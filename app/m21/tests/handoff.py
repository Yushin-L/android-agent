"""Exercise the packaged conversation and first Responses body offline, with Android callbacks stubbed."""
import base64
from contextlib import redirect_stderr
import io
import json
import sys
import tempfile
from pathlib import Path
from unittest.mock import Mock, patch
from zipfile import ZipFile


def test_case(root, case):
    host = Mock(root=root, android=True, fixture="")
    session = Conversation(host, "lab-" + case, root, {
        "dynamicTools": [{"name": name} for name in ("device_capabilities", "device_execute", "other")],
        "model": "test",
    }, [])
    jpeg = base64.b64encode(b"\xff\xd8test-data-only\xff\xd9").decode()
    frame = {"type": "image", "mimeType": "image/jpeg", "data": jpeg}
    calls = []
    bodies = []

    def callback(method, params, agent):
        assert method == "item/tool/call" and params["turnId"] == turn["id"]
        args = params["arguments"]
        assert args["capability"] == "android.computer"
        calls.append(params["tool"])
        if params["tool"] == "device_capabilities":
            result = {"status": "read", "capabilities": [
                {"id": "android.computer", "status": "unavailable" if case == "hidden" else "ready"}]}
            return {"success": True, "contentItems": [{"type": "inputText", "text": json.dumps(result)}]}
        if case == "navigate" and len(calls) in (3, 5):
            if len(calls)==3:
                assert args["operation"] == "tap" and args["arguments"] == {"frame":17,"x":320,"y":65}
            else:
                assert args["operation"] == "input" and args["arguments"] == {"frame":18,"text":"naver.com"}
            return {"success": True, "contentItems": [{"type": "inputText", "text": '{"status":"input_sent"}'}]}
        assert args["operation"] == "observe" and args["arguments"] == {}
        if case == "cancel":
            agent.cancel()
        parts = [{"type": "inputText", "text": '{"status":"read","frame":17}'}]
        if case == "navigate" and len(calls)==4:
            parts[0]["text"] = '{"status":"read","frame":18}'
        if case != "missing":
            parts.append(dict(frame, data="YmFk" if case == "invalid" else jpeg))
        return {"success": case != "denied", "contentItems": parts}

    def fake_turn(agent, **kwargs):
        bodies.append(agent.provider.body(agent, True))
        if case == "navigate":
            def command(name, **arguments):
                params = {"capability":"android.computer", "operation":name, "arguments":arguments}
                cmd = "fh-call device_execute '" + json.dumps(params) + "'"
                return agent.tool_bash({"command": cmd}, 1)

            assert "input_sent" in command("tap",frame=17,x=320,y=65)
            parts = command("observe")
            assert parts[1]["type"] == "input_image" and "18" in parts[0]["text"]
            assert "input_sent" in command("input",frame=18,text="naver.com")
            assert "Not run" in agent.tool_bash({"command": "fh-call unrelated '{}'"}, 1)
            assert "Not run" in agent.tool_bash({"command": "echo test"}, 1)
        return "done", "ok"

    host.request.side_effect = callback
    question = "네이버 열어 줘" if case=="navigate" else "지금 무엇이 보여?"
    turn, run = session.begin({"input": [{"type": "text", "text": question}]}, False)
    with patch.object(ChromeAgent, "run_turn", fake_turn), redirect_stderr(io.StringIO()):
        run()
    count = {"hidden":0, "navigate":4}.get(case,1)
    assert calls == ["device_capabilities"] + ["device_execute"] * count, (case, calls)
    assert jpeg not in session.ledger.read_text()
    if case in ("approved","navigate"):
        assert turn["status"] == "completed" and len(bodies) == 1, (turn["status"], len(bodies))
        user, = [msg for msg in bodies[0]["input"] if msg.get("role") == "user"]
        text, image = user["content"]
        assert question in text["text"] and "frame 17" in text["text"]
        assert image == {"type": "input_image", "image_url": "data:image/jpeg;base64," + jpeg}
        assert "android.computer" in bodies[0]["instructions"]
    else:
        assert not bodies and turn["status"] in ("failed", "interrupted"), (case, turn["status"])


with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    with ZipFile("build/assets/freehand-runtime.zip") as runtime:
        for name in runtime.namelist():
            if name.startswith("host/"):
                runtime.extract(name, root)
    sys.path.insert(0, str(root / "host"))
    from host import Conversation, HostAgent
    from m21_handoff import ChromeAgent

    assert HostAgent is ChromeAgent
    for case in ("approved", "navigate", "hidden", "denied", "missing", "invalid", "cancel"):
        test_case(root, case)
    print("PASS packaged Chrome handoff, first multimodal request, manual tool simulation, missing/denied/invalid/cancelled, ledger redaction")
