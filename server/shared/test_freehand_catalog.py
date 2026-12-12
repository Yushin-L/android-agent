"""Exercise authenticated catalog requests with synthetic credentials and no external traffic."""

import io
import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.error import HTTPError

from freehand_host import catalog
from test_freehand import model


class Catalog(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.login = Path(temp.name) / "auth.json"
        environment = patch.dict(os.environ, CODEX_HOME=temp.name)
        environment.start()
        self.addCleanup(environment.stop)
        self.host = SimpleNamespace(fixture="", utility=Mock())
        self.sign_in("first")

    def sign_in(self, name):
        self.login.write_text(
            json.dumps(
                {
                    "tokens": {
                        "access_token": "access-" + name,
                        "account_id": "id-" + name,
                        "refresh_token": "private",
                    }
                }
            )
        )

    def test_fresh_account_headers_and_metadata_only(self):
        def request(req, timeout):
            self.assertEqual(
                req.full_url, "https://chatgpt.com/backend-api/codex/models?client_version=0.177.3"
            )
            headers = {k.lower(): v for k, v in req.header_items()}
            self.assertEqual(headers["authorization"], "Bearer access-" + current)
            self.assertEqual(headers["chatgpt-account-id"], "id-" + current)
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
        self.assertFalse(self.host.utility.call.called)

    def test_refresh_once_on_unauthorized(self):
        self.host.utility.call.side_effect = lambda *args, **kwargs: self.sign_in("renewed")
        with patch.object(catalog, "build_opener") as opener:
            send = opener.return_value.open
            send.side_effect = [
                HTTPError(catalog.CATALOG_URL, 401, "expired", {}, io.BytesIO()),
                io.BytesIO(json.dumps({"models": [model("new")]}).encode()),
            ]
            self.assertEqual(catalog.fetch(self.host)[0]["model"], "new")
            self.assertEqual(send.call_args.args[0].get_header("Authorization"), "Bearer access-renewed")
        self.host.utility.call.assert_called_once_with("account/read", {"refreshToken": True}, timeout=10)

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
