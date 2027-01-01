"""Authority boundary between a signed web session, a web turn, and the tab service."""
import shutil
import tempfile
from http.client import HTTPException
import json
import os
import sqlite3
import time
from contextlib import closing, contextmanager
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

import library
from store import Error, digest, ident, require, transaction

TOKEN = Path('/run/browser-control/token')
FRAME_INTERVAL = 1 / 60
OPS = {'downloads','upload','approveUpload','declineUpload','openFile','inputs','tabs','copySelection','open','frame','release','watch','park','resume','resize','hover','down','pointerMove','up','take','back','forward','reload','select','new','closeTab','navigate','click','drag','move','key','text','scroll','download','region'}
MCP_OBSERVATIONS = {'read_page','find'}
FIELDS = {'query','role','limit','ref','max_chars','cancel','button','connection','events','lease','tab','target','url','mode','x','y','toX','toY','dy','text','key','clip','width','height','frameId','after'}


def remote(payload,receive=None):
    try:
        token = TOKEN.read_text().strip()
        url = os.environ.get('BROWSER_CONTROLLER','http://web-browser.android-agent-browser.svc.cluster.local:8791')
        request = Request(url, json.dumps(payload).encode(), {'Content-Type':'application/json','Authorization':'Bearer '+token})
        with urlopen(request, timeout=1 if payload["op"]=="protect" else 90 if payload['op'] in ('download','approveUpload') else 12) as response:
            if payload['op']=='download':
                require(response.headers.get_content_type()=='application/octet-stream',
                        '브라우저 파일 전송을 지원하는 버전이 필요합니다.',503)
                line=response.readline(262145)
                require(line.endswith(b'\n') and len(line)<=262144,'다운로드 정보 오류',502)
                result=json.loads(line)
                size=result['size']
                require(type(size) is int and size>=0 and int(response.headers.get('Content-Length',-1))==size+len(line),
                        '다운로드 크기 오류',502)
                return receive(result,response)
            return json.load(response)
    except HTTPError as exc:
        raise Error(exc.code, json.load(exc).get('error','브라우저 요청 실패')) from exc
    except (OSError, URLError, ValueError, HTTPException) as exc:
        raise Error(503,'브라우저에 연결할 수 없습니다.') from exc


@contextmanager
def read_access(path):
    with closing(sqlite3.connect(path.resolve().as_uri()+'?mode=ro',uri=True,timeout=10)) as db:
        db.row_factory=sqlite3.Row
        db.execute('BEGIN')
        yield db


def authorize(db, handler, data, internal):
    if internal:
        require(handler.client_address[0]=='127.0.0.1','웹 턴 권한 필요',403)
        row=db.execute("""SELECT id,chat FROM turns WHERE id=? AND runner=? AND host='web'
            AND state='running' AND stop=0""",(ident(data,'turn'),ident(data,'runner'))).fetchone()
        require(row,'활성 웹 턴 권한 필요',403)
        from schedules import run_policy
        policy=run_policy(db,row["id"])
        require(policy is None or policy["browser"],"공유 브라우저 사용이 허용되지 않은 예약입니다.",403)
        chat=row['chat']
        authority={'turn':row['id']}
    else:
        role,_,session=handler.credentials(db)
        require(role=='web' and session and handler.headers.get('Origin')==handler.server.origin,'웹 소유자 로그인 필요',403)
        chat=ident(data,'chat')
        authority={'viewer':digest(session+ident(data,'client'))}
    row=db.execute("""SELECT space FROM chats WHERE id=? AND id NOT IN (SELECT id FROM deleted_chats)
        AND space NOT IN (SELECT id FROM removed_spaces)""",(chat,)).fetchone()
    require(row,'대화를 찾을 수 없습니다.',404)
    return chat,row['space'],authority


def handle(handler,data,internal):
    op=data.get('op')
    require(op in (OPS-{'approveUpload','declineUpload','inputs','copySelection','open','release','watch','park','resume','resize','hover','down','pointerMove','up','take'}|{'claim'}|MCP_OBSERVATIONS if internal else OPS),'브라우저 작업 오류')
    path=handler.server.db_path
    with read_access(path) as db:
        chat,space,authority=authorize(db,handler,data,internal)
        payload = {k:v for k,v in data.items() if k in FIELDS}
        if op in ('openFile','upload') and internal:
            from schedules import run_policy
            require(run_policy(db,authority['turn']) is None,'예약 작업에서는 작업 공간 문서 열기와 첨부를 사용할 수 없습니다.',403)
        if op in ('approveUpload','declineUpload'):
            payload['requestId']=ident(data,'requestId')
        if op=='download' and 'downloadId' in data:
            payload['downloadId']=ident(data,'downloadId')
    if op in ('openFile','upload'):
        if 'id' in data:
            with read_access(path) as db:
                version=library.revision(db, {'space':space,'id':data['id']})
        else:
            with transaction(path) as db:
                authorize(db,handler,data,internal)
                version=library.current_file(path.parent,db,space,data.get('path'))
        payload['document']={k:version[k] for k in ('id','path','size','version')}
        payload['document']['name']=Path(version['path']).name
        if op=='upload':
            field=data.get('field',1)
            require(type(field) is int and 1<=field<=100,'파일 입력란 번호 오류')
            payload['field']=field
            if internal:
                require(isinstance(data.get('expectedOrigin'),str),'대상 사이트가 필요합니다.')
                payload['expectedOrigin']=data['expectedOrigin']
    if op=='download':
        def receive(result,stream):
            return save_download(handler,data,internal,space,authority,result,stream)
        return remote(dict(payload,op=op,chat=chat,**authority),receive)
    if internal and op=='text' and 'expectedOrigin' in data:
        # A controller without the guarded operation must reject it, never type blindly.
        op='authText'
        payload['expectedOrigin']=data['expectedOrigin']
    result=remote(dict(payload, op=op, chat=chat, **authority))
    # Recheck session, deletion and cancellation before returning pixels or saving a file.
    with read_access(path) as db:
        authorize(db,handler,data,internal)
        # Older persisted tabs have only a version ID and basename.
        legacy = [t for t in result.get('tabs', ()) if t.get('legacyFile')]
        if legacy:
            ids = [t['legacyFile'] for t in legacy]
            marks = ','.join('?' for _ in ids)
            paths = dict(db.execute(f'SELECT id,path FROM file_versions WHERE space=? AND id IN ({marks})', [space,*ids]))
            for tab in legacy:
                tab['filePath'] = paths.get(tab.pop('legacyFile'), tab.get('title'))
    return result


def save_download(handler,data,internal,space,authority,result,stream):
    path=handler.server.db_path
    root=path.parent
    name=result.pop('filename')
    require(len(library.parts(name))==1,'파일 이름 오류')
    require('downloadId' not in data or result.get('downloadId')==data['downloadId'],'다운로드가 변경되었습니다.',409)
    size=result['size']
    require(size*2<=shutil.disk_usage(root).free,'저장 공간이 부족합니다.',507)
    # No DB lock during network reads, hashing or staging the editable copy.
    with tempfile.TemporaryDirectory(dir=library.objects(root)) as tmp:
        staged=Path(tmp)/'working'
        with staged.open('xb') as out, library.stage_blob(root,stream,size,out) as (blob,key):
            out.flush()
            staged.chmod(0o600)
            relative='브라우저 다운로드/'+key[:16]+'/'+name
            with transaction(path) as db:
                _,current,_=authorize(db,handler,data,internal)
                require(current==space,'작업 공간이 변경되었습니다.',409)
                if internal:
                    from schedules import run_policy
                    policy=run_policy(db,authority['turn'])
                    if policy is not None:
                        from schedule_files import allowed
                        allowed(relative,policy)
                library.commit_blob(root,blob,key)
                version=library.publish_download(root,db,space,relative,staged,key,size)
                if internal:
                    db.execute('INSERT OR IGNORE INTO turn_files VALUES(?,?)',(authority['turn'],version['id']))
    return dict(result,path=relative,fileId=version['id'])


def stream_frames(handler, data):
    # handle() checks the owner, conversation and Origin both before and after every watch.
    frame = handle(handler, data, False)
    handler.send_response(200)
    handler.send_header('Content-Type', 'text/event-stream')
    handler.send_header('Cache-Control', 'no-store, no-transform')
    handler.send_header('X-Accel-Buffering', 'no')
    handler.send_header('Connection', 'close')
    handler.end_headers()
    handler.close_connection = True
    end = time.monotonic() + 45
    next_frame_at = 0.0
    # Reopening acknowledges consumption and bounds stale frames on slower connections.
    frames = sent = 0
    try:
        while True:
            payload = b'data:'+json.dumps(frame, separators=(',', ':')).encode()+b'\n\n'
            if frame.get('image'):
                # Capture and encoding count toward the interval. Idle watches wait for Chrome.
                delay = next_frame_at - time.monotonic()
                if delay > 0:
                    time.sleep(delay)
                next_frame_at = time.monotonic() + FRAME_INTERVAL
            handler.wfile.write(payload)
            sent += len(payload)
            frames += int(bool(frame.get('image')))
            handler.wfile.flush()
            if time.monotonic() >= end or frames >= 10 or sent >= 384 * 1024:
                return
            data = dict(data, after=frame['after'], frameId=frame['frameId'])
            try:
                frame = handle(handler, data, False)
            except Error as error:
                handler.wfile.write(b'data:'+json.dumps({'status':error.status,'error':str(error)}).encode()+b'\n\n')
                return
    except (BrokenPipeError, ConnectionResetError, TimeoutError):
        return

def notify_browser(turn,starting):
    # Ordinary turns must still run when the optional Chrome service is offline.
    try:
        if TOKEN.exists():
            remote({"op":"protect","turn":turn["id"],"chat":turn["chat"]} if starting
                   else {"op":"finish","turn":turn["id"]})
    except (Error,OSError,ValueError):
        pass  # Reconcile missed notifications with the authoritative turn state.


def reconcile_browser(path):
    with read_access(path) as db:
        ids=[r[0] for r in db.execute("""SELECT id FROM deleted_chats WHERE id NOT IN (SELECT chat FROM chat_undo)
            UNION SELECT id FROM chats WHERE space IN (SELECT id FROM removed_spaces)""")]
    for start in range(0,max(1,len(ids)),100):
        report=remote({'op':'prune','removed':ids[start:start+100]})
    # Check *after* listing browser owners. A turn starting during this check
    # cannot be mistaken for an orphan. Keep manual takeover blocks until finish.
    tracked=set(report.get('trackedTurns',[]))
    with read_access(path) as db:
        active=dict(db.execute("""SELECT t.id,t.chat FROM turns t
            WHERE t.host='web' AND t.state IN ('running','approval')
            AND NOT EXISTS (SELECT 1 FROM schedule_runs r WHERE r.turn=t.id
                            AND coalesce(json_extract(r.policy,'$.browser'),0)=0)"""))
    for turn in tracked-active.keys():
        remote({'op':'finish','turn':turn})
    for turn in active.keys()-tracked:
        remote({'op':'protect','turn':turn,'chat':active[turn]})


def clean_removed(path,stop):
    while not stop.wait(30):
        try:
            reconcile_browser(path)
        except (OSError,Error):
            continue
