"""One-time import of visible messages and durable completion events from local rollout JSONL."""

import json
import os
import uuid
from pathlib import Path


def read(sid, cwd=None):
    home = Path(os.environ.get("LEGACY_SESSION_HOME") or Path.home() / ".codex")
    for directory in ("sessions", "archived_sessions"):
        for path in (home / directory).rglob(f"rollout-*-{sid}.jsonl"):
            if not path.resolve().is_relative_to((home / directory).resolve()):
                continue
            with path.open(encoding="utf-8") as source:
                meta = json.loads(next(source))
                data = meta["payload"]
                if meta["type"] != "session_meta" or data.get("id") != sid:
                    continue
                root = Path(data["cwd"]).resolve()
                if cwd and cwd != root:
                    raise ValueError("Workspace mismatch")
                return root, collect(source)
    raise ValueError("Missing historical session")


def collect(source):
    turns = []
    active = None
    for line in source:
        if not line.endswith("\n"):
            break  # A torn write is never proof of completion.
        record = json.loads(line)
        payload = record.get("payload") or {}
        kind = payload.get("type")
        if record["type"] == "turn_context" or (record["type"] == "event_msg" and kind == "task_started"):
            tid = payload.get("turn_id")
            if tid and (not active or active["id"] != tid):
                active = {"id": tid, "status": "unknown", "items": []}
                turns.append(active)
        if not active:
            continue
        if record["type"] == "response_item" and kind == "message":
            role = payload.get("role")
            if role not in ("user", "assistant"):
                continue
            texts = [
                part["text"]
                for part in payload.get("content", [])
                if part.get("type") in ("input_text", "output_text") and isinstance(part.get("text"), str)
            ]
            if not texts:
                continue
            item = {"id": str(uuid.uuid4())}
            if role == "user":
                item.update(type="userMessage", content=[{"type": "text", "text": text} for text in texts])
            else:
                item.update(type="agentMessage", text="\n".join(texts))
            active["items"].append(item)
        if record["type"] == "event_msg" and payload.get("turn_id") == active["id"]:
            if kind == "task_complete":
                active["status"] = "completed"
            elif kind == "turn_aborted":
                active["status"] = "interrupted"
    return turns
