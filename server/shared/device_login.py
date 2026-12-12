"""Owner-only web sign-in. A PC helper or an SSH tunnel receives the loopback redirect."""

import base64
import json
import re
import secrets
import threading
import time
from urllib.request import Request, build_opener

from freehand_host.accounts import Accounts, auth
from store import require


def signing_keys():
    request = Request(auth.auth_base() + "/.well-known/jwks.json", headers={"User-Agent": auth.USER_AGENT})
    with build_opener(auth._NoRedirect()).open(request, timeout=8) as response:
        return json.loads(response.read(262144))["keys"]


def verify_signature(token):
    # Only the server needs cryptography. Never follow a key URL supplied in the JWT.
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding, rsa

    def decode(value):
        return base64.b64decode(value + "=" * (-len(value) % 4), altchars=b"-_", validate=True)

    header, payload, signature = token.split(".")
    meta = json.loads(decode(header))
    if meta.get("alg") != "RS256" or not meta.get("kid") or meta.get("crit"):
        raise auth.AuthError("Unsupported ID token")
    (key,) = (
        k
        for k in signing_keys()
        if k.get("kid") == meta["kid"]
        and k.get("kty") == "RSA"
        and k.get("use", "sig") == "sig"
        and k.get("alg", "RS256") == "RS256"
    )
    public = rsa.RSAPublicNumbers(
        int.from_bytes(decode(key["e"]), "big"), int.from_bytes(decode(key["n"]), "big")
    ).public_key()
    public.verify(
        decode(signature), (header + "." + payload).encode("ascii"), padding.PKCS1v15(), hashes.SHA256()
    )


class BrowserCallback:
    """The browser returns the result via its original authenticated HTTPS session."""

    def __init__(self, port, listener):
        self.redirect_uri = f"http://127.0.0.1:{port}{auth.CALLBACK_PATH}"
        self.done = threading.Event()
        self.result = {}
        self.listener = listener
        self.state = ""
        self.deadline = time.monotonic() + 600

    def open(self, state, _port):
        self.state = self.listener + "." + state
        return self

    def close(self):
        self.done.set()
        self.result = {}
        self.state = ""

    def finish(self, fields):
        require(not self.done.is_set() and time.monotonic() < self.deadline, "로그인을 다시 시작하세요.", 409)
        require(
            isinstance(fields, dict)
            and all(
                k in {"code", "state", "client_id", "iss", "error"}
                and isinstance(v, str)
                and v.isascii()
                and v.isprintable()
                and 0 < len(v) <= 4096
                for k, v in fields.items()
            ),
            "잘못된 승인 응답입니다.",
        )
        require(
            self.state and secrets.compare_digest(fields.get("state", ""), self.state),
            "현재 로그인 요청과 일치하지 않습니다.",
            403,
        )
        require(
            fields.get("iss", auth.auth_base()) == auth.auth_base(), "승인 서버가 일치하지 않습니다.", 403
        )
        require(("code" in fields) != ("error" in fields), "승인 결과를 확인할 수 없습니다.")
        self.result = fields
        self.done.set()


class DeviceLogin:
    def __init__(self):
        self.accounts = Accounts(verify_signature=verify_signature)
        self.lock = threading.Lock()
        self.owner = None
        self.callback = None

    def cancel_session(self, session):
        with self.lock:
            if self.owner == session:
                self.accounts.cancel()
                self.callback = self.owner = None

    def handle(self, session, action, data):
        with self.lock:
            status = self.accounts.status()
            waiting = status["state"] == "waiting"
            if not waiting:
                self.callback = self.owner = None
            if waiting and session != self.owner:
                if action == "model_login_status":
                    return {"state": "busy"}
                require(False, "다른 브라우저에서 계정을 연결하고 있습니다.", 409)
            if action == "model_logout":
                revoked = self.accounts.logout()
                self.callback = self.owner = None
                return dict(self.accounts.status(), revoked=revoked)
            if action == "model_login_complete":
                require(waiting and self.callback is not None, "로그인을 다시 시작하세요.", 409)
                self.callback.finish(data.get("callback"))
                return {"state": "exchanging"}
            if action == "model_login" and status["state"] != "connected":
                require(not waiting, "진행 중인 로그인을 먼저 취소하세요.", 409)
                self.owner = session
                self.callback = None
                if "port" in data:
                    port = data["port"]
                    require(type(port) is int and 1024 <= port <= 65535, "PC 로그인 포트가 잘못되었습니다.")
                    listener = data.get("listener")
                    require(
                        isinstance(listener, str) and re.fullmatch(r"[a-zA-Z0-9_-]{22}", listener),
                        "PC 로그인 도우미를 다시 실행하세요.",
                    )
                    self.callback = BrowserCallback(port, listener)
                    login = self.accounts.start(callback_factory=self.callback.open)
                    return {"state": "waiting", "url": login["authUrl"]}
                self.accounts.start()
                return self.accounts.status()
            if waiting and self.callback:
                return {"state": "exchanging" if self.callback.done.is_set() else "pc"}
            return status
