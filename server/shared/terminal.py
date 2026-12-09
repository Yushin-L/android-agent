"""Owner web sessions with a bounded PTY in the selected workspace's Codex sandbox."""
import base64
import errno
import fcntl
import os
import pty
import select
import signal
import struct
import subprocess
import termios
import threading
import time
import uuid

import library
from store import ident, one, require


def workspace(db, data):
    chat = ident(data, "chat")
    row = one(db, """SELECT space FROM chats WHERE id=?
              AND id NOT IN (SELECT chat FROM chat_undo)
              AND id NOT IN (SELECT id FROM deleted_chats)
              AND space NOT IN (SELECT id FROM removed_spaces)""", (chat,))
    return chat, row["space"]


def dimension(data, key, maximum):
    value = data.get(key)
    require(type(value) is int and 1 <= value <= maximum, "터미널 크기 오류")
    return value


def dimensions(data):
    return struct.pack("HHHH", dimension(data, "rows", 500), dimension(data, "cols", 1000), 0, 0)


class Shell:
    def __init__(self, cwd, size):
        self.changed = threading.Condition()
        self.output = bytearray()
        self.end = 0
        self.seq = 0
        self.pending = bytearray()
        self.last = time.monotonic()
        self.done = False
        self.closed = False
        master, slave = pty.openpty()
        try:
            fcntl.ioctl(slave, termios.TIOCSWINSZ, size)
            # The inner session claims the inherited PTY after entering the sandbox.
            cmd = ["/usr/local/bin/codex", "sandbox",
                   "-P", "shared", "-C", str(cwd), "--", "/usr/bin/env", "-u", "CODEX_HOME",
                   "HOME="+str(cwd), "PATH=/usr/local/bin:/usr/bin:/bin:"+str(cwd/".local/bin"),
                   "TERM=xterm-256color", "HISTFILE=/dev/null", "PS1=\\w \\$ ",
                   "/usr/bin/setsid", "--ctty", "--wait", "/bin/bash", "--noprofile", "--norc", "-i"]
            settings = {k: os.environ[k] for k in ("HOME", "CODEX_HOME", "LANG", "PATH") if k in os.environ}
            self.process = subprocess.Popen(cmd, cwd="/", env=settings, stdin=slave, stdout=slave,
                                            stderr=slave, start_new_session=True)
        except BaseException:
            os.close(master)
            raise
        finally:
            os.close(slave)
        self.fd = master
        os.set_blocking(master, False)
        threading.Thread(target=self.pump, daemon=True).start()

    def pump(self):
        try:
            while True:
                with self.changed:
                    if self.closed or time.monotonic() - self.last > 300:
                        break
                    write = [self.fd] if self.pending else []
                readable, writable, _ = select.select([self.fd], write, [], .1)
                with self.changed:
                    if writable:
                        del self.pending[:os.write(self.fd, self.pending)]
                    if readable:
                        data = os.read(self.fd, 32768)
                        if not data:
                            break
                        self.output.extend(data)
                        self.end += len(data)
                        del self.output[:max(0, len(self.output)-262144)]
                        self.changed.notify_all()
        except OSError as error:
            if error.errno != errno.EIO:
                raise
        finally:
            with self.changed:
                self.done = True
                os.close(self.fd)
                self.changed.notify_all()
            try:
                os.killpg(self.process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            self.process.wait()

    def close(self):
        with self.changed:
            self.closed = True
            self.changed.notify_all()

    def exchange(self, op, data):
        with self.changed:
            self.last = time.monotonic()
            require(not self.closed, "터미널이 종료되었습니다", 410)
            if op == "read":
                offset = data.get("offset")
                require(type(offset) is int and 0 <= offset <= self.end, "출력 위치 오류")
                if offset == self.end and not self.done:
                    self.changed.wait(2)
                first = self.end-len(self.output)
                pos = max(first, offset)
                buf = self.output[pos-first:pos-first+32768]
                return {"output": base64.b64encode(buf).decode(), "offset": pos+len(buf),
                        "lost": pos != offset, "done": self.done and pos+len(buf) == self.end}
            require(not self.done, "터미널이 종료되었습니다", 410)
            if op == "resize":
                fcntl.ioctl(self.fd, termios.TIOCSWINSZ, dimensions(data))
            else:
                require(op == "write", "터미널 요청 오류")
                seq, value = data.get("seq"), data.get("input")
                require(type(seq) is int and seq in (self.seq, self.seq+1) and isinstance(value,str)
                        and 0 < len(value.encode()) <= 32768, "터미널 입력 오류")
                if seq > self.seq:
                    require(len(self.pending) < 65536, "입력 처리를 기다려 주세요", 429)
                    self.pending.extend(value.encode())
                    self.seq = seq
            return {}


class Terminals:
    def __init__(self):
        self.lock = threading.Lock()
        self.shells = {}

    def handle(self, owner, chat, root, space, data):
        require(os.getenv("SHARED_PERMISSION_PROFILE") == "shared", "공유 터미널 설정 필요", 503)
        op = data.get("op")
        with self.lock:
            if op == "open":
                self.shells = {key: s for key, s in self.shells.items()
                               if not s.closed and not (s.done and time.monotonic()-s.last > 15)}
                require(len(self.shells) < 8, "열린 터미널을 닫아 주세요", 429)
                handle = str(uuid.uuid4())
                with library.folder_fd(root, space, []):
                    self.shells[owner, chat, handle] = Shell(root/"workspaces"/space, dimensions(data))
                return {"id": handle}
            key = (owner, chat, ident(data, "id"))
            shell = self.shells.get(key)
            require(shell, "터미널이 종료되었습니다", 410)
            if op == "close":
                self.shells.pop(key).close()
                return {}
        return shell.exchange(op, data)

    def logout(self, owner):
        with self.lock:
            for key in list(self.shells):
                if key[0] == owner:
                    self.shells.pop(key).close()
