"""Exercise authenticated catalog requests with synthetic credentials and no external traffic."""

import io
import sys
import time
from urllib.parse import parse_qs, urlsplit, urlencode
from urllib.request import urlopen
import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
from urllib.error import HTTPError

from freehand_host import catalog
from freehand_host.accounts import Accounts, auth
from test_freehand import model


class Catalog(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.login = Path(temp.name) / "auth.json"
        environment = patch.dict(os.environ, FREEHAND_HOME=temp.name, OPENAI_API_KEY="")
        environment.start()
        self.addCleanup(environment.stop)
        self.host = SimpleNamespace(fixture="", accounts=Accounts(), android=False)
        self.sign_in("first")
        self.refresh = patch.object(
            auth,
            "post_form",
            return_value={
                "access_token": "access-renewed",
                "refresh_token": "private-rotated",
                "scope": auth.PLAN_SCOPE,
                "expires_in": 3600,
            },
        )
        self.exchange = self.refresh.start()
        self.addCleanup(self.refresh.stop)

    def sign_in(self, name):
        self.host.accounts.store.save(
            {
                "active": name,
                "accounts": {
                    name: {
                        "client_id": "issued",
                        "access_token": "access-" + name,
                        "refresh_token": "private",
                        "expires_at": time.time() + 3600,
                        "plan_usage": True,
                    }
                },
            }
        )

    def test_loopback_registration_state_nonce_and_logout(self):
        self.login.unlink()
        accounts = self.host.accounts
        login = accounts.start()
        fields = {k: v[0] for k, v in parse_qs(urlsplit(login["authUrl"]).query).items()}
        self.assertEqual(fields["client_id"], auth.DYNAMIC_CLIENT_ID)
        self.assertEqual(fields["code_challenge_method"], "S256")
        self.assertEqual(fields["resource"], catalog.API)
        callback = fields["redirect_uri"]
        with self.assertRaises(HTTPError):
            urlopen(callback + "?state=wrong&code=test", timeout=3)
        self.assertFalse(self.exchange.called)
        claims = dict(
            iss=auth.auth_base(), aud="issued", nonce=fields["nonce"], sub="owner", exp=time.time() + 600
        )
        self.exchange.return_value["id_token"] = (
            "e30." + auth.b64url(json.dumps(claims).encode()) + ".fixture"
        )
        with urlopen(
            callback + "?" + urlencode(dict(state=fields["state"], code="test", client_id="issued")),
            timeout=3,
        ) as resp:
            self.assertEqual(resp.status, 200)
        for _ in range(60):
            if accounts.status()["state"] != "waiting":
                break
            time.sleep(0.05)
        self.assertEqual(accounts.status(), {"state": "connected"})
        self.assertEqual(self.login.stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.exchange.call_args.args[1]["client_id"], "issued")
        self.assertNotIn("access-", str(accounts.call("account/read", {})))
        with patch.object(
            auth, "get_json", return_value={"revocation_endpoint": auth.auth_base() + "/revoke"}
        ):
            self.assertTrue(accounts.logout())
        self.assertFalse(accounts.store.has_login())
        self.assertNotIn("private-rotated", self.login.read_text())
        self.assertEqual(accounts.store.active()["client_id"], "issued")

    def test_cancel_does_not_authorize_or_reuse_old_login(self):
        self.login.unlink()
        (self.login.parent / "legacy.json").write_text('{"tokens":{"access_token":"old"}}')
        accounts = self.host.accounts
        attempt = accounts.start()
        accounts.cancel(attempt["loginId"])
        self.assertEqual(accounts.status()["state"], "idle")
        with self.assertRaises(auth.NeedLogin):
            catalog.fetch(self.host)
        self.assertFalse(self.exchange.called)

    def test_logout_never_switches_to_server_billing(self):
        with patch.object(
            auth, "get_json", return_value={"revocation_endpoint": auth.auth_base() + "/revoke"}
        ):
            self.host.accounts.logout()
        with patch.dict(os.environ, OPENAI_API_KEY="unrelated"):
            with self.assertRaises(auth.NeedLogin):
                catalog.credentials(self.host)

    def test_plan_request_namespaces_local_calls_without_editing_transcript(self):
        with patch.object(sys, "path", [str(Path(catalog.__file__).parent), *sys.path]):
            from engine import HostResponses

        agent = SimpleNamespace(
            cfg={"model": "fixture", "stream": False, "prompt_cache_key": False},
            items=[{"type": "function_call", "name": "bash", "call_id": "1", "arguments": "{}"}],
            tools=[
                {"type": "function", "name": "bash"},
                {"type": "image_generation"},
                {"type": "web_search"},
            ],
            prompt="test",
        )
        body = HostResponses().body(agent, True)
        self.assertTrue(body["stream"])
        self.assertFalse(body["store"])
        self.assertEqual([t["type"] for t in body["tools"]], ["web_search", "namespace"])
        self.assertEqual(body["tools"][1]["tools"], agent.tools[:1])
        self.assertEqual(body["input"][0]["namespace"], body["tools"][1]["name"])
        self.assertNotIn("namespace", agent.items[0])

    def test_astra_prefix_preserves_plan_namespace_and_transcript(self):
        with patch.object(sys, "path", [str(Path(catalog.__file__).parent), *sys.path]):
            from engine import HostResponses

        call = dict(type="function_call", name="bash", call_id="1", arguments="{}")
        agent = SimpleNamespace(cfg=dict(model="gpt-6.3-astra", api_base=catalog.API),
                                items=[call.copy()], tools=[dict(type="function", name="bash")],
                                prompt="fixed policy", meta=dict(session_id="stable"))
        provider = HostResponses()
        for plan in (True, False):
            body = provider.body(agent, plan)
            self.assertEqual(body["instructions"], "")
            self.assertEqual(body["input"][0], provider.note(agent.prompt))
            self.assertEqual(body["prompt_cache_key"], "stable")
            self.assertEqual(body["input"][1].get("namespace"), "freehand" if plan else None)
            self.assertEqual(agent.items, [call])
        agent._compacting = True
        self.assertEqual(provider.body(agent, True)["instructions"], agent.prompt)
        agent._compacting = False
        agent.cfg["api_base"] = "http://127.0.0.1:8080/v1"
        self.assertEqual(provider.body(agent, True)["instructions"], agent.prompt)

    def test_fresh_account_headers_and_metadata_only(self):
        def request(req, timeout):
            self.assertEqual(req.full_url, "https://api.openai.com/v1/models")
            headers = {k.lower(): v for k, v in req.header_items()}
            self.assertEqual(headers["authorization"], "Bearer access-" + current)
            self.assertNotIn("chatgpt-account-id", headers)
            self.assertNotIn("private", str(headers))
            return io.BytesIO(
                json.dumps({"models": [dict(model(current), base_instructions="private")]}).encode()
            )

        with patch.object(catalog, "build_opener") as opener:
            opener.return_value.open.side_effect = request
            for current in ("first", "second"):
                self.sign_in(current)
                rows = catalog.fetch(self.host)
                self.assertEqual([m["model"] for m in rows], [current])
                self.assertNotIn("private", str(rows))
                self.assertNotIn("access-", str(rows))
        self.assertFalse(self.exchange.called)

    def test_refresh_once_on_unauthorized(self):
        with patch.object(catalog, "build_opener") as opener:
            send = opener.return_value.open
            send.side_effect = [
                HTTPError(catalog.CATALOG_URL, 401, "expired", {}, io.BytesIO()),
                io.BytesIO(json.dumps({"models": [model("new")]}).encode()),
            ]
            self.assertEqual(catalog.fetch(self.host)[0]["model"], "new")
            self.assertEqual(send.call_args.args[0].get_header("Authorization"), "Bearer access-renewed")
        self.exchange.assert_called_once()
        self.assertEqual(self.exchange.call_args.args[1]["grant_type"], "refresh_token")

    def test_refresh_is_bounded_and_redirects_are_rejected(self):
        for code, attempts in ((401, 2), (403, 1), (302, 1)):
            with patch.object(catalog, "build_opener") as opener:
                send = opener.return_value.open
                send.side_effect = HTTPError(catalog.CATALOG_URL, code, "private", {}, io.BytesIO())
                with self.assertRaisesRegex(ValueError, "^Model catalog unavailable$"):
                    catalog.fetch(self.host)
                self.assertEqual(send.call_count, attempts)
                self.assertIsNone(opener.call_args.args[0].redirect_request())

    def test_visibility_defaults_and_efforts(self):
        rows = catalog.normalize(
            {
                "models": [
                    model("private", -1, visibility="hide"),
                    model("first", 1),
                    dict(model("chosen", 2), is_default=True),
                    model("broken", 3, default="unsupported"),
                    model("chosen", 4),
                    model("unavailable", 0, visibility="none"),
                ]
            }
        )
        self.assertEqual([r["model"] for r in rows], ["first", "chosen"])
        self.assertEqual([r["isDefault"] for r in rows], [False, True])
        self.assertEqual(
            [e["reasoningEffort"] for e in rows[1]["supportedReasoningEfforts"]], ["low", "medium", "high"]
        )
