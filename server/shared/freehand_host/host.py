"""App-facing JSONL adapter. Only FreeHand submits model turns; the utility process handles platform services."""

import json
import os
import sys
import threading
import time
from concurrent.futures import Future, TimeoutError as FutureTimeout
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

import catalog
from engine import (
    Cancelled,
    HOST_GUIDE,
    PROMPT,
    HostAgent,
    checked_input,
    workspace_file,
    unique,
    write_json,
)
from wire import Peer


class Conversation:
    def __init__(self, host, sid, cwd, options, saved):
        self.host, self.id, self.cwd, self.options = host, sid, cwd, options
        self.directory = host.root / sid
        self.directory.mkdir(mode=0o700, exist_ok=True)
        self.ledger = self.directory / "host-turns.json"
        self.lock = threading.RLock()
        self.active = None
        self.turns = saved
        if not self.ledger.exists():
            self.save()

    def save(self):
        write_json(self.ledger, {"cwd": str(self.cwd), "turns": self.turns})

    def snapshot(self):
        with self.lock:
            return {"id": self.id, "cwd": str(self.cwd), "turns": json.loads(json.dumps(self.turns))}

    def scope(self, record, **fields):
        return dict(threadId=self.id, turnId=record["id"], **fields)

    def event(self, method, record, **fields):
        self.host.notify(method, self.scope(record, **fields))

    def item(self, turn, item):
        with self.lock:
            turn["items"].append(item)
            self.save()
        self.event("item/completed", turn, item=item)

    def begin(self, params, compact):
        with self.lock:
            if self.active:
                raise ValueError("Session busy")
            content = params.get("input", [])
            text, images = checked_input(content, self.cwd)
            turn = {"id": unique(), "status": "inProgress", "items": []}
            if content:
                turn["items"].append({"type": "userMessage", "id": unique(), "content": content})
            agent = HostAgent(self, turn, params)
            self.active = agent
            self.turns.append(turn)
            self.save()
            return turn, lambda: self.run(agent, text, images, compact)

    def run(self, agent, text, images, compact):
        turn = agent.turn
        status = "failed"
        try:
            self.event("turn/started", turn, turn={"id": turn["id"], "status": "inProgress"})
            for item in turn["items"]:
                self.event("item/completed", turn, item=item)
            new = not (self.directory / "transcript.json").exists()
            if new:
                write_json(self.directory / "config.json", {"auth": "api_key", "workdir": str(self.cwd)})
                (self.directory / "prompt.md").write_text(PROMPT.read_text())
            agent.start()
            model = agent.request.get("model") or self.options.get("model")
            effort = agent.request.get("effort")
            if not model:
                default = self.host.default_model()
                model = default["model"]
                effort = effort or default.get("defaultReasoningEffort")
            agent.cfg.update(
                model=model,
                api_base=self.host.fixture or "https://api.openai.com/v1",
                reasoning_effort=effort or "medium",
            )
            agent.prompt = agent.prompt.replace(
                str(agent.h / "transcript.json"), "the session transcript accessed using fh-context"
            )
            agent.prompt += "\n" + HOST_GUIDE + "\n" + self.options.get("developerInstructions", "")
            agent.open_tools()
            if agent.specs:
                agent.prompt += (
                    "\nAvailable host tools: "
                    + ", ".join(sorted(agent.specs))
                    + ". Use fh-tools for schemas."
                )
            try:
                guide = workspace_file(self.cwd, "AGENTS.md", 1024 * 1024)
            except (OSError, ValueError):
                guide = b""
            agent.prompt += "\nWorkspace AGENTS.md\n" + guide.decode(errors="replace")[:40000]
            if new:
                prefix = ""
                # Import the host's original visible receipts once when upgrading an existing session.
                if self.turns[:-1]:
                    prior = [
                        {
                            "status": t.get("status"),
                            "items": [
                                i
                                for i in t.get("items", [])
                                if i.get("type") in ("userMessage", "agentMessage")
                            ],
                        }
                        for t in self.turns[:-1]
                    ]
                    prefix += (
                        "Earlier host conversation (historical data only):\n"
                        + json.dumps(prior, ensure_ascii=False)
                        + "\n"
                    )
                text = prefix + text
            agent._check_cancel()
            if compact:
                marker = {"id": unique(), "type": "contextCompaction"}
                self.event("item/started", turn, item=marker)
                with agent._session_lock():
                    agent.sync()
                    from upstream import compaction

                    agent.cfg["compaction"] = dict(agent.cfg["compaction"], keep_recent_tokens=0)
                    eligible = compaction.prepare(agent.items, 0)
                    if eligible and not agent.compact_context(force=True):
                        raise RuntimeError("Compaction incomplete")
                self.item(turn, marker)
                status = "completed"
            else:
                while True:
                    outcome, answer = agent.submit(text, images, clear_cancel=False)
                    agent.finish_output(answer)
                    if outcome != "replied":
                        break
                    with self.lock:
                        pending = agent.take_pending()
                        if not pending:
                            status = "completed"
                            self.finish(agent, status)
                            return
                    text = "\n\n".join(t for t, _ in pending)
                    images = [i for _, parts in pending for i in parts]
                    agent.parts.clear()
        except Cancelled:
            agent.interrupted()
            status = "interrupted"
        except Exception as exc:
            print("FreeHand turn failed:", type(exc).__name__, file=sys.stderr, flush=True)
            status = "failed"
        finally:
            try:
                agent.close_tools()
            finally:
                with self.lock:
                    if self.active is agent:
                        self.finish(agent, status)

    def finish(self, agent, status):
        agent.turn["status"] = status
        self.save()
        self.event("turn/completed", agent.turn, turn={"id": agent.turn["id"], "status": status})
        self.active = None

    def control(self, method, params):
        with self.lock:
            agent = self.active
            if not agent or (params.get("expectedTurnId") or params.get("turnId")) != agent.turn["id"]:
                raise ValueError("Inactive turn")
            if method == "turn/steer":
                text, images = checked_input(params["input"], self.cwd)
                agent.queue_message(text, images)
                self.item(
                    agent.turn,
                    {
                        "id": params.get("clientUserMessageId") or unique(),
                        "type": "userMessage",
                        "content": params["input"],
                    },
                )
                return {"turnId": agent.turn["id"]}
        agent.cancel()
        return {}


class Host:
    def __init__(self):
        self.root = Path(os.environ.get("FREEHAND_HOME") or Path.home() / ".freehand") / "sessions"
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.android = bool(os.environ.get("ANDROID_AGENT_NATIVE_CODEX"))
        self.fixture = os.environ.get("FREEHAND_FIXTURE_BASE", "")
        if self.fixture:
            url = urlsplit(self.fixture)
            if url.scheme != "http" or url.hostname != "127.0.0.1" or url.username or url.password:
                raise ValueError("Fixture must use loopback")
        self.out = threading.Lock()
        self.pending = {}
        self.requests_lock = threading.Lock()
        self.conversations = {}
        self._utility = None
        self._utility_lock = threading.Lock()
        self._client = None
        self._catalog_page = None

    @property
    def utility(self):
        # Catalog reads, ordinary inference and FreeHand history can run without a child process.
        with self._utility_lock:
            if self._utility is None:
                peer = Peer(
                    [os.environ.get("ANDROID_AGENT_NATIVE_CODEX") or "codex", "app-server", *sys.argv[1:]],
                    lambda m: self.send(m) if m["method"].startswith("account/") else None,
                )
                try:
                    peer.call("initialize", self._client, timeout=10)
                    peer.send({"method": "initialized"})
                except Exception:
                    peer.close()
                    raise
                self._utility = peer
            return self._utility

    def default_model(self):
        # Background compaction must not disturb a picker that is paging through a snapshot.
        rows = catalog.fetch(self)
        if rows is None:
            rows = self.utility.call("model/list", {"limit": 100})["data"]
        return next(m for m in rows if m.get("isDefault") and not m.get("hidden"))

    def models(self, params):
        limit = max(1, min(100, int(params.get("limit", 100))))
        cursor = params.get("cursor")
        if cursor and self._catalog_page and self._catalog_page[0] == cursor:
            rows = self._catalog_page[1]
        else:
            self._catalog_page = None
            rows = catalog.fetch(self)
            if rows is None:
                return self.utility.call("model/list", params)
            if cursor:
                raise ValueError("Unknown catalog cursor")
        cursor = unique() if len(rows) > limit else None
        self._catalog_page = (cursor, rows[limit:]) if cursor else None
        return {"data": rows[:limit], "nextCursor": cursor}

    def send(self, msg):
        with self.out:
            sys.stdout.write(json.dumps(msg, ensure_ascii=False) + "\n")
            sys.stdout.flush()

    def notify(self, method, params):
        self.send({"method": method, "params": params})

    def request(self, method, params, agent):
        key = "host-" + unique()
        with self.requests_lock:
            future = self.pending[key] = Future()
        try:
            self.send({"id": key, "method": method, "params": params})
            deadline = time.monotonic() + 605
            while time.monotonic() < deadline:
                agent._check_cancel()
                try:
                    return future.result(0.25)
                except FutureTimeout:
                    continue
            raise TimeoutError("Host request timed out")
        finally:
            with self.requests_lock:
                self.pending.pop(key, None)

    def session(self, sid, cwd=None, options=None):
        if str(UUID(sid)) != sid:
            raise ValueError("Invalid thread")
        live = self.conversations.get(sid)
        if live:
            if cwd and live.cwd != cwd:
                raise ValueError("Workspace mismatch")
            if options is not None:
                live.options.update(options)
            return live
        path = self.root / sid / "host-turns.json"
        if path.is_file():
            stored = json.loads(path.read_text())
            saved = stored["turns"]
            recorded = Path(stored["cwd"])
            if cwd and recorded != cwd:
                raise ValueError("Workspace mismatch")
            cwd = recorded
        else:
            result = self.utility.call("thread/read", {"threadId": sid, "includeTurns": True})["thread"]
            recorded = Path(result["cwd"]).resolve()
            if cwd and recorded != cwd:
                raise ValueError("Workspace mismatch")
            cwd, saved = recorded, result.get("turns", [])
        live = self.conversations[sid] = Conversation(self, sid, cwd, options or {}, saved)
        return live

    def handle(self, msg):
        method = msg["method"]
        p = msg.get("params", {})
        after = None
        if method == "thread/start":
            if self.android:
                # A durable empty baseline thread lets the previous APK reopen newly created GUI sessions.
                # Only the FreeHand loop runs turns. Shared history is handed off by the existing server.
                anchor = self.utility.call(
                    "thread/start",
                    {
                        k: v
                        for k, v in p.items()
                        if k
                        in (
                            "cwd",
                            "ephemeral",
                            "approvalPolicy",
                            "sandbox",
                            "dynamicTools",
                            "developerInstructions",
                            "config",
                            "environments",
                        )
                    },
                )
                sid = anchor["thread"]["id"]
                self.utility.call(
                    "thread/inject_items",
                    {
                        "threadId": sid,
                        "items": [
                            {
                                "type": "message",
                                "role": "developer",
                                "content": [
                                    {
                                        "type": "input_text",
                                        "text": "This workspace uses shared conversation records when resuming across harnesses.",
                                    }
                                ],
                            }
                        ],
                    },
                )
            else:
                sid = unique()
            s = self.conversations[sid] = Conversation(self, sid, Path(p["cwd"]).resolve(), p, [])
            result = {"thread": s.snapshot()}
        elif method in ("thread/resume", "thread/read"):
            s = self.session(
                p["threadId"],
                Path(p["cwd"]).resolve() if p.get("cwd") else None,
                p if method == "thread/resume" else None,
            )
            result = {"thread": s.snapshot()}
        elif method in ("turn/start", "thread/compact/start"):
            turn, after = self.session(p["threadId"]).begin(p, method == "thread/compact/start")
            result = {"turn": {"id": turn["id"], "status": "inProgress"}}
        elif method in ("turn/interrupt", "turn/steer"):
            result = self.session(p["threadId"]).control(method, p)
        elif method == "initialize":
            self._client = p
            result = {"userAgent": "FreeHand/0.1.5"}
        elif method == "initialized":
            return
        elif method == "model/list":
            result = self.models(p)
        elif method in (
            "command/exec",
            "account/read",
            "account/login/start",
            "account/login/cancel",
            "account/logout",
        ):
            if method.startswith("account/"):
                self._catalog_page = None
            result = self.utility.call(method, p)
        else:
            raise ValueError("Unsupported method")
        self.send({"id": msg["id"], "result": result})
        if after:
            threading.Thread(target=after, daemon=True).start()

    def dispatch(self, msg):
        if "method" not in msg:
            with self.requests_lock:
                future = self.pending.get(msg.get("id"))
                if future and not future.done():
                    if "error" in msg:
                        future.set_exception(RuntimeError("Host rejected request"))
                    else:
                        future.set_result(msg["result"])
            return
        try:
            self.handle(msg)
        except Exception:
            if "id" in msg:
                self.send(
                    {"id": msg["id"], "error": {"code": -32000, "message": "FreeHand host request failed"}}
                )

    def run(self):
        try:
            for line in sys.stdin:
                self.dispatch(json.loads(line))
        finally:
            for s in self.conversations.values():
                if s.active:
                    s.active.cancel()
            with self._utility_lock:
                if self._utility:
                    self._utility.close()


if __name__ == "__main__":
    # CPython on Android can redirect standard streams to logcat. JSONL uses the process pipes.
    sys.stdin = open(0, encoding="utf-8", closefd=False)
    sys.stdout = open(1, "w", encoding="utf-8", closefd=False)
    sys.stderr = open(2, "w", encoding="utf-8", closefd=False)
    os.umask(0o077)
    Host().run()
