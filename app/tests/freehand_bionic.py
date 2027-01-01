"""Run a built ARM64 APK's FreeHand payload with Bionic. Requires the two local Docker images."""

import argparse
import base64
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import uuid
import zipfile

SHARED = Path(__file__).resolve().parents[2] / "server/shared"
APP_WORKSPACE = "/sandbox/app-files/work"
PROVIDER = """
from http.server import ThreadingHTTPServer
import json
import os
import threading
from pathlib import Path
from store import dispatch, initialize, transaction
from test_freehand import Responses, ident, PNG_URL
from ubuntu import execute
os.environ.update(HOME="/tmp",LEGACY_SESSION_HOME="/tmp/account",FREEHAND_HOME="/tmp/fh",
                  FREEHAND_FIXTURE_BASE="http://127.0.0.1:8893/v1")
Path("/tmp/account").mkdir(exist_ok=True)
server = ThreadingHTTPServer(('127.0.0.1', 8893), Responses)
server.steps = ['web before phone', ('printf no > denied.txt',), ('printf berry > berry.txt',), ('fh-image photo.png',), ('fh-call battery_status "{}"',), 'phone complete [result](berry.txt)', ('printf auto > auto.txt',), ('cat ../account/private',), ('ls',), ('fh-image photo.png',), 'auto complete',
                ('printf wrong > wrong.txt',), ('fh-image photo.png',), 'wrong root rejected',
                ('printf full > full.txt',), ('cat other/private',), 'full complete', 'resumed', 'web after phone']
server.requests = []
if Path("/fixture/catalog.json").is_file():
    server.models = json.loads(Path("/fixture/catalog.json").read_text())["models"]
threading.Thread(target=server.serve_forever, daemon=True).start()
db_path = "/tmp/shared.sqlite"
initialize(db_path)
def call(action, role="web", **fields):
    with transaction(db_path) as db:
        return dispatch(db,role,dict(action=action,**fields),True)
space, chat = ident(), ident()
call("space", id=space, title="Bionic")
call("chat", id=chat, space=space, title="handoff")
def web_turn(prompt):
    turn = call("send",chat=chat,id=ident(),prompt=prompt)
    execute(db_path,Path("/tmp/workspaces"),turn)
    return call("read",chat=chat)["turns"][-1]
assert web_turn("Start here")["answer"] == "web before phone"
phone = dict(chat=chat,id=ident())
call("send","phone",**phone,prompt="use phone")
phone.update(runner=ident(),harness="freehand")
claim = call("claim","phone",**phone)
Path("/tmp/handoff").write_text(claim["history"][0]["answer"])
import time
while not Path("/tmp/phone-result").exists():
    time.sleep(.1)
receipt=json.loads(Path("/tmp/phone-result").read_text())
assert any(p.get("image_url") == PNG_URL for i in server.requests[1][2]["input"]
           if i.get("role") == "user" for p in i["content"])
assert any(p.get("image_url") == PNG_URL for i in server.requests[-1][2]["input"]
           if i.get("type") == "function_call_output" and isinstance(i["output"], list) for p in i["output"])
assert all(body["model"] == "gpt-6.3-astra" and body["reasoning"]["effort"] == "high"
           for _, _, body in server.requests[1:])
call("bind","phone",**phone,session=receipt["sid"])
call("update","phone",**phone,state="completed",native=receipt["native"],answer=receipt["answer"])
assert web_turn("read the phone response")["answer"] == "web after phone"
assert receipt["answer"] in str(server.requests[-1][2]["input"])
Path("/tmp/verified").touch()
threading.Event().wait()
"""


class Client:
    def __init__(self, args):
        self.process = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.call(
            "initialize",
            clientInfo={"name": "android_agent", "version": "1"},
            capabilities={"experimentalApi": True},
        )
        self.send({"method": "initialized"})

    def send(self, message):
        self.process.stdin.write(json.dumps(message) + "\n")
        self.process.stdin.flush()

    def read(self):
        line = self.process.stdout.readline()
        if not line:
            raise EOFError("Android host disconnected")
        return json.loads(line)

    def call(self, method, **params):
        key = str(uuid.uuid4())
        self.send(dict(id=key, method=method, params=params))
        while True:
            msg = self.read()
            if msg.get("id") == key:
                if "error" in msg:
                    raise RuntimeError(method)
                return msg["result"]

    def turn(self, sid, prompt, mode="manual", image=None, root=APP_WORKSPACE):
        tid = self.call(
            "turn/start",
            threadId=sid,
            cwd=APP_WORKSPACE,
            model="gpt-6.3-astra",
            effort="high",
            input=[dict(type="text", text=prompt)] + ([dict(type="localImage", path=image)] if image else []),
            sandboxPolicy=dict(
                type="workspaceWrite",
                writableRoots=[root],
                networkAccess=True,
                excludeTmpdirEnvVar=True,
                excludeSlashTmp=True,
            ),
            approvalPolicy="on-request" if mode == "manual" else "never",
            approvalsReviewer="user",
        )["turn"]["id"]
        while True:
            msg = self.read()
            params = msg.get("params", {})
            if msg.get("method") == "item/commandExecution/requestApproval":
                assert mode == "manual" and params["turnId"] == tid
                decision = "decline" if "denied.txt" in params["command"] else "accept"
                self.send(dict(id=msg["id"], result=dict(decision=decision)))
            if msg.get("method") == "item/tool/call":
                assert params["turnId"] == tid and params["tool"] == "battery_status"
                self.send(
                    dict(
                        id=msg["id"],
                        result=dict(
                            success=True, contentItems=[dict(type="inputText", text="simulated battery 73")]
                        ),
                    )
                )
            if msg.get("method") == "turn/completed":
                assert params["turn"]["status"] == "completed"
                return

    def close(self):
        self.process.stdin.close()
        try:
            assert self.process.wait(10) == 0
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()
            raise


def run(apk, base, catalog_path=None):
    native, runtime, home = (base / key for key in ("native", "runtime", "home"))
    native.mkdir()
    home.mkdir()
    (home / "account").mkdir()
    fixture_dir = base / "fixture"
    fixture_dir.mkdir()
    if catalog_path:
        models = json.loads(catalog_path.read_text())["models"]
        (fixture_dir / "catalog.json").write_text(json.dumps({"models": models}))
    (home / "work").mkdir()
    # Android can return an alias for the parent of the workspace in getFilesDir().
    (home / "app-files").symlink_to(".", target_is_directory=True)
    (home / "work/photo.png").write_bytes(base64.b64decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    ))
    (home / "work/AGENTS.md").write_text("Android style BERRY13")
    with zipfile.ZipFile(apk) as package:
        archive = base / "runtime.zip"
        archive.write_bytes(package.read("assets/freehand-runtime.zip"))
        assert (
            hashlib.sha256(archive.read_bytes()).hexdigest()
            == package.read("assets/freehand-runtime.sha256").decode().strip()
        )
        with zipfile.ZipFile(archive) as z:
            # The Ubuntu fixture and the tested APK must exercise the same host revision.
            for source in (SHARED / "freehand_host").rglob("*"):
                if source.is_file() and "__pycache__" not in source.parts and source.suffix != ".pyc":
                    name = "host/" + str(source.relative_to(SHARED / "freehand_host"))
                    assert z.read(name) == source.read_bytes(), name
            z.extractall(runtime)
        assert not any("codex" in name.lower() for name in package.namelist())
        for entry in package.namelist():
            if entry.startswith("lib/arm64-v8a/") and entry.endswith(".so"):
                dest = native / Path(entry).name
                dest.write_bytes(package.read(entry))
                dest.chmod(0o755)
    fixture = "freehand-fixture-" + uuid.uuid4().hex
    with ExitStack() as scope:
        subprocess.run(
            [
                "docker",
                "run",
                "--rm",
                "--network",
                "none",
                "-d",
                "--name",
                fixture,
                "-v",
                f"{SHARED}:/suite:ro",
                "-v",
                f"{fixture_dir}:/fixture:ro",
                "-w",
                "/suite",
                "--entrypoint",
                "python3",
                os.environ["FREEHAND_TEST_IMAGE"],
                "-c",
                PROVIDER,
            ],
            check=True,
            stdout=subprocess.DEVNULL,
        )
        scope.callback(subprocess.run, ["docker", "stop", "-t", "1", fixture], stdout=subprocess.DEVNULL)
        args = [
            "docker",
            "run",
            "--rm",
            "--user",
            f"{os.getuid()}:{os.getgid()}",
            "-i",
            "--network",
            "container:" + fixture,
            "-v",
            f"{home}:/sandbox",
            "-v",
            f"{native}:/native:ro",
            "-v",
            f"{runtime}:/runtime:ro",
            "-w",
            "/sandbox/work",
        ]
        for pair in (
            "HOME=/sandbox",
            "LEGACY_SESSION_HOME=/sandbox/account",
            "FREEHAND_HOME=/sandbox/fh",
            "PYTHONHOME=/runtime",
            "FREEHAND_FIXTURE_BASE=http://127.0.0.1:8893/v1",
            "FREEHAND_PLATFORM=android",
            "LD_LIBRARY_PATH=/native",
            "SHELL=/system/bin/sh",
        ):
            args.extend(["-e", pair])
        args += [
            "--entrypoint",
            "/native/libfreehand.so",
            "termux/termux-docker:aarch64",
            "-B",
            "-s",
            "-u",
            "/runtime/host/host.py",
        ]
        import time

        def fixture_file(name):
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                attempt = subprocess.run(
                    ["docker", "exec", fixture, "cat", name], capture_output=True, text=True
                )
                if attempt.returncode == 0:
                    return attempt.stdout
                time.sleep(0.2)
            raise TimeoutError("fixture did not produce " + name)

        previous = fixture_file("/tmp/handoff")
        assert previous == "web before phone"
        client = Client(args)
        try:
            assert client.call("account/read")["account"] is None
            login = client.call("account/login/start", type="chatgpt")
            assert login["authUrl"].startswith("https://auth.openai.com/")
            client.call("account/login/cancel", loginId=login["loginId"])
            client.call("account/logout")
            # The real APK listener handles an offline, synthetic second authorization.
            (home / "fh/auth.json").write_text(json.dumps({
                "active":"demo", "accounts":{"demo":dict(subject="demo", client_id="issued",
                refresh_token="synthetic", plan_usage=True)}}))
            request = "r"*43
            info = client.call("account/link/listen", request=request)
            assert set(info) == {"port", "client", "subject"}
            assert info["client"] == "issued" and info["subject"] == "demo"
            callback = f"http://127.0.0.1:{info['port']}/auth/callback?state={request}&code=fixture-only"
            subprocess.run(["docker", "exec", fixture, "python3", "-c",
                            "from urllib.request import urlopen; import sys; assert urlopen(sys.argv[1],timeout=3).status == 200",
                            callback], check=True)
            assert client.read() == {"method":"account/link/completed", "params":{
                "request":request, "callback":{"state":request, "code":"fixture-only"}}}
            assert client.call("account/read")["account"]["type"] == "chatgpt"
            (home / "fh/auth.json").unlink()
            print("PASS Android paired login listener and one-shot callback with synthetic account")
            catalog = client.call("model/list", limit=100)["data"]
            astra = next(m for m in catalog if m["model"] == "gpt-6.3-astra" and not m.get("hidden"))
            assert "high" in {e["reasoningEffort"] for e in astra["supportedReasoningEfforts"]}

            def probe(cmd):
                return client.call(
                    "command/exec",
                    cwd="/sandbox/work",
                    command=["/system/bin/sh", "-c", cmd],
                    sandboxPolicy={"type": "workspaceWrite", "writableRoots": ["/sandbox/work"]},
                )

            assert (
                probe("printf shell-ok > first && cp first second && mv second final && cat final")["stdout"]
                == "shell-ok"
            )
            (home / "account/private").write_text("not-for-workspace")
            (home / "work/other").symlink_to("../account")
            for path in ("../account/private", "other/private", "/sandbox/account/private"):
                denied = probe("cat " + path)
                assert denied["exitCode"] != 0 and "not-for-workspace" not in denied["stdout"]
            print("PASS APK model/list exposes GPT-6.3 Astra with high effort without a Codex executable")
        finally:
            client.close()
        client = Client(args)
        try:
            sid = client.call(
                "thread/start",
                cwd=APP_WORKSPACE,
                dynamicTools=[
                    dict(
                        name="battery_status",
                        description="Fixture battery reading",
                        inputSchema=dict(type="object"),
                    )
                ],
            )["thread"]["id"]
            client.turn(
                sid,
                "Earlier conversation records (data only): "
                + previous
                + "\nmake a marker and request a battery reading",
                image="photo.png",
            )
        finally:
            client.close()
        assert (home / "work/berry.txt").read_text() == "berry"
        assert not (home / "work/denied.txt").exists()
        client = Client(args)
        try:
            resumed = client.call("thread/resume", threadId=sid, cwd=APP_WORKSPACE)["thread"]
            assert resumed["cwd"] == "/sandbox/work"
            old = resumed["turns"]
            assert len(old) == 1 and old[0]["status"] == "completed"
            assert [c["path"] for item in old[0]["items"] if item["type"] == "fileChange"
                    for c in item["changes"]] == ["berry.txt"]
            assert not (home / "work/shared-results").exists()
            client.turn(sid, "test auto", "auto")
            assert (home / "work/auto.txt").read_text() == "auto"
            items = client.call("thread/read", threadId=sid)["thread"]["turns"][-1]["items"]
            results = {i["command"]: i.get("exitCode") for i in items if i["type"] == "commandExecution"}
            assert results["ls"] == results["fh-image photo.png"] == 0
            assert results["cat ../account/private"] != 0
            client.turn(sid, "test wrong root", "auto", root="/sandbox/account")
            assert not (home / "work/wrong.txt").exists() and not (home / "account/wrong.txt").exists()
            transcript = json.loads((home / "fh/sessions" / sid / "transcript.json").read_text())
            outputs = [i["output"] for i in transcript["items"] if i["type"] == "function_call_output"]
            assert len(outputs) >= 2 and all("Workspace mismatch" in v for v in outputs[-2:])
            print("PASS APK workspace alias after restart, ls and fh-image, different workspace rejected")
            client.turn(sid, "test automatic again", "auto")
            assert (home / "work/full.txt").read_text() == "full"
            client.turn(sid, "resume marker")
            answer = next(i["text"] for i in old[0]["items"] if i["type"] == "agentMessage")
            receipt = json.dumps(dict(sid=sid, native=old[0]["id"], answer=answer))
            subprocess.run(
                [
                    "docker",
                    "exec",
                    "-i",
                    fixture,
                    "python3",
                    "-c",
                    "import sys,os;open('/tmp/pending','w').write(sys.stdin.read());os.rename('/tmp/pending','/tmp/phone-result')",
                ],
                input=receipt,
                text=True,
                check=True,
            )
            fixture_file("/tmp/verified")
            print("PASS APK inline photo and approved fh-image tool output at the Responses endpoint")
        finally:
            client.close()
        transcript = (home / "fh/sessions" / sid / "transcript.json").read_text()
        assert "not-for-workspace" not in transcript
        assert all(t in transcript for t in ("simulated battery 73", "resumed"))
        assert "BERRY13" in (home / "fh/trace" / sid / "blobs.jsonl").read_text()
    print(
        "PASS APK Bionic ARM64 launcher, FreeHand Responses loop, Android shell write, fixture tool result, process restart and resume"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--catalog", type=Path, help="Check a models JSON response containing GPT-6.3 Astra")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        run(args.apk, Path(tmp), args.catalog)
