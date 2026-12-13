"""Owner-only web sign-in. A paired phone, PC helper or SSH tunnel receives the loopback redirect."""

import base64
import json
import re
import secrets
import threading
import time
from urllib.request import Request, build_opener

from browser_access import read_access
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


class PhoneLink(BrowserCallback):
    """One web session invites its currently paired app to receive a new OAuth callback."""

    def __init__(self, path, owner):
        super().__init__(0, None)
        self.path = path
        self.owner = owner
        with read_access(path) as db:
            row = db.execute("SELECT digest FROM grants WHERE role='phone'").fetchone()
        require(row, "먼저 설정에서 휴대폰을 연결하세요.", 409)
        self.phone = row[0]
        self.number = f"{secrets.randbelow(1000000):06d}"
        self.state = secrets.token_urlsafe(32)
        self.started = False

    def valid(self):
        if time.monotonic() >= self.deadline:
            return False
        with read_access(self.path) as db:
            return bool(db.execute(
                """SELECT 1 FROM grants g, web_sessions w
                   WHERE g.role='phone' AND g.digest=? AND w.digest=? AND w.expires>?""",
                (self.phone, self.owner, int(time.time())),
            ).fetchone())

    def check(self):
        require(self.valid(), "웹 로그인 또는 휴대폰 연결이 만료되었습니다.", 409)

    def open(self, _state, _port):
        # The listener already knows our random state before opening the browser.
        return self

    def start(self, accounts, data):
        require(not self.started, "이미 승인을 진행하고 있습니다.", 409)
        port, client, subject = data.get("port"), data.get("client"), data.get("subject")
        require(type(port) is int and 1024 <= port <= 65535, "휴대폰 포트를 확인하세요.")
        require(isinstance(client, str) and re.fullmatch(r"[A-Za-z0-9_-]{1,256}", client)
                and client != auth.DYNAMIC_CLIENT_ID, "휴대폰에서 먼저 로그인하세요.")
        require(isinstance(subject, str) and 0 < len(subject) <= 512 and subject.isprintable(),
                "휴대폰 계정을 확인하세요.")
        self.redirect_uri = f"http://127.0.0.1:{port}{auth.CALLBACK_PATH}"
        self.started = True
        result = accounts.start(callback_factory=self.open, before_save=self.check,
                                registration=dict(client_id=client, subject=subject, linked_phone=self.phone))
        return {"url": result["authUrl"]}


class DeviceLogin:
    def __init__(self, db_path=None):
        self.db_path = db_path
        self.accounts = Accounts(verify_signature=verify_signature)
        self.lock = threading.Lock()
        self.owner = None
        self.callback = None

    def _cancel(self):
        self.accounts.cancel()
        self.callback = self.owner = None

    def cancel_session(self, session):
        with self.lock:
            if self.owner == session:
                self._cancel()

    def _status(self):
        status = self.accounts.status()
        if isinstance(self.callback, PhoneLink):
            if self.callback.started and status["state"] != "waiting":
                self.callback = self.owner = None
            elif not self.callback.valid():
                self._cancel()
                return {"state": "ended"}
            else:
                return {"state": "waiting"}
        if status["state"] != "waiting":
            self.callback = self.owner = None
        return status

    def phone(self, phone, action, data):
        with self.lock:
            status = self._status()
            link = self.callback
            linked = (status["state"] == "connected" and
                      self.accounts.store.active().get("linked_phone") == phone)
            if action == "phone_link_disconnect":
                require(linked, "이 휴대폰에서 연결한 웹 계정이 없습니다.", 409)
                return {"revoked": self.accounts.logout()}
            if action == "phone_link_info" and not isinstance(link, PhoneLink):
                return {"state": "linked" if linked else "idle"}
            require(isinstance(link, PhoneLink) and link.phone == phone,
                    "웹에서 휴대폰 로그인을 다시 요청하세요.", 409)
            if action == "phone_link_info":
                if link.started:
                    return {"state": "waiting"}
                return {"state": "requested", "number": link.number, "request": link.state}
            require(link.state and data.get("request") == link.state, "승인 요청이 변경되었습니다.", 409)
            if action == "phone_link_start":
                return link.start(self.accounts, data)
            require(action == "phone_link_complete" and link.started, "승인을 먼저 시작하세요.", 409)
            link.finish(data.get("callback"))
            return {"state": "exchanging"}

    def handle(self, session, action, data):
        with self.lock:
            status = self._status()
            waiting = status["state"] == "waiting"
            if waiting and session != self.owner:
                if action == "model_login_status":
                    return {"state": "busy"}
                require(False, "다른 브라우저에서 계정을 연결하고 있습니다.", 409)
            if action == "model_logout":
                revoked = self.accounts.logout()
                self.callback = self.owner = None
                return dict(self.accounts.status(), revoked=revoked)
            if action == "model_login_complete":
                require(waiting and self.callback is not None and not isinstance(self.callback, PhoneLink), "로그인을 다시 시작하세요.", 409)
                self.callback.finish(data.get("callback"))
                return {"state": "exchanging"}
            if action == "model_phone_login":
                require(not waiting and status["state"] != "connected", "이미 연결했거나 진행 중입니다.", 409)
                self.callback = PhoneLink(self.db_path, session)
                self.owner = session
                waiting = True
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
            if waiting and isinstance(self.callback, PhoneLink):
                if self.callback.done.is_set():
                    return {"state": "exchanging"}
                return {"state": "phone", "number": self.callback.number, "started": self.callback.started}
            if waiting and self.callback:
                return {"state": "exchanging" if self.callback.done.is_set() else "pc"}
            return status
