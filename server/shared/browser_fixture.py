"""Ephemeral loopback-only HTTP fixture inside the isolated Chromium test container."""
import json
import os
import tempfile
from http.server import ThreadingHTTPServer
from pathlib import Path

from server import Handler
from device_login import DeviceLogin
from github_login import new_session
from store import initialize, rotate, transaction

if __name__=="__main__":
    with tempfile.TemporaryDirectory() as folder:
        os.environ["FREEHAND_HOME"]=str(Path(folder)/"freehand")
        credentials=os.environ.get("TEST_SHARED_CREDENTIALS")
        handler=Handler
        if credentials:
            from credential_broker import Handler as CredentialHandler, Vault
            class Combined(Handler):
                def do_POST(self):
                    if self.path=="/shared/credentials":return CredentialHandler.do_POST(self)
                    return super().do_POST()
            handler=Combined
        server=ThreadingHTTPServer(("127.0.0.1",8781 if credentials else 0),handler)
        if credentials:server.vault=Vault(Path(folder)/"fixture-credentials.sqlite",os.urandom(32))
        server.origin=f"http://127.0.0.1:{server.server_port}"
        server.db_path=Path(folder)/"test.db"
        server.device_login=DeviceLogin()
        server.read_models=lambda: [dict(id="fixture",name="Fixture",default=True,defaultEffort="low",efforts=["low","high"])]
        initialize(server.db_path)
        with transaction(server.db_path) as db:
            keys={"web":new_session(db),"phone":rotate(db,"phone")}
        print(json.dumps({"origin":server.origin,"db":str(server.db_path),**keys}),flush=True)
        server.serve_forever()
