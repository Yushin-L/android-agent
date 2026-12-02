"""Fresh owner, phone and running Ubuntu turn. Never points at product data."""
import json
import os
from pathlib import Path
import tempfile
import uuid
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
    print(json.dumps(dict(chat=chat,other=other,turn=turn,runner=runner,owner=owner,phone=phone,space=space)),flush=True)
    app.serve_forever()
