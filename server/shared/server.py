"""Run behind the owner's HTTPS reverse proxy at /shared/."""
import argparse
import shutil
import fcntl
import gzip
import json
import os
import threading
import time
import socketserver
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, urlsplit
import github_cli
import calendar_authority
import browser_access
import terminal
import library
import schedules
from preview import preview_bytes

from store import exchange_phone_code, issue_phone_code, Error, authenticate, dispatch, purge_expired_chats, initialize, digest, require, transaction
from github_login import CALLBACK, FLOW_SECONDS, SESSION_SECONDS, GithubLogin, web_authenticated
from device_login import DeviceLogin
from ubuntu import execute, read_models, reconcile, recover_activity, resolve_model

ASSETS=Path(__file__).parent/"web"
MIME={"swallow.svg":"image/svg+xml","browser.js":"text/javascript","browser.css":"text/css","index.html":"text/html; charset=utf-8","shared.js":"text/javascript","shared.css":"text/css","files.js":"text/javascript","fflate.js":"text/javascript","folders.js":"text/javascript","markdown-it.min.js":"text/javascript","credentials.js":"text/javascript"}


MIME.update({"schedules.js":"text/javascript", "schedules.css":"text/css", "terminal.js":"text/javascript", "terminal.css":"text/css",
             "connect.html":"text/html; charset=utf-8", "connect.js":"text/javascript",
             "terminal-frame.html":"text/html; charset=utf-8", "terminal-vendor/xterm.js":"text/javascript",
             "terminal-vendor/fit.js":"text/javascript", "terminal-vendor/xterm.css":"text/css"})


class Handler(BaseHTTPRequestHandler):
    terminals = terminal.Terminals()
    timeout = 15

    def log_message(self, *args):
        pass

    def reply(self, code, content, mime="application/json", cookie=None, filename=None, stream_size=None, compress=False):
        route=urlsplit(self.path).path
        if code in (403,409,415,422) and route in ('/shared/browser','/shared/preview','/shared/api','/shared/file','/shared/upload'):
            print("shared request", code, route, getattr(self,'diagnostic_op',''), flush=True)
        encoded=False
        if compress and len(content)>=1024:
            for value in self.headers.get("Accept-Encoding","").lower().split(","):
                name,_,quality=value.strip().partition(";")
                if name.strip()!="gzip":continue
                try:allowed=not quality or 0<float(quality.strip().removeprefix("q="))<=1
                except ValueError:allowed=False
                if allowed:
                    content=gzip.compress(content,compresslevel=4)
                    encoded=True
                break
        self.send_response(code)
        if compress:self.send_header("Vary","Accept-Encoding")
        if encoded:self.send_header("Content-Encoding","gzip")
        self.send_header("Content-Type",mime)
        self.send_header("Content-Length",str(len(content) if stream_size is None else stream_size))
        self.send_header("Cache-Control","no-store")
        self.send_header("Referrer-Policy","no-referrer")
        self.send_header("X-Content-Type-Options","nosniff")
        if route == "/shared/report":
            # A paired phone renders the original document in an opaque WebView
            # frame. It must never run with the app's cookies or scripting rights.
            self.send_header("Content-Security-Policy", "sandbox; default-src 'none'; style-src 'unsafe-inline'; img-src data:; font-src data:; frame-ancestors 'self'; base-uri 'none'; form-action 'none'")
            self.send_header("Cross-Origin-Resource-Policy","same-origin")
        elif route == "/shared/terminal-frame.html":
            # xterm generates font metrics and cell styles inside this same-origin frame.
            self.send_header("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'self'; base-uri 'none'; form-action 'none'")
        else:
            self.send_header("Content-Security-Policy","default-src 'self'; style-src 'self'; style-src-attr 'none'; frame-ancestors 'none'; img-src 'self' blob: data:; frame-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'" + ("; report-uri /shared/style-report" if mime.startswith('text/html') else ""))
        if filename:
            self.send_header("Content-Disposition","attachment; filename*=UTF-8''"+quote(filename,safe=""))
        if cookie:
            self.send_header("Set-Cookie",cookie)
        try:
            self.end_headers()
            if stream_size is None:
                self.wfile.write(content)
            else:
                shutil.copyfileobj(content,self.wfile,length=128*1024)
        except (BrokenPipeError,ConnectionResetError,TimeoutError):
            # A hidden or closed browser panel cancels its pending frame request.
            self.close_connection=True

    def redirect(self, target, *cookies):
        self.send_response(303)
        self.send_header("Location",target)
        self.send_header("Cache-Control","no-store")
        self.send_header("Referrer-Policy","no-referrer")
        for cookie in cookies:
            self.send_header("Set-Cookie",cookie)
        self.send_header("Content-Length","0")
        self.end_headers()

    def github(self, path):
        flow_cookie="; Path=/shared/auth/github/; HttpOnly; Secure; SameSite=Lax; Max-Age="
        try:
            if path.endswith("/start"):
                with transaction(self.server.db_path) as db:
                    target,binding=self.server.github.begin(db)
                self.redirect(target,"github_flow="+binding+flow_cookie+str(FLOW_SECONDS))
                return
            cookies=SimpleCookie(self.headers.get("Cookie",""))
            params=parse_qs(urlsplit(self.path).query)
            binding=cookies["github_flow"].value if "github_flow" in cookies else ""
            token=self.server.github.finish(self.server.db_path,params.get("state",[""])[0],binding,params.get("code",[""])[0])
            self.redirect("/shared/","github_flow="+flow_cookie+"0",session_cookie(token,SESSION_SECONDS))
        except Error as error:
            # The callback URL may include an authorization code. Leave it immediately.
            self.redirect("/shared/?login="+("unavailable" if error.status>=429 else "denied"),"github_flow="+flow_cookie+"0")

    def credentials(self,db):
        cookies=SimpleCookie(self.headers.get("Cookie",""))
        auth=self.headers.get("Authorization","")
        bearer=auth[7:] if auth.startswith("Bearer ") else ""
        session=cookies["web_session"].value if "web_session" in cookies else ""
        if not bearer and web_authenticated(db,session):return "web",False,session
        token=bearer or (cookies["shared"].value if "shared" in cookies else "")
        return authenticate(db,token),bool(bearer),""

    def file_request(self,mode):
        root=self.server.db_path.parent
        try:
            data={k:v[0] for k,v in parse_qs(urlsplit(self.path).query,keep_blank_values=True).items()}
            with transaction(self.server.db_path) as db:
                role,native,_=self.credentials(db)
                library.check_space(db,data)
                if mode=="upload":
                    require(native or self.headers.get("Origin")==self.server.origin,"출처 확인 실패",403)
                    require(not data.get("turn") or native,"폰 앱 권한 필요",403)
                    library.parts(data.get("path"))
                else:
                    row=dict(library.revision(db,data))
                    if mode=="report":
                        require(role=="phone","연결된 휴대폰이 필요합니다.",403)
                        require(Path(row["path"]).suffix.lower() in (".htm",".html"),"HTML 보고서가 아닙니다.",415)
                        require(db.execute("""SELECT 1 FROM schedule_runs r JOIN schedules s ON s.id=r.schedule
                            JOIN turn_files f ON f.turn=r.turn WHERE r.turn=? AND s.space=? AND s.deleted=0
                            AND f.file=?""",(data.get("turn"),row["space"],row["id"])).fetchone(),
                            "해당 실행의 보고서가 없습니다.",404)
            if mode=="upload":
                size=int(self.headers.get("Content-Length",-1))
                # A regular upload needs both an immutable version and a working copy.
                copies=1 if data.get("linkOnly")=="1" and data.get("turn") else 2
                require(size*copies<=shutil.disk_usage(root).free,"서버 저장 공간이 부족합니다.",507)
                key=library.ingest(root,self.rfile,size)
                with transaction(self.server.db_path) as db:
                    role,_,_=self.credentials(db)
                    result=library.store_upload(root,db,data,key,size,role)
                self.reply(200,json.dumps(result).encode())
            elif mode=="media":
                from browser_documents import send_video
                send_video(self, library.objects(root)/row["hash"], row["path"])
            elif mode=="preview":
                result=preview_bytes(library.objects(root)/row["hash"],row["path"],int(data.get("page",1)))
                self.reply(200,result)
            else:
                with (library.objects(root)/row["hash"]).open("rb") as src:
                    if mode=="report":
                        self.reply(200,src,"text/html; charset=utf-8",stream_size=row["size"])
                    else:
                        self.reply(200,src,"application/octet-stream",filename=Path(row["path"]).name,stream_size=row["size"])
        except Error as error:
            self.reply(error.status,json.dumps({"error":str(error)}).encode())
        except (OSError,ValueError):
            self.reply(400,json.dumps({"error":"파일을 열거나 저장할 수 없습니다"}).encode())

    def do_GET(self):
        path=urlsplit(self.path).path
        if path.rstrip("/") in ("/shared/manual-chrome","/shared/manual-chrome/vnc.html"):
            return self.redirect("/shared/?browser=1")
        if path in ("/shared/file","/shared/preview","/shared/media","/shared/report"):
            return self.file_request(path.rsplit("/",1)[1])
        if path in ("/shared/auth/github/start",CALLBACK):
            return self.github(path)
        if path=="/shared":
            self.send_response(308)
            self.send_header("Location","/shared/")
            self.end_headers()
            return
        file=urlsplit(self.path).path.removeprefix("/shared/") or "index.html"
        if path=="/shared/freehand_login.py":
            # Use the configured service origin, never a client-supplied Host header.
            script=(ASSETS/file).read_text().replace('"__SHARED_ORIGIN__"',json.dumps(self.server.origin))
            return self.reply(200,script.encode(),"application/octet-stream",filename=file)
        if not self.path.startswith("/shared/") or file not in MIME:
            self.reply(404,b"{}")
            return
        self.reply(200,(ASSETS/file).read_bytes(),MIME[file])

    def do_POST(self):
        if urlsplit(self.path).path=="/shared/upload":return self.file_request("upload")
        try:
            if self.path=="/shared/style-report":
                length=int(self.headers.get("Content-Length",0))
                require(0<length<=16384 and self.headers.get_content_type()=="application/csp-report","보고 형식 오류")
                payload=json.loads(self.rfile.read(length))
                require(isinstance(payload,dict),"보고 형식 오류")
                report=payload.get("csp-report",{})
                require(isinstance(report,dict),"보고 형식 오류")
                with browser_access.read_access(self.server.db_path) as db:
                    try: role,_,session=self.credentials(db)
                    except Error: role,session=None,None
                directive=report.get("effective-directive")
                if role=="web" and session and directive in ("style-src","style-src-attr","style-src-elem"):
                    source=Path(urlsplit(str(report.get("source-file",""))).path).name
                    line=report.get("line-number")
                    print("shared style CSP",directive,source if source in MIME else "unattributed",
                          line if type(line) is int else 0,flush=True)
                return self.reply(204,b"")
            if self.path in ("/internal/browser","/shared/browser"):
                require(self.headers.get_content_type()=="application/json","JSON 요청 필요",415)
                length=int(self.headers.get("Content-Length",0))
                require(0<length<=48000,"요청 크기 초과",413)
                data=json.loads(self.rfile.read(length))
                require(isinstance(data,dict),"요청 형식 오류")
                self.diagnostic_op=data.get("op") if isinstance(data.get("op"),str) and data["op"] in (browser_access.OPS | browser_access.MCP_OBSERVATIONS) else "unknown"
                if self.path=="/shared/browser" and data.get("op")=="watch" and self.headers.get("Accept")=="text/event-stream":
                    return browser_access.stream_frames(self,data)
                result=browser_access.handle(self,data,self.path=="/internal/browser")
                self.reply(200,json.dumps(result).encode())
                return
            if self.path=="/internal/credential-access":
                require(self.client_address[0]=="127.0.0.1","권한 없음",403)
                length=int(self.headers.get("Content-Length",0))
                require(0<length<=200000,"인증 범위 오류")
                scope=json.loads(self.rfile.read(length))
                result={}
                with transaction(self.server.db_path) as db:
                    if any(k in scope for k in ("calendarSpace","calendar","grant")):
                        result=calendar_authority.context(self,db,scope)
                    elif scope:
                        require(set(scope)=={"turn","runner"},"권한 범위 오류",403)
                        row=db.execute("""SELECT c.space FROM turns t JOIN chats c ON c.id=t.chat
                            WHERE t.id=? AND t.runner=? AND t.host='web' AND t.state='running' AND t.stop=0
                            AND c.id NOT IN (SELECT id FROM deleted_chats)
                            AND c.space NOT IN (SELECT id FROM removed_spaces)""",(scope["turn"],scope["runner"])).fetchone()
                        require(row,"활성 턴 권한 필요",403)
                        result={"space":row["space"]}
                    else:
                        role,native,session=self.credentials(db)
                        origin=self.headers.get("Origin")
                        require((role=="web" and session and origin==self.server.origin) or
                                (role=="phone" and native and origin in (None,self.server.origin)),"소유자 로그인 또는 연결된 앱 필요",403)
                    if "runner" in scope and "turn" in scope:
                        policy=schedules.run_policy(db,scope["turn"])
                        if policy is not None:
                            result["schedulePolicy"]={k:policy[k] for k in ("network","domains","credentials")}
                self.reply(200,json.dumps(result).encode())
                return
            require(self.path=="/shared/api","경로 오류",404)
            require(self.headers.get_content_type()=="application/json","JSON 요청 필요",415)
            length=int(self.headers.get("Content-Length",0))
            require(0<length<=4200000,"요청 크기 초과",413)
            data=json.loads(self.rfile.read(length))
            require(isinstance(data,dict),"요청 형식 오류")
            bearer=self.headers.get("Authorization","").removeprefix("Bearer ")
            origin=self.headers.get("Origin")
            if origin or not bearer:
                require(origin==self.server.origin,"출처 확인 실패",403)
            action=data.get("action")
            cookie=None
            phone_link=action in ("phone_link_info", "phone_link_start", "phone_link_complete", "phone_link_disconnect")
            if phone_link or action in ("model_login", "model_phone_login", "model_login_status", "model_login_complete", "model_logout"):
                with browser_access.read_access(self.server.db_path) as db:
                    role,native,session=self.credentials(db)
                    if phone_link:
                        require(role=="phone" and native and origin is None,"연결된 앱 필요",403)
                    else:
                        require(role=="web" and session and origin==self.server.origin,"웹 소유자 로그인 필요",403)
                try:
                    if phone_link:
                        result=self.server.device_login.phone(digest(bearer),action,data)
                    else:
                        result=self.server.device_login.handle(digest(session),action,data)
                except Error:
                    raise
                except Exception as exc:
                    raise Error(503,"계정 연결을 처리하지 못했습니다.") from exc
                self.reply(200,json.dumps(result).encode())
                return
            if action=="terminal":
                with browser_access.read_access(self.server.db_path) as db:
                    role, _, session = self.credentials(db)
                    require(role=="web" and session and origin==self.server.origin,"웹 소유자 로그인 필요",403)
                    chat, space = terminal.workspace(db, data)
                result = self.terminals.handle(digest(session),chat,self.server.db_path.parent,space,data)
                self.reply(200,json.dumps(result).encode())
                return
            if action=="bootstrap":
                with transaction(self.server.db_path) as db:
                    try:role,native,_=self.credentials(db)
                    except Error as error:
                        if error.status!=401:raise
                        response={"role":None}
                    else:response=dispatch(db,role,{"action":"list"},native=native)
                self.reply(200,json.dumps(response).encode())
                return
            if action=="file_manifest" and "version" in data:
                import workspace_watch
                response=workspace_watch.manifest(self.server.db_path,data,self.credentials,browser_access.read_access)
                self.reply(200,json.dumps(response).encode(),compress=True)
                return
            if action=="file_search" or (action=="files" and "expanded" in data):
                with transaction(self.server.db_path) as db:
                    self.credentials(db)
                    space=library.check_space(db,data)
                if action=="files":
                    response=library.expanded_tree(self.server.db_path.parent,space,data["expanded"])
                else:
                    response=library.search_entries(self.server.db_path.parent,space,data.get("query"))
                self.reply(200,json.dumps(response).encode())
                return
            if action=="pair_phone":
                require(len(bearer)==6 and bearer.isascii() and bearer.isdigit(),"숫자 6자리가 필요합니다",403)
                with transaction(self.server.db_path) as db:
                    phone_token=exchange_phone_code(db,bearer)
                require(phone_token,"코드를 확인하거나 새 코드를 발급해 주세요",403)
                self.reply(200,json.dumps({"token":phone_token}).encode())
                return
            if action in ("web_models","save_web_model"):
                with transaction(self.server.db_path) as db:
                    role,_,_=self.credentials(db)
                    require(role=="web","웹 로그인 권한 필요",403)
                    space=library.check_space(db,data)
                models=self.server.read_models()
                with transaction(self.server.db_path) as db:
                    role,_,_=self.credentials(db)
                    require(role=="web","웹 로그인 권한 필요",403)
                    library.check_space(db,data)
                    if action=="save_web_model":
                        model,effort=data.get("model"),data.get("effort")
                        resolve_model(models,model,effort)
                        db.execute("INSERT OR REPLACE INTO web_model_settings VALUES(?,?,?)",(space,model,effort))
                    row=db.execute("SELECT model,effort FROM web_model_settings WHERE space=?",(space,)).fetchone()
                self.reply(200,json.dumps({"models":models,"selection":dict(row) if row else {"model":"","effort":""}}).encode())
                return
            with transaction(self.server.db_path) as db:
                role,native,session=self.credentials(db)
                if action=="logout":
                    require(role=="web","웹 로그인 권한 필요",403)
                    db.execute("DELETE FROM web_sessions WHERE digest=?",(digest(session),))
                    self.terminals.logout(digest(session))
                    self.server.device_login.cancel_session(digest(session))
                    response={}
                    cookie=session_cookie("",0)
                elif action in ("file_manifest","sync_bases","sync_mkdir","sync_remove","file_rename","file_move","file_info","folder_info","remove_folder","removal_info","remove_entries"):
                    import file_sync
                    if action in ("folder_info","remove_folder"):
                        response=file_sync.folder_info(self.server.db_path.parent,db,data,action=="remove_folder")
                    elif action in ("removal_info","remove_entries"):
                        response=file_sync.removal_info(self.server.db_path.parent,db,data,action=="remove_entries")
                    elif action=="file_info":
                        response=file_sync.current(self.server.db_path.parent,db,library.check_space(db,data),data.get("path"))
                    else:
                        response={"file_manifest":file_sync.manifest,"sync_bases":file_sync.missing_bases,"file_rename":file_sync.rename,"file_move":file_sync.move,"sync_mkdir":file_sync.mutate,"sync_remove":file_sync.mutate}[action](self.server.db_path.parent,db,data)
                elif action in ("files","file_versions","file_mkdir","remove_file"):
                    method={"files":library.entries,"file_versions":library.versions,"file_mkdir":library.mkdir,"remove_file":library.remove_file}[action]
                    if action in ("file_mkdir","remove_file"):
                        import file_sync
                        file_sync.idle_ubuntu(db,library.check_space(db,data))
                    response=method(self.server.db_path.parent,db,data)
                elif action=="phone_key":
                    require(role=="web","웹 연결 권한 필요",403)
                    code=issue_phone_code(db)
                    expires=db.execute("SELECT expires FROM phone_pairing WHERE id=1").fetchone()[0]
                    response={"code":code,"expires":expires,"remaining":max(0,expires-int(time.time()))}
                else:
                    response=dispatch(db,role,data,native=bool(bearer) and role=="phone")
            self.reply(200,json.dumps(response).encode(),cookie=cookie,
                       compress=action in ("file_manifest","sync_bases","list"))
        except Error as e:
            self.reply(e.status,json.dumps({"error":str(e)}).encode())
        except OSError:
            self.reply(400,json.dumps({"error":"파일 경로를 열 수 없습니다"}).encode())
        except (TypeError,ValueError,KeyError):
            self.reply(400,b'{"error":"invalid request"}')


def session_cookie(token,seconds):
    return f"web_session={token}; Path=/shared/; Max-Age={seconds}; HttpOnly; Secure; SameSite=Strict"


def run_web_queue(path, workspaces, stop):
    reconcile(path,workspaces)
    last_check=None
    workers={}
    scheduled=set()
    def run(turn):
        try:
            execute(path,workspaces,turn)
        except Error:
            # A queued request may have been cancelled before execute claimed it.
            return
    while not stop.wait(.25):
        workers={key: worker for key,worker in workers.items() if worker.is_alive()}
        with transaction(path) as db:
            now=int(time.time())
            purge_expired_chats(db,now)
            if last_check!=now:
                schedules.tick(db,now)
                last_check=now
            queued=db.execute("""SELECT t.*,r.turn IS NOT NULL AS scheduled FROM turns t
                LEFT JOIN schedule_runs r ON r.turn=t.id
                WHERE t.state='queued' AND t.host='web' ORDER BY t.seq""").fetchall()
        scheduled.intersection_update(workers)
        for turn in queued:
            if turn["id"] in workers:
                continue
            if turn["scheduled"] and len(scheduled)>=2:
                continue
            worker=threading.Thread(target=run,args=(turn,),daemon=True)
            try:
                worker.start()
            except RuntimeError:
                # OS thread resources are temporarily exhausted. Unclaimed jobs stay queued.
                break
            workers[turn["id"]]=worker
            if turn["scheduled"]:
                scheduled.add(turn["id"])
    for worker in workers.values():
        worker.join()


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--data",type=Path,required=True)
    sub=parser.add_subparsers(dest="command",required=True)
    sub.add_parser("revoke").add_argument("role",choices=("phone","web"))
    run=sub.add_parser("serve")
    run.add_argument("--origin",required=True)
    run.add_argument("--socket",type=Path,help="Unix socket for the HTTPS gateway")
    run.add_argument("--listen",default="127.0.0.1",help="HTTP bind address behind the TLS ingress")
    run.add_argument("--port",type=int,default=8781)
    args=parser.parse_args()
    os.umask(0o077)
    root=args.data.resolve()
    root.mkdir(mode=0o700,parents=True,exist_ok=True)
    path=root/"shared.sqlite"
    if args.command!="serve":
        with transaction(path) as db:
            if args.role=="web":
                db.execute("DELETE FROM web_sessions")
            else:
                dispatch(db,"phone",{"action":"revoke"})
        return
    origin=urlsplit(args.origin)
    if origin.scheme!="https" or origin.path or not origin.netloc:
        parser.error("--origin requires an HTTPS origin")
    github=GithubLogin.configured(args.origin)
    lock=(root/"server.lock").open("a")
    fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
    initialize(path)
    with transaction(path) as db:
        os.environ['FREEHAND_GH_CONFIG_DIR'] = str(github_cli.prepare(root, db))
    if args.socket:
        if args.socket.exists():
            if not args.socket.is_socket():
                parser.error("gateway path already exists")
            args.socket.unlink()
        server=socketserver.ThreadingUnixStreamServer(str(args.socket),Handler)
        os.chmod(args.socket,0o660)
    else:
        server=ThreadingHTTPServer((args.listen,args.port),Handler)
    server.github=github
    server.read_models=read_models
    server.device_login=DeviceLogin(path)
    server.db_path,server.origin=path,args.origin
    stop=threading.Event()
    threading.Thread(target=recover_activity,args=(path,root/"workspaces"),daemon=True).start()
    documents = None
    if browser_access.TOKEN.exists() and os.getenv("BROWSER_DOCUMENT_PORT"):
        from browser_documents import document_server
        documents = document_server((args.listen, int(os.environ["BROWSER_DOCUMENT_PORT"])), path)
        threading.Thread(target=documents.serve_forever, daemon=True).start()
    if browser_access.TOKEN.exists():
        threading.Thread(target=browser_access.clean_removed,args=(path,stop),daemon=True).start()
    threading.Thread(target=run_web_queue,args=(path,root/"workspaces",stop),daemon=True).start()
    try:
        server.serve_forever()
    finally:
        stop.set()
        server.server_close()
        if documents:
            documents.shutdown()
            documents.server_close()


if __name__=="__main__":
    main()
