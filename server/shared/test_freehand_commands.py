import os
from pathlib import Path
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from freehand_host.commands import run_command
from freehand_host.egress import target


class Commands(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.workspace = self.root / "work"
        self.workspace.mkdir()

    def test_timeout_output_and_exit(self):
        code, data = run_command(self.workspace, "head -c 90000 /dev/zero; echo last >&2; exit 7", 5)
        self.assertEqual(code, 7)
        self.assertIn("truncated", data)
        self.assertLess(len(data), 64100)
        self.assertTrue(data.endswith("last\n"))
        code, data = run_command(self.workspace, "sleep 2; touch late", 0.25)
        self.assertEqual(code, 124)
        self.assertIn("timed out", data)

    def test_cancel_terminates_children(self):
        event = threading.Event()
        timer = threading.Timer(0.5, event.set)
        timer.start()
        self.addCleanup(timer.cancel)
        code, _ = run_command(self.workspace, "(sleep 1; touch late) & wait", 5, cancel=event)
        self.assertEqual(code, 130)
        time.sleep(1)
        self.assertFalse((self.workspace / "late").exists())

    def test_cannot_read_other_workspace_or_host_login(self):
        secret = self.root / "private"
        secret.write_text("private")
        (self.workspace / "other").symlink_to(secret)
        with patch.dict(os.environ, OPENAI_API_KEY="synthetic", TEST_SECRET="synthetic"):
            code, output = run_command(
                self.workspace,
                'test ! -r other && test ! -e ../private && test -z "$OPENAI_API_KEY$TEST_SECRET" && '
                'test "$HOME" = "$PWD" && test "$GH_CONFIG_DIR" = "$PWD/.config/gh" && echo "$HTTPS_PROXY"',
                5,
                network=True,
            )
        self.assertEqual(code, 0, output)
        self.assertTrue(output.startswith("http://127.0.0.1:"))

    def test_proxy_rejects_internal_destinations(self):
        for addr in ("10.1.2.3:443", "127.0.0.1:443", "169.254.169.254:443", "8.8.8.8:80", "224.0.0.1:443"):
            with self.assertRaises(ValueError):
                target(addr)
        self.assertEqual(target("8.8.8.8:443"), ("8.8.8.8", 443))
