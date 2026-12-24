import os
from pathlib import Path
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from freehand_host.commands import android_workspace_matches, run_command
from freehand_host.egress import target


class Commands(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.workspace = self.root / "work"
        self.workspace.mkdir()

    def test_domain_policy_before_lookup(self):
        with patch("socket.getaddrinfo", return_value=[(0, 0, 0, "", ("8.8.8.8", 443))]) as resolve:
            for address in ("other.example.org:443", "api.example.org.evil:443", "api.example.org:80"):
                with self.assertRaises(ValueError):
                    target(address, ["api.example.org"])
            resolve.assert_not_called()
            self.assertEqual(target("API.example.org:443", ["api.example.org"]), ("8.8.8.8", 443))

    def test_android_workspace_matches_one_absolute_directory(self):
        work = self.workspace
        alias = self.root / "alias"
        alias.symlink_to(work, target_is_directory=True)
        other = self.root / "other"
        other.mkdir()
        self.assertTrue(android_workspace_matches(work, [str(work)]))
        self.assertTrue(android_workspace_matches(work, [str(alias)]))
        for roots in (None, [], str(work), [None], [str(work), str(other)], [str(other)],
                      [str(self.root)], ["work"], [str(other / ".." / "work")],
                      [str(work / "missing")], [str(work) + "\0"]):
            with self.subTest(roots=roots):
                self.assertFalse(android_workspace_matches(work, roots))
        alias.unlink()
        alias.symlink_to(other, target_is_directory=True)
        self.assertFalse(android_workspace_matches(work, [str(alias)]))
        work.rmdir()
        work.symlink_to(other, target_is_directory=True)
        self.assertFalse(android_workspace_matches(work, [str(work)]))

    def test_bash_binding_is_per_process_and_redacted(self):
        secret="fixture-unique+token/value"
        binding=("DEMO_PAT",secret)
        script='python3 -c \'import os;print(os.environ["DEMO_PAT"])\'; echo "$DEMO_PAT" >&2'
        code,result=run_command(self.workspace,script,5,network=True,binding=binding)
        self.assertEqual(code,0,result)
        self.assertEqual(result,("*"*len(secret)+"\n")*2)
        code,result=run_command(self.workspace,'test -z "$DEMO_PAT"',5,network=True)
        self.assertEqual(code,0,result)
        code,result=run_command(self.workspace,'printf %s "$DEMO_PAT"; sleep 5',1,network=True,binding=binding)
        self.assertEqual(code,124)
        self.assertNotIn(secret,result)
        code,result=run_command(self.workspace,'printf %s "$DEMO_PAT"; head -c 63990 /dev/zero',5,network=True,binding=binding)
        self.assertEqual(code,0)
        self.assertNotIn("value",result)
        with self.assertRaises(ValueError):
            run_command(self.workspace,"true",1,network=True,binding=binding,android=True)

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
