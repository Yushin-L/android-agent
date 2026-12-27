"""Run the APK guest on ARM64 Bionic against an offline TLS / Git fixture.

From repository root: PYTHONPATH=server/shared python3.11 app/tests/isolated_bionic.py
Uses an isolated Docker network and a disposable Git repository. Does not emulate
Android Binder, isolated UIDs, app lifecycle, or SELinux.
"""

import zipfile
from pathlib import Path
import socket
import subprocess
import tempfile
import threading
import os
import ssl
from unittest.mock import patch
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from freehand_host.isolated import serve


class HTTP(BaseHTTPRequestHandler):
    def git(self):
        path, _, q = self.path.partition("?")
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        env = dict(
            os.environ,
            GIT_PROJECT_ROOT=str(root),
            GIT_HTTP_EXPORT_ALL="1",
            PATH_INFO=path,
            QUERY_STRING=q,
            REQUEST_METHOD=self.command,
            REMOTE_USER="fixture",
            CONTENT_TYPE=self.headers.get("Content-Type", ""),
            CONTENT_LENGTH=str(len(body)),
        )
        out = subprocess.run(
            ["git", "http-backend"], input=body, env=env, stdout=subprocess.PIPE, check=True
        ).stdout
        headers, data = out.split(b"\r\n\r\n", 1)
        self.send_response(200)
        for line in headers.decode().splitlines():
            k, v = line.split(":", 1)
            self.send_header(k, v.strip())
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        if self.path.startswith("/repo.git/"):
            return self.git()
        data = self.rfile.read(int(self.headers["Content-Length"]))
        assert b"hello" in data and self.headers["Authorization"] == "Bearer test-secret-123"
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b"POSTED")

    def do_GET(self):
        if self.path.startswith("/repo.git/"):
            return self.git()
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b"connected")


with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    apk = Path(os.environ.get("M18_APK", "app/artifacts/android-agent-m11-freehand-arm64.apk")).resolve()
    with zipfile.ZipFile(apk) as archive:
        assert "lib/arm64-v8a/libisolated.so" in archive.namelist()
        for source in Path("app/isolated").glob("*.py"):
            assert archive.read("isolated/" + source.name) == source.read_bytes()
        for entry in archive.namelist():
            if entry.startswith("lib/arm64-v8a/"):
                Path(archive.extract(entry, root)).chmod(0o755)
    crt = root / "cert.pem"
    key = root / "key.pem"
    subprocess.run(
        [
            "openssl",
            "req",
            "-newkey",
            "rsa:2048",
            "-nodes",
            "-x509",
            "-keyout",
            key,
            "-out",
            crt,
            "-subj",
            "/CN=test.example",
            "-addext",
            "subjectAltName=DNS:test.example",
            "-days",
            "1",
        ],
        check=True,
        stderr=subprocess.DEVNULL,
    )
    server = ThreadingHTTPServer(("127.0.0.1", 0), HTTP)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(crt, key)
    server.socket = ctx.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    os.environ["SSL_CERT_FILE"] = str(crt)
    repo = root / "repo.git"
    seed = root / "seed"

    def git(*args):
        return subprocess.check_output(
            ["git", *args], cwd=root, env={"PATH": os.environ["PATH"], "HOME": str(root)}
        )

    git("init", "-q", "-b", "main", seed)
    (seed / "readme").write_text("original")
    git("-C", seed, "add", "readme")
    git("-C", seed, "-c", "user.name=test", "-c", "user.email=test@example.org", "commit", "-qm", "seed")
    git("clone", "-q", "--bare", seed, repo)
    work = root / "work"
    work.mkdir()
    (work / "first").write_text("hello")
    (work / "unread").touch()
    (work / "unread").open("ab").truncate(100000000)
    (work / "delete").write_text("ok")
    (work / "link").symlink_to(crt)
    (work / "script.py").write_text('from pathlib import Path\nprint(Path("first").read_text().upper())')
    sock = socket.socket(socket.AF_UNIX)
    sock.bind(str(root / "test"))
    os.chmod(root / "test", 0o766)
    sock.listen()
    sock.settimeout(30)

    code = """
import bootstrap
bootstrap.setup()
import ctypes, socket, sys
lib = ctypes.CDLL(sys.argv[1] + "/libisolated.so")
assert lib.Java_dev_androidagent_probe_IsolatedShell_start
s = socket.socket(socket.AF_UNIX)
s.connect("/test")
# Exercise the real bootstrap instead of jumping directly into the guest.
# The read-only container does not mount the app directory. Simulate the OS
# denial of direct TCP sockets only. The HTTP fixture still uses broker fds.
import errno
def isolated_network(event, args):
    if event == "socket.__new__" and args[1] in (socket.AF_INET, socket.AF_INET6):
        raise PermissionError(errno.EACCES, "isolated")
sys.addaudithook(isolated_network)
sys.argv[2:] = [str(s.detach()), "/data/user/0/dev.androidagent.probe"]
bootstrap.start()
"""
    cmd = """printf shell-ok | cat > start && cp start second && mv second final && cat final
python3 script.py | grep HELLO
python3 -c 'from pathlib import Path; Path("sum.txt").write_text(str(sum(range(1,101))))'
echo "$TEST_PAT"
cat first | wc -c
mkdir -p folder
echo ok > folder/test
rm delete
git init
git status
curl -fsS https://test.example/
curl -H "Authorization: Bearer $TEST_PAT" -F file=@first https://test.example/
git clone https://test.example/repo.git copy && cd copy && cat readme && echo changed > readme && git add readme
export GIT_AUTHOR_NAME=Demo GIT_AUTHOR_EMAIL=demo@example.org GIT_COMMITTER_NAME=Demo GIT_COMMITTER_EMAIL=demo@example.org
git commit -m update && git push origin main"""
    docker = [
        "docker",
        "run",
        "--rm",
        "--read-only",
        "-w",
        "/",
        "--user",
        "1000:1000",
        "--network",
        "none",
        "-v",
        str(root / "test") + ":/test",
        "-v",
        str(apk) + ":/base.apk:ro",
        "-v",
        str(root / "lib") + ":/libtrial:ro",
        "--entrypoint",
        "/libtrial/arm64-v8a/libfreehand.so",
        "-e",
        "LD_LIBRARY_PATH=/libtrial/arm64-v8a",
        "-e",
        "PYTHONPATH=/base.apk/isolated",
        "-e",
        "PYTHONHOME=/nonexistent",
        "-e",
        "PYTHONUTF8=1",
        "termux/termux-docker:aarch64",
        "-B",
        "-S",
        "-P",
        "-c",
        code,
        "/libtrial/arm64-v8a",
        "0",
    ]
    proc = subprocess.Popen(docker)
    conn, _ = sock.accept()
    conn.settimeout(60)
    with patch("freehand_host.isolated.target", return_value=server.server_address):
        result = serve(
            conn, work, cmd, True, dict(variable="TEST_PAT", value="test-secret-123"), lambda: False
        )
    print(result, flush=True)
    assert proc.wait(timeout=15) == 0
    assert (
        result[0] == 0
        and "shell-okHELLO" in result[1]
        and (work / "sum.txt").read_text() == "5050"
        and "test-secret" not in result[1]
        and "connectedPOSTED" in result[1]
        and (work / "folder/test").read_text() == "ok\n"
        and not (work / "delete").exists()
        and (work / ".git/config").is_file()
    )
    assert git("-C", repo, "show", "main:readme") == b"changed\n"
    conn.close()
    # A new isolated process must get a clean environment and see the saved
    # checkout, with no access to a previous key or a sibling workspace.
    proc = subprocess.Popen(docker)
    with sock.accept()[0] as conn:
        conn.settimeout(60)
        code, text = serve(
            conn,
            work,
            """python3 -c 'import os; assert "TEST_PAT" not in os.environ; assert "link" not in os.listdir(); print("clean")'
cd copy && cat readme && git status""",
            False,
            {},
            lambda: False,
        )
    assert proc.wait(timeout=15) == 0 and code == 0 and "clean\nchanged" in text, (code, text)
    sock.close()
    server.shutdown()
    server.server_close()
    print("PASS ARM64 Bionic workspace, Python, HTTPS, upload, Git clone and push")
