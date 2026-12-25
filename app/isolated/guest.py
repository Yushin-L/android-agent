"""Disposable interpreter. Android UID isolation is the security boundary.

The in-memory tree only provides filesystem compatibility. The host validates
each operation independently, including messages sent by arbitrary guest code.
"""

import _io
import json
import os
from pathlib import Path
import socket
import ssl
import struct
import sys
import threading
import types
import zipimport
from pyfakefs.fake_file import FakeFile
from pyfakefs.fake_os import FakeOsModule
from pyfakefs.fake_filesystem_unittest import Patcher

# zipimport must retain its original APK reader after virtualizing user files.
zipimport._io = types.SimpleNamespace(open_code=lambda path, op=_io.open: op(path, "rb"))
ROOT = "/work"

# pyfakefs requires a positional path even though os.listdir() defaults to ".".
_listdir = FakeOsModule.listdir
FakeOsModule.listdir = lambda self, path=".": _listdir(self, path)


class Channel:
    def __init__(self, sock):
        self.sock = sock
        self.lock = threading.Lock()

    def read(self):
        def exact(n):
            data = bytearray(n)
            view = memoryview(data)
            while view:
                count = self.sock.recv_into(view)
                if not count:
                    raise EOFError()
                view = view[count:]
            return bytes(data)

        return exact(struct.unpack("!I", exact(4))[0])

    def send(self, value):
        data = value if isinstance(value, bytes) else json.dumps(value, ensure_ascii=False).encode()
        self.sock.sendall(struct.pack("!I", len(data)))
        self.sock.sendall(data)

    def file(self, op, path, data=None):
        with self.lock:
            self.send(dict(op=op, path=path))
            if data is not None:
                self.send(data)
            return self.read()

    def connect(self, address, timeout=None, *args, **kw):
        host, port = address
        if int(port) != 443:
            raise OSError("Only public port 443 is available")
        with self.lock:
            self.send(dict(op="connect", host=host))
            status, fds, _, _ = socket.recv_fds(self.sock, 1, 1)
        if status != b"+" or len(fds) != 1:
            raise OSError("Network not permitted or destination unavailable")
        stream = socket.socket(fileno=fds[0])
        stream.settimeout(timeout if isinstance(timeout, (int, float)) else 90)
        return stream


class RemoteFile(FakeFile):
    def __init__(self, fs, channel, path, size):
        super().__init__(Path(path).name, filesystem=fs)
        self.channel = channel
        self.source = path
        self.st_size = size
        self.loaded = False

    @property
    def byte_contents(self):
        if not self.loaded:
            self._byte_contents = self.channel.file("read", self.source)
            self.loaded = True
        return self._byte_contents

    def set_contents(self, *args, **kwargs):
        self.loaded = True
        return super().set_contents(*args, **kwargs)


def mount(fs, channel, entries):
    fs.create_dir(str(ROOT))
    for path, size in entries:
        if size is None:
            fs.create_dir(str(Path(ROOT) / path))
        else:
            fs.add_object(str((Path(ROOT) / path).parent), RemoteFile(fs, channel, path, size))
    os.chdir(ROOT)
    return fs.get_object(ROOT)


def save(fs, channel, entries, root):
    def failed(exc):
        raise exc

    if fs.get_object(ROOT) is not root or os.path.islink(ROOT):
        raise ValueError("Cannot replace the workspace root")
    before = dict(entries)
    after, changed = {}, {}
    for directory, dirs, files in os.walk(ROOT, onerror=failed):
        for name in dirs + files:
            path = Path(directory) / name
            key = str(path.relative_to(ROOT))
            if path.is_symlink():
                raise ValueError("Workspace links are not supported")
            if path.is_dir():
                after[key] = None
            else:
                f = fs.get_object(str(path))
                after[key] = f.st_size
                if not isinstance(f, RemoteFile) or f.source != key or f.epoch:
                    changed[key] = f.byte_contents
    # Never remove the source of a move until its new copy has been written.
    if any((before[key] is None) != (after[key] is None) for key in before.keys() & after.keys()):
        raise ValueError("File/directory replacements require separate commands")
    if any(data is None or len(data) > 64 * 1024 * 1024 for data in changed.values()):
        raise ValueError("File exceeds the isolated workspace transfer limit")
    for path, size in after.items():
        if size is None and (path not in before or before[path] is not None):
            channel.file("mkdir", path)
    for path, data in changed.items():
        channel.file("write", path, data)
    for path in sorted(before.keys() - after.keys(), key=lambda p: -p.count("/")):
        channel.file("remove", path)


def configure_network(channel, ca):
    import urllib3.util.connection

    socket.create_connection = urllib3.util.connection.create_connection = channel.connect
    if ca:

        def roots(ctx, purpose=ssl.Purpose.SERVER_AUTH):
            ctx.load_verify_locations(cadata=ca)

        ssl.SSLContext.load_default_certs = roots
        ssl.SSLContext.set_default_verify_paths = roots


def main(fd):
    # Explicit family/type avoid probing a Binder-transferred fd with getsockopt.
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM, 0, fileno=fd) as sock:
        channel = Channel(sock)
        channel.stage = "CONFIG"
        try:
            run_command(channel)
        except BaseException:
            channel.send(dict(op="failed", stage=channel.stage))


def run_command(channel):
    # CPython on Android may direct the original streams to logcat. Libraries
    # can cache stderr during import. Keep all such diagnostics off logcat.
    import io

    sys.stdout = sys.stderr = io.TextIOWrapper(io.BytesIO(), encoding="utf-8")
    config = json.loads(channel.read())
    env = config["env"]
    os.environ.clear()
    os.environ.update(HOME="/work", PWD="/work", TMPDIR="/tmp", LANG="C.UTF-8")
    if env:
        os.environ[env["variable"]] = env["value"]
    channel.stage = "TRANSPORT"
    configure_network(channel, config["ca"])
    from shell import execute

    channel.stage = "FILESYSTEM"
    with Patcher() as patcher:
        channel.stage = "MOUNT"
        root = mount(patcher.fs, channel, config["entries"])
        sys.path.append("/work")
        channel.stage = "COMMAND"
        code, output = execute(config["command"])
        channel.stage = "SAVE"
        save(patcher.fs, channel, config["entries"], root)
        text = output.decode("utf-8", "replace")
        if env:
            # Keep a token crossing the truncation boundary out of the visible tail.
            text = text.replace(env["value"], "*" * len(env["value"]))
        channel.send(dict(op="exit", code=code, output=text[-40000:]))
