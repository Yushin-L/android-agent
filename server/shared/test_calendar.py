import concurrent.futures
import json
import subprocess
import sys
import time
import unittest
import uuid
from contextlib import closing
from http.client import HTTPConnection
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.parse import parse_qs, urlencode, urlsplit

import credential_broker
import test_credentials
from calendar_events import BASE, SCOPES, NAME, CalendarError, plan
from calendar_oauth import Calendar, canonical
from github_login import new_session
from phone_tool import credential_call
from store import dispatch, transaction


class CalendarTest(unittest.TestCase):
    def setUp(self):
        self.fx=test_credentials.SharedCredentialTest()
        self.addCleanup(self.fx.doCleanups)
        self.fx.setUp()
        fx=self.fx
        fx.app.github=SimpleNamespace(owner=1234)
        key=fx.file.parent/"control-key"
        key.write_text("fixture-authority-key"*3)
        for target in ("calendar_authority.CONTROL_KEY","credential_broker.CALENDAR_KEY"):
            p=patch(target,key);p.start();self.addCleanup(p.stop)
        self.vault=fx.endpoint.vault
        self.vault.send=self.google
        self.auth=lambda scope:credential_broker.authorize({},scope)
        self.cal=Calendar(self.vault,fx.app.origin,"fixture-client","fixture-secret",self.auth)
        fx.endpoint.calendar=self.cal
        self.stored={}
        self.calls=[]
        self.reject=False
        self.lose_write=False
        self.fail_verify=False
        self.bad_scope=False
        self.task={"summary":"치과","start":{"dateTime":"2027-02-01T15:00:00+09:00"},
                   "end":{"dateTime":"2027-02-01T16:00:00+09:00"},"location":"서울"}

    def google(self,url,method,headers,body):
        self.calls.append((method,url.path))
        code=200
        if url.hostname=="oauth2.googleapis.com":
            form=parse_qs(body.decode())
            self.assertEqual(form["client_secret"],["fixture-secret"])
            if form["grant_type"]==["refresh_token"]:
                self.assertEqual(form["refresh_token"],["private-refresh"])
                if self.reject:code,data=400,{"error":"invalid_grant"}
                else:data={"access_token":"refreshed-access","expires_in":3600}
            else:
                self.assertTrue(form["code_verifier"][0])
                data={"access_token":"private-access","refresh_token":"private-refresh","scope":" ".join(SCOPES) if not self.bad_scope else "openid","expires_in":3600}
        else:
            self.assertIn(headers["Authorization"],("Bearer private-access","Bearer refreshed-access"))
            if url.hostname=="openidconnect.googleapis.com":data={"sub":"google-account"}
            elif url.path.endswith("/primary"):data={"id":"test@example.test","timeZone":"Asia/Seoul"}
            elif method=="POST":
                event=json.loads(body);self.assertNotIn(event["id"],self.stored)
                self.stored[event["id"]]=dict(event,status="confirmed",etag='"v1"',htmlLink="https://calendar.google.com/calendar/event")
                if self.lose_write:raise TimeoutError()
                data={"id":event["id"]}
            elif url.path.endswith("/events"):
                query=parse_qs(url.query);self.assertEqual(query["singleEvents"],["true"])
                data={"items":list(self.stored.values())} if "pageToken" in query else {"items":[],"nextPageToken":"next"}
            else:
                key=url.path.rsplit("/",1)[-1]
                if key not in self.stored:code,data=404,{}
                elif method=="PATCH":
                    self.assertEqual(headers["If-Match"],self.stored[key]["etag"])
                    self.stored[key].update(json.loads(body));data={"id":key}
                elif self.fail_verify:code,data=503,{}
                else:data=self.stored[key]
        return dict(httpStatus=code,body=json.dumps(data),contentType="application/json")

    def browser(self,path,headers=None,form=None):
        with closing(HTTPConnection("127.0.0.1",self.fx.endpoint.server_port)) as conn:
            conn.request("POST" if form else "GET",path,form,headers if headers is not None else self.fx.web)
            response=conn.getresponse()
            return response.status,response.getheader("Location"),response.read().decode()

    def call(self,method="GET",sub="",body=None,*,run=None):
        args=dict(credential=NAME,method=method,url=BASE+sub)
        if body is not None:args["body"]=json.dumps(body)
        turn,runner=run or (self.fx.turn,self.fx.runner)
        reply=json.loads(credential_call(turn,runner,"credential_request",args))
        return json.loads(reply["body"])

    def other_run(self):
        sid,cid,tid,rid=[str(uuid.uuid4()) for _ in range(4)]
        with transaction(self.fx.db) as db:
            for action,args in [('space',dict(id=sid,title="other")),('chat',dict(id=cid,space=sid,title="other")),
                                ('send',dict(id=tid,chat=cid,prompt="other")),('claim',dict(id=tid,chat=cid,runner=rid))]:
                dispatch(db,"web",dict(action=action,**args),True)
        return sid,(tid,rid)

    def legacy_connections(self,rows):
        with closing(self.vault.connect()) as db,db:
            db.execute("DROP TABLE cal_connections")
            db.execute("""CREATE TABLE cal_connections(owner TEXT,space TEXT,account TEXT,calendar TEXT,
                timezone TEXT,scopes TEXT,expiry INTEGER,sealed BLOB,status TEXT,PRIMARY KEY(owner,space))""")
            for owner,space,account,expiry,status in rows:
                creds=dict(access_token="private-access",refresh_token="private-refresh",
                           app=["fixture.apps.googleusercontent.com","fixture-secret"])
                sealed=self.cal.seal(creds,canonical([owner,space,account]))
                db.execute("INSERT INTO cal_connections VALUES(?,?,?,?,?,?,?,?,?)",
                           (owner,space,account,"test@example.test","Asia/Seoul"," ".join(SCOPES),expiry,sealed,status))

    def test_migrate_desktop_grants_and_refresh_from_another_space(self):
        self.legacy_connections([
            ("1234","older","google-account",1,"connected"),
            ("1234",self.fx.space,"google-account",2,"connected"),
            ("1234","broken","google-account",3,"reconnect"),
            ("5678","other","second-account",4,"reconnect")])
        sid,run=self.other_run()
        for _ in range(2):
            cal=Calendar(self.vault,self.fx.app.origin,"","",self.auth,desktop=True)
            self.fx.endpoint.calendar=cal
            with closing(self.vault.connect()) as db:
                rows=db.execute("SELECT owner,expiry,status FROM cal_connections ORDER BY owner")
                self.assertEqual([tuple(r) for r in rows],[("1234",2,"connected"),("5678",4,"reconnect")])
            self.assertEqual(cal.saved_app(dict(owner="1234",space=sid)),["fixture.apps.googleusercontent.com","fixture-secret"])
        self.assertEqual(self.calls,[])
        self.assertEqual(self.call(run=run)["id"],"test@example.test")
        self.assertEqual(self.call()["id"],"test@example.test")
        self.assertEqual(self.calls.count(("POST","/token")),1)
        cal.disconnect(dict(owner="1234",space=sid))
        self.assertEqual(cal.metadata(dict(owner="5678"))["status"],"reconnect")
        self.assertEqual(cal.metadata(dict(owner="1234"))["status"],"disconnected")
        for value in (b"fixture-secret",b"private-refresh",b"private-access"):
            self.assertNotIn(value,self.fx.file.read_bytes())

    def test_migration_rolls_back_on_invalid_ciphertext_or_conflicting_accounts(self):
        from cryptography.exceptions import InvalidTag
        self.legacy_connections([("1234","one","account",2,"connected"),("1234","two","other",1,"connected")])
        with self.assertRaises(CalendarError):
            Calendar(self.vault,self.fx.app.origin,"","",self.auth)
        with closing(self.vault.connect()) as db,db:
            self.assertEqual(db.execute("SELECT count(space) FROM cal_connections").fetchone()[0],2)
            db.execute("UPDATE cal_connections SET space='changed' WHERE space='one'")
        with self.assertRaises(InvalidTag):
            Calendar(self.vault,self.fx.app.origin,"","",self.auth)
        with closing(self.vault.connect()) as db:
            self.assertEqual(db.execute("SELECT count(space) FROM cal_connections").fetchone()[0],2)

    def test_approval_only_runs_original_job_across_spaces(self):
        sid,run=self.other_run()
        first=self.start()
        second=self.start(self.call("POST","/events",dict(self.task,summary="other"),run=run))
        self.assertIn(self.fx.chat,self.browser(first)[1])
        self.cal.tick()
        self.assertEqual([e["summary"] for e in self.stored.values()],["치과"])
        self.assertEqual(self.call(run=run)["id"],"test@example.test")
        with closing(self.vault.connect()) as db:
            self.assertEqual(db.execute("SELECT status FROM cal_jobs WHERE space=?",(sid,)).fetchone()[0],"waiting")
        self.cal.disconnect(dict(owner="1234",space=self.fx.space))
        self.assertIn("/notice",self.browser(second)[1])
        self.cal.tick()
        self.assertEqual(len(self.stored),1)

    def test_isolated_phone_key_requires_active_paired_turn(self):
        f=self.fx
        name="demo.api"
        self.assertEqual(f.api(f.phone,"credential_create",name=name,origin="https://api.example.org",
            header="Authorization",bearer=True,token=f.expected)[0],200)
        action="credential_phone_environment"
        scope=dict(name=name,harness="freehand",space=f.space,turn=f.turn,runner=f.runner)
        with patch.dict("os.environ",ANDROID_ISOLATED_SHELL="1"):
            self.assertEqual(f.api(f.phone,action,**scope)[0],403)  # running web turn
            with transaction(f.db) as db:
                db.execute("UPDATE turns SET host='phone' WHERE id=?",(f.turn,))
            with patch.dict("os.environ",ANDROID_ISOLATED_SHELL="0"):
                self.assertEqual(f.api(f.phone,action,**scope)[0],403)
                self.assertFalse(f.api(f.phone,"credential_list",space=f.space)[1]["phoneShellEnabled"])
            metadata=f.api(f.phone,"credential_list",space=f.space,harness="freehand")[1]
            self.assertTrue(metadata["phoneShellEnabled"])
            self.assertNotIn(f.expected,str(metadata))
            self.assertEqual(metadata["credentials"][0]["bashVariable"],"DEMO_API_PAT")
            self.assertEqual(f.api(f.phone,action,**scope),(200,dict(variable="DEMO_API_PAT",value=f.expected)))
            for user,change in [(f.web,{}),({},{}),(f.phone,dict(space=str(uuid.uuid4()))),
                (f.phone,dict(runner=str(uuid.uuid4()))),(f.phone,dict(name=NAME)),
                (f.phone,dict(runner="")),(f.phone,dict(harness="other")),(dict(f.phone,Cookie="test=1"),{}),
                (dict(f.phone,Origin=f.app.origin),{}),(f.phone,dict(extra=True))]:
                status,data=f.api(user,action,**(scope|change))
                self.assertNotEqual(status,200)
                self.assertNotIn(f.expected,str(data))
            with transaction(f.db) as db:
                db.execute("UPDATE turns SET stop=1 WHERE id=?",(f.turn,))
            self.assertEqual(f.api(f.phone,action,**scope)[0],403)

    def test_phone_shell_rechecks_key_and_rejects_scheduled_scope(self):
        f=self.fx
        action="credential_phone_environment"
        scope=dict(name="demo.api",harness="freehand",space=f.space,turn=f.turn,runner=f.runner)
        with transaction(f.db) as db:
            db.execute("UPDATE turns SET host='phone' WHERE id=?",(f.turn,))
        def create(name,value):
            status,reply=f.api(f.web,"credential_create",name=name,origin="https://api.example.org",
                header="Authorization",bearer=True,token=value)
            self.assertEqual(status,200)
            return reply["revision"]
        with patch.dict("os.environ",ANDROID_ISOLATED_SHELL="1"):
            revision=create("demo.api",f.expected)
            create("demo-api","unselected-value")
            self.assertEqual(f.api(f.phone,action,**scope),(200,dict(variable="DEMO_API_PAT",value=f.expected)))
            self.assertEqual(f.api(f.web,"credential_replace",name="demo.api",revision=revision,token="new-value")[0],200)
            self.assertEqual(f.api(f.phone,action,**scope),(200,dict(variable="DEMO_API_PAT",value="new-value")))
            with transaction(f.db) as db:
                dispatch(db,"web",dict(action="schedule_create",id=str(uuid.uuid4()),space=f.space,
                    name="test",prompt="test",repeat="daily",clock="11:00"))
                db.execute("INSERT INTO schedule_runs SELECT id,'test',0,0,?,?,policy FROM schedules",
                           (f.chat,f.turn))
            self.assertEqual(f.api(f.phone,action,**scope)[0],403)
            with transaction(f.db) as db:
                db.execute("DELETE FROM schedule_runs WHERE turn=?",(f.turn,))
            rows=f.api(f.web,"credential_list")[1]["credentials"]
            revision=next(row["revision"] for row in rows if row["name"]=="demo.api")
            self.assertEqual(f.api(f.web,"credential_delete",name="demo.api",revision=revision)[0],200)
            self.assertEqual(f.api(f.phone,action,**scope)[0],404)

    def test_phone_shares_connection_but_requires_its_own_active_space(self):
        f=self.fx
        self.browser(self.start())
        self.cal.tick()
        def status(space):
            return f.api(f.phone,"credential_list",space=space)[1]["credentials"][-1]["status"]
        self.assertEqual(status(f.space),"connected")
        turn,runner,other,chat=[str(uuid.uuid4()) for _ in range(4)]
        with transaction(f.db) as db:
            dispatch(db,"web",dict(action="space",id=other,title="Other"),True)
            dispatch(db,"web",dict(action="chat",id=chat,space=other,title="Other"),True)
            db.execute("UPDATE turns SET state='completed' WHERE id=?",(f.turn,))
            db.execute("INSERT INTO turns(id,chat,host,origin,prompt,state,stamp,runner) VALUES(?,?,'phone','phone','fixture','running',?,?)",
                       (turn,chat,int(time.time()),runner))
        self.assertEqual(status(other),"connected")
        args=dict(credential="shared:"+NAME,method="GET",url=BASE,space=other,turn=turn,runner=runner)
        for user,change in [(f.web,{}),({},{}),(f.phone,dict(space=f.space)),(f.phone,dict(runner=f.runner)),
                            (f.phone,dict(turn=f.turn,runner=f.runner)),(dict(f.phone,Origin="https://other.test"),{})]:
            self.assertEqual(f.api(user,"credential_request",**(args|change))[0],403)
        code,response=f.api(f.phone,"credential_request",**args)
        self.assertEqual((code,response["httpStatus"]),(200,200))
        self.assertIn("test@example.test",response["body"])
        with closing(self.vault.connect()) as db,db:
            db.execute("UPDATE cal_connections SET status='reconnect'")
        self.assertEqual(status(f.space),"reconnect")
        reply=f.api(f.phone,"credential_request",**args)[1]
        self.assertEqual(reply["httpStatus"],202)
        self.assertTrue(json.loads(reply["body"])["retryAfterConnection"])
        with transaction(f.db) as db:db.execute("UPDATE turns SET stop=1 WHERE id=?",(turn,))
        self.assertEqual(f.api(f.phone,"credential_request",**args)[0],403)

    def start(self,request=None):
        link=urlsplit((request or self.call("POST","/events",self.task))["connectUrl"])
        status,google,_=self.browser(link.path+"?"+link.query)
        self.assertEqual(status,303)
        params=parse_qs(urlsplit(google).query)
        self.assertEqual(params["access_type"],["offline"])
        self.assertEqual(params["code_challenge_method"],["S256"])
        return "/shared/calendar/callback?"+urlencode(dict(code="private-code",state=params["state"][0]))

    def test_chat_link_resume_and_idempotency(self):
        callback=self.start()
        with transaction(self.fx.db) as db:other={"Cookie":"web_session="+new_session(db)}
        self.assertIn("/notice",self.browser(callback,other)[1])
        self.assertIn(self.fx.chat,self.browser(callback)[1])
        self.assertIn("/notice",self.browser(callback)[1])
        self.assertNotIn("private-code",self.browser(callback)[1])
        self.assertEqual(len(self.stored),0)
        # Recover a pending operation after the MCP process and vault instance have gone away.
        restarted=Calendar(self.vault,self.fx.app.origin,"fixture-client","fixture-secret",self.auth)
        self.lose_write=True
        restarted.tick()
        restarted.tick()
        self.assertEqual(len(self.stored),1)
        with transaction(self.fx.db) as db:
            fx=self.fx
            dispatch(db,"web",dict(action="update",id=fx.turn,chat=fx.chat,runner=fx.runner,state="completed",answer="승인 링크"),True)
        restarted.tick();restarted.tick()
        with transaction(self.fx.db) as db:
            rows=dispatch(db,"web",dict(action="read",chat=self.fx.chat,view="conversation"))["turns"]
        self.assertEqual(len(rows),2)
        self.assertIn("치과",rows[-1]["answer"]);self.assertIn("15:00",rows[-1]["answer"])
        self.assertIn("calendar.google.com",rows[-1]["answer"])
        for path in (self.fx.db,self.fx.file):
            raw=path.read_bytes()
            for secret in (b"private-access",b"private-refresh",b"private-code",b"fixture-secret"):
                self.assertNotIn(secret,raw)

    def test_desktop_chat_registration_and_refresh(self):
        from html import unescape
        import re
        from calendar_oauth import DESKTOP_REDIRECT
        fx=self.fx
        directory=fx.file.parent/"desktop-config"
        directory.mkdir()
        for k,v in {"mode":"desktop-manual","origin":"https://192.0.2.1","control-key":"fixture-authority-key"*3}.items():
            (directory/k).write_text(v)
        fx.app.origin=(directory/"origin").read_text()
        fx.web["Origin"]=fx.app.origin
        self.cal=Calendar.configured(self.vault,self.auth,directory)
        fx.endpoint.calendar=self.cal
        req=self.call()
        link=urlsplit(req["connectUrl"])
        path=link.path+"?"+link.query
        self.assertIn("데스크톱 클라이언트 ID",self.browser(path)[2])
        self.assertEqual(self.browser(path,{})[0],403)
        fields=urlencode(dict(action="start",client="fixture.apps.googleusercontent.com",secret="fixture-secret"))
        self.assertEqual(self.browser(path,dict(fx.web,Origin="https://other.test"),fields)[0],403)
        headers=dict(fx.web,**{"Content-Type":"application/x-www-form-urlencoded"})
        status,_,html=self.browser(path,headers,fields)
        self.assertEqual(status,200)
        url=unescape(re.search(r'href="(https://accounts.google.com/[^"]+)"',html)[1])
        params=parse_qs(urlsplit(url).query)
        self.assertEqual(params["redirect_uri"],[DESKTOP_REDIRECT])
        self.assertEqual(params["code_challenge_method"],["S256"])
        self.assertNotIn("fixture-secret",html)
        state=params["state"][0]
        def submit(host=DESKTOP_REDIRECT,returned_state=None):
            return urlencode(dict(action="finish",state=state,response=host+"/?"+urlencode(dict(code="fixture-code",state=returned_state or state))))
        self.assertEqual(self.browser(path,headers,submit("https://other.test"))[0],400)
        self.assertEqual(self.browser(path,headers,submit(returned_state="different"))[0],403)
        with transaction(fx.db) as db:other=dict(headers,Cookie="web_session="+new_session(db))
        self.assertEqual(self.browser(path,other,submit())[0],403)
        self.assertIn(fx.chat,self.browser(path,headers,submit())[1])
        with closing(self.vault.connect()) as db,db:
            self.assertEqual(db.execute("SELECT status FROM cal_connections").fetchone()[0],"connected")
            db.execute("UPDATE cal_connections SET expiry=0")
        self.cal.tick()
        self.assertEqual(self.calls.count(("POST","/token")),2)
        self.assertEqual(self.cal.saved_app(dict(owner="1234",space=fx.space)),["fixture.apps.googleusercontent.com","fixture-secret"])
        self.assertNotEqual(self.browser(path,headers,submit())[0],303)
        # Reconnect from another workspace without entering desktop credentials again.
        other_space,run=self.other_run()
        self.reject=True
        with closing(self.vault.connect()) as db,db:
            db.execute("UPDATE cal_connections SET expiry=0")
        self.assertEqual(self.call(run=run)["status"],"authorization_required")
        manage="/shared/calendar/manage?space="+other_space
        path=self.browser(manage,form="action=connect")[1]
        html=self.browser(path)[2]
        self.assertNotIn("클라이언트 시크릿",html)
        url=unescape(re.search(r'href="(https://accounts.google.com/[^"]+)"',html)[1])
        state=parse_qs(urlsplit(url).query)["state"][0]
        self.reject=False
        self.assertEqual(self.browser(path,headers,submit())[1],manage)
        self.assertIn("연결됨",self.browser("/shared/calendar/manage?space="+fx.space)[2])
        self.assertIn("items",self.call("GET","/events?"+urlencode({"timeMin":"2027-02-01T00:00:00Z","timeMax":"2027-02-03T00:00:00Z"})))
        for value in (b"fixture-secret",b"private-refresh",b"fixture-code"):
            self.assertNotIn(value,fx.file.read_bytes())

    def test_shared_refresh_disconnect_and_updates(self):
        self.assertIn(self.fx.chat,self.browser(self.start())[1])
        self.cal.tick()
        status_path="/shared/calendar/status?space="
        def stored(space):
            code,_,body=self.browser(status_path+space)
            self.assertEqual(code,200)
            return json.loads(body)
        self.assertEqual(stored(self.fx.space),dict(account="test@example.test",status="connected"))
        self.assertEqual(self.browser(status_path+self.fx.space,{})[0],403)
        sid,run=self.other_run()
        self.assertEqual(stored(sid),stored(self.fx.space))
        event=next(iter(self.stored))
        with closing(self.vault.connect()) as db,db:db.execute("UPDATE cal_connections SET expiry=0")
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            self.assertEqual([r["id"] for r in pool.map(lambda r:self.call(run=r),[run,None]*2)],["test@example.test"]*4)
        self.assertEqual(self.calls.count(("POST","/token")),2)
        patch={"start":{"dateTime":"2027-02-01T17:00:00+09:00"},"end":{"dateTime":"2027-02-01T18:00:00+09:00"}}
        self.assertEqual(self.call("PATCH","/events/"+event,patch,run=run)["event"]["start"],patch["start"])
        self.assertEqual(self.call("POST","/events",{**self.task,**patch})["status"],"already_exists")
        self.assertEqual(self.call("GET","/events?"+urlencode({"timeMin":"2027-02-01T00:00:00Z","timeMax":"2027-02-03T00:00:00Z"}))["items"][0]["id"],event)
        self.stored[event]["recurringEventId"]="series"
        with self.assertRaises(ValueError):self.call("PATCH","/events/"+event,{"summary":"수정"})
        with closing(self.vault.connect()) as db,db:db.execute("UPDATE cal_connections SET expiry=0")
        self.reject=True
        pending=self.call()
        self.assertEqual(pending["status"],"authorization_required")
        meta=json.loads(credential_call(self.fx.turn,self.fx.runner,"credential_list",{}))
        self.assertEqual(next(c for c in meta["credentials"] if c["name"]==NAME)["status"],"reconnect")
        meta=json.loads(credential_call(*run,"credential_list",{}))
        self.assertEqual(meta["credentials"][-1]["status"],"reconnect")
        self.assertEqual(stored(sid),stored(self.fx.space))
        self.assertEqual(stored(self.fx.space),dict(account="test@example.test",status="reconnect"))
        callback=self.start(pending)
        manage="/shared/calendar/manage?space="+sid
        self.assertIn("재연결 필요",self.browser(manage)[2])
        self.assertEqual(self.browser(manage,{"Authorization":self.fx.phone["Authorization"]})[0],403)
        self.assertEqual(self.browser(manage,dict(self.fx.web,Origin="https://other.test"),"action=disconnect")[0],403)
        self.assertEqual(self.browser(manage,form="action=disconnect")[0],303)
        self.assertEqual(stored(self.fx.space),dict(account=None,status="disconnected"))
        self.assertEqual(stored(sid),stored(self.fx.space))
        self.assertIn("/notice",self.browser(callback)[1])
        with closing(self.vault.connect()) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM cal_connections").fetchone()[0],0)
            self.assertEqual(db.execute("SELECT count(*) FROM cal_flows").fetchone()[0],0)
            self.assertEqual(db.execute("SELECT count(*) FROM cal_jobs WHERE status IN ('waiting','ready')").fetchone()[0],0)
        self.assertFalse(self.browser(urlsplit(pending["connectUrl"]).path+"?"+urlsplit(pending["connectUrl"]).query)[1])

    def test_restricted_writes_and_readback(self):
        self.assertIn(self.fx.chat,self.browser(self.start())[1]);self.cal.tick()
        for method,url,body in [("DELETE",BASE+"/events/test",{}),("POST",BASE.replace("primary","other")+"/events",self.task),
                                ("POST",BASE+"/events",{**self.task,"attendees":[]}),("POST",BASE+"/events",{**self.task,"recurrence":[]})]:
            with self.assertRaises(CalendarError):plan(dict(method=method,url=url,body=json.dumps(body)))
        self.fail_verify=True
        result=self.call("POST","/events",dict(summary="종일",start={"date":"2027-02-02"},end={"date":"2027-02-03"}))
        self.assertEqual(result["status"],"written_unverified")

    def test_stdio_mcp_returns_owner_only_link_and_expires(self):
        fx=self.fx
        # Keep the child MCP implementation unchanged, route its HTTP client to the fixture port.
        launch=("from http.client import HTTPConnection; import phone_tool as m; "
                "m.HTTPConnection=lambda host,port,timeout: HTTPConnection(host,"+str(fx.endpoint.server_port)+",timeout=timeout); m.main()")
        args=dict(credential=NAME,method="POST",url=BASE+"/events",body=json.dumps(self.task))
        msg=dict(jsonrpc="2.0",id=1,method="tools/call",params={"name":"credential_request","arguments":args})
        child=subprocess.run([sys.executable,"-c",launch,str(fx.db),fx.turn,fx.runner],input=json.dumps(msg)+"\n",
                             cwd=Path(__file__).resolve().parent,text=True,capture_output=True,check=True)
        result=json.loads(child.stdout)["result"]
        self.assertFalse(result["isError"])
        reply=json.loads(result["content"][0]["text"])
        self.assertEqual(reply["httpStatus"],202)
        link=urlsplit(json.loads(reply["body"])["connectUrl"])
        self.assertEqual(self.browser(link.path+"?"+link.query,{})[0],403)
        with closing(self.vault.connect()) as db,db:db.execute("UPDATE cal_jobs SET expires=0")
        self.assertEqual(self.browser(link.path+"?"+link.query)[0],410)
        self.assertFalse(self.stored)

    def test_read_after_consent_resumes_original_chat_once(self):
        from calendar_authority import resumed_prompt
        fx=self.fx
        request=self.call("GET","/events?"+urlencode({"timeMin":"2027-02-01T00:00:00Z","timeMax":"2027-02-03T00:00:00Z"}))
        self.assertIn(fx.chat,self.browser(self.start(request))[1])
        session=str(uuid.uuid4())
        with transaction(fx.db) as db:
            dispatch(db,"web",dict(action="bind",id=fx.turn,chat=fx.chat,runner=fx.runner,session=session),True)
            dispatch(db,"web",dict(action="update",id=fx.turn,chat=fx.chat,runner=fx.runner,state="completed",answer="승인 링크"),True)
        self.cal.tick();self.cal.tick();self.cal.tick()
        with transaction(fx.db) as db:
            rows=db.execute("SELECT * FROM turns WHERE chat=? ORDER BY seq",(fx.chat,)).fetchall()
            self.assertEqual(len(rows),2)
            self.assertEqual((rows[1]["state"],rows[1]["prompt"]),("queued",""))
            context=resumed_prompt(db,rows[1]["id"])
            self.assertIn('"originalRequest": "fixture"',context)
            self.assertIn('2027-02-01T00:00:00Z',context)
            self.assertIn('"items": []',context)

        # Exercise the same claim / thread-resume / publish path used by the running web worker.
        from ubuntu import execute
        native=str(uuid.uuid4())
        rpc=Mock()
        default={"model":"fixture","isDefault":True,"defaultReasoningEffort":"low",
                 "supportedReasoningEfforts":[{"reasoningEffort":"low"}]}
        rpc.call.side_effect=[{"data":[default]},{"thread":{"id":session}},{"turn":{"id":native}}]
        rpc.events=[
            {"method":"item/completed","params":{"threadId":session,"turnId":native,
               "item":{"id":"reply","type":"agentMessage","text":"조회 결과를 확인했습니다."}}},
            {"method":"turn/completed","params":{"threadId":session,"turn":{"id":native,"status":"completed"}}}]
        execute(fx.db,fx.db.parent/"workspaces",rows[1],lambda _:rpc)
        calls=rpc.call.call_args_list
        self.assertEqual([c.args[0] for c in calls],["model/list","thread/resume","turn/start"])
        self.assertEqual(calls[1].args[1]["threadId"],session)
        submitted=calls[2].args[1]
        self.assertEqual((submitted["model"],submitted["effort"]),("fixture","low"))
        self.assertIn(context,[p["text"] for p in submitted["input"]])
        with transaction(fx.db) as db:
            saved=db.execute("SELECT state,answer FROM turns WHERE id=?",(rows[1]["id"],)).fetchone()
            self.assertEqual(tuple(saved),("completed","조회 결과를 확인했습니다."))

    def test_denied_scope_and_stopped_turn(self):
        self.bad_scope=True
        self.assertIn("/notice",self.browser(self.start())[1])
        self.assertFalse(self.stored)
        self.bad_scope=False
        self.assertIn(self.fx.chat,self.browser(self.start())[1])
        with transaction(self.fx.db) as db:db.execute("UPDATE turns SET stop=1 WHERE id=?",(self.fx.turn,))
        self.cal.tick()
        self.assertFalse(self.stored)
