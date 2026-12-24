"""Authority boundary between a signed web session, a web turn, and the tab service."""
import base64
import io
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
OPS = {'openFile','inputs','tabs','copySelection','open','frame','release','watch','park','resume','resize','hover','down','pointerMove','up','take','back','forward','reload','select','new','closeTab','navigate','click','drag','move','key','text','scroll','download','region'}
MCP_OBSERVATIONS = {'read_page','find'}
FIELDS = {'query','role','limit','ref','max_chars','cancel','button','connection','events','lease','tab','target','url','mode','x','y','toX','toY','dy','text','key','clip','width','height','frameId','after'}


def remote(payload):
    try:
        token = TOKEN.read_text().strip()
        url = os.environ.get('BROWSER_CONTROLLER','http://web-browser.android-agent-browser.svc.cluster.local:8791')
        request = Request(url, json.dumps(payload).encode(), {'Content-Type':'application/json','Authorization':'Bearer '+token})
        with urlopen(request, timeout=1 if payload["op"]=="protect" else 12) as response:
            return json.load(response)
    except HTTPError as exc:
        raise Error(exc.code, json.load(exc).get('error','브라우저 요청 실패')) from exc
    except (OSError, URLError, ValueError) as exc:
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
    require(op in (OPS-{'openFile','inputs','copySelection','open','release','watch','park','resume','resize','hover','down','pointerMove','up','take'}|{'claim'}|MCP_OBSERVATIONS if internal else OPS),'브라우저 작업 오류')
    path=handler.server.db_path
    with read_access(path) as db:
        chat,space,authority=authorize(db,handler,data,internal)
        payload = {k:v for k,v in data.items() if k in FIELDS}
        if op == 'openFile':
            version = library.revision(db, {'space':space, 'id':data.get('id')})
            payload['document'] = {'id':version['id'], 'name':Path(version['path']).name, 'path':version['path'], 'size':version['size']}
    if internal and op=='text' and 'expectedOrigin' in data:
        # A controller without the guarded operation must reject it, never type blindly.
        op='authText'
        payload['expectedOrigin']=data['expectedOrigin']
    result=remote(dict(payload, op=op, chat=chat, **authority))
    # Recheck session, deletion and cancellation before returning pixels or saving a file.
    with (transaction(path) if op=="download" else read_access(path)) as db:
        authorize(db,handler,data,internal)
        # Older persisted tabs have only a version ID and basename.
        legacy = [t for t in result.get('tabs', ()) if t.get('legacyFile')]
        if legacy:
            ids = [t['legacyFile'] for t in legacy]
            marks = ','.join('?' for _ in ids)
            paths = dict(db.execute(f'SELECT id,path FROM file_versions WHERE space=? AND id IN ({marks})', [space,*ids]))
            for tab in legacy:
                tab['filePath'] = paths.get(tab.pop('legacyFile'), tab.get('title'))
        if op=='download':
            blob=base64.b64decode(result.pop('bytes'),validate=True)
            name=result.pop('filename')
            library.parts(name)
            require('/' not in name,'파일 이름 오류')
            key=library.ingest(path.parent,io.BytesIO(blob),len(blob))
            relative='브라우저 다운로드/'+key[:16]+'/'+name
            if internal:
                from schedules import run_policy
                policy=run_policy(db,authority['turn'])
                if policy is not None:
                    from schedule_files import allowed
                    allowed(relative,policy)
            # The browser writes an immutable download, including during its own turn.
            *parents,leaf=library.parts(relative)
            with library.folder_fd(path.parent,space,parents,True) as fd:
                try:
                    out=os.open(leaf,os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW|os.O_WRONLY,0o600,dir_fd=fd)
                except FileExistsError:
                    pass
                else:
                    try:
                        with os.fdopen(out,'wb') as f: f.write(blob)
                    except BaseException:
                        os.unlink(leaf,dir_fd=fd)
                        raise
                version=library.snapshot(path.parent,db,space,relative,fd,leaf)
                require(version['hash']==key,'같은 이름의 파일이 수정되어 저장할 수 없습니다.',409)
            if internal:
                db.execute('INSERT OR IGNORE INTO turn_files VALUES(?,?)',(authority['turn'],version['id']))
            result['path']=relative
    return result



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
