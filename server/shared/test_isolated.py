"""Tests of the trusted broker. No device or production credentials."""

import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import select
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import threading
import unittest
from unittest.mock import Mock, patch

from freehand_host import isolated as shell


class IsolatedCommand(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "work"
        self.root.mkdir()
        self.other = self.root.parent / "private"
        self.other.write_bytes(b"private")
        self.folder = self.root / "folder"
        self.folder.mkdir()
        self.file = self.folder / "x"
        self.file.write_bytes(b"hello")
        fd = os.open(self.root, shell.DIRECTORY)
        self.addCleanup(os.close, fd)
        self.fs = shell.Workspace(fd)
        list(self.fs.snapshot(fd))

    def test_host_probe_roundtrip(self):
        env = dict(
            os.environ,
            FREEHAND_HOME=str(self.root.parent / "sessions"),
            FREEHAND_PLATFORM="android",
            FREEHAND_ISOLATED_SHELL="1",
        )
        # A mock app accepts the registered channel. No API key, Android binder or LLM.
        with subprocess.Popen(
            [sys.executable, str(Path(shell.__file__).with_name("host.py"))],
            env=env,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
        ) as proc:

            def send(message):
                proc.stdin.write(json.dumps(message) + "\n")
                proc.stdin.flush()

            def receive():
                self.assertTrue(select.select([proc.stdout], [], [], 8)[0])
                return json.loads(proc.stdout.readline())

            try:
                send(
                    dict(
                        id=1,
                        method="command/exec",
                        params=dict(
                            cwd=str(self.root),
                            command=["/system/bin/sh", "-c", "echo ignored > injected"],
                            sandboxPolicy=dict(writableRoots=[str(self.root)]),
                        ),
                    )
                )
                message = receive()
                self.assertEqual(message["method"], "android/isolatedProbe")
                params = message["params"]
                self.assertFalse(params["network"])
                with socket.socket(socket.AF_UNIX) as sock:
                    sock.settimeout(5)
                    sock.connect("\0" + params["channel"])
                    shell.send(sock, {})
                    config = json.loads(shell.read(sock, 65536))
                    self.assertNotIn("injected", config["command"])
                    shell.send(sock, dict(op="write", path="final"))
                    shell.send(sock, b"shell-ok")
                    self.assertEqual(shell.read(sock, 128), b"OK")
                    shell.send(sock, dict(op="exit", code=0, output="shell-ok"))
                send(dict(id=message["id"], result=dict(result=0, isolatedUid=os.getuid() + 1)))
                result = receive()
                self.assertEqual(result["id"], 1)
                self.assertEqual(result["result"]["exitCode"], 0)
                self.assertEqual((self.root / "final").read_bytes(), b"shell-ok")
                self.assertFalse((self.root / "injected").exists())
            finally:
                proc.terminate()

    def test_host_approval_and_no_fallback(self):
        # Import in a child to match the packaged FreeHand sys.path without
        # poisoning the web test suite with the Android host's module names.
        program = """from types import SimpleNamespace
from unittest.mock import Mock, patch
from pathlib import Path
import sys
import engine
import isolated
session = SimpleNamespace(host=SimpleNamespace(android=True, request=Mock(return_value={"decision":"decline"})),
                          scope=lambda turn, **kw:kw, cwd=Path(sys.argv[1]), item=Mock(), event=Mock())
agent = SimpleNamespace(session=session, scheduled=False, turn={}, _check_cancel=lambda:None,
    request={"sandboxPolicy":{"type":"workspaceWrite","writableRoots":[str(session.cwd)]}})
with patch.object(engine, "run_command") as legacy, patch.object(isolated, "run",return_value=(126,"unavailable")) as launch:
    invoke = lambda: engine.HostAgent.tool_bash(agent,{"command":"echo test"},None)
    assert invoke() == "Command declined"
    launch.assert_not_called()
    session.host.request.return_value={"decision":"accept"}
    assert "[exit 126]" in invoke()
    assert launch.call_args.args[-1] is False
    policy = agent.request["sandboxPolicy"]
    policy["networkAccess"] = True
    assert "[exit 126]" in invoke()
    assert launch.call_args.args[-1] is True
    session.host.request.reset_mock()
    agent.request["approvalPolicy"] = "never"
    assert "[exit 126]" in invoke()
    assert launch.call_args.args[-1] is True
    session.host.request.assert_not_called()
    agent.scheduled = True
    assert "[exit 126]" in invoke()
    assert launch.call_args.args[-1] is False
    agent.scheduled = False
    launch.reset_mock()
    for rejected in (dict(policy, writableRoots=[str(session.cwd.parent)]), {"type":"dangerFullAccess"}):
        agent.request["sandboxPolicy"] = rejected
        try:
            invoke()
        except ValueError:
            pass
        else:
            raise AssertionError("Invalid workspace accepted")
    launch.assert_not_called()
    legacy.assert_not_called()
"""
        subprocess.run(
            [sys.executable, "-c", program, str(self.root)],
            check=True,
            cwd=Path(shell.__file__).parent,
            env=dict(os.environ, FREEHAND_ISOLATED_SHELL="1"),
            timeout=10,
        )

    def test_confine_mutations_and_reads(self):
        for path in ("", "/private", "..", "../private", "folder/../private", "folder//x", "a\0b"):
            for op in ("read", "write", "mkdir", "remove"):
                with self.subTest(path=path, op=op), self.assertRaises(ValueError):
                    self.fs.apply(op, path, b"injected")
        self.file.unlink()
        self.file.symlink_to(self.other)
        for op in ("read", "write", "remove"):
            with self.assertRaises(ValueError):
                self.fs.apply(op, "folder/x", b"injected")
        self.assertEqual(self.other.read_bytes(), b"private")

    def test_conflict_and_parent_swap(self):
        self.file.write_bytes(b"edited elsewhere")
        with self.assertRaises(ValueError):
            self.fs.apply("write", "folder/x", b"lost")
        self.assertEqual(self.file.read_bytes(), b"edited elsewhere")
        self.folder.rename(self.root / "moved")
        self.folder.symlink_to(self.root.parent)
        with self.assertRaises(OSError):
            self.fs.apply("write", "folder/injected", b"unsafe")
        self.assertFalse((self.root.parent / "injected").exists())

    def test_file_lifecycle(self):
        self.fs.apply("mkdir", "new")
        with patch("os.link", side_effect=PermissionError("Android hard link denial")):
            self.fs.apply("write", "new/data", b"hello")
        self.assertEqual(self.fs.apply("read", "new/data"), b"hello")
        self.fs.apply("write", "new/data", b"new")
        self.assertEqual(self.fs.apply("read", "new/data"), b"new")
        self.fs.apply("remove", "new/data")
        self.fs.apply("remove", "new")
        self.assertFalse((self.root / "new").exists())

    def test_new_file_does_not_replace_a_racing_writer(self):
        real_open = os.open
        path = self.root / "sum.txt"

        def race(name, flags, *args, **kwargs):
            if name == path.name:
                path.write_bytes(b"other")
            return real_open(name, flags, *args, **kwargs)

        with patch("os.open", side_effect=race), self.assertRaises(FileExistsError):
            self.fs.apply("write", path.name, b"5050")
        self.assertEqual(path.read_bytes(), b"other")

    def test_create_error_removes_partial_file_and_reports_fixed_stage(self):
        left, right = socket.socketpair()
        with left, right:
            shell.send(right, dict(op="write", path="partial"))
            shell.send(right, b"contents")
            real_fdopen = os.fdopen

            def fail_write(fd, mode):
                stream = real_fdopen(fd, mode)
                stream.write = Mock(side_effect=OSError("private details"))
                return stream

            with patch("os.fdopen", side_effect=fail_write):
                code, text = shell.serve(left, self.root, "pwd", False, {}, lambda: False)
            self.assertEqual(code, 126)
            self.assertTrue(text.startswith("ISOLATED_FILE_WRITE:"))
            self.assertNotIn("private details", text)
            self.assertFalse((self.root / "partial").exists())

    def test_private_destinations(self):
        for name in ("127.0.0.1", "192.168.1.1", "10.0.0.1", "169.254.169.254", "localhost:443", "::1"):
            with self.subTest(name=name), self.assertRaises((OSError, ValueError)):
                shell.tunnel(None, name, [])

    def test_session_and_redaction(self):
        cancelled = threading.Event()
        key = "test-token+123"

        def request(method, params, agent):
            self.assertEqual(method, "android/isolatedShell")
            self.assertEqual(params["name"], "test.key")
            self.assertNotIn(key, str(params))
            with socket.socket(socket.AF_UNIX) as guest:
                guest.connect("\0" + params["channel"])
                shell.send(guest, dict(variable="TEST_KEY_PAT", value=key))
                env = json.loads(shell.read(guest, 65536))
                self.assertEqual(env["command"], "python3 run.py")
                self.assertEqual(env["env"]["value"], key)
                shell.send(guest, dict(op="exit", code=0, output=key))
            return dict(result=0, isolatedUid=os.getuid() + 1)

        session = SimpleNamespace(
            cwd=self.root, host=SimpleNamespace(request=request), scope=lambda turn, **kwargs: kwargs
        )
        agent = SimpleNamespace(session=session, _cancel=cancelled, turn={}, _check_cancel=lambda: None)
        with patch.object(shell, "open_ca", return_value="certificate"):
            self.assertEqual(
                shell.run(agent, "cmd", "fh-env test.key python3 run.py", 3, True), (0, "*" * len(key))
            )
        self.assertEqual(shell.run(agent, "cmd", "fh-env test.key pwd", 3, False)[0], 126)
        session.host.request = lambda *args: {}
        self.assertEqual(shell.run(agent, "cmd", "echo fail > injected", 3, False)[0], 126)
        self.assertFalse((self.root / "injected").exists())

    def test_failure_messages_are_fixed_and_distinguishable(self):
        for stage, expected in (
            ("STORAGE", "STORAGE"),
            ("IMPORT", "IMPORT"),
            ("private/path", "EXECUTION"),
        ):
            left, right = socket.socketpair()
            with left, right:
                shell.send(right, {"op": "failed", "stage": stage})
                code, message = shell.serve(left, self.root, "pwd", False, {}, lambda: False)
                self.assertEqual(code, 126)
                self.assertTrue(message.startswith("ISOLATED_" + expected + ":"))
                self.assertNotIn("private/path", message)
        host = SimpleNamespace(request=lambda *args: {"failure": "BINDER"})
        code, message = shell.probe(host, self.root)
        self.assertEqual(code, 126)
        self.assertTrue(message.startswith("ISOLATED_BINDER:"))

    def test_disabled_network_and_cancellation(self):
        stop = threading.Event()
        left, right = socket.socketpair()
        with left, right:
            shell.send(right, dict(op="connect", host="example.org"))
            shell.send(right, dict(op="exit", code=0, output="done"))
            with patch.object(shell, "tunnel") as tunnel:
                self.assertEqual(shell.serve(left, self.root, "pwd", False, {}, stop.is_set), (0, "done"))
                tunnel.assert_not_called()
            shell.read(right, 65536)
            self.assertEqual(right.recv(1), b"-")
            stop.set()
            shell.send(right, dict(op="remove", path="folder/x"))
            with self.assertRaises(InterruptedError):
                shell.serve(left, self.root, "rm folder/x", False, {}, stop.is_set)
            self.assertTrue(self.file.exists())
