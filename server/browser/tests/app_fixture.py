"""Fresh owner, phone and running Ubuntu turn. Never points at product data."""
import json
import os
from pathlib import Path
import tempfile
import uuid
import threading
from browser_documents import document_server
from http.server import ThreadingHTTPServer
import browser_access
from server import Handler
from github_login import new_session
from store import initialize, rotate, transaction
from store import dispatch
from device_login import DeviceLogin

with tempfile.TemporaryDirectory() as folder:
    app=ThreadingHTTPServer(('127.0.0.1',8781),Handler)
    app.db_path=Path(folder)/'shared.sqlite'
    app.origin='http://127.0.0.1:8781'
    app.device_login=DeviceLogin()
    app.read_models=lambda:[]
    browser_access.TOKEN=Path(folder)/'browser-token'
    browser_access.TOKEN.write_text('isolated-test')
    os.environ['BROWSER_CONTROLLER']='http://127.0.0.1:8791'
    initialize(app.db_path)
    space,chat,other,turn,runner=(str(uuid.uuid4()) for _ in range(5))
    with transaction(app.db_path) as db:
        owner=new_session(db)
        phone=rotate(db,'phone')
        dispatch(db,'web',dict(action='create_workspace',id=space,chat=chat,title='시험'))
        dispatch(db,'web',dict(action='chat',id=other,space=space,title='다른 대화'))
        dispatch(db,'web',dict(action='send',id=turn,chat=chat,prompt='test'))
        dispatch(db,'web',dict(action='claim',id=turn,chat=chat,runner=runner),True)
        activity=[dict(at=1,label='확인',result=value,state='completed',created=0) for value in ('첫 출력','둘째 출력','')]
        answer='앞뒤\n\n[결과 문서](./문서.html) · [결과 폴더](./folder)'
        dispatch(db,'web',dict(action='update',id=turn,chat=chat,runner=runner,state='running',answer=answer,activity=activity),True)
    docdir = Path(folder)/"workspaces"/space
    docdir.mkdir(parents=True, exist_ok=True)
    (docdir/"문서.html").write_text('<!doctype html><meta charset=utf-8><link rel="stylesheet" href="theme.css"><h1>같은 화면</h1><script src="test.js"></script>')
    (docdir/"theme.css").write_text("h1{color:rgb(11, 22, 33)}")
    (docdir/"test.js").write_text("document.querySelector('h1').dataset.loaded='yes'")
    for clip in (Path(__file__).parent/"media").iterdir():
        (docdir/clip.name).write_bytes(clip.read_bytes())
    (docdir/"broken.mp4").write_bytes(b"fixture: damaged video")
    (docdir/"broken.avif").write_bytes(b"fixture: damaged image")
    (docdir/"folder").mkdir()
    (docdir/"folder"/"nested.html").write_text("<h1>folder click</h1>")
    documents=document_server(("127.0.0.1",8783),app.db_path)
    threading.Thread(target=documents.serve_forever,daemon=True).start()
    print(json.dumps(dict(chat=chat,other=other,turn=turn,runner=runner,owner=owner,phone=phone,space=space)),flush=True)
    app.serve_forever()
