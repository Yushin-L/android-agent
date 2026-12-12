"""Remote FreeHand registration with a real PC listener and a simulated token service."""

import hashlib
import tempfile
import time
import os
import threading
import unittest
from contextlib import closing
from http.client import HTTPConnection
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit, urlencode

from device_login import DeviceLogin, auth
from browser_fixture import TestIssuer
from store import Error
from web.freehand_login import Listener


class PCLogin(unittest.TestCase):
    def setUp(self):
        home = tempfile.TemporaryDirectory()
        self.addCleanup(home.cleanup)
        env = patch.dict(os.environ, FREEHAND_HOME=home.name)
        env.start()
        self.addCleanup(env.stop)
        self.login = DeviceLogin()
        self.issuer = TestIssuer()
        keys = patch("device_login.signing_keys", return_value=self.issuer.keys)
        keys.start()
        self.addCleanup(keys.stop)
        self.addCleanup(self.login.cancel_session, "owner")
        self.pc = Listener("https://web.example")
        self.addCleanup(self.pc.server_close)
        params = {"port": self.pc.server_port, "listener": self.pc.listener}
        result = self.login.handle("owner", "model_login", params)
        self.fields = {k: v[0] for k, v in parse_qs(urlsplit(result["url"]).query).items()}
        self.callback = dict(
            state=self.fields["state"], code="synthetic", client_id="registered", iss=auth.auth_base()
        )
        exchange = patch.object(auth, "post_form", side_effect=self.tokens)
        self.exchange = exchange.start()
        self.addCleanup(exchange.stop)

    def tokens(self, url, form):
        self.assertEqual(form["grant_type"], "authorization_code")
        self.assertEqual(form["client_id"], "registered")
        self.assertEqual(form["redirect_uri"], "http://" + self.pc.address + "/auth/callback")
        self.assertEqual(form["redirect_uri"], self.fields["redirect_uri"])
        self.assertEqual(
            auth.b64url(hashlib.sha256(form["code_verifier"].encode()).digest()),
            self.fields["code_challenge"],
        )
        claims = dict(
            iss=auth.auth_base(),
            aud="registered",
            nonce=self.fields["nonce"],
            sub="owner",
            exp=time.time() + 300,
        )
        return dict(
            access_token="access",
            refresh_token="refresh",
            expires_in=3600,
            scope=auth.PLAN_SCOPE,
            id_token=self.issuer.sign(claims),
        )

    def deliver(self, callback, host=None):
        thread = threading.Thread(target=self.pc.handle_request)
        thread.start()
        with closing(HTTPConnection(self.pc.address, timeout=3)) as conn:
            conn.request(
                "GET", "/auth/callback?" + urlencode(callback), headers={"Host": host or self.pc.address}
            )
            reply = conn.getresponse()
            reply.read()
        thread.join(2)
        return reply

    def submit(self, fields, owner="owner"):
        return self.login.handle(owner, "model_login_complete", {"callback": fields})

    def wait(self):
        for _ in range(60):
            result = self.login.handle("owner", "model_login_status", {})
            if result["state"] not in ("pc", "exchanging"):
                return result
            time.sleep(0.05)
        self.fail("sign-in did not finish")

    def test_pc_loopback(self):
        self.assertEqual(self.deliver(self.callback, "untrusted").status, 404)
        self.assertEqual(self.deliver(dict(self.callback, state="other")).status, 400)
        self.assertFalse(self.pc.received)
        reply = self.deliver(dict(self.callback, extra="discard"))
        self.assertEqual(reply.status, 303)
        self.assertEqual(reply.getheader("Cache-Control"), "no-store")
        url = urlsplit(reply.getheader("Location"))
        self.assertEqual(url._replace(fragment="").geturl(), self.pc.page)
        fields = {k: v[0] for k, v in parse_qs(url.fragment).items()}
        self.assertEqual(fields, self.callback)
        self.submit(fields)
        self.assertEqual(self.wait(), {"state": "connected"})
        self.exchange.assert_called_once()
        with self.assertRaises(Error):
            self.submit(fields)
        self.exchange.assert_called_once()

    def test_binding_and_cancellation(self):
        self.assertEqual(self.login.handle("other", "model_login_status", {}), {"state": "busy"})
        self.assertEqual(self.login.handle("owner", "model_login_status", {}), {"state": "pc"})
        with self.assertRaises(Error):
            self.submit(self.callback, "other")
        with self.assertRaises(Error):
            self.login.handle("other", "model_logout", {})
        for change in [
            dict(state="stale"),
            dict(iss="https://wrong.example"),
            dict(error="denied"),
            dict(code=[]),
        ]:
            with self.assertRaises(Error):
                self.submit(dict(self.callback, **change))
        self.login.cancel_session("owner")
        with self.assertRaises(Error):
            self.submit(self.callback)
        self.exchange.assert_not_called()

    def test_expiration(self):
        self.login.callback.deadline = 0
        with self.assertRaises(Error):
            self.submit(self.callback)
        self.exchange.assert_not_called()

    def test_wrong_signature_saves_nothing(self):
        self.issuer = TestIssuer()
        self.submit(self.callback)
        self.assertEqual(self.wait(), {"state": "ended"})
        self.assertFalse(self.login.accounts.store.has_login())

    def test_declined(self):
        self.submit({"state": self.fields["state"], "error": "access_denied"})
        self.assertEqual(self.wait(), {"state": "ended"})
        self.exchange.assert_not_called()
