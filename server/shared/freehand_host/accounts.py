"""User-initiated browser sign-in on the execution host. Credentials stay in FreeHand's private home."""

import threading
import uuid

if __package__:
    from .upstream import auth
else:
    from upstream import auth


class Accounts:
    def __init__(self, notify=None, *, verify_signature=None):
        self.store = auth.Store()
        self.notify = notify
        self.verify_signature = verify_signature
        self.lock = threading.RLock()
        self.pending = None
        self.url = ""
        self.failed = False

    def status(self):
        with self.lock:
            if self.pending:
                return {"state": "waiting", "url": self.url}
            if self.store.has_login():
                return {"state": "connected"}
            return {"state": "ended" if self.failed else "idle"}

    def start(self, *, callback_factory=auth._Callback):
        with self.lock:
            if self.pending:
                raise ValueError("Already signing in")
            login_id = str(uuid.uuid4())
            stopped = threading.Event()
            ready = threading.Event()
            self.pending = login_id, stopped
            self.url = ""

        def opened(url):
            with self.lock:
                if not stopped.is_set():
                    self.url = url
                    ready.set()

        def run():
            ok = False
            try:
                account, _ = auth.login(
                    self.store,
                    open_browser=opened,
                    notify=lambda _: None,
                    port=0 if self.notify else 1455,
                    cancelled=stopped,
                    callback_factory=callback_factory,
                    verify_signature=self.verify_signature,
                )
                ok = account["plan_usage"]
            except Exception:
                # OAuth responses and callback URLs never go to logs or model output.
                pass
            with self.lock:
                if not stopped.is_set():
                    self.pending = None
                    self.failed = not ok
                    self.url = ""
                    if self.notify:
                        self.notify("account/login/completed", {"loginId": login_id, "success": ok})
                ready.set()

        threading.Thread(target=run, daemon=True).start()
        ready.wait(5)
        with self.lock:
            if not self.pending or self.pending[0] != login_id or not self.url:
                self.cancel(login_id)
                raise RuntimeError("Cannot start sign-in")
            return {"loginId": login_id, "authUrl": self.url, "type": "chatgpt"}

    def cancel(self, login_id=None):
        with self.lock:
            if self.pending and (not login_id or self.pending[0] == login_id):
                self.pending[1].set()
                self.pending = None
                self.url = ""

    def logout(self):
        with self.lock:
            self.cancel()
            self.failed = False
            with self.store._locked():
                return auth.logout(self.store)

    def call(self, method, params):
        if method == "account/login/start":
            return self.start()
        if method == "account/login/cancel":
            self.cancel(params["loginId"])
            return {}
        if method == "account/logout":
            return {"revoked": self.logout()}
        if method == "account/read":
            connected = self.store.has_login()
            if connected and params.get("refreshToken"):
                self.store.access_token(True, timeout=8)
            return {"account": {"type": "chatgpt"} if connected else None}
        raise ValueError("Unknown account operation")
