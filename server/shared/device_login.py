"""Owner-initiated Codex device authorization in the service's own home."""
import os
import re
import subprocess
import threading
from pathlib import Path


class DeviceLogin:
    def __init__(self):
        self.lock = threading.Lock()
        self.state = "idle"
        self.code = ""

    def status(self, start=False):
        with self.lock:
            if (Path(os.environ.get("CODEX_HOME", Path.home() / ".codex")) / "auth.json").is_file():
                return {"state": "connected"}
            if start and self.state != "waiting":
                self.code = ""
                self.state = "waiting"
                threading.Thread(target=self.run, daemon=True).start()
            return {"state": self.state, "code": self.code}

    def run(self):
        try:
            with subprocess.Popen(["codex", "login", "--device-auth"], stdin=subprocess.DEVNULL,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as process:
                timer = threading.Timer(16 * 60, process.kill)
                timer.start()
                try:
                    for line in process.stdout:
                        plain = re.sub(r"\x1b\[[0-9;]*[a-zA-Z]", "", line).strip()
                        if re.fullmatch(r"[A-Z0-9]{4,6}-[A-Z0-9]{4,6}", plain):
                            with self.lock:
                                self.code = plain
                finally:
                    timer.cancel()
        finally:
            with self.lock:
                self.state = "ended"
                self.code = ""
