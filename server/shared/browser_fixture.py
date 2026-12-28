"""Ephemeral loopback-only HTTP fixture inside the isolated Chromium test container."""
import json
import os
import tempfile
from http.server import ThreadingHTTPServer
from pathlib import Path

from server import Handler
from device_login import DeviceLogin
from github_login import new_session
import github_cli
from store import initialize, rotate, transaction


class TestIssuer:
    """Local signing key for the offline browser and registration tests."""
    def __init__(self):
        from cryptography.hazmat.primitives.asymmetric import rsa
        from freehand_host.upstream import auth
        self.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        numbers = self.key.public_key().public_numbers()
        self.keys = [dict(kid="fixture", kty="RSA", alg="RS256", use="sig",
                          n=auth.b64url(numbers.n.to_bytes(256, "big")),
                          e=auth.b64url(numbers.e.to_bytes(3, "big")))]

    def sign(self, claims):
        from cryptography.hazmat.primitives import hashes
        from cryptography.hazmat.primitives.asymmetric import padding
        from freehand_host.upstream import auth
        header = auth.b64url(b'{"alg":"RS256","kid":"fixture"}')
        data = header+"."+auth.b64url(json.dumps(claims).encode())
        signature = self.key.sign(data.encode(), padding.PKCS1v15(), hashes.SHA256())
        return data+"."+auth.b64url(signature)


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
        if os.getenv("TEST_REPORT_BROWSER"):
            import threading
            import browser_access
            from browser_documents import document_server
            browser_access.TOKEN=Path(folder)/"browser-token"
            browser_access.TOKEN.write_text("report-test")
            os.environ["BROWSER_CONTROLLER"]=os.environ["TEST_REPORT_BROWSER"]
            documents=document_server(("127.0.0.1",0),server.db_path)
            threading.Thread(target=documents.serve_forever,daemon=True).start()
        server.device_login=DeviceLogin(server.db_path)
        if os.getenv("TEST_PC_LOGIN"):
            import time
            import device_login
            from urllib.parse import parse_qs, urlsplit
            from freehand_host.upstream import auth
            issuer = TestIssuer()
            device_login.signing_keys = lambda: issuer.keys

            auth.get_json = lambda *a, **kw: {"revocation_endpoint":auth.auth_base()+"/revoke"}

            def exchange(url, fields, **kwargs):
                if url.endswith("/revoke"):
                    assert fields["token"] == "test"
                    return {}
                assert fields["code"] == "fixture-only"
                authorize = server.device_login.accounts.status()["url"]
                query = parse_qs(urlsplit(authorize).query)
                assert fields["redirect_uri"] == query["redirect_uri"][0]
                claims = dict(iss=auth.auth_base(), aud="issued", nonce=query["nonce"][0],
                              sub="demo", exp=time.time()+600)
                return dict(access_token="test", refresh_token="test", scope=auth.PLAN_SCOPE,
                            expires_in=3600, id_token=issuer.sign(claims))

            auth.post_form = exchange
        server.read_models=lambda: [dict(id="fixture",name="Fixture",default=True,defaultEffort="low",efforts=["low","high"])]
        initialize(server.db_path)
        with transaction(server.db_path) as db:
            os.environ['FREEHAND_GH_CONFIG_DIR'] = str(github_cli.prepare(server.db_path.parent, db))
            keys={"web":new_session(db),"phone":rotate(db,"phone")}
        if os.getenv("TEST_REPORT_BROWSER"):
            keys["documents"]=f"http://127.0.0.1:{documents.server_port}/document"
        print(json.dumps({"origin":server.origin,"db":str(server.db_path),**keys}),flush=True)
        server.serve_forever()
