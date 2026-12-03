"""Authority boundary between a signed web session, a web turn, and the tab service."""
import base64
import io
import json
import os
import sqlite3
from contextlib import closing, contextmanager
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

import library
from store import Error, digest, ident, require, transaction

TOKEN = Path('/run/browser-control/token')
OPS = {'tabs','copySelection','open','frame','release','watch','park','resume','resize','down','pointerMove','up','take','back','forward','reload','select','new','closeTab','navigate','click','drag','move','key','text','scroll','download','region'}
FIELDS = {'lease','tab','target','url','mode','x','y','toX','toY','dy','text','key','clip','width','height','frameId','after'}


def remote(payload):
    try:
        token = TOKEN.read_text().strip()
        url = os.environ.get('BROWSER_CONTROLLER','http://web-browser.android-agent-browser.svc.cluster.local:8791')
        request = Request(url, json.dumps(payload).encode(), {'Content-Type':'application/json','Authorization':'Bearer '+token})
        with urlopen(request, timeout=12) as response:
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
    require(op in (OPS-{'copySelection','open','release','watch','park','resume','resize','down','pointerMove','up','take'}|{'claim'} if internal else OPS),'브라우저 작업 오류')
    path=handler.server.db_path
    with read_access(path) as db:
        chat,space,authority=authorize(db,handler,data,internal)
    result=remote(dict({k:v for k,v in data.items() if k in FIELDS},op=op,chat=chat,**authority))
    # Recheck session, deletion and cancellation before returning pixels or saving a file.
    with (transaction(path) if op=="download" else read_access(path)) as db:
        authorize(db,handler,data,internal)
        if op=='download':
            blob=base64.b64decode(result.pop('bytes'),validate=True)
            name=result.pop('filename')
            library.parts(name)
            require('/' not in name,'파일 이름 오류')
            key=library.ingest(path.parent,io.BytesIO(blob),len(blob))
            relative='브라우저 다운로드/'+key[:16]+'/'+name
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


def clean_removed(path,stop):
    while not stop.wait(30):
        try:
            with transaction(path) as db:
                ids=[r[0] for r in db.execute("""SELECT id FROM deleted_chats WHERE id NOT IN (SELECT chat FROM chat_undo)
                    UNION SELECT id FROM chats WHERE space IN (SELECT id FROM removed_spaces)""")]
            for start in range(0,len(ids),100):
                remote({'op':'prune','removed':ids[start:start+100]})
        except (OSError,Error):
            continue
