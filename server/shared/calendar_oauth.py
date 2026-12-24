"""Owner-wide Calendar OAuth and workspace-scoped deferred requests in the vault."""
import base64
import hashlib
import json
import os
import re
import secrets
import sqlite3
import threading
import time
import uuid
from contextlib import closing
from http.client import HTTPException
from pathlib import Path
from urllib.parse import quote, urlencode, urlsplit

from calendar_events import BASE, NAME, SCOPES, CalendarError, ensure, execute, plan

PREFIX="/shared/calendar/"
DESKTOP_REDIRECT="http://127.0.0.1:1"
TOKEN="https://oauth2.googleapis.com/token"
USER="https://openidconnect.googleapis.com/v1/userinfo"


def digest(s):
    return hashlib.sha256(s.encode()).hexdigest()


def canonical(value):
    return json.dumps(value,sort_keys=True,separators=(",",":"),ensure_ascii=False)


def connection_key(owner,account):
    return canonical(["calendar-owner-v1",owner,account])


def summary(result):
    status=result.get("status")
    if status=="failed":return "Google 캘린더 · "+result["message"]
    if status=="written_unverified":return "Google 캘린더에 저장했습니다. 저장 후 다시 조회한 결과는 확인하지 못했습니다."
    if status=="write_unknown":return "Google 캘린더의 저장 결과를 확인하지 못했습니다. 다시 등록하기 전에 일정을 확인해 주세요."
    def line(e):
        when=lambda k: e.get(k,{}).get("dateTime") or e.get(k,{}).get("date","")
        def plain(value):
            return re.sub(r"([\\`*_{}\[\]()<>#!|~])",r"\\\1"," ".join(str(value).split()))
        return f"{plain(e.get('summary','(제목 없음)'))} · {plain(when('start'))} ~ {plain(when('end'))}"+(" · "+plain(e["location"]) if e.get("location") else "")
    if "items" in result:
        items=result["items"]
        return f"Google 캘린더에서 일정 {len(items)}개를 확인했습니다."+("\n"+"\n".join(line(e) for e in items[:40]) if items else "")
    if "timeZone" in result:return f"Google 캘린더 연결을 확인했습니다. {result['id']} · {result['timeZone']}"
    event=result.get("event",result)
    url=event.get("htmlLink","")
    link="\n[Google 캘린더에서 보기]("+quote(url,safe=":/?&=%.-_")+")" if url.startswith("https://www.google.com/calendar/") or url.startswith("https://calendar.google.com/") else ""
    return ("같은 일정이 이미 있습니다." if status=="already_exists" else "Google 캘린더에서 일정을 확인했습니다.")+"\n"+line(event)+link


class Calendar:
    def __init__(self,vault,origin,client,secret,authority,desktop=False):
        self.desktop=desktop
        self.vault,self.origin,self.client,self.secret,self.authority=vault,origin,client,secret,authority
        self.lock=threading.RLock()
        with closing(vault.connect()) as db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS cal_jobs(id TEXT PRIMARY KEY,ticket TEXT UNIQUE,owner TEXT,space TEXT,
                  chat TEXT,turn TEXT,grant_key TEXT,expected TEXT,expires INTEGER,status TEXT,task BLOB,result BLOB);
                CREATE TABLE IF NOT EXISTS cal_flows(state TEXT PRIMARY KEY,owner TEXT,space TEXT,session TEXT,
                  ticket TEXT,expires INTEGER,verifier TEXT);
            """)

            if "app" not in {row[1] for row in db.execute("PRAGMA table_info(cal_flows)")}:
                db.execute("ALTER TABLE cal_flows ADD COLUMN app BLOB")
            self.initialize_connections(db)

    def initialize_connections(self,db):
        # DDL and re-encryption must roll back together, including on a bad vault key.
        with db:
            db.execute("BEGIN IMMEDIATE")
            legacy=any(row["name"]=="space" for row in db.execute("PRAGMA table_info(cal_connections)"))
            if legacy:
                db.execute("ALTER TABLE cal_connections RENAME TO cal_workspace_connections")
            db.execute("""CREATE TABLE IF NOT EXISTS cal_connections(
                owner TEXT PRIMARY KEY NOT NULL,account TEXT NOT NULL,calendar TEXT,timezone TEXT,
                scopes TEXT,expiry INTEGER,sealed BLOB NOT NULL,status TEXT NOT NULL)""")
            if not legacy:return
            # Older versions required one Google account across all of an owner's spaces.
            # Prefer a connected grant, then the most recent access-token expiry.
            selected={}
            for row in db.execute("""SELECT * FROM cal_workspace_connections
                    ORDER BY owner, (status='connected') DESC, expiry DESC, rowid DESC"""):
                owner,account=row["owner"],row["account"]
                if owner in selected:
                    ensure(selected[owner]==account,"소유자에게 서로 다른 Google 계정이 연결되어 있습니다.")
                    continue
                selected[owner]=account
                values=self.unseal(row["sealed"],canonical([owner,row["space"],account]))
                db.execute("INSERT INTO cal_connections VALUES(?,?,?,?,?,?,?,?)",
                           (owner,account,row["calendar"],row["timezone"],row["scopes"],row["expiry"],
                            self.seal(values,connection_key(owner,account)),row["status"]))
            db.execute("DROP TABLE cal_workspace_connections")

    @classmethod
    def configured(cls,vault,authority,directory=Path("/run/google-calendar")):
        mode=directory/"mode"
        desktop=mode.is_file() and mode.read_text().strip()=="desktop-manual"
        if not desktop and not (directory/"client-id").exists():return None
        with closing(vault.connect()) as db:
            if db.execute("SELECT 1 FROM credentials WHERE name=?",(NAME,)).fetchone():return None
        ensure(len((directory/"control-key").read_text().strip())>=32,"캘린더 서비스 키 설정을 확인하세요.")
        origin=(directory/"origin").read_text().strip()
        client,secret=("","") if desktop else [(directory/k).read_text().strip() for k in ("client-id","client-secret")]
        import re,ipaddress
        url=urlsplit(origin)
        ensure((desktop or (client and secret)) and url.scheme=="https" and url.hostname and url.netloc==url.hostname
               and "." in url.hostname and re.fullmatch(r"[a-z0-9.-]+",url.hostname) and origin=="https://"+url.hostname,
               "Google 캘린더 OAuth 설정을 확인하세요.")
        if desktop:return cls(vault,origin,client,secret,authority,desktop=True)
        try:ipaddress.ip_address(url.hostname)
        except ValueError:return cls(vault,origin,client,secret,authority)
        raise CalendarError("공인 HTTPS 도메인을 설정하세요.")

    def seal(self,value,key):
        nonce=os.urandom(12)
        return nonce+self.vault.cipher.encrypt(nonce,canonical(value).encode(),key.encode())

    def unseal(self,blob,key):
        return json.loads(self.vault.cipher.decrypt(blob[:12],blob[12:],key.encode()))

    def remote(self,method,url,body=None,headers=None,form=False):
        h=dict(headers or {})
        raw=None
        if body is not None:
            h["Content-Type"]="application/x-www-form-urlencoded" if form else "application/json"
            raw=(urlencode(body) if form else canonical(body)).encode()
        try:
            response=self.vault.send(urlsplit(url),method,h,raw)
            data=json.loads(response["body"])
            ensure(isinstance(data,dict),"Google 응답 형식 오류",502)
            return response["httpStatus"],data
        except (OSError,HTTPException,ValueError) as exc:
            raise CalendarError("Google 응답을 확인할 수 없습니다.",503) from None

    def api(self,access):
        def call(method,url,body=None,headers=None):
            status,data=self.remote(method,url,body,dict(headers or {},Authorization="Bearer "+access))
            ensure(200<=status<300,f"Google Calendar API 요청 실패 (HTTP {status})",status)
            return data
        return call

    def exchange(self,app=None,**fields):
        client,secret=app or (self.client,self.secret)
        return self.remote("POST",TOKEN,dict(fields,client_id=client,client_secret=secret),form=True)

    def connection(self,db,ctx):
        return db.execute("SELECT * FROM cal_connections WHERE owner=?",(ctx["owner"],)).fetchone()

    def metadata(self,ctx):
        with closing(self.vault.connect()) as db:
            c=db.execute("SELECT status,calendar,timezone FROM cal_connections WHERE owner=?",(ctx["owner"],)).fetchone()
            return dict(name=NAME,origin="https://www.googleapis.com",type="oauth",status=c["status"] if c else "disconnected",
                        account=c["calendar"] if c else None,timeZone=c["timezone"] if c else None)

    def access(self,db,c):
        aad=connection_key(c["owner"],c["account"])
        creds=self.unseal(c["sealed"],aad)
        if c["expiry"]>time.time()+90:return creds["access_token"]
        status,new=self.exchange(creds.get("app"),grant_type="refresh_token",refresh_token=creds["refresh_token"])
        if new.get("error")=="invalid_grant":
            with db:db.execute("UPDATE cal_connections SET status='reconnect' WHERE owner=?",(c["owner"],))
            raise CalendarError("Google 캘린더 재연결이 필요합니다.",401)
        ensure(status==200 and new.get("access_token"),"Google 토큰 갱신을 완료하지 못했습니다.",503)
        creds["access_token"]=new["access_token"]
        if new.get("refresh_token"):creds["refresh_token"]=new["refresh_token"]
        with db:db.execute("UPDATE cal_connections SET sealed=?,expiry=? WHERE owner=?",
                           (self.seal(creds,aad),int(time.time())+int(new["expires_in"]),c["owner"]))
        return creds["access_token"]

    def perform(self,db,c,task,key):
        def run(connection):
            api=self.api(self.access(db,connection))
            calendar=api("GET",BASE+"?fields=id,timeZone")
            ensure(calendar.get("id")==connection["calendar"] and calendar.get("timeZone"),
                   "기본 캘린더 정보가 변경됐습니다. 계정을 다시 확인하세요.",401)
            return execute(api,task,key,calendar)
        try:return run(c)
        except CalendarError as exc:
            if exc.status!=401 or self.connection(db,c)["status"]!="connected":
                raise
        # Google can invalidate an access token before its advertised expiry.
        with db:db.execute("UPDATE cal_connections SET expiry=0 WHERE owner=?",(c["owner"],))
        return run(self.connection(db,c))

    def request(self,ctx,data):
        task=plan(data)
        key=str(uuid.uuid5(uuid.UUID(ctx["turn"]),canonical(task)))
        with self.lock,closing(self.vault.connect()) as db:
            c=self.connection(db,ctx)
            job=db.execute("SELECT * FROM cal_jobs WHERE id=? AND owner=? AND space=?",(key,ctx["owner"],ctx["space"])).fetchone()
            if job and job["result"]:
                return self.unseal(job["result"],key)
            if not job and c and c["status"]=="connected":
                try:return self.perform(db,c,task,key)
                except CalendarError as exc:
                    if exc.status!=401:raise
                    with db:db.execute("UPDATE cal_connections SET status='reconnect' WHERE owner=?",(ctx["owner"],))
            if ctx.get("schedulePolicy") is not None:
                raise CalendarError("예약 실행 전에 Google 캘린더 재연결이 필요합니다.",401)
            if ctx.get("phone"):
                return {"status":"authorization_required","operation":task["op"],"retryAfterConnection":True,
                        "connectUrl":self.origin+PREFIX+"manage?"+urlencode({"space":ctx["space"]})}
            if job:
                if job["status"]!="waiting":return {"status":job["status"]}
                ensure(job["expires"]>time.time(),"연결 링크가 만료됐습니다. 새 대화 요청으로 다시 시작하세요.",410)
                ticket=job["ticket"]
            else:
                ticket=secrets.token_urlsafe(32)
                with db:db.execute("INSERT INTO cal_jobs VALUES(?,?,?,?,?,?,?,?,?,'waiting',?,NULL)",
                    (key,ticket,ctx["owner"],ctx["space"],ctx["chat"],ctx["turn"],ctx["grant"],c["account"] if c else None,
                     int(time.time())+900,self.seal(task,key)))
            return {"status":"authorization_required","connectUrl":self.origin+PREFIX+"connect?"+urlencode({"ticket":ticket}),
                    "operation":task["op"],"expiresInSeconds":max(0,int((job["expires"] if job else time.time()+900)-time.time()))}

    def job(self,db,ticket):
        j=db.execute("SELECT * FROM cal_jobs WHERE ticket=? AND expires>? AND status='waiting'",(ticket,time.time())).fetchone()
        ensure(j,"연결 요청이 만료됐거나 이미 처리됐습니다.",410)
        return j

    def saved_app(self,ctx):
        with closing(self.vault.connect()) as db:
            c=self.connection(db,ctx)
            if c:
                return self.unseal(c["sealed"],connection_key(c["owner"],c["account"])).get("app")

    def begin(self,ctx,ticket="",app=None):
        ensure(bool(app)==self.desktop,"OAuth 클라이언트 유형을 확인하세요.")
        if app:
            ensure(len(app)==2 and re.fullmatch(r"[A-Za-z0-9._-]+\.apps\.googleusercontent\.com",app[0]) and
                   len(app[0])<=256 and re.fullmatch(r"[A-Za-z0-9_-]{1,256}",app[1]),"데스크톱 앱의 클라이언트 ID와 시크릿을 확인하세요.")
        with self.lock,closing(self.vault.connect()) as db,db:
            if ticket:
                j=self.job(db,ticket)
                ensure(j["space"]==ctx["space"] and j["owner"]==ctx["owner"],"연결 권한이 없습니다.",403)
            state,verifier=secrets.token_urlsafe(32),secrets.token_urlsafe(48)
            db.execute("DELETE FROM cal_flows WHERE expires<=? OR (owner=? AND space=? AND ticket=?)",
                       (time.time(),ctx["owner"],ctx["space"],ticket))
            db.execute("INSERT INTO cal_flows(state,owner,space,session,ticket,expires,verifier,app) VALUES(?,?,?,?,?,?,?,?)",(digest(state),ctx["owner"],ctx["space"],ctx["session"],ticket,time.time()+600,verifier,self.seal(app,"app:"+digest(state)) if app else None))
        challenge=base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        return "https://accounts.google.com/o/oauth2/v2/auth?"+urlencode(dict(client_id=app[0] if app else self.client,
            redirect_uri=DESKTOP_REDIRECT if app else self.origin+PREFIX+"callback",response_type="code",scope=" ".join(sorted(SCOPES)),
            state=state,code_challenge=challenge,code_challenge_method="S256",access_type="offline",prompt="consent select_account"))

    def finish(self,state,code,session_auth,manual_ticket=None):
        with self.lock,closing(self.vault.connect()) as db:
            f=db.execute("SELECT * FROM cal_flows WHERE state=? AND expires>?",(digest(state),time.time())).fetchone()
            ensure(f,"승인 요청이 만료됐거나 이미 처리됐습니다.",403)
            ensure((manual_ticket is not None)==bool(f["app"]) and
                   (manual_ticket is None or manual_ticket==f["ticket"]),"승인을 시작한 연결 화면을 사용하세요.",403)
            app=self.unseal(f["app"],"app:"+digest(state)) if f["app"] else None
            ctx=session_auth(f["space"])
            ensure(ctx["owner"]==f["owner"] and ctx["space"]==f["space"] and ctx["session"]==f["session"],
                   "승인을 시작한 브라우저에서 다시 연결하세요.",403)
            with db:db.execute("DELETE FROM cal_flows WHERE state=?",(digest(state),))
            j=self.job(db,f["ticket"]) if f["ticket"] else None
            if not code:
                if j:self.complete(db,j,{"status":"failed","message":"Google 승인이 취소되었습니다."})
                raise CalendarError("Google 승인이 취소되었습니다.")
            status,tokens=self.exchange(app,grant_type="authorization_code",code=code,code_verifier=f["verifier"],redirect_uri=DESKTOP_REDIRECT if app else self.origin+PREFIX+"callback")
            ensure(status==200 and tokens.get("access_token"),"Google 승인을 다시 시작하세요.",403)
            granted=set(tokens.get("scope","").split())
            ensure(SCOPES<=granted,"요청한 캘린더 권한을 모두 승인해 주세요.",403)
            api=self.api(tokens["access_token"])
            account=api("GET",USER).get("sub")
            cal=api("GET",BASE+"?fields=id,timeZone")
            ensure(account and cal.get("id") and cal.get("timeZone"),"기본 캘린더를 확인할 수 없습니다.",502)
            old=self.connection(db,ctx)
            ensure((not old or old["account"]==account)
                   and (not j or not j["expected"] or j["expected"]==account),"기존에 연결한 Google 계정을 선택하세요.",409)
            aad=connection_key(ctx["owner"],account)
            previous=self.unseal(old["sealed"],aad) if old and old["account"]==account else {}
            refresh=tokens.get("refresh_token") or (previous.get("refresh_token") if previous.get("app")==app else None)
            ensure(refresh,"오프라인 접근 권한을 다시 승인하세요.",403)
            values=dict(refresh_token=refresh,access_token=tokens["access_token"])
            if app:values["app"]=app
            sealed=self.seal(values,aad)
            with db:
                db.execute("INSERT OR REPLACE INTO cal_connections VALUES(?,?,?,?,?,?,?,'connected')",
                           (ctx["owner"],account,cal["id"],cal["timeZone"]," ".join(sorted(granted)),
                            int(time.time())+int(tokens["expires_in"]),sealed))
                if j:db.execute("UPDATE cal_jobs SET status='ready',expected=? WHERE id=?",(account,j["id"]))
            return "/shared/?"+urlencode({"chat":j["chat"],"space":ctx["space"]}) if j else PREFIX+"manage?"+urlencode({"space":ctx["space"]})

    def complete(self,db,j,result):
        with db:db.execute("UPDATE cal_jobs SET status='notify',result=? WHERE id=?",(self.seal(result,j["id"]),j["id"]))

    def disconnect(self,ctx):
        with self.lock,closing(self.vault.connect()) as db,db:
            scope=(ctx["owner"],)
            db.execute("DELETE FROM cal_connections WHERE owner=?",scope)
            db.execute("DELETE FROM cal_flows WHERE owner=?",scope)
            for j in db.execute("SELECT * FROM cal_jobs WHERE owner=? AND status IN ('waiting','ready')",scope).fetchall():
                result=self.seal({"status":"failed","message":"연결 해제로 요청이 취소됐습니다."},j["id"])
                db.execute("UPDATE cal_jobs SET status='notify',result=? WHERE id=?",(result,j["id"]))

    def tick(self):
        with self.lock,closing(self.vault.connect()) as db:
            rows=db.execute("""SELECT * FROM cal_jobs WHERE status IN ('ready','notify')
                             OR (status='waiting' AND expires<=?) ORDER BY rowid""",(time.time(),)).fetchall()
            for j in rows:
                auth={"turn":j["turn"],"grant":j["grant_key"],"job":j["id"]}
                try:
                    ctx=self.authority(auth)
                    if ctx.get("gone") or ctx.get("owner")!=j["owner"] or ctx.get("space")!=j["space"]:
                        with db:db.execute("DELETE FROM cal_jobs WHERE id=?",(j["id"],))
                        continue
                    if j["status"]=="notify":
                        result=self.unseal(j["result"],j["id"])
                        task=self.unseal(j["task"],j["id"])
                        delivery=dict(auth,message=summary(result)[:16000])
                        if task["op"] in ("get","calendar","list") and result.get("status")!="failed":
                            observation=result
                            if len(canonical(result))>16000:
                                observation={"partial":True,"items":result.get("items",[])[:3]}
                            delivery["observation"]={"task":task,"result":observation}
                        if self.authority(delivery).get("delivered"):
                            with db:db.execute("UPDATE cal_jobs SET status='done' WHERE id=?",(j["id"],))
                        continue
                    c=self.connection(db,ctx)
                    try:
                        ensure(j["status"]=="ready","연결 요청이 만료되었습니다.",410)
                        ensure(c and c["status"]=="connected" and c["account"]==j["expected"],"연결을 다시 확인하세요.")
                        result=self.perform(db,c,self.unseal(j["task"],j["id"]),j["id"])
                    except CalendarError as exc:result=dict(status="failed",message=str(exc))
                    self.complete(db,j,result)
                except (OSError,HTTPException,sqlite3.Error,CalendarError):
                    continue
            with db:db.execute("DELETE FROM cal_jobs WHERE status='done' AND expires<?",(time.time()-86400,))

    def run(self):
        while True:
            try:self.tick()
            except Exception:
                print("calendar worker: processing interrupted; will retry",flush=True)
            time.sleep(2)
