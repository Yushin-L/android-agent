"""User-initiated browser sign-in on the execution host. Credentials stay in FreeHand's private home."""

import re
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
        self.link = None
        self.verify_signature = verify_signature
        self.lock = threading.RLock()
        self.pending = None
        self.url = ""
        self.failed = False

    def _stop_link(self):
        if self.link:
            self.link.done.set()
            self.link = None

    def listen_for_web(self, request):
        """Android receives a second grant. Only Ubuntu holds the PKCE verifier."""
        with self.lock:
            if (not self.notify or self.pending or not self.store.has_login()
                    or not re.fullmatch(r"[a-zA-Z0-9_-]{43}", request)):
                raise ValueError("Phone sign-in required")
            account = self.store.active()
            identity = dict(client=account["client_id"], subject=account["subject"])
            self._stop_link()
            callback = self.link = auth._Callback(request, 0)

        def receive():
            try:
                callback.done.wait(600)
                with self.lock:
                    if self.link is not callback:
                        return
                    self.link = None
                    active = self.store.active() or {}
                    if (active.get("client_id") == identity["client"] and
                            active.get("subject") == identity["subject"] and self.store.has_login()):
                        result = callback.result or {"state": request, "error": "timeout"}
                        self.notify("account/link/completed", dict(request=request, callback=result))
            finally:
                callback.close()

        threading.Thread(target=receive, daemon=True).start()
        return dict(identity, port=callback.port)

    def status(self):
        with self.lock:
            if self.pending:
                return {"state": "waiting", "url": self.url}
            if self.store.has_login():
                return {"state": "connected"}
            return {"state": "ended" if self.failed else "idle"}

    def start(self, *, callback_factory=auth._Callback, registration=None, before_save=None):
        with self.lock:
            if self.pending:
                raise ValueError("Already signing in")
            self._stop_link()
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
                    registration=registration,
                    before_save=before_save,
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
            self._stop_link()
            self.cancel()
            self.failed = False
            with self.store._locked():
                return auth.logout(self.store)

    def call(self, method, params):
        if method == "account/link/listen":
            return self.listen_for_web(params["request"])
        if method == "account/link/cancel":
            with self.lock:
                if self.link and self.link.state == params["request"]:
                    self._stop_link()
            return {}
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
