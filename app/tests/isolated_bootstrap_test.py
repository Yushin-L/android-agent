"""Exercise the startup checks separately from the Bionic command fixture."""

import errno
import json
from pathlib import Path
from unittest.mock import patch
import socket
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "isolated"))
import bootstrap


class StartupTest(unittest.TestCase):
    def test_private_mount_hidden_or_denied(self):
        with tempfile.TemporaryDirectory() as directory:
            bootstrap.check_storage(str(Path(directory) / "hidden"))
            with patch("os.open", side_effect=PermissionError()):
                bootstrap.check_storage(directory)
            with self.assertRaises(RuntimeError):
                bootstrap.check_storage(directory)
            with self.assertRaises(ValueError):
                bootstrap.check_storage("")
            with patch("os.open", side_effect=OSError(errno.EIO, "unexpected")):
                with self.assertRaises(OSError):
                    bootstrap.check_storage(directory)

    def test_direct_sockets_must_be_blocked(self):
        with patch("socket.socket", side_effect=PermissionError(errno.EACCES, "blocked")) as create:
            bootstrap.check_network()
            self.assertEqual(create.call_count, 2)
        with patch("socket.socket") as create:
            with self.assertRaises(RuntimeError):
                bootstrap.check_network()
            create.return_value.close.assert_called_once()

    def test_no_guest_on_failed_isolation(self):
        parent, worker = socket.socketpair()
        with parent, worker, tempfile.TemporaryDirectory() as directory:
            parent.settimeout(1)
            with patch.object(
                sys, "argv", ["isolated", "/lib", str(worker.fileno()), directory]
            ), patch.object(bootstrap, "setup"), patch.object(bootstrap, "check_network") as network:
                bootstrap.start()
                network.assert_not_called()
            length = int.from_bytes(parent.recv(4), "big")
            self.assertEqual(json.loads(parent.recv(length)), {"op": "failed", "stage": "STORAGE"})


if __name__ == "__main__":
    unittest.main()
