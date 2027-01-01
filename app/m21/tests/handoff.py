"""Drive the packaged FreeHand loop with streamed model fixtures and Android callbacks."""
import base64
from contextlib import redirect_stderr
import io
import json
import sys
import tempfile
from pathlib import Path
from unittest.mock import Mock, patch
from zipfile import ZipFile


def stream(agent, items, status="completed"):
    lines = []
    for index, item in enumerate(items):
        event = {"type":"response.output_item.done", "output_index":index, "item":item}
        # A replayed stream event must not deliver two taps.
        lines.extend([b"data: " + json.dumps(event).encode(), b""] * 2)
    lines.extend([b"data: " + json.dumps({"type":"response." + status, "response":{"status":status}}).encode(), b""])
    return read_stream(lines, agent.stream_event)


def test_case(root, case):
    host = Mock(root=root, android=True, fixture="")
    session = Conversation(host, "lab-" + case, root, {
        "dynamicTools": [{"name": name} for name in ("device_capabilities", "device_execute", "other")],
        "model": "test", "chromeHandoff": True,
    }, [])
    calls, bodies, frames = [], [], []
    actions = [("chrome_tap", {"frame":17,"x":320,"y":65}),
               ("chrome_type", {"frame":18,"text":"naver.com"}),
               ("chrome_enter", {"frame":19}),
               ("chrome_scroll", {"frame":20,"direction":"down"}),
               ("chrome_observe", {})]

    def callback(method, params, agent):
        assert method == "item/tool/call" and params["turnId"] == turn["id"]
        args = params["arguments"]
        assert args["capability"] == "android.computer"
        if params["tool"] == "device_capabilities":
            calls.append("discover")
            result = {"status":"read", "capabilities":[
                {"id":"android.computer", "status":"unavailable" if case == "hidden" else "ready"}]}
            return {"success":True, "contentItems":[{"type":"inputText","text":json.dumps(result)}]}
        assert params["tool"] == "device_execute"
        op = args["operation"]
        calls.append(op)
        if op != "observe":
            assert op == ["tap", "input", "enter", "scroll"][len(frames)-1]
            assert args["arguments"] == actions[len(frames)-1][1]
            if case == "input_denied":
                return {"success":False, "contentItems":[]}
            status = ({"status":"input_not_sent", "reason":"FRAME_CHANGED"} if case=="changed"
                      else {"status":"input_sent"})
            return {"success":True, "contentItems":[{"type":"inputText","text":json.dumps(status)}]}
        assert args["arguments"] == {}
        if case == "cancel":
            agent.cancel()
        number = 17 + len(frames)
        jpeg = base64.b64encode(b"\xff\xd8fixture" + bytes([number]) + b"\xff\xd9").decode()
        frames.append(jpeg)
        parts = [{"type":"inputText", "text":json.dumps({"status":"read","frame":number})}]
        if case != "missing":
            parts.append({"type":"image","mimeType":"image/jpeg","data":"YmFk" if case=="invalid" else jpeg})
        return {"success":case!="denied" and not (case=="result_denied" and number>17), "contentItems":parts}

    def model(agent):
        body = agent.provider.body(agent, True)
        index = len(bodies)
        bodies.append(body)
        assert index <= len(actions)
        if case == "navigate" and index<len(actions) or index==0 and case in single:
            name, args = actions[index]
            if case == "shell":
                name, args = "bash", {"command":"echo unwanted"}
            elif case == "stale":
                args = dict(args, frame=16)
            elif case == "badpoint":
                args = dict(args, x=720)
            elif case == "extra":
                args = dict(args, display=0)
            fn = {"type":"function_call", "name":name, "namespace":"freehand",
                  "arguments":json.dumps(args), "call_id":f"call_{index}", "id":f"fn_{index}"}
            items = [fn, dict(fn, call_id="second", id="second")] if case=="parallel" else [fn]
            return stream(agent, items, "incomplete" if case=="partial" else "completed")
        return stream(agent, [{"type":"message","role":"assistant","id":"final",
                               "content":[{"type":"output_text","text":"done"}]}])

    host.request.side_effect = callback
    question = "네이버 열어 줘" if case=="navigate" else "지금 무엇이 보여?"
    turn, run = session.begin({"input":[{"type":"text","text":question}]}, False)
    errors = io.StringIO()
    with patch.object(ChromeAgent,"call_model",model), redirect_stderr(errors):
        run()
    expected = ["discover"] + ([] if case=="hidden" else ["observe"])
    if case=="navigate":
        expected += ["tap","observe","input","observe","enter","observe","scroll","observe","observe"]
    if case in ("changed","result_denied","input_denied"):
        expected += ["tap"] if case=="input_denied" else ["tap","observe"]
    assert calls == expected, (case, calls, errors.getvalue())
    assert all(data not in session.ledger.read_text() for data in frames)
    if case in blocked:
        assert not bodies and turn["status"] in ("failed","interrupted"), case
        return
    assert turn["status"]=="completed", (case, turn["status"], errors.getvalue())
    assert len(bodies)==(6 if case=="navigate" else 2 if case in single else 1), case
    first = bodies[0]
    user, = [msg for msg in first["input"] if msg.get("role")=="user"]
    text, image = user["content"]
    assert question in text["text"] and "frame 17" in text["text"]
    assert image["image_url"]=="data:image/jpeg;base64,"+frames[0]
    assert "android.computer" in first["instructions"] and "bash" not in first["instructions"]
    namespace, = first["tools"]
    assert namespace["name"]=="freehand" and first["parallel_tool_calls"] is False
    assert {tool["name"] for tool in namespace["tools"]} == {name for name,_ in actions}
    if case in ("input_denied","result_denied"):
        assert not bodies[1]["tools"] and frames[-1] not in str(bodies[1]["input"][-1])
    if case in ("navigate","changed"):
        for i, body in enumerate(bodies[1:]):
            fn = [it for it in body["input"] if it.get("type")=="function_call"][-1]
            result = [it for it in body["input"] if it.get("type")=="function_call_output"][-1]
            assert fn["name"]==actions[i][0] and fn["call_id"]==result["call_id"]==f"call_{i}"
            note, image = result["output"]
            assert ("NOT sent" in note["text"]) == (case=="changed")
            assert f"frame {18+i}" in note["text"]
            assert image["image_url"]=="data:image/jpeg;base64,"+frames[i+1]


with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    with ZipFile("build/assets/freehand-runtime.zip") as runtime:
        for name in runtime.namelist():
            if name.startswith("host/"):
                runtime.extract(name, root)
    sys.path.insert(0, str(root / "host"))
    from host import Conversation, HostAgent
    from m21_handoff import ChromeAgent
    from upstream.providers import read_stream

    assert HostAgent is not ChromeAgent
    for name, android, options in (("ordinary",True,{}), ("web",False,{"chromeHandoff":True})):
        normal = Conversation(Mock(root=root,android=android),name,root,options,[])
        normal.begin({"input":[]},False)
        assert type(normal.active) is HostAgent
    for name, options in (("scheduled",{"scheduled":True}), ("compact",{})):
        invalid = Conversation(Mock(root=root,android=True),name,root,dict(options,chromeHandoff=True),[])
        try:
            invalid.begin({"input":[]},name=="compact")
            raise AssertionError("Unexpected Chrome session")
        except ValueError:
            pass
    blocked = ("hidden","denied","missing","invalid","cancel")
    single = ("input_denied","result_denied","changed","stale","badpoint","extra","parallel","partial","shell")
    for case in ("approved","navigate",*blocked,*single):
        test_case(root, case)
    print("PASS packaged FreeHand loop, typed tools, streamed calls, approved result images, rejection, no replay")
