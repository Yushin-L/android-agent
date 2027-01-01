"""Exercise the actual fh-call handler against a fake Android callback without a model or device."""
from types import SimpleNamespace
from unittest.mock import Mock
from engine import HostAgent

frame = {"type": "image", "mimeType": "image/jpeg", "data": "bTIx"}
session = Mock()
session.host.request.return_value = {
    "success": True,
    "contentItems": [{"type": "inputText", "text": '{"frame":12}'}, frame],
}
agent = SimpleNamespace(routes={}, session=session, turn="turn", _check_cancel=lambda: None)
parts = HostAgent.host_tool(agent, "device_execute", {"capability": "android.computer", "operation": "observe",
                                                       "arguments": {}})
assert parts[1] == {"type": "input_image", "image_url": "data:image/jpeg;base64,bTIx"}
assert "bTIx" not in parts[0]["text"]
record = session.item.call_args.args[1]
assert "bTIx" not in str(record)
assert record["contentItems"][1] == {"type": "image", "mimeType": "image/jpeg"}
assert frame["data"] == "bTIx"
print("PASS approved frame reaches model input and image bytes are omitted from tool events")
