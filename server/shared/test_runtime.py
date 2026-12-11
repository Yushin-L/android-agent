"""Opt-in real Codex stdio integration against a local deterministic Responses provider."""
import json
import os
import shutil
import tempfile
import time
import concurrent.futures
import threading
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

from store import Error, dispatch, initialize, rotate, transaction
from ubuntu import execute, read_models


class Provider(BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass
    def do_POST(self):
        body=self.rfile.read(int(self.headers["Content-Length"]))
        if self.headers.get("Content-Encoding")=="zstd":
            import subprocess
            body=subprocess.check_output(["zstd","-dc"],input=body)
        self.server.inputs.append(body)
        answer="apples and pears" if len(self.server.inputs)==1 else "phone verified pears"
        msg={"id":"msg_1","type":"message","role":"assistant","content":[]}
        rid="resp_"+uuid.uuid4().hex
        self.send_response(200)
        self.send_header("Content-Type","text/event-stream")
        self.end_headers()
        events=[
            {"type":"response.created","response":{"id":rid}},
            {"type":"response.output_item.added","output_index":0,"item":msg},
            {"type":"response.output_text.delta","item_id":"msg_1","output_index":0,"content_index":0,"delta":answer},
            {"type":"response.output_item.done","output_index":0,"item":dict(msg,content=[{"type":"output_text","text":answer}])},
            {"type":"response.completed","response":{"id":rid,"status":"completed","output":[]}}]
        if getattr(self.server,"ask_intent",False):
            self.server.ask_intent=False
            call={"type":"function_call","id":"fc_intent","call_id":"intent_1","namespace":"mcp__paired_phone","name":"android_intent","arguments":json.dumps({"kind":"launch_app","packageName":"org.example.test"})}
            if self.server.code_mode:
                call={"type":"custom_tool_call","id":"fc_intent","call_id":"intent_1","name":"exec",
                      "input":"const t=ALL_TOOLS.find(t=>t.name.includes('paired_phone') && t.name.endsWith('android_intent')); text(await tools[t.name]({kind:'start_activity',action:'android.intent.action.VIEW',data:'geo:0,0?q=Seoul'}));"}
            events=[events[0],{"type":"response.output_item.done","output_index":0,"item":call},events[-1]]
        for event in events:
            self.wfile.write(("data: "+json.dumps(event)+"\n\n").encode())
        self.wfile.flush()


@unittest.skipUnless(os.getenv("SHARED_CODEX_TEST"),"set SHARED_CODEX_TEST=1 to use the installed Codex CLI")
class Runtime(unittest.TestCase):
    def setUp(self):
        harness = patch.dict(os.environ, {"ANDROID_AGENT_HARNESS":"codex"})
        harness.start()
        self.addCleanup(harness.stop)

    def test_queue_runs_three_chats_in_one_workspace(self):
        from server import run_web_queue

        release=threading.Event()
        arrived=threading.Barrier(4,timeout=30)
        class SlowProvider(Provider):
            def do_POST(self):
                arrived.wait()
                release.wait(45)
                try:
                    super().do_POST()
                except (BrokenPipeError, ConnectionResetError):
                    pass

        provider=ThreadingHTTPServer(("127.0.0.1",0),SlowProvider)
        provider.inputs=[]
        threading.Thread(target=provider.serve_forever,daemon=True).start()
        self.addCleanup(provider.server_close)
        self.addCleanup(provider.shutdown)
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            home=root/"codex"
            home.mkdir()
            profile=Path(__file__).with_name("permissions.toml").read_text()
            (home/"config.toml").write_text(f'''model="gpt-5.4"
model_provider="fixture"
{profile}
[model_providers.fixture]
name="fixture"
base_url="http://127.0.0.1:{provider.server_port}/v1"
wire_api="responses"
requires_openai_auth=false
request_max_retries=0
stream_max_retries=0
supports_websockets=false
''')
            db_path=root/"db"
            initialize(db_path)
            def call(action,**fields):
                with transaction(db_path) as db:
                    return dispatch(db,"web",dict(action=action,**fields))
            space=str(uuid.uuid4())
            call("space",id=space,title="same workspace")
            chats=[]
            for i in range(3):
                chat=str(uuid.uuid4())
                call("chat",id=chat,space=space,title=str(i))
                chats.append(call("send",chat=chat,id=str(uuid.uuid4()),prompt=str(i)))
            def states():
                with transaction(db_path) as db:
                    return [tuple(r) for r in db.execute("SELECT state,native FROM turns ORDER BY seq")]
            def await_states(expected):
                deadline=time.monotonic()+30
                while time.monotonic()<deadline:
                    rows=states()
                    if all(native for _,native in rows) and [s for s,_ in rows]==expected:
                        return rows
                    time.sleep(.1)
                self.fail(f"expected {expected}, saw {states()}")

            stop=threading.Event()
            with patch.dict(os.environ,{"CODEX_HOME":str(home),"HOME":folder,"SHARED_PERMISSION_PROFILE":"shared"}):
                worker=threading.Thread(target=run_web_queue,args=(db_path,root/"workspaces",stop),daemon=True)
                worker.start()
                try:
                    rows=await_states(["running"]*3)
                    self.assertEqual(len({native for _,native in rows}),3)
                    arrived.wait()  # Three simultaneous model requests reached the fixture.
                    call("cancel",chat=chats[0]["chat"],id=chats[0]["id"])
                    await_states(["cancelled","running","running"])
                    release.set()
                    await_states(["cancelled","completed","completed"])
                finally:
                    release.set()
                    stop.set()
                    worker.join(15)
                    self.assertFalse(worker.is_alive())

    def test_real_codex_reopens_after_phone_turn(self):
        self.check_phone_tool(code_mode=False)

    def test_code_mode_host_discovers_and_executes_phone_tool(self):
        self.check_phone_tool(code_mode=True)

    def check_phone_tool(self, code_mode):
        server=ThreadingHTTPServer(("127.0.0.1",0),Provider)
        server.inputs=[]
        server.code_mode=code_mode
        threading.Thread(target=server.serve_forever,daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            private=root/"codex"
            private.mkdir()
            (private/"config.toml").write_text(f'''model="gpt-5.4"
model_provider="fixture"
[model_providers.fixture]
name="fixture"
base_url="http://127.0.0.1:{server.server_port}/v1"
wire_api="responses"
requires_openai_auth=false
request_max_retries=0
stream_max_retries=0
supports_websockets=false
''')
            with (private/"config.toml").open("a") as config:
                permissions = Path(__file__).with_name("permissions.toml").read_text().split("\n",1)[1]
                if code_mode:
                    permissions = permissions.replace("[features]", "[features]\ncode_mode=true\ncode_mode_host=true")
                config.write("\n"+permissions)
            path=root/"db"
            initialize(path)
            def call(action,role="web",**kwargs):
                with transaction(path) as db:return dispatch(db,role,dict(action=action,**kwargs),True)
            space,chat=[str(uuid.uuid4()) for _ in range(2)]
            call("space",id=space,title="test")
            call("chat",id=chat,space=space,title="test")
            binary=shutil.which("codex")
            env={"ANDROID_AGENT_HARNESS":"codex","HOME":folder,"CODEX_HOME":str(private),"PATH":str(Path(binary).parent)+":/usr/bin:/bin"}
            if os.getenv("SHARED_PERMISSION_PROFILE"):
                env["SHARED_PERMISSION_PROFILE"]=os.environ["SHARED_PERMISSION_PROFILE"]
            with patch.dict(os.environ,env,clear=True):
                catalog=read_models()
                default=next(m for m in catalog if m["default"])
                selected=next(m for m in catalog if not m["default"] and "high" in m["efforts"])
                effort="high"
                with transaction(path) as db:
                    db.execute("INSERT INTO web_model_settings VALUES(?,?,?)",(space,selected["id"],effort))
                workspace=root/"work"/space
                workspace.mkdir(parents=True)
                (workspace/"AGENTS.md").write_text("Workspace role fixture ELM459. For weekly reviews read skills/weekly/SKILL.md.")
                turn=call("send",chat=chat,id=str(uuid.uuid4()),prompt="list two")
                with transaction(path) as db:
                    db.execute("UPDATE web_model_settings SET model='',effort='' WHERE space=?",(space,))
                execute(path,root/"work",turn)
                first=call("read",chat=chat)["turns"][-1]
                self.assertEqual((first["state"],first["answer"]),("completed","apples and pears"))
                first_request=json.loads(server.inputs[0])
                self.assertIn(b"ELM459",server.inputs[0])
                self.assertIn(b"skills/<name>/SKILL.md",server.inputs[0])
                self.assertEqual(first_request["model"],selected["id"])
                self.assertEqual(first_request["reasoning"]["effort"],effort)
                args=dict(chat=chat,id=str(uuid.uuid4()))
                call("send","phone",**args,prompt="verify second")
                args["runner"]=str(uuid.uuid4())
                history=call("claim","phone",**args)["history"]
                self.assertEqual(history[0]["answer"],"apples and pears")
                call("bind","phone",**args,session=str(uuid.uuid4()))
                call("update","phone",**args,state="completed",answer="phone receipt PEAR123",native="t2")
                compact=call("send",chat=chat,id=str(uuid.uuid4()),prompt="/compact")
                execute(path,root/"work",compact)
                receipt=call("read",chat=chat)["turns"][-1]
                self.assertEqual((receipt["state"],receipt["answer"]),("completed","대화 문맥을 압축했습니다."))
                after_compact=len(server.inputs)
                turn=call("send",chat=chat,id=str(uuid.uuid4()),prompt="report on previous check")
                execute(path,root/"work",turn)
                self.assertEqual(call("read",chat=chat)["turns"][-1]["state"],"completed")
                resumed=json.loads(server.inputs[-1])
                self.assertEqual(resumed["model"],default["id"])
                self.assertEqual(resumed["reasoning"]["effort"],default["defaultEffort"])
                self.assertIn(b"skills/<name>/SKILL.md",server.inputs[-1])
                self.assertIn(b"PEAR123",server.inputs[-1])
                self.assertEqual(len(server.inputs),after_compact+1)

                # Request the phone tool on a resumed Ubuntu session, with a simulated phone.
                with transaction(path) as db:
                    rotate(db,"phone")
                server.ask_intent=True
                turn=call("send",chat=chat,id=str(uuid.uuid4()),prompt="open on my phone")
                scope=dict(chat=chat,id=turn["id"])
                with concurrent.futures.ThreadPoolExecutor() as pool:
                    future=pool.submit(execute,path,root/"work",turn)
                    deadline=time.monotonic()+12
                    while not call("inbox","phone",intents=True)["turns"]:
                        if future.done() or time.monotonic()>deadline:
                            if not future.done():
                                call("cancel",**scope)
                            self.fail("phone request missing")
                        time.sleep(.1)
                    scope["request"]=call("inbox","phone",intents=True)["turns"][0]["intentRequest"]
                    reviewed=call("intent_review","phone",**scope)["intent"]
                    self.assertEqual(reviewed["kind"],"start_activity" if code_mode else "launch_app")
                    with self.assertRaises(Error):
                        call("intent_receipt","phone",**scope,outcome="dispatched")
                    with self.assertRaises(Error):
                        call("intent_allow","web",**scope)
                    call("intent_notice","phone",**scope)
                    call("intent_allow","phone",**scope)
                    with self.assertRaises(Error):call("intent_allow","phone",**scope)
                    call("intent_receipt","phone",**scope,outcome="dispatched")
                    future.result(timeout=10)
                self.assertEqual(call("read",chat=chat)["turns"][-1]["intentState"],"dispatched")
                visible=call("read",chat=chat,view="conversation")["turns"][-1]
                results=[s for b in visible["blocks"] for s in b.get("steps",[])]
                self.assertTrue(any("dispatch_only" in step["result"] for step in results))
                inputs=json.loads(server.inputs[-1])["input"]
                output_type="custom_tool_call_output" if code_mode else "function_call_output"
                self.assertTrue(any(x.get("type")==output_type and "dispatch_only" in str(x["output"]) for x in inputs))
