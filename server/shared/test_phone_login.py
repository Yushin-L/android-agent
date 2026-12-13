"""Two independent FreeHand homes, a real loopback receiver and an offline OAuth issuer."""

import hashlib
import os
from pathlib import Path
import queue
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import urlopen

from browser_fixture import TestIssuer
from device_login import DeviceLogin, auth
from freehand_host.accounts import Accounts
from github_login import new_session
from store import Error, digest, initialize, rotate, transaction


class PhoneLogin(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        self.path = root / "db"
        initialize(self.path)
        with transaction(self.path) as db:
            self.web = digest(new_session(db))
            self.phone = digest(rotate(db, "phone"))
        with patch.dict(os.environ, FREEHAND_HOME=str(root / "server")):
            self.login = DeviceLogin(self.path)
        self.events = queue.Queue()
        with patch.dict(os.environ, FREEHAND_HOME=str(root / "app")):
            self.app = Accounts(lambda name, params: self.events.put((name, params)))
        self.addCleanup(self.login.cancel_session, self.web)
        self.addCleanup(self.app._stop_link)
        self.original = dict(subject="alice", client_id="issued", access_token="app-access",
                             refresh_token="app-refresh", plan_usage=True, expires_at=time.time()+3600)
        self.app.store.save({"active":"alice", "accounts":{"alice":self.original}})
        self.issuer = TestIssuer()
        self.subject, self.scope = "alice", auth.PLAN_SCOPE
        for mock in [patch("device_login.signing_keys", return_value=self.issuer.keys),
                     patch.object(auth, "post_form", side_effect=self.exchange)]:
            self.post = mock.start()
            self.addCleanup(mock.stop)

    def owner(self, action="model_login_status"):
        return self.login.handle(self.web, action, {})

    def native(self, action="info", **data):
        return self.login.phone(self.phone, "phone_link_" + action, data)

    def request(self):
        status = self.owner("model_phone_login")
        self.assertEqual(status["state"], "phone")
        info = self.native()
        self.assertEqual(info["number"], status["number"])
        self.assertNotIn("request", status)
        return info["request"]

    def begin(self):
        self.state = self.request()
        fields = self.app.call("account/link/listen", {"request":self.state})
        self.assertEqual(set(fields), {"port", "subject", "client"})
        result = self.native("start", request=self.state, **fields)
        self.q = {k:v[0] for k,v in parse_qs(urlsplit(result["url"]).query).items()}
        self.assertEqual(self.q["state"], self.state)
        self.assertEqual(self.q["client_id"], "issued")
        self.assertNotIn("agent_name_hint", self.q)
        self.assertNotIn("id_token_hint", self.q)
        self.assertNotEqual(self.q["ext_agent_host_id"], self.app.store.host_id())
        self.assertEqual(self.q["ext_agent_host_id"], self.login.accounts.store.host_id())
        self.assertEqual(self.q["redirect_uri"], f"http://127.0.0.1:{fields['port']}/auth/callback")
        self.assertNotIn("url", self.owner())
        return dict(state=self.state, code="approval", iss=auth.auth_base())

    def exchange(self, url, form):
        self.assertEqual(form["code"], "approval")
        self.assertEqual(form["client_id"], "issued")
        self.assertEqual(form["redirect_uri"], self.q["redirect_uri"])
        self.assertEqual(auth.b64url(hashlib.sha256(form["code_verifier"].encode()).digest()),
                         self.q["code_challenge"])
        claims = dict(iss=auth.auth_base(), sub=self.subject, aud="issued",
                      nonce=self.q["nonce"], exp=time.time()+600)
        return dict(access_token="web-access", refresh_token="web-refresh", expires_in=3600,
                    scope=self.scope, id_token=self.issuer.sign(claims))

    def wait(self, expected):
        for _ in range(100):
            status = self.owner()["state"]
            if status == expected:
                return
            time.sleep(.02)
        self.fail(status)

    def test_phone_browser_and_independent_refresh(self):
        callback = self.begin()
        address = self.q["redirect_uri"] + "?"
        for bad in [urlencode(dict(callback, state="bad")), urlencode(callback)+"&code=duplicate",
                    urlencode(dict(callback, iss="https://other.example"))]:
            with self.assertRaises(HTTPError):
                urlopen(address+bad, timeout=2)
        with urlopen(address+urlencode(dict(callback, ignored="not-forwarded")), timeout=2) as response:
            self.assertEqual(response.status, 200)
        name, data = self.events.get(timeout=2)
        self.assertEqual(name, "account/link/completed")
        self.assertEqual(data, {"request":self.state, "callback":callback})
        self.native("complete", **data)
        self.wait("connected")
        self.assertEqual(self.native(), {"state":"linked"})
        with self.assertRaises(Error):
            self.native("complete", **data)
        self.post.assert_called_once()
        web = self.login.accounts.store
        self.assertEqual(web.access_token(), "web-access")
        with patch.object(auth, "post_form", return_value=dict(access_token="web-new",
                          refresh_token="web-rotated", expires_in=3600)) as refresh:
            self.assertEqual(web.access_token(True), "web-new")
            self.assertEqual(refresh.call_args.args[1]["refresh_token"], "web-refresh")
        with self.assertRaises(Error):
            self.login.phone("other", "phone_link_disconnect", {})
        with patch.object(auth, "get_json", return_value={"revocation_endpoint":auth.auth_base()+"/revoke"}), \
             patch.object(auth, "post_form", return_value={}) as revoke:
            self.assertTrue(self.native("disconnect")["revoked"])
            self.assertEqual(revoke.call_args.args[1]["token"], "web-rotated")
        self.assertFalse(web.has_login())
        self.assertEqual(self.app.store.active(), self.original)

    def test_web_and_phone_authority(self):
        callback = self.begin()
        self.assertEqual(self.login.handle("other", "model_login_status", {}), {"state":"busy"})
        with self.assertRaises(Error):
            self.login.handle(self.web, "model_login_complete", {"callback":callback})
        with self.assertRaises(Error):
            self.login.phone("other", "phone_link_info", {})
        with self.assertRaises(Error):
            self.native("complete", request="other", callback=callback)
        self.login.cancel_session(self.web)
        with self.assertRaises(Error):
            self.native("complete", request=self.state, callback=callback)
        self.post.assert_not_called()

    def test_expiry_and_replaced_pairing(self):
        self.request()
        self.login.callback.deadline = 0
        self.assertEqual(self.owner()["state"], "ended")
        callback = self.begin()
        with transaction(self.path) as db:
            rotate(db, "phone")
        with self.assertRaises(Error):
            self.native("complete", request=self.state, callback=callback)
        self.post.assert_not_called()

    def test_owner_expires_during_exchange(self):
        callback = self.begin()
        entered, release = threading.Event(), threading.Event()
        def delayed(*args):
            entered.set()
            release.wait(3)
            return self.exchange(*args)
        self.post.side_effect = delayed
        self.native("complete", request=self.state, callback=callback)
        self.assertTrue(entered.wait(2))
        with transaction(self.path) as db:
            db.execute("DELETE FROM web_sessions")
        release.set()
        for _ in range(100):
            if self.login.accounts.status()["state"] != "waiting":
                break
            time.sleep(.02)
        self.assertFalse(self.login.accounts.store.has_login())

    def test_identity_permission_and_registration(self):
        for sub,scope,changes in [("other",auth.PLAN_SCOPE,{}),("alice","openid",{}),
                                  ("alice",auth.PLAN_SCOPE,{"client_id":"other"})]:
            self.subject,self.scope = sub,scope
            callback = dict(self.begin(), **changes)
            self.native("complete", request=self.state, callback=callback)
            self.wait("ended")
            self.assertFalse(self.login.accounts.store.path.exists())
            self.assertEqual(self.app.store.active(), self.original)

    def test_separate_registration_for_same_subject(self):
        store = self.login.accounts.store
        previous = dict(subject="alice", client_id="other-workspace")
        store.save({"active":"alice", "accounts":{"alice":previous}})
        callback = self.begin()
        self.native("complete", request=self.state, callback=callback)
        self.wait("connected")
        self.assertEqual(store.load()["accounts"]["alice"], previous)
        self.assertEqual(store.active()["client_id"], "issued")

    def test_owner_must_have_paired_phone(self):
        with transaction(self.path) as db:
            db.execute("DELETE FROM grants")
        with self.assertRaises(Error):
            self.owner("model_phone_login")
        self.assertEqual(self.owner(), {"state":"idle"})

    def test_app_login_required_and_cancel(self):
        request = self.request()
        self.app.call("account/link/listen", {"request":request})
        self.app.call("account/link/cancel", {"request":request})
        self.app.store.save({"active":None, "accounts":{}})
        with self.assertRaises(ValueError):
            self.app.call("account/link/listen", {"request":request})
        self.owner("model_logout")
        self.assertEqual(self.native(), {"state":"idle"})
        self.assertTrue(self.events.empty())
