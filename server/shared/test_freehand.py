"""Exercise the actual FreeHand host against an offline Responses server and the workspace sandbox."""

import base64
import io
import json
import os
import shlex
import subprocess
import tempfile
import threading
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

from store import Error, dispatch, initialize, transaction
from ubuntu import Rpc, execute, reconcile, read_models


PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
PNG_URL = "data:image/png;base64," + PNG


def ident():
    return str(uuid.uuid4())


def model(slug, priority=0, default="medium", visibility="list"):
    return dict(
        slug=slug,
        display_name=slug.upper(),
        priority=priority,
        visibility=visibility,
        default_reasoning_level=default,
        supported_reasoning_levels=[{"effort": level} for level in ("low", "medium", "high")],
    )


class Responses(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        if (
            self.path != "/v1/models"
            or self.headers.get("Authorization")
            or self.headers.get("ChatGPT-Account-Id")
        ):
            self.send_error(400)
            return
        models = getattr(self.server, "models", [model("gpt-6.2-sol"), model("gpt-6.3-astra", 1)])
        if models is None:
            self.send_error(503)
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps({"models": models}).encode())

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        if self.headers.get("Content-Encoding") == "zstd":
            body = subprocess.check_output(["zstd", "-dc"], input=body)
        body = json.loads(body)
        self.server.requests.append((self.path, self.headers.get("Authorization"), body))
        if not self.server.steps:
            self.send_error(400, "Unexpected fixture request")
            return
        action = self.server.steps.pop(0)
        if callable(action):
            action = action()
        if action == 401:
            self.send_error(401, "Expired session")
            return
        key = ident()
        if isinstance(action, dict):
            item = action
        elif isinstance(action, tuple):
            item = dict(
                type="function_call",
                name="bash",
                id=key,
                call_id=key,
                arguments=json.dumps(dict(command=action[0], description="fixture")),
            )
        else:
            item = dict(
                type="message", role="assistant", id=key, content=[dict(type="output_text", text=action)]
            )
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        events = []
        if isinstance(action, str):
            events.append(dict(type="response.output_text.delta", item_id=key, delta=action))
        if isinstance(action, list):
            for index, output in action:
                events.append(dict(type="response.output_item.done", output_index=index, item=output))
        else:
            events.append(dict(type="response.output_item.done", item=item))
        events.append(dict(type="response.completed", response=dict(id=ident(), status="completed",
                           usage=getattr(self.server, "usage", {}))))
        try:
            for event in events:
                self.wfile.write(("data: " + json.dumps(event) + "\n\n").encode())
        except (BrokenPipeError, ConnectionResetError):
            pass


class FreeHand(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.db = self.root / "shared.sqlite"
        initialize(self.db)
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Responses)
        self.server.steps, self.server.requests = [], []
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        home = self.root / "account"
        home.mkdir()
        environment = patch.dict(
            os.environ,
            dict(
                HOME=temp.name,
                LEGACY_SESSION_HOME=str(home),
                FREEHAND_HOME=str(self.root / "fh"),
                SHARED_PERMISSION_PROFILE="shared",
                FREEHAND_FIXTURE_BASE=f"http://127.0.0.1:{self.server.server_port}/v1",
            ),
        )
        environment.start()
        self.addCleanup(environment.stop)
        self.space, self.chat = ident(), ident()
        self.call("space", id=self.space, title="test")
        self.call("chat", id=self.chat, space=self.space, title="test")
        self.workspace = self.root / "workspaces" / self.space
        self.workspace.mkdir(parents=True)

    def call(self, action, role="web", **fields):
        with transaction(self.db) as db:
            return dispatch(db, role, dict(action=action, **fields), True)

    def turn(self, prompt, *steps):
        self.server.steps.extend(steps)
        turn = self.call("send", chat=self.chat, id=ident(), prompt=prompt)
        execute(self.db, self.workspace.parent, turn)
        receipt = self.call("read", chat=self.chat)["turns"][-1]
        self.assertEqual(receipt["state"], "completed", receipt)
        self.assertEqual(self.server.steps, [])
        return receipt

    def upload(self, name, data):
        import library
        with transaction(self.db) as db:
            key = library.ingest(self.root, io.BytesIO(data), len(data))
            result = library.store_upload(self.root, db, dict(space=self.space, path=name), key, len(data), "phone")
        return result["id"]

    def test_image_bytes_are_pinned_and_context_cannot_inject_paths(self):
        name = "첨부/사진 둘.JPG"
        photo = self.upload(name, base64.b64decode(PNG))
        other = self.upload("memo.txt", b"memo")
        invalid = self.upload(name, b"not a picture")
        prompt = f"inspect shared-file:{photo} shared-file:{other} shared-file:{invalid}"
        replacement = [dict(type="message", role="user", content=[dict(type="input_image", image_url=name)])]
        self.turn(prompt, ("fh-context read",), ("fh-context replace " + shlex.quote(json.dumps(replacement)),), "ok")
        first = self.server.requests[0][2]
        self.assertNotIn("To view an image, add it as", str(first))
        self.assertIn("fh-image", str(first))
        content = next(i["content"] for i in first["input"] if i.get("role") == "user")
        self.assertEqual([p["image_url"] for p in content if p["type"] == "input_image"], [PNG_URL])
        self.assertIn("Image not included", content[0]["text"])
        final = self.server.requests[-1][2]["input"]
        self.assertEqual(str(final).count(PNG_URL), 1)
        self.assertIn("Use fh-image", str(final))
        self.assertIn("Image omitted", str(final))
        self.assertNotIn(PNG, next((self.root / "fh").rglob("host-turns.json")).read_text())
        self.assertNotIn(PNG, next((self.root / "fh").rglob("blobs.jsonl")).read_text())

    def test_phone_image_reopened_after_web_watermark(self):
        name = "사진 한 장.png"
        photo = self.upload(name, base64.b64decode(PNG))
        phone = dict(chat=self.chat, id=ident())
        self.call("send", "phone", **phone, prompt=f"see shared-file:{photo}")
        phone.update(runner=ident(), harness="freehand")
        pin = self.call("claim", "phone", **phone)["files"][0]
        self.assertTrue(pin["image"])
        self.call("update", "phone", **phone, state="completed", native=ident(), answer="reply")
        self.upload(name, b"changed")
        self.turn("move past earlier phone context", "ok")
        (self.workspace / pin["path"]).unlink()
        self.turn("check the same photo", ("fh-image " + shlex.quote(pin["path"]),), "inspected")
        before = self.server.requests[-2][2]["input"]
        self.assertIn(pin["path"], str(before))
        self.assertNotIn(PNG_URL, str(before))
        output = next(i["output"] for i in self.server.requests[-1][2]["input"] if i["type"] == "function_call_output")
        self.assertEqual(output[-1]["image_url"], PNG_URL)
        self.assertNotIn(PNG, next((self.root / "fh").rglob("host-turns.json")).read_text())
        self.assertNotIn(PNG, next((self.root / "fh").rglob("blobs.jsonl")).read_text())
        self.chat = ident()
        self.call("chat", id=self.chat, space=self.space, title="other")
        self.turn("unrelated", "done")
        self.assertNotIn(pin["path"], str(self.server.requests[-1][2]["input"]))

    def test_delivered_image_followup_handoff_to_phone(self):
        from ubuntu import input_items
        photo = self.upload("extra.png", base64.b64decode(PNG))
        turn = dict(chat=self.chat, id=ident())
        self.call("send", **turn, prompt="text")
        turn.update(runner=ident(), harness="freehand")
        self.call("claim", **turn)
        mid = ident()
        self.call("followup", chat=self.chat, parent=turn["id"], id=mid, prompt=f"see shared-file:{photo}")
        extra = self.call("take_followup", **turn)
        parts = input_items([], extra["prompt"], files=extra["files"])
        self.assertEqual(parts[-1], dict(type="localImage", path=f".shared-inputs/{photo}/extra.png"))
        self.call("finish_followup", **turn, message=mid, delivery="delivered")
        self.call("update", **turn, state="completed", native=ident(), answer="done")
        phone = dict(chat=self.chat, id=ident())
        self.call("send", "phone", **phone, prompt="recheck")
        claim = self.call("claim", "phone", **phone, runner=ident(), harness="freehand")
        self.assertEqual(claim["files"], [])
        self.assertEqual(claim["previousImages"], extra["files"])

    def test_workspace_image_rejects_escapes(self):
        secret = self.root / "outside.png"
        secret.write_bytes(base64.b64decode(PNG))
        (self.workspace / "link.png").symlink_to(secret)
        self.turn("check boundaries", ("fh-image link.png",), ("fh-image ../../outside.png",),
                  ("fh-image " + str(secret),), "done")
        final = str(self.server.requests[-1][2]["input"])
        self.assertEqual(final.count("Cannot open image"), 3)
        self.assertNotIn(PNG, final)

    def test_account_catalog_without_broker(self):
        self.server.models = [
            model("private", -1, visibility="hide"),
            model("new-release", 1, "low"),
            model("other", 3),
        ]
        with patch.dict(os.environ, {"PATH": str(self.root / "no-programs")}):
            self.assertEqual([m["id"] for m in read_models()], ["new-release", "other"])
            self.turn("new chat", "ready")
            self.assertEqual(self.server.requests[-1][2]["model"], "new-release")
            self.assertEqual(self.server.requests[-1][2]["reasoning"]["effort"], "low")
            self.server.models = [model("next-release", 2, "high")]
            self.turn("same chat", "resumed")
            self.assertEqual(self.server.requests[-1][2]["model"], "next-release")
            self.assertEqual(self.server.requests[-1][2]["reasoning"]["effort"], "high")

    def test_paging_uses_one_snapshot_and_refreshes_on_next_list(self):
        self.server.models = [model("one"), model("two"), model("three")]
        rpc = Rpc(self.workspace)
        self.addCleanup(rpc.close)
        rpc.init()
        page = rpc.call("model/list", {"limit": 1})
        self.assertEqual([m["model"] for m in page["data"]], ["one"])
        self.server.models = [model("replacement")]
        page = rpc.call("model/list", {"limit": 2, "cursor": page["nextCursor"]})
        self.assertEqual([m["model"] for m in page["data"]], ["two", "three"])
        self.assertIsNone(page["nextCursor"])
        self.assertEqual(rpc.call("model/list", {})["data"][0]["model"], "replacement")

    def test_missing_selection_and_outage_do_not_submit_or_reset(self):
        with transaction(self.db) as db:
            db.execute("INSERT INTO web_model_settings VALUES(?,?,?)", (self.space, "saved", "high"))
        self.server.models = [model("saved")]
        self.turn("start with saved model", "ready")
        self.assertEqual(self.server.requests[-1][2]["model"], "saved")
        for models, message in (
            (None, "모델 목록"),
            ([], "모델 목록"),
            ([model("other")], "모델을 다시"),
            ([model("saved", visibility="hide"), model("other")], "모델을 다시"),
            ([dict(model("saved"), supported_reasoning_levels=[{"effort": "medium"}])], "추론 강도를 다시"),
        ):
            self.server.models = models
            turn = self.call("send", chat=self.chat, id=ident(), prompt="no silent switch")
            execute(self.db, self.workspace.parent, turn)
            receipt = self.call("read", chat=self.chat)["turns"][-1]
            self.assertEqual(receipt["state"], "failed")
            self.assertIn(message, receipt["answer"])
            self.assertEqual(len(self.server.requests), 1)
        self.server.models = [model("other"), model("saved", 1)]
        self.turn("restored", "done")
        self.assertEqual(self.server.requests[-1][2]["model"], "saved")
        self.assertEqual(self.server.requests[-1][2]["reasoning"]["effort"], "high")

    def test_astra_selection_on_resumed_chat(self):
        self.turn("start chat", "ready")
        with transaction(self.db) as db:
            db.execute("INSERT INTO web_model_settings VALUES(?,?,?)", (self.space, "gpt-6.3-astra", "high"))
        self.turn("use selected model", "done")
        request = self.server.requests[-1][2]
        self.assertEqual(request["model"], "gpt-6.3-astra")
        self.assertEqual(request["reasoning"]["effort"], "high")

    def test_chat_key_reference_is_scoped_and_masked(self):
        import hashlib
        key = "abc+" + uuid.uuid4().hex + "-xyz"
        self.turn("API_KEY=" + key, "Received")
        command = ("fh-env @chat:abc...xyz "
                   'printf %s "$CHAT_API_KEY" | sha256sum; echo "$CHAT_API_KEY"')
        self.turn("Use that key to authenticate to my API", (command,),
                  ('test -z "$CHAT_API_KEY" && echo unbound',), "done")
        request = self.server.requests[-1][2]
        self.assertIn("explicitly authorizes", request["instructions"])
        self.assertNotIn("Never print, log, persist or forward", request["instructions"])
        self.assertIn("Never ask for raw tokens in chat", request["instructions"])
        self.assertIn("real restriction or observed failure", request["instructions"])
        results = str([i for i in request["input"] if i.get("role") != "user"])
        self.assertIn(hashlib.sha256(key.encode()).hexdigest(), results)
        self.assertIn("unbound", results)
        self.assertNotIn(key, results)
        ledger = json.loads(next((self.root/"fh").rglob("host-turns.json")).read_text())
        self.assertNotIn(key, str(ledger["turns"][-1]["items"]))
        self.turn("Another key: abc-" + uuid.uuid4().hex + "-xyz", ("fh-env @chat:abc...xyz touch ambiguous",), "done")
        self.assertFalse((self.workspace/"ambiguous").exists())
        self.chat = ident()
        self.call("chat", id=self.chat, space=self.space, title="other")
        self.turn("No key supplied here", ("fh-env @chat:abc...xyz touch leaked",), "abc-" + uuid.uuid4().hex + "-xyz")
        self.turn("Only the assistant mentioned a key", ("fh-env @chat:abc...xyz touch leaked",), "done")
        self.assertFalse((self.workspace/"leaked").exists())

    def test_bash_credential_upload(self):
        import credential_broker
        import hashlib
        import server
        import tarfile

        for port,handler in [(8781,server.Handler),(8782,credential_broker.Handler)]:
            service=ThreadingHTTPServer(("127.0.0.1",port),handler)
            service.db_path=self.db
            threading.Thread(target=service.serve_forever,daemon=True).start()
            self.addCleanup(service.server_close)
            self.addCleanup(service.shutdown)
        vault=service.vault=credential_broker.Vault(self.root/"keys.sqlite",os.urandom(32))
        secret=uuid.uuid4().hex
        created=vault.handle("credential_create",dict(name="demo",origin="https://api.example.org",
                             token=secret,header="Authorization",bearer=True))
        vault.handle("credential_create",dict(name="other",origin="https://api.example.org",
                             token=uuid.uuid4().hex,header="Authorization",bearer=True))
        (self.workspace/"data").write_bytes(os.urandom(102400))
        archive=self.workspace/"release.tar.gz"
        with tarfile.open(archive,"w:gz") as tar:
            tar.add(self.workspace/"data",arcname="data")
        # Loopback fixture runs inside the isolated workspace network. No external upload.
        (self.workspace/"receive.py").write_text("""
import hashlib, http.server, pathlib
class Receiver(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        auth=self.headers.get("Authorization","")
        assert hashlib.sha256(auth.encode()).hexdigest()==%r
        assert self.headers.get_content_type()=="multipart/form-data"
        body=self.rfile.read(int(self.headers["Content-Length"]))
        assert pathlib.Path("release.tar.gz").read_bytes() in body
        self.send_response(201)
        self.end_headers()
        self.wfile.write(b"verified-upload")
with http.server.HTTPServer(("127.0.0.1",0),Receiver) as server:
    pathlib.Path("port").write_text(str(server.server_port))
    server.timeout=8
    server.handle_request()
""" % hashlib.sha256(("Bearer "+secret).encode()).hexdigest())
        script="""fh-env demo
        test -z "$OTHER_PAT" || exit 1
        python3 receive.py &
        for i in {1..100}; do test -s port && break; sleep .03; done
        curl -fsS --max-time 5 -H "Authorization: Bearer $DEMO_PAT" -F file=@release.tar.gz "http://127.0.0.1:$(cat port)/"
        wait
        echo "$DEMO_PAT" >&2"""
        receipt=self.turn("upload",("fh-call credential_list '{}'",),(script,),
                          ('test -z "$DEMO_PAT" && echo no-inheritance',),"done")
        observed=str(self.server.requests[-1][2]["input"])
        self.assertIn("verified-upload",observed)
        self.assertIn("no-inheritance",observed)
        self.assertNotIn(secret,str(self.server.requests))
        self.assertNotIn(secret,str(receipt))
        for path in (self.root/"fh").rglob("*.json*"):
            self.assertNotIn(secret.encode(),path.read_bytes())
        self.space,self.chat=ident(),ident()
        self.call("space",id=self.space,title="Another workspace")
        self.call("chat",id=self.chat,space=self.space,title="Another chat")
        self.workspace=self.workspace.parent/self.space
        self.turn("same key",('fh-env demo test -n "$DEMO_PAT" && touch used',),"done")
        self.assertTrue((self.workspace/"used").exists())
        vault.handle("credential_delete",dict(name="demo",**created))
        self.turn("deleted",("fh-env demo touch deleted",),"done")
        self.assertFalse((self.workspace/"deleted").exists())

    def test_shell_shares_gh_across_chats_and_workspaces(self):
        from github_cli import prepare

        with transaction(self.db) as db:
            os.environ["FREEHAND_GH_CONFIG_DIR"] = str(prepare(self.root, db))
        self.turn("set CLI config", ('echo first > "$GH_CONFIG_DIR/marker"',), "done")
        for space in (self.space, ident()):
            workspace = self.workspace.parent / space
            if space != self.space:
                self.call("space", id=space, title="other")
            self.chat = ident()
            self.call("chat", id=self.chat, space=space, title="fresh chat")
            self.turn(
                "check CLI config",
                ('mkdir -p nested && cd nested && cat "$GH_CONFIG_DIR/marker" > ../seen',),
                "done",
            )
            self.assertEqual((workspace / "seen").read_text(), "first\n")

    def test_shell_outputs_are_direct_and_only_delivered_versions_are_attached(self):
        import library
        old = self.upload("prior.txt", b"old")
        receipt = self.turn(
            "make a repository and two reports",
            ("set -e; mkdir -p '보고서'; git init -q /tmp/source; echo source > /tmp/source/code.py; "
             "git -C /tmp/source add code.py; git -C /tmp/source -c user.name=test "
             "-c user.email=test@example.org commit -qm fixture; git clone -q /tmp/source project; "
             "echo one > memo.txt; echo report > '보고서/a b(1).html'; echo private > .private; "
             "ln -s memo.txt alias; ln -s 보고서 linked",),
            "`memo.txt` [보고서](보고서/a%20b(1).html) [폴더](project) [이전](prior.txt) "
            "[링크](alias) [별칭](linked/a%20b(1).html) [외부](../outside) [숨김](.private)",
        )
        self.assertNotIn("shared-results", str(self.server.requests[0][2]))
        self.assertFalse((self.workspace / "shared-results").exists())
        self.assertTrue((self.workspace / "project/.git/HEAD").is_file())
        self.assertFalse((self.workspace / "project").is_symlink())
        tree = library.expanded_tree(self.root, self.space, ["", "project"])["directories"]
        self.assertIn("project", {f["name"] for f in tree[""] if f["folder"]})
        self.assertEqual([f["name"] for f in tree["project"]], ["code.py"])
        self.assertEqual({f["path"] for f in receipt["files"]}, {"memo.txt", "보고서/a b(1).html"})
        self.assertNotIn(old, {f["id"] for f in receipt["files"]})
        revision = self.turn("edit", ("echo two > memo.txt",), "[memo](memo.txt)")
        self.assertEqual([(f["path"], f["version"]) for f in revision["files"]], [("memo.txt", 2)])
        with transaction(self.db) as db:
            first = db.execute("SELECT hash FROM file_versions WHERE space=? AND path='memo.txt' AND version=1",
                               (self.space,)).fetchone()
            self.assertEqual((self.root / "file-objects" / first["hash"]).read_text(), "one\n")

    def test_shell_context_handoff_recovery_and_rollback(self):
        (self.workspace / "AGENTS.md").write_text("Style marker ELM459")
        r = self.turn(
            "original wording OAK17",
            ("test ! -r /repo/server/shared/server.py && printf 'workspace-ok' > result.txt",),
            ("fh-tools",),
            "first reply",
        )
        self.assertEqual((self.workspace / "result.txt").read_text(), "workspace-ok")
        self.assertEqual(r["answer"], "first reply")
        requests = self.server.requests
        self.assertIn("ELM459", str(requests[0]))
        self.assertIn("android_intent", str(requests[2]))
        self.assertIn("credential_request", str(requests[2]))
        replacement = [
            {
                "type": "message",
                "role": "user",
                "content": [{"type": "input_text", "text": "edited summary ELM5"}],
            }
        ]
        self.turn(
            "shorten memory", ("fh-context replace " + shlex.quote(json.dumps(replacement)),), "updated"
        )
        self.assertIn("edited summary ELM5", str(requests[-1][2]["input"]))
        self.assertNotIn("original wording OAK17", str(requests[-1][2]["input"]))
        phone = dict(chat=self.chat, id=ident())
        self.call("send", "phone", **phone, prompt="check on phone")
        phone.update(runner=ident(), harness="freehand")
        inherited = self.call("claim", "phone", **phone)["history"]
        self.assertEqual(inherited[0]["prompt"], "original wording OAK17")
        self.call("bind", "phone", **phone, session=ident())
        self.call("update", "phone", **phone, state="completed", native=ident(), answer="phone receipt FIR88")
        self.turn("continue on web", "third reply")
        self.assertIn("phone receipt FIR88", str(requests[-1][2]["input"]))
        self.assertTrue(all(path == "/v1/responses" and auth is None for path, auth, _ in requests))
        with transaction(self.db) as db:
            db.execute("UPDATE turns SET state='unknown' WHERE id=?", (r["id"],))
        calls = len(requests)
        reconcile(self.db, self.workspace.parent)
        self.assertEqual(len(requests), calls)
        self.assertEqual(self.call("read", chat=self.chat)["turns"][0]["state"], "completed")
        next_turn = dict(chat=self.chat, id=ident())
        self.call("send", **next_turn, prompt="back on baseline")
        claim = self.call("claim", **next_turn, runner=ident())
        self.assertEqual(claim["session"], "")
        self.assertIn("third reply", [row["answer"] for row in claim["history"]])

    def test_legacy_import_and_recovery(self):
        sid, native, runner, tid = ident(), ident(), ident(), ident()
        self.call("send", chat=self.chat, id=tid, prompt="baseline clay")
        scope = dict(chat=self.chat, id=tid, runner=runner)
        self.call("claim", **scope)
        self.call("bind", **scope, session=sid)
        self.call("update", **scope, state="running", native=native)
        folder = Path(os.environ["LEGACY_SESSION_HOME"]) / "sessions/2026/12/01"
        folder.mkdir(parents=True)
        log = folder / ("rollout-2026-12-01-" + sid + ".jsonl")
        records = [
            ("session_meta", dict(id=sid, cwd=str(self.workspace))),
            ("event_msg", dict(type="task_started", turn_id=native)),
            (
                "response_item",
                dict(type="message", role="user", content=[dict(type="input_text", text="baseline clay")]),
            ),
            ("response_item", dict(type="function_call", name="bash", arguments="never replay this")),
            (
                "response_item",
                dict(
                    type="message", role="assistant", content=[dict(type="output_text", text="draft CLAY34")]
                ),
            ),
            ("event_msg", dict(type="task_complete", turn_id=native)),
        ]
        log.write_text("".join(json.dumps(dict(type=k, payload=v)) + "\n" for k, v in records))
        reconcile(self.db, self.workspace.parent)
        self.assertEqual(self.server.requests, [])
        self.assertEqual(self.call("read", chat=self.chat)["turns"][0]["answer"], "draft CLAY34")
        self.turn("continue the draft", "FreeHand revision WILLOW47")
        self.assertIn("draft CLAY34", str(self.server.requests[-1][2]["input"]))
        self.assertNotIn("never replay this", str(self.server.requests))
        log.unlink()
        self.turn("resume without legacy log", "done")
        self.assertIn("FreeHand revision WILLOW47", str(self.server.requests[-1][2]["input"]))
        with transaction(self.db) as db:
            bindings = db.execute("SELECT session FROM bindings WHERE chat=?", (self.chat,)).fetchall()
        self.assertEqual([b[0] for b in bindings], [sid, sid])

    def test_rejected_auto_summary_restores_history_and_followup(self):
        from freehand_host.upstream.agent import Agent, ModelError

        home = self.root / "compaction"
        agent = Agent(home)
        agent.start()
        agent.cfg.update(auth="api_key", max_turns=4,
                         compaction=dict(enabled=True, threshold_tokens=2000, keep_recent_tokens=200))
        agent.items = [agent.provider.user([dict(type="input_text", text=text)])
                       for text in ("OLIVE " * 4000, "next question " * 120)]
        agent.save_transcript()
        agent.save_meta()
        agent.queue_message("follow-up")
        summary = dict(type="message", role="assistant", content=[dict(type="output_text", text="summary")])
        with patch.object(agent, "call_model", side_effect=[
            dict(status="completed", output=[summary], usage={"input_tokens": 100}),
            ModelError(400, "invalid type in messages.1.content"),
        ]) as model:
            status, detail = agent.run_turn(interactive=True)
            self.assertEqual(status, "error")
            self.assertIn("Restored the original", detail)
            self.assertEqual(model.call_count, 2)
        restored = Agent(home)
        self.assertTrue(restored.start())
        self.assertEqual([item["content"][0]["text"] for item in restored.items],
                         ["OLIVE " * 4000, "next question " * 120, "follow-up"])
        restored.cfg.update(agent.cfg)
        with patch.object(restored, "call_model") as model:
            self.assertFalse(restored.compact_context(force=True))
            model.assert_not_called()

    def test_compact_preserves_original_and_guidance(self):
        original = "prior draft sentence " * 300
        self.turn(original, "accepted wording: ELM")
        self.turn("use this wording", "accepted")
        summary = "The selected wording is ELM."
        compact = self.turn("/compact", summary, summary)
        self.assertEqual(compact["answer"], "대화 문맥을 압축했습니다.")
        self.turn("resume", "ELM")
        self.assertIn(summary, str(self.server.requests[-1][2]["input"]))
        self.assertNotIn(original, str(self.server.requests[-1][2]["input"]))
        self.assertEqual(self.call("read", chat=self.chat)["turns"][0]["prompt"], original)

    def test_repeated_output_and_crash_during_next_tool(self):
        # Simulate an SSE replay, then stop the actual host while a second tool is pending.
        def command(key, text):
            return dict(type="function_call", name="bash", id=key, call_id=key,
                        arguments=json.dumps(dict(command=text, description="fixture")))

        first = command("first", "printf A >> count.txt && printf saved-A")
        second = command("second", "fh-call pending '{}'")
        self.server.steps.extend([[(0, first), (0, first), (1, second)], "recovered"])
        options = dict(cwd=str(self.workspace), dynamicTools=[dict(name="pending")])
        rpc = Rpc(self.workspace)
        self.addCleanup(rpc.close)
        rpc.init()
        sid = rpc.call("thread/start", options)["thread"]["id"]
        params = dict(threadId=sid, model="fixture", input=[dict(type="text", text="start")])
        rpc.call("turn/start", params)
        while True:
            event = rpc.read()
            self.assertNotEqual(event.get("method"), "turn/completed", event)
            if event.get("method") == "item/tool/call":
                break
        rpc.process.kill()
        rpc.process.wait(timeout=5)
        session = self.root / "fh" / "sessions" / sid
        items = json.loads((session / "transcript.json").read_text())["items"]
        self.assertEqual([i["call_id"] for i in items if i["type"] == "function_call"], ["first", "second"])
        self.assertEqual([i["call_id"] for i in items if i["type"] == "function_call_output"], ["first"])

        resumed = Rpc(self.workspace)
        self.addCleanup(resumed.close)
        resumed.init()
        resumed.call("thread/resume", dict(options, threadId=sid))
        self.assertEqual(len(self.server.requests), 1)
        resumed.call("turn/start", dict(params, input=[dict(type="text", text="check results")]))
        while True:
            event = resumed.read()
            self.assertNotEqual(event.get("method"), "item/tool/call")
            if event.get("method") == "turn/completed":
                self.assertEqual(event["params"]["turn"]["status"], "completed")
                break
        results = {i["call_id"]: i["output"] for i in self.server.requests[1][2]["input"]
                   if i.get("type") == "function_call_output"}
        self.assertIn("saved-A", results["first"])
        self.assertIn("no result", results["second"])
        self.assertEqual((self.workspace / "count.txt").read_text(), "A")

    def test_concurrency_steering_and_interrupt(self):
        def session():
            rpc = Rpc(self.workspace)
            self.addCleanup(rpc.close)
            rpc.init()
            sid = rpc.call("thread/start", dict(cwd=str(self.workspace)))["thread"]["id"]
            return rpc, sid

        def start(rpc, sid, text):
            return rpc.call(
                "turn/start", dict(threadId=sid, model="fixture", input=[dict(type="text", text=text)])
            )["turn"]["id"]

        def completed(rpc):
            while True:
                msg = rpc.events.pop(0) if rpc.events else rpc.message()
                if msg.get("method") == "turn/completed":
                    return msg["params"]["turn"]

        one, sid = session()
        two, other = session()
        waiting, release = threading.Event(), threading.Event()

        def hold():
            waiting.set()
            release.wait(15)
            return "first answer"

        self.addCleanup(release.set)
        self.server.steps.extend([hold, "independent", "steered answer"])
        tid = start(one, sid, "initial")
        self.assertTrue(waiting.wait(10))
        start(two, other, "second conversation")
        self.assertEqual(completed(two)["status"], "completed")
        (self.workspace / "extra.png").write_bytes(base64.b64decode(PNG))
        one.call(
            "turn/steer",
            dict(threadId=sid, expectedTurnId=tid, input=[dict(type="text", text="steer OAK522"), dict(type="localImage", path="extra.png")]),
        )
        release.set()
        self.assertEqual(completed(one)["status"], "completed")
        self.assertIn(PNG_URL, str(self.server.requests[-1][2]["input"]))
        self.assertIn("steer OAK522", str(self.server.requests[-1][2]["input"]))
        waiting.clear()
        release.clear()
        self.server.steps.append(hold)
        tid = start(one, sid, "interrupt")
        self.assertTrue(waiting.wait(10))
        try:
            one.call("turn/interrupt", dict(threadId=sid, turnId=tid))
            self.assertEqual(completed(one)["status"], "interrupted")
            journal = self.root / "fh" / "sessions" / sid / "log" / "journal.jsonl"
            self.assertEqual(sum(json.loads(row)["kind"] == "interrupt"
                                 for row in journal.read_text().splitlines()), 1)
        finally:
            release.set()

    def test_interactive_schedule_draft_is_read_only_and_workspace_scoped(self):
        s = self.call("schedule_create", id=ident(), space=self.space, name="IT 뉴스", prompt="전날 뉴스",
                      repeat="daily", clock="10:00")
        other = ident()
        self.call("space", id=other, title="other")
        hidden = self.call("schedule_create", id=ident(), space=other, name="다른 공간", prompt="검토",
                           repeat="daily", clock="09:00")
        proposal = json.dumps(dict(op="pause", id=s["id"], rev=s["rev"]))
        self.turn("IT 뉴스 예약을 일시 정지해 줘", "```schedule\n" + proposal + "\n```")
        model_input = json.dumps(self.server.requests[-1][2])
        self.assertIn(s["id"], model_input)
        self.assertNotIn(hidden["id"], model_input)
        self.assertTrue(self.call("schedule_history", id=s["id"])["schedule"]["enabled"])

    def scheduled_turn(self, **fields):
        schedule = self.call("schedule_create", id=ident(), space=self.space, name="IT 뉴스",
                             prompt="전날 뉴스", repeat="daily", clock="10:00", **fields)
        run = self.call("schedule_run", id=schedule["id"], rev=schedule["rev"], request=ident())
        with transaction(self.db) as db:
            return db.execute("SELECT * FROM turns WHERE id=?", (run["turn"],)).fetchone()

    def run_with_log(self, *steps):
        turn = self.scheduled_turn()
        self.server.steps.extend(steps)
        execute(self.db, self.workspace.parent, turn)
        log = self.call("execution_log", chat=turn["chat"], id=turn["id"])
        self.assertEqual(log["state"], "completed")
        self.assertEqual(self.server.steps, [])
        return log

    def test_normal_chat_retains_compact_steps_without_collecting_execution_log(self):
        self.server.usage = {"input_tokens": 80, "output_tokens": 12}
        with patch("activity.log_details", side_effect=AssertionError("ordinary run logged")) as collect:
            receipt = self.turn("log test", ("echo hello",), "done")
            collect.assert_not_called()
        self.assertIn("hello", str(self.call("read", chat=self.chat, view="conversation")["turns"][0]["blocks"]))
        with transaction(self.db) as db:
            self.assertIsNone(db.execute("SELECT turn FROM execution_logs").fetchone())
        native = json.loads(next((self.root / "fh").rglob("host-turns.json")).read_text())
        for item in native["turns"][-1]["items"]:
            self.assertNotIn(item["type"], ("modelCall", "modelRetry"))
            self.assertFalse({"startedMs", "endedMs"} & item.keys())
        with self.assertRaises(Error):
            self.call("execution_log", chat=self.chat, id=receipt["id"])

    def test_old_phone_log_ignored_and_previous_ordinary_logs_inaccessible(self):
        fields = dict(chat=self.chat, id=ident())
        self.call("send", "phone", **fields, prompt="phone")
        runner = dict(**fields, runner=ident(), harness="freehand")
        self.call("claim", "phone", **runner)
        self.call("update", "phone", **runner, native=ident(), state="completed", answer="done",
                  runLog=[dict(index=0, command="echo example")])
        with transaction(self.db) as db:
            self.assertIsNone(db.execute("SELECT turn FROM execution_logs").fetchone())
            db.execute("INSERT INTO execution_logs VALUES(?,?)", (fields["id"], "[]"))
        for role in ("phone", "web"):
            with self.assertRaises(Error):
                self.call("execution_log", role, **fields)
        self.assertEqual(self.call("read", chat=self.chat)["turns"][0]["answer"], "done")

    def test_execution_log_records_actual_calls_and_bounded_output(self):
        self.server.usage = {"input_tokens": 80, "output_tokens": 12}
        log = self.run_with_log(("printf '%03000d' 0; exit 7",), "done")
        first, command, second = log["entries"]
        self.assertEqual(first["model"], "gpt-6.2-sol")
        self.assertEqual((first["inputTokens"], second["outputTokens"]), (80, 12))
        self.assertEqual(command["state"], "failed")
        self.assertEqual(command["exitCode"], 7)
        self.assertIn("exit 7", command["command"])
        self.assertEqual(len(command["result"]), 3000)
        self.assertLessEqual(first["endedMs"], command["startedMs"])
        self.assertLessEqual(command["endedMs"], second["startedMs"])
        self.assertEqual(len(self.run_with_log("done")["entries"]), 1)

    def test_execution_log_search_and_empty_reply_retry(self):
        search = dict(type="web_search_call", id=ident(), status="completed",
                      action=dict(type="search", query="fixture news"))
        log = self.run_with_log(search, "done")
        self.assertIn("fixture news", [r.get("result") for r in log["entries"]])
        retry, = [r for r in log["entries"] if r.get("kind")=="modelRetry"]
        self.assertEqual(retry["attempt"], 1)
        self.assertGreaterEqual(retry["waitMs"], 0)
        self.assertEqual(len([r for r in log["entries"] if r.get("kind")=="modelCall"]), 2)

    def test_scheduled_selected_tools_proxy_and_limits(self):
        turn = self.scheduled_turn(policy=dict(network="domains",domains=["api.example.org"],
                                   credentials=["sample"],calls=4,files="edit",directories=["reports"]))
        self.server.steps.extend([("fh-tools",),("fh-env other env",),
                                  ("test -n \"$HTTPS_PROXY\" && mkdir /output/reports && echo done > /output/reports/test",),
                                  "done"])
        execute(self.db, self.workspace.parent, turn)
        self.assertEqual((self.workspace/"reports/test").read_text().strip(),"done")
        inputs = str(self.server.requests[2][2]["input"])
        self.assertIn("credential_request",inputs)
        self.assertNotIn("install_skill", inputs)
        self.assertIn("허용되지 않은 인증정보",inputs)
        log = str(self.call("execution_log", chat=turn["chat"], id=turn["id"]))
        self.assertIn("허용되지 않은 인증정보",log)
        self.assertNotIn("fh-env other",log)
        turn = self.scheduled_turn(policy=dict(calls=2))
        self.server.steps.extend([("fh-tools",), ("fh-tools",)])
        execute(self.db, self.workspace.parent, turn)
        receipt, = self.call("read", chat=turn["chat"])["turns"]
        self.assertIn("2회",receipt["answer"])

    def test_scheduled_auth_expiry_and_call_limit(self):
        turn = self.scheduled_turn()
        self.server.steps.extend([("echo partial > /output/unfinished.html",), 401])
        execute(self.db, self.workspace.parent, turn)
        receipt, = self.call("read", chat=turn["chat"])["turns"]
        self.assertEqual(receipt["state"], "failed", receipt)
        self.assertIn("401", receipt["answer"])
        log = self.call("execution_log", chat=turn["chat"], id=turn["id"])
        self.assertEqual(log["entries"][-1]["state"], "failed")
        self.assertFalse((self.workspace / "unfinished.html").exists())
        self.assertFalse(list(self.root.glob(".schedule-*")))
        self.assertEqual(len(self.server.requests), 2)
        turn = self.scheduled_turn()
        self.server.steps.extend([("fh-delegate 'no'",)] * 16)
        execute(self.db, self.workspace.parent, turn)
        receipt, = self.call("read", chat=turn["chat"])["turns"]
        self.assertEqual(receipt["state"], "failed", receipt)
        self.assertIn("16회", receipt["answer"])
        self.assertEqual(len(self.server.requests), 18)

    def test_recover_finished_schedule_without_rerunning_or_overwriting(self):
        from ubuntu import schedule_stage
        turn = self.scheduled_turn()
        self.server.steps.append("완료")
        execute(self.db, self.workspace.parent, turn)
        stage = schedule_stage(self.workspace.parent, turn["id"])
        stage.mkdir()
        (stage / "report.html").write_text("second")
        (self.workspace / "report.html").write_text("first")
        with transaction(self.db) as db:
            db.execute("UPDATE turns SET state='running' WHERE id=?", (turn["id"],))
        reconcile(self.db, self.workspace.parent)
        reconcile(self.db, self.workspace.parent)
        receipt, = self.call("read", chat=turn["chat"])["turns"]
        self.assertEqual(receipt["state"], "completed", receipt)
        self.assertEqual([f["path"] for f in receipt["files"]], ["report (2).html"])
        self.assertIn("report (2).html", receipt["answer"])
        self.assertEqual((self.workspace / "report.html").read_text(), "first")
        self.assertEqual((self.workspace / "report (2).html").read_text(), "second")
        self.assertFalse(stage.exists())
        self.assertEqual(len(self.server.requests), 1)

    def test_scheduled_timeout_and_stop(self):
        for cancel in (False, True):
            turn = self.scheduled_turn()
            started = threading.Event()
            def command():
                started.set()
                return ("sleep 30",)
            self.server.steps.append(command)
            with patch("ubuntu.SCHEDULE_TIMEOUT", 10 if cancel else 3):
                worker = threading.Thread(target=execute, args=(self.db, self.workspace.parent, turn))
                worker.start()
                self.assertTrue(started.wait(6))
                if cancel:
                    self.call("cancel", chat=turn["chat"], id=turn["id"])
                worker.join(12)
                self.assertFalse(worker.is_alive())
            receipt, = self.call("read", chat=turn["chat"])["turns"]
            self.assertEqual(receipt["state"], "cancelled" if cancel else "failed", receipt)
            if not cancel:
                self.assertIn("시간 한도", receipt["answer"])
        self.assertEqual(len(self.server.requests), 2)

    def test_schedule_picks_workspace_and_archives_html_via_web_queue(self):
        import time
        from datetime import datetime, timedelta
        from zoneinfo import ZoneInfo
        from server import run_web_queue

        now = datetime.now(ZoneInfo("Asia/Seoul"))
        slot = now.replace(hour=10, minute=0, second=0, microsecond=0)
        if slot > now:
            slot -= timedelta(days=1)
        yesterday = (slot.date() - timedelta(days=1)).isoformat()
        key = ident()
        for path, data in {
            "source.txt": "fixture news",
            "skills/news/SKILL.md": "cite sources",
            "template.html": '<h1>%s</h1><a href="https://example.org/news">원문</a>',
            "shared-results/prior/news.html": "older",
            ".config/gh/hosts.yml": "test-only",
        }.items():
            file = self.workspace / path
            file.parent.mkdir(exist_ok=True, parents=True)
            file.write_text(data)
        with patch("store.time.time", return_value=slot.timestamp() - 60):
            self.call("schedule_create", id=key, space=self.space, name="IT 뉴스", prompt="전날 소식을 HTML로 저장",
                      repeat="daily", zone="Asia/Seoul", clock="10:00")

        def write_report():
            dest = "/output/뉴스"
            return ("set -e; test ! -e .config/gh/hosts.yml; test ! -w source.txt; "
                    "test ! -w shared-results/prior/news.html; test ! -w .; "
                    "test -z \"$HTTPS_PROXY\"; grep -q 'cite sources' skills/news/SKILL.md; "
                    "grep -q older shared-results/prior/news.html; "
                    f'mkdir -p {dest}; printf "$(cat template.html)" "$(cat source.txt)" > {dest}/news.html',)

        self.server.steps.extend([("fh-env SAMPLE env",), ("fh-delegate 'no'",),
                                  write_report, "보고서를 저장했습니다."])
        stop = threading.Event()
        worker = threading.Thread(target=run_web_queue, args=(self.db, self.workspace.parent, stop), daemon=True)
        worker.start()
        try:
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                runs = self.call("schedule_history", id=key)["runs"]
                if runs and runs[0]["state"] not in ("queued", "running"):
                    break
                time.sleep(0.1)
            run, = runs
            self.assertEqual(run["state"], "completed", run)
            self.assertEqual(run["due"], int(slot.timestamp()))
            self.assertEqual(len(self.server.requests), 4)
            self.assertNotIn("fh-chat-input", self.server.requests[0][2]["instructions"])
            self.assertNotIn("only propose a draft", str(self.server.requests[0][2]))
            self.assertIn({"type": "web_search"}, self.server.requests[0][2]["tools"])
            self.assertIn("only offline bash", str(self.server.requests[2][2]["input"]))
            self.assertIn(yesterday, str(self.server.requests[0][2]["input"]))
            self.assertTrue(run["summary"].startswith("보고서를 저장했습니다."))
            self.assertEqual([c["id"] for c in self.call("list")["chats"]], [self.chat])
            with transaction(self.db) as db:
                file, = db.execute("""SELECT f.* FROM file_versions f JOIN turn_files a ON f.id=a.file
                                      WHERE a.turn=?""", (run["turn"],))
            self.assertEqual(file["path"], "뉴스/news.html")
            self.assertTrue((self.workspace / file["path"]).is_file())
            self.assertFalse((self.workspace / "shared-results" / run["turn"]).exists())
            log = self.call("execution_log", chat=run["chat"], id=run["turn"])
            self.assertIn(yesterday, log["prompt"])
            self.assertEqual(log["files"][0]["path"], file["path"])
            self.assertFalse(log["files"][0]["input"])
            self.assertEqual(len([r for r in log["entries"] if r.get("kind")=="modelCall"]), 4)
            self.assertEqual((self.root / "file-objects" / file["hash"]).read_text(),
                             '<h1>fixture news</h1><a href="https://example.org/news">원문</a>')
        finally:
            stop.set()
            worker.join(10)
            self.assertFalse(worker.is_alive())
        self.assertFalse(list(self.root.glob(".schedule-*")))

    def test_cloud_tool_selection_and_saved_artifact(self):
        image = {
            "type": "image_generation_call",
            "id": ident(),
            "status": "completed",
            "result": "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZQmcAAAAASUVORK5CYII=",
        }
        # Hosted tools can finish without a text item. FreeHand then requests the final text.
        r = self.turn("make a fixture image", ("fh-enable image_generation",), image, "image ready")
        self.assertIn({"type": "image_generation"}, self.server.requests[1][2]["tools"])
        images = list(self.workspace.glob("*.png"))
        self.assertEqual(len(images), 1)
        self.assertFalse((self.workspace / "shared-results").exists())
        with transaction(self.db) as db:
            self.assertEqual(db.execute("SELECT path FROM file_versions JOIN turn_files ON file=id WHERE turn=?", (r["id"],)).fetchone()[0], images[0].name)
        self.assertIn(images[0].name, str(self.server.requests[-1][2]["input"]))
        self.assertNotIn(image["result"], str(self.server.requests[-1][2]["input"]))

    def test_delegated_analysis(self):
        receipt = self.turn(
            "delegate a wording review",
            ("fh-delegate 'Review the phrase oak leaf'",),
            "specialist wording suggestion",
            "accepted wording",
        )
        self.assertEqual(self.server.requests[1][2]["tools"], [])
        self.assertIn("specialist wording suggestion", str(self.server.requests[2][2]["input"]))
        self.assertEqual(receipt["answer"], "accepted wording")

    def test_browser_lifetime_covers_model_wait_without_claim(self):
        import browser_access
        token=self.root/"browser-present"
        token.touch()
        with patch.object(browser_access,"TOKEN",token), patch.object(browser_access,"remote") as remote:
            def waiting():
                self.assertEqual(remote.call_count,1)
                self.assertEqual(remote.call_args.args[0]["op"],"protect")
                return "done"
            receipt=self.turn("no browser tool required",waiting)
            self.assertEqual([call.args[0] for call in remote.call_args_list],[
                {"op":"protect","chat":self.chat,"turn":receipt["id"]},
                {"op":"finish","turn":receipt["id"]}])
            remote.reset_mock()
            self.run_with_log("scheduled")
            remote.assert_not_called()
            turn = self.scheduled_turn(policy=dict(network="internet", browser=True))
            self.server.steps.extend([("fh-tools",), "done"])
            execute(self.db, self.workspace.parent, turn)
            self.assertEqual([call.args[0]["op"] for call in remote.call_args_list], ["protect","finish"])
            self.assertIn("browser", str(self.server.requests[-1][2]["input"]))
            remote.reset_mock()
            remote.side_effect=Error(503,"offline")
            self.turn("unavailable browser must not block the model","done")
            self.assertEqual(remote.call_count,2)

    def test_chat_key_browser_origin_and_receipts(self):
        import browser_access
        key = "abc-" + uuid.uuid4().hex + "-xyz"
        typed = []
        class Service(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                result = {"lease":"fixture", "tab":"one"}
                if data["op"] == "tabs":
                    result["tabs"] = [{"id":"one", "url":"https://example.org/settings"}]
                if data["op"] == "text":
                    typed.append(data["text"])
                    result["echo"] = data["text"]
                self.send_response(200)
                self.end_headers()
                self.wfile.write(json.dumps(result).encode())

        server = ThreadingHTTPServer(("127.0.0.1",8781),Service)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        token = self.root/"browser-present"
        token.touch()
        with patch.object(browser_access, "TOKEN", token), patch.object(browser_access,"remote"):
            self.turn("Use this key in my example.org API field: " + key,
                      ("fh-chat-input @chat:abc...xyz https://example.org.invalid",),
                      ("fh-chat-input @chat:abc...xyz https://example.org",), "done")
        self.assertEqual(typed,[key])
        log = json.loads(next((self.root/"fh").rglob("host-turns.json")).read_text())
        tools = [i for i in log["turns"][0]["items"] if i["type"]=="mcpToolCall"]
        self.assertEqual([i["status"] for i in tools],["failed","completed"])
        self.assertNotIn(key,str(tools))
        self.assertIn("[redacted]",str(tools))
        self.assertNotIn(key,str([i for i in self.server.requests[-1][2]["input"] if i.get("role")!="user"]))

    def test_browser_frame_and_credential_metadata(self):
        import browser_access

        calls = []

        class Service(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                calls.append(data)
                result = {"lease": "fixture", "tab": "tab-one"}
                if data.get("op") == "frame":
                    result["image"] = "ZmFrZQ=="
                if data.get("action") == "credential_list":
                    result = {"credentials": [{"name": "fixture-metadata"}]}
                self.send_response(200)
                self.end_headers()
                self.wfile.write(json.dumps(result).encode())

        for port in (8781, 8782):
            server = ThreadingHTTPServer(("127.0.0.1", port), Service)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)
        token = self.root / "browser-config-present"
        token.touch()
        with patch.object(browser_access, "TOKEN", token), patch.object(browser_access,"remote"):
            self.turn(
                "inspect my browser and list credential names",
                ("fh-call browser " + shlex.quote(json.dumps(dict(op="frame"))),),
                ("fh-call credential_list '{}'",),
                "checked",
            )
        parts = next(
            i["output"]
            for i in self.server.requests[1][2]["input"]
            if i.get("type") == "function_call_output"
        )
        self.assertEqual(parts[-1], {"type": "input_image", "image_url": "data:image/jpeg;base64,ZmFrZQ=="})
        self.assertIn("fixture-metadata", str(self.server.requests[-1][2]["input"]))
        self.assertEqual(len(set((c["turn"], c["runner"]) for c in calls)), 1)
