"""Private JSONL peers. The model never receives a raw RPC method or a server command."""

import json
import subprocess
import threading
from concurrent.futures import Future


class Peer:
    def __init__(self, argv, notify=None):
        self.process = subprocess.Popen(
            argv,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            encoding="utf-8",
        )
        self.lock = threading.Lock()
        self.serial = 0
        self.pending = {}
        self.notify = notify
        self.closed = False
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        try:
            for line in self.process.stdout:
                msg = json.loads(line)
                if "method" in msg:
                    if "id" in msg:
                        self.send({"id": msg["id"], "error": {"code": -32601, "message": "Unavailable"}})
                    elif self.notify:
                        self.notify(msg)
                    continue
                with self.lock:
                    reply = self.pending.pop(msg.get("id"), None)
                if reply:
                    if "error" in msg:
                        reply.set_exception(RuntimeError("Host service rejected request"))
                    else:
                        reply.set_result(msg["result"])
        finally:
            with self.lock:
                self.closed = True
                for reply in self.pending.values():
                    reply.set_exception(EOFError())
                self.pending.clear()

    def send(self, value):
        with self.lock:
            self.process.stdin.write(json.dumps(value) + "\n")
            self.process.stdin.flush()

    def call(self, method, params, timeout=60):
        with self.lock:
            if self.closed:
                raise EOFError()
            self.serial += 1
            serial = self.serial
            future = self.pending[serial] = Future()
        try:
            self.send({"id": serial, "method": method, "params": params})
            return future.result(timeout)
        finally:
            with self.lock:
                self.pending.pop(serial, None)

    def close(self):
        self.process.stdin.close()
        try:
            self.process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()
