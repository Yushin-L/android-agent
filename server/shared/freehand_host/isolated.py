"""Trusted side of an Android command. All guest messages are untrusted.

Only the app opens workspace paths and connects to the network. No command text
is executed here. The worker receives a connected socket, never a directory fd.
"""

from contextlib import contextmanager, ExitStack
import base64
import json
import os
import re
import secrets
import select
import socket
import stat
import struct
import threading
import time
from types import SimpleNamespace
from urllib.parse import quote, quote_plus

if __package__:
    from .egress import target
else:
    from egress import target

GUIDE = """Android isolated shell preview. Use relative paths under /work. Supports pipes,
redirects, variable expansion, && and ||, python3 -c or scripts, a curl subset and git via Dulwich.
No arbitrary native executables. Use fh-call for device operations. The app brokers public HTTPS on port 443.
Use fh-env NAME SCRIPT only when the shared credential broker is enabled. Use only user-authorized services. Select an API key by credentials/list name,
refer to its bashVariable without printing or saving it. Keep Calendar on network.http/request.
Do not repeat writes if disconnected or cancelled. Files persist when the worker reports its changes."""
DIRECTORY = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
MAX_FILE = 64 * 1024 * 1024
MAX_ENTRIES = 20000
FAILURE_STAGES = frozenset("""
    APP_DATA BIND CONNECT BINDER PROCESS LIBRARY PYTHON STOPPED EXTENSIONS STORAGE NETWORK
    IMPORT CHANNEL CONFIG TRANSPORT FILESYSTEM MOUNT COMMAND SAVE WORKSPACE RPC EXECUTION
    PROBE STARTUP DISABLED FILE_WRITE FILE_READ FILE_REMOVE FILE_MKDIR
""".split())


def failure(stage):
    if not isinstance(stage, str) or stage not in FAILURE_STAGES:
        stage = "EXECUTION"
    return 126, f"ISOLATED_{stage}: isolated shell unavailable. Check state before retrying."



def read(sock, limit):
    def exact(count):
        data = bytearray(count)
        view = memoryview(data)
        while view:
            n = sock.recv_into(view)
            if not n:
                raise EOFError()
            view = view[n:]
        return data

    (size,) = struct.unpack("!I", exact(4))
    if size > limit:
        raise ValueError("Frame too large")
    return exact(size)


def send(sock, value):
    data = value if isinstance(value, bytes) else json.dumps(value, ensure_ascii=False).encode()
    sock.sendall(struct.pack("!I", len(data)))
    sock.sendall(data)


def stamp(info):
    if stat.S_ISDIR(info.st_mode):
        return ("dir", info.st_dev, info.st_ino)
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
        raise ValueError("Unsupported file")
    return ("file", info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)


class Workspace:
    def __init__(self, root):
        self.root = root
        self.known = {}

    def snapshot(self, directory, prefix=""):
        if prefix.count("/") > 64:
            raise ValueError("Workspace too deep")
        for name in os.listdir(directory):
            if len(self.known) >= MAX_ENTRIES:
                raise ValueError("Workspace too large")
            path = prefix + name
            info = os.stat(name, dir_fd=directory, follow_symlinks=False)
            if not (stat.S_ISDIR(info.st_mode) or stat.S_ISREG(info.st_mode)):
                continue
            meta = self.known[path] = stamp(info)
            yield (path, None if meta[0] == "dir" else info.st_size)
            if meta[0] == "dir":
                child = os.open(name, DIRECTORY, dir_fd=directory)
                try:
                    if stamp(os.fstat(child)) != meta:
                        raise ValueError("Changed directory")
                    yield from self.snapshot(child, path + "/")
                finally:
                    os.close(child)

    @contextmanager
    def parent(self, path):
        parts = path.split("/")
        if len(parts) > 65 or any(p in ("", ".", "..") or "\0" in p for p in parts):
            raise ValueError("Invalid guest path")
        directory = self.root
        with ExitStack() as stack:
            for i, part in enumerate(parts[:-1], 1):
                directory = os.open(part, DIRECTORY, dir_fd=directory)
                stack.callback(os.close, directory)
                if stamp(os.fstat(directory)) != self.known.get("/".join(parts[:i])):
                    raise ValueError("Workspace changed")
            yield directory, parts[-1]

    def check(self, path, directory, leaf):
        try:
            actual = stamp(os.stat(leaf, dir_fd=directory, follow_symlinks=False))
        except FileNotFoundError:
            actual = None
        if self.known.get(path) != actual:
            raise ValueError("Workspace conflict")
        return actual

    def apply(self, op, path, data=None):
        with self.parent(path) as (directory, leaf):
            before = self.check(path, directory, leaf)
            if op == "read" and before and before[0] == "file":
                fd = os.open(leaf, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
                with os.fdopen(fd, "rb") as f:
                    if stamp(os.fstat(fd)) != before or before[3] > MAX_FILE:
                        raise ValueError("Workspace read failed")
                    content = f.read(MAX_FILE + 1)
                    if stamp(os.fstat(fd)) != before or len(content) > MAX_FILE:
                        raise ValueError("Workspace changed")
                    return content
            if op == "mkdir" and before is None:
                os.mkdir(leaf, mode=0o700, dir_fd=directory)
            elif op == "remove" and before:
                (os.rmdir if before[0] == "dir" else os.unlink)(leaf, dir_fd=directory)
                del self.known[path]
                return
            elif op == "write" and before is None:
                # Android forbids hard links for ordinary apps. Claim the new
                # name exclusively so a racing file or symlink is never replaced.
                fd = os.open(leaf, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                             0o600, dir_fd=directory)
                with os.fdopen(fd, "wb") as f:
                    created = os.fstat(fd)
                    try:
                        f.write(data)
                        f.flush()
                    except OSError:
                        current = os.stat(leaf, dir_fd=directory, follow_symlinks=False)
                        if os.path.samestat(created, current):
                            os.unlink(leaf, dir_fd=directory)
                        raise
                    saved = stamp(os.fstat(fd))
                if stamp(os.stat(leaf, dir_fd=directory, follow_symlinks=False)) != saved:
                    raise ValueError("Workspace changed")
                self.known[path] = saved
                return
            elif op == "write" and before[0] == "file":
                tmp = ".fh-write-" + secrets.token_hex(16)
                fd = os.open(tmp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600, dir_fd=directory)
                try:
                    with os.fdopen(fd, "wb") as f:
                        f.write(data)
                    self.check(path, directory, leaf)
                    os.replace(tmp, leaf, src_dir_fd=directory, dst_dir_fd=directory)
                finally:
                    try:
                        os.unlink(tmp, dir_fd=directory)
                    except FileNotFoundError:
                        pass
            else:
                raise ValueError("Invalid file operation")
            self.known[path] = stamp(os.stat(leaf, dir_fd=directory, follow_symlinks=False))


def tunnel(channel, host, peers):
    if not re.fullmatch(r"[A-Za-z0-9.-]{1,253}", host) or len(peers) >= 32:
        raise ValueError("Invalid destination")
    peer = target(host + ":443")
    remote = socket.create_connection(peer, timeout=12)
    peers.append(remote)
    left, right = socket.socketpair()
    peers.append(left)
    with right:
        socket.send_fds(channel, [b"+"], [right.fileno()])

    def forward():
        with left, remote:
            try:
                # TLS peers can still send close_notify after the server sends EOF.
                # Half-close first so the guest can drain a close-delimited response.
                while True:
                    ready, _, _ = select.select([left, remote], [], [], 120)
                    if not ready:
                        return
                    for src in ready:
                        dest = remote if src is left else left
                        chunk = src.recv(65536)
                        if not chunk:
                            dest.shutdown(socket.SHUT_WR)
                            if src is remote:
                                left.settimeout(2)
                                while left.recv(4096):
                                    pass
                            return
                        dest.sendall(chunk)
            except OSError:
                pass

    threading.Thread(target=forward, daemon=True).start()


def serve(sock, cwd, command, network, env, cancelled):
    secret = env.get("value", "")
    with ExitStack() as stack:
        root = os.open(cwd, DIRECTORY)
        stack.callback(os.close, root)
        files = Workspace(root)
        peers = []
        stack.callback(lambda: [s.close() for s in peers])
        send(
            sock,
            dict(
                command=command,
                entries=list(files.snapshot(root)),
                env=env,
                ca=open_ca() if network else "",
            ),
        )
        for _ in range(60000):
            req = json.loads(read(sock, 256000))
            if cancelled():
                raise InterruptedError()
            op = req["op"]
            if op == "failed":
                return failure(req.get("stage"))
            if op == "exit":
                output = req["output"]
                if secret:
                    masks = {
                        secret,
                        quote(secret, safe=""),
                        quote_plus(secret),
                        json.dumps(secret)[1:-1],
                        base64.b64encode(secret.encode()).decode(),
                    }
                    for value in sorted(masks, key=len, reverse=True):
                        output = output.replace(value, "*" * len(value))
                return int(req["code"]), output[-40000:]
            if op == "connect":
                try:
                    if not network:
                        raise ValueError()
                    tunnel(sock, req["host"], peers)
                except (ValueError, OSError):
                    sock.sendall(b"-")
                continue
            body = read(sock, MAX_FILE) if op == "write" else None
            if cancelled():
                raise InterruptedError()
            try:
                result = files.apply(op, req["path"], body)
            except (OSError, ValueError):
                return failure({
                    "write": "FILE_WRITE", "read": "FILE_READ",
                    "mkdir": "FILE_MKDIR", "remove": "FILE_REMOVE",
                }.get(op, "WORKSPACE"))
            send(sock, result if op == "read" else b"OK")
        raise ValueError("Operation limit")


def open_ca():
    with open(os.environ["SSL_CERT_FILE"], encoding="ascii") as f:
        return f.read(2000000)


def probe(host, cwd):
    # The app provides a new empty directory for this fixed diagnostic.
    session = SimpleNamespace(host=host, cwd=cwd, scope=lambda turn, **fields: fields)
    agent = SimpleNamespace(
        session=session, turn=None, _cancel=threading.Event(), _check_cancel=lambda: None
    )
    return run(
        agent,
        "probe",
        "printf shell-ok | cat > first && cp first second && mv second final && cat final",
        30,
        False,
        probe=True,
    )


def run(agent, item, command, seconds, network, *, probe=False):
    name = ""
    if command.split(maxsplit=1)[:1] == ["fh-env"]:
        fields = command.split(maxsplit=2)
        name = fields[1].removeprefix("shared:") if len(fields) == 3 else ""
        if not network or not re.fullmatch("[a-z][a-z0-9._-]{0,63}", name):
            return 126, "fh-env requires an active shared phone turn and network access."
        command = fields[2]
    session = agent.session
    address = "fh-" + secrets.token_hex(24)
    seconds = min(seconds, 540)
    stopped = threading.Event()
    done = []
    errors = []
    deadline = time.monotonic() + seconds

    def cancelled():
        return stopped.is_set() or agent._cancel.is_set() or time.monotonic() >= deadline

    with socket.socket(socket.AF_UNIX) as listener:
        listener.bind("\0" + address)
        listener.listen(1)
        listener.settimeout(0.2)
        connections = []

        def handle():
            try:
                while not cancelled():
                    try:
                        sock, _ = listener.accept()
                    except socket.timeout:
                        continue
                    with sock:
                        connections.append(sock)
                        _, uid, _ = struct.unpack(
                            "3i", sock.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12)
                        )
                        if uid != os.getuid():
                            return
                        sock.settimeout(seconds)
                        env = json.loads(read(sock, 16384))
                        if name:
                            if env.get("variable") != re.sub(
                                r"[.-]", "_", name.upper()
                            ) + "_PAT" or not env.get("value"):
                                return
                        elif env:
                            return
                        done.append(serve(sock, session.cwd, command, network, env, cancelled))
                        return
            except (EOFError, ConnectionError):
                errors.append("CHANNEL")
            except (OSError, ValueError):
                errors.append("WORKSPACE")
            except Exception:
                errors.append("EXECUTION")

        thread = threading.Thread(target=handle, daemon=True)
        thread.start()
        try:
            response = session.host.request(
                "android/isolatedProbe" if probe else "android/isolatedShell",
                session.scope(
                    agent.turn,
                    callId=item,
                    channel=address,
                    seconds=seconds,
                    name=name,
                    cwd=str(session.cwd),
                    network=network,
                ),
                agent,
            )
            if "failure" in response:
                return failure(response["failure"])
            thread.join(1)
            if (
                done
                and response.get("result") == 0
                and response.get("isolatedUid", -1) > 0
                and response["isolatedUid"] != os.getuid()
            ):
                return done[0]
        except Exception:
            agent._check_cancel()
            errors.append("RPC")
        finally:
            stopped.set()
            for channel in connections:
                try:
                    channel.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            thread.join(0.5)
    return failure(errors[0] if errors else "EXECUTION")
