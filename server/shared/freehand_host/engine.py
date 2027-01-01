"""One upstream FreeHand loop per host session, with tools bound to its active turn."""

import base64
import json
import os
import re
import shlex
import stat
import time
import uuid
from contextlib import ExitStack
from pathlib import Path
from urllib.parse import unquote

from upstream.compaction import SummaryRequest
from upstream.providers import Responses
from upstream.agent import VERSION, Agent, Cancelled, image_part, truncate_middle, write_json
from catalog import API, credentials
from commands import android_workspace_matches, run_command, bash_environment
from wire import Peer

PROMPT = Path(__file__).with_name("upstream") / "prompt.md"
HOST_GUIDE = """
Use the bash tool with these host commands as standalone calls:
fh-tools lists registered host tools and their schemas.
fh-enable web_search makes the hosted search tool available on your next call.
Use hosted tools only when the user's task calls for them. For a generated image, report the saved workspace path.
If the user requests delegation, fh-delegate 'TASK AND MATERIAL' asks a separate model call for an independent
read-only analysis. Supply the relevant material and summarize the result in the main conversation.
fh-call NAME '{"key":"value"}' invokes a listed tool on this host.
fh-image 'workspace-relative path' opens a PNG, JPEG, GIF or WebP as visual input. Use it for a relevant
earlier attachment (prefer its .shared-inputs path) or workspace image if you need to see the pixels.
Never put paths or image bytes in fh-context. If an image is unavailable, say so before drawing conclusions.
fh-context read returns your editable transcript.json with images omitted. fh-context replace '<JSON array of items>' replaces
the saved items of this session. Keep important user constraints. The host preserves its separate user-visible
turn ledger. Ordinary shell commands operate in the workspace under the host's execution policy.
"""


def unique():
    return str(uuid.uuid4())


def open_workspace_file(stack, cwd, relative):
    # Open each path component relative to its directory, including the last one. A concurrent
    # workspace writer must never turn an attachment or instruction read into a private host read.
    parts = Path(relative).parts
    if not parts or Path(relative).is_absolute() or ".." in parts:
        raise ValueError("Invalid workspace file")
    directory = os.open(cwd, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    stack.callback(os.close, directory)
    for part in parts[:-1]:
        directory = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=directory)
        stack.callback(os.close, directory)
    fd = os.open(parts[-1], os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
    stack.callback(os.close, fd)
    if not stat.S_ISREG(os.fstat(fd).st_mode):
        raise ValueError("Expected a regular workspace file")
    return fd


def workspace_file(cwd, relative, limit):
    with ExitStack() as stack:
        fd = open_workspace_file(stack, cwd, relative)
        with os.fdopen(fd, "rb", closefd=False) as stream:
            data = stream.read(limit + 1)
            if len(data) > limit:
                raise ValueError("Workspace file too large")
            return data


def delivered_files(cwd, text, started):
    """Only inspect named deliverables. Other conversations may be writing in the same tree."""
    paths = set()
    for link, code in re.findall(r"\]\(((?:[^()\n]|\([^()\n]*\))+)\)|`([^`\n]+)`", text or ""):
        try:
            path = Path(unquote(link.split("#", 1)[0].strip("<>")) if link else code)
            if path.is_absolute():
                path = path.relative_to(cwd)
            if not path.parts or any(p.startswith(".") for p in path.parts):
                continue
            with ExitStack() as stack:
                info = os.fstat(open_workspace_file(stack, cwd, path))
                if info.st_nlink == 1 and info.st_mtime_ns >= started:
                    paths.add(str(path))
        except (OSError, ValueError):
            continue
    return sorted(paths)


class HostResponses(Responses):
    def body(self, agent, plan):
        body = super().body(agent, plan)
        if plan:
            functions = [tool for tool in body["tools"] if tool["type"] == "function"]
            body["tools"] = [
                tool for tool in body["tools"] if tool["type"] not in ("function", "image_generation")
            ]
            if functions:
                body["tools"].append(
                    {
                        "type": "namespace",
                        "name": "freehand",
                        "description": "Local workspace tools",
                        "tools": functions,
                    }
                )
            body["input"] = [
                dict(item, namespace="freehand") if item.get("type") == "function_call" else item
                for item in body["input"]
            ]
        return body

    def digest(self, response, keep_reasoning=True):
        # Hosted image output can be several MiB and is already saved by the event handler.
        # The model receives the local path instead of replaying the base64 result.
        output = []
        for item in response.get("output", []):
            if item.get("type") == "image_generation_call":
                continue
            output.append(item)
        return super().digest(dict(response, output=output), keep_reasoning)


IMAGE_LIMIT = 24 * 1024 * 1024


def workspace_image(cwd, relative, limit=IMAGE_LIMIT):
    data = workspace_file(cwd, relative, limit)
    part = image_part(data)
    if not part:
        raise ValueError("Expected PNG, JPEG, GIF or WebP")
    return part, len(data)


def context_without_images(item):
    if item.get("type") == "input_image":
        return {"type": "input_text", "text": "[Image omitted from context view. Reopen with fh-image.]"}
    return item


def validate_context(item):
    if item.get("type") == "input_image":
        raise ValueError("Use fh-image to open a workspace image, not fh-context replace")
    return item


def checked_input(items, cwd):
    text, images = [], []
    remaining = IMAGE_LIMIT
    for item in items:
        if item["type"] == "text":
            text.append(item["text"])
        elif item["type"] == "localImage":
            path = Path(item["path"])
            relative = path.relative_to(cwd) if path.is_absolute() else path
            try:
                image, size = workspace_image(cwd, relative, remaining)
            except ValueError as exc:
                text.append(f"Image not included ({exc}): {relative}. Use fh-image if needed.")
                continue
            remaining -= size
            images.append(image)
        else:
            raise ValueError("Unsupported input")
    return "\n\n".join(text), images


class HostAgent(Agent):
    schedule_call_limit = 16

    def __init__(self, session, turn, request):
        super().__init__(session.directory)
        self.session, self.turn, self.request = session, turn, request
        self.servers = {}
        self.specs = {s["name"]: s for s in session.options.get("dynamicTools", [])}
        self.routes = {}
        self.stream_listener = self.stream_event
        self.searches = {}
        self.parts = {}
        self.output_items = set()
        self.scheduled = bool(session.options.get("scheduled"))
        self.policy = session.options.get("schedulePolicy", {}) if self.scheduled else {}
        self.browser_secrets = set()
        if self.scheduled:
            self.schedule_call_limit = self.policy.get("calls", self.schedule_call_limit)
            self.observer = self.observe_run
        self.hosted = {"web_search"} if self.scheduled else set()
        self.remaining_calls = self.schedule_call_limit
        self.generated = set()
        self.started = time.time_ns()

    @property
    def tools(self):
        return super().tools + [{"type": name} for name in sorted(self.hosted)]

    def start(self):
        resumed = super().start()
        self.provider = HostResponses()
        return resumed

    def call_model(self):
        if not self.scheduled:
            return super().call_model()
        if self.remaining_calls <= 0:
            raise RuntimeError("Scheduled call limit reached")
        self.remaining_calls -= 1
        # Emit per-request usage, never cumulative session counters or request bodies.
        item = dict(type="modelCall", id=unique(), model=self.cfg["model"], status="inProgress")
        self.session.event("item/started", self.turn, item=item)
        try:
            response = super().call_model()
        except Cancelled:
            self.session.item(self.turn, dict(item, status="cancelled"))
            raise
        except Exception as exc:
            status = getattr(exc, "status", None)
            self.session.item(self.turn, dict(item, status="failed", httpStatus=status if isinstance(status, int) else None))
            raise
        usage = response.get("usage") or {}
        self.session.item(self.turn, dict(item, status=response.get("status") or "completed",
                                          inputTokens=usage.get("input_tokens"),
                                          outputTokens=usage.get("output_tokens")))
        return response

    def observe_run(self, kind, data):
        if kind == "retry":
            self.session.item(self.turn, dict(type="modelRetry", id=unique(), status="waiting",
                                              attempt=data.get("attempt"), httpStatus=data.get("status"),
                                              waitMs=round((data.get("wait_s") or 0) * 1000)))

    def credentials(self, force_refresh=False):
        token, kind = credentials(self.session.host, force_refresh)
        self.plan = kind == "chatgpt"
        settings = (self._summary_request or self).cfg
        settings["api_base"] = self.session.host.fixture or API
        return token, kind

    def open_tools(self):
        for key, spec in self.session.options.get("config", {}).items():
            if key not in ("mcp_servers.paired_phone", "mcp_servers.shared_browser"):
                continue
            server = key.split(".", 1)[1]
            if self.scheduled and not self.policy.get("browser" if server == "shared_browser" else "credentials"):
                continue
            peer = self.servers[server] = Peer([spec["command"], *spec["args"]])
            peer.call(
                "initialize",
                {
                    "protocolVersion": "2024-11-05",
                    "capabilities": {},
                    "clientInfo": {"name": "FreeHand", "version": VERSION},
                },
            )
            peer.send({"method": "notifications/initialized"})
            for tool in peer.call("tools/list", {})["tools"]:
                if self.scheduled and tool["name"] not in (
                        ("browser",) if server == "shared_browser" else ("credential_list", "credential_request")):
                    continue
                self.routes[tool["name"]] = server
                self.specs[tool["name"]] = tool

    def close_tools(self):
        for peer in self.servers.values():
            peer.close()

    def stream_event(self, event, data):
        if self._compacting:
            return
        if event == "response.output_text.delta":
            key = data.get("item_id") or "message"
            item = self.parts.setdefault(key, {"id": unique(), "type": "agentMessage", "text": ""})
            delta = data.get("delta", "")
            item["text"] += delta
            self.session.event("item/agentMessage/delta", self.turn, itemId=item["id"], delta=delta)
        elif self.scheduled and event == "response.output_item.added" and data.get("item", {}).get("type") == "web_search_call":
            item = dict(type="webSearch", id=unique(), status="inProgress")
            self.searches[data["item"].get("id")] = item
            self.session.event("item/started", self.turn, item=item)
        elif event == "response.output_item.done":
            remote = data.get("item", {})
            if remote.get("type") == "web_search_call":
                action = remote.get("action") or {}
                item = self.searches.pop(remote.get("id"), None) or dict(type="webSearch", id=unique())
                query = action.get("query", "")
                if self.scheduled:
                    item["status"] = remote.get("status") or "completed"
                    query = query or action.get("queries") or action.get("url") or ""
                    if isinstance(query, list):
                        query = "\n".join(map(str, query))
                self.session.item(self.turn, dict(item, action=action, query=query))
            if not self.scheduled and remote.get("type") == "image_generation_call" and remote.get("result"):
                self.save_image(remote)
            if remote.get("type") == "message" and remote.get("role") == "assistant":
                key = remote.get("id") or "message"
                item = self.parts.pop(key, {"id": unique(), "type": "agentMessage", "text": ""})
                text = "".join(
                    part.get("text", "")
                    for part in remote.get("content", [])
                    if part.get("type") == "output_text"
                )
                item["text"] = text or item["text"]
                self.session.item(self.turn, item)
                self.output_items.add(item["text"])

    def save_image(self, remote):
        key = remote.get("id")
        if key in self.generated:
            return
        raw = remote["result"]
        if not isinstance(raw, str) or len(raw) > 32 * 1024 * 1024:
            raise ValueError("Generated image too large")
        image = base64.b64decode(raw, validate=True)
        if not image.startswith(b"\x89PNG\r\n\x1a\n"):
            raise ValueError("Expected a generated PNG")
        name = "generated-" + unique() + ".png"
        with ExitStack() as stack:
            directory = os.open(self.session.cwd, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            stack.callback(os.close, directory)
            fd = os.open(name, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW, 0o600, dir_fd=directory)
            with os.fdopen(fd, "wb") as f:
                f.write(image)
        path = Path(name)
        self.generated.add(key)
        self.hosted.discard("image_generation")
        self.notes.append("Generated image saved in the workspace: " + str(path))
        self.session.item(
            self.turn,
            dict(
                id=unique(),
                type="imageGeneration",
                status="completed",
                savedPath=str(self.session.cwd / path),
            ),
        )

    def finish_output(self, text):
        for item in self.parts.values():
            self.session.item(self.turn, item)
            self.output_items.add(item["text"])
        self.parts.clear()
        if text and text not in self.output_items:
            self.session.item(self.turn, {"id": unique(), "type": "agentMessage", "text": text})
        self.output_items.clear()
        if not self.scheduled and any(i["type"] == "commandExecution" and "exitCode" in i for i in self.turn["items"]):
            paths = delivered_files(self.session.cwd, text, self.started)
            if paths:
                self.session.item(self.turn, dict(type="fileChange", id=unique(), status="completed",
                                                  changes=[dict(path=p) for p in paths]))

    def cancel(self):
        super().cancel()
        for peer in tuple(self.servers.values()):
            if peer.process.poll() is None:
                peer.process.terminate()

    def delegate(self, task):
        if not task.strip():
            raise ValueError("A delegated task is required")
        child = SummaryRequest(self)
        child.prompt = (
            "Perform this delegated analysis. Return your findings to the parent agent. You have no tools."
        )
        child.items = [self.provider.user([{"type": "input_text", "text": task}])]
        item = dict(
            id=unique(),
            type="dynamicToolCall",
            tool="delegate",
            arguments={"task": task},
            status="inProgress",
        )
        self.session.event("item/started", self.turn, item=item)
        self._summary_request = child
        self._compacting = (
            True  # Independent output is returned as a tool result, not a main conversation delta.
        )
        try:
            response = self.call_model()
            self.account(response)
            _, calls, answer = self.provider.digest(response)
            if calls or not answer.strip():
                raise ValueError("Delegated analysis returned no answer")
            self.session.item(
                self.turn,
                dict(
                    item,
                    status="completed",
                    success=True,
                    contentItems=[{"type": "inputText", "text": answer}],
                ),
            )
            return answer
        finally:
            self._compacting = False
            self._summary_request = None

    def chat_key(self, reference):
        """Resolve a masked reference only within user messages in the current model context."""
        scope = self.session.options.get("bashScope")
        if (self.scheduled or self.session.host.android or self.session.options.get("permissions") != "shared"
                or not scope or scope.get("space") != self.session.cwd.name):
            return None
        alphabet = r"[a-zA-Z0-9_~+/=.-]"
        match = re.fullmatch(rf"@chat:({alphabet}{{3}})\.\.\.({alphabet}{{3}})", reference)
        if not match:
            return None
        first, last = map(re.escape, match.groups())
        pattern = re.compile(rf"(?<![a-zA-Z0-9_~+/.-]){first}{alphabet}{{10,7994}}{last}(?!{alphabet})")
        # Cross-check editable model context against the original user messages.
        # The final text part is the direct prompt, after any imported history.
        visible = {key for message in self.items if message.get("role") == "user"
                   for part in message.get("content", []) if isinstance(part, dict) and part.get("type") == "input_text"
                   for key in pattern.findall(part["text"])}
        if len(visible) != 1:
            return None
        candidate = visible.pop()
        for turn in self.session.turns:
            for item in turn["items"]:
                if item.get("type") != "userMessage":
                    continue
                text = next((p["text"] for p in reversed(item["content"]) if p.get("type") == "text"), "")
                text = text.partition("\nAttached file versions (workspace paths):")[0]
                if candidate in pattern.findall(text):
                    return candidate
        return None

    def denied(self, reason):
        # Record only the fixed denial reason, never the submitted script or arguments.
        self.session.item(self.turn, dict(type="commandExecution", id=unique(), command="예약 권한 확인",
                                          status="failed", exitCode=126, aggregatedOutput=reason))
        return reason

    def tool_bash(self, args, k):
        cmd = args["command"].strip()
        name = cmd.split(maxsplit=1)[0] if cmd else ""
        if self.scheduled and name.startswith("fh-"):
            if not self.specs and self.policy.get("network", "search") == "search":
                return self.denied("Scheduled tasks support only offline bash and hosted web_search. 예약 권한에서 차단됐습니다.")
            fields = cmd.split(maxsplit=2)
            if name == "fh-env":
                if len(fields) < 3 or fields[1].removeprefix("shared:") not in self.policy.get("credentials", []):
                    return self.denied("예약 작업에 허용되지 않은 인증정보입니다.")
            elif name == "fh-call":
                if len(fields) < 3 or fields[1] not in self.routes:
                    return self.denied("예약 작업에 허용되지 않은 도구입니다.")
            elif name != "fh-tools":
                return self.denied("예약 작업에서 지원하지 않는 명령입니다.")
        if name == "fh-chat-input":
            if self.routes.get("browser") != "shared_browser":
                return "Not run. No shared browser is available."
            parts = cmd.split()
            if len(parts) != 3 or not re.fullmatch(r"https://[a-zA-Z0-9.-]+", parts[2]):
                return "Not run. Expected fh-chat-input @chat:abc...xyz https://service.example"
            secret = self.chat_key(parts[1])
            if not secret:
                return "Not run. No unique matching chat key in this context."
            self.browser_secrets.add(secret)
            return self.host_tool("browser", {"op": "text", "text": "[redacted]", "expectedOrigin": parts[2]},
                                  browser_text=secret)
        if name in ("fh-context", "fh-tools", "fh-call", "fh-enable", "fh-delegate"):
            parts = shlex.split(cmd)
            if len(parts) == 2 and parts[0] == "fh-delegate":
                return self.delegate(parts[1])
            if len(parts) == 2 and parts[0] == "fh-enable" and parts[1] in ("web_search", "image_generation"):
                if parts[1] == "image_generation" and getattr(self, "plan", False):
                    return "Hosted image generation is unavailable for this account."
                self.hosted.add(parts[1])
                return parts[1] + " enabled for this turn"
            if parts == ["fh-tools"]:
                return json.dumps(list(self.specs.values()), ensure_ascii=False)
            if parts == ["fh-context", "read"]:
                context = json.loads((self.h / "transcript.json").read_text(), object_hook=context_without_images)
                return json.dumps(context, ensure_ascii=False)
            if len(parts) == 3 and parts[:2] == ["fh-context", "replace"]:
                items = json.loads(parts[2], object_hook=validate_context)
                if not isinstance(items, list) or not all(isinstance(i, dict) for i in items):
                    raise ValueError("Expected transcript items")
                write_json(self.h / "transcript.json", {"items": items})
                return "Updated transcript.json"
            if len(parts) == 3 and parts[0] == "fh-call" and parts[1] in self.specs:
                payload = json.loads(parts[2])
                if not isinstance(payload, dict):
                    raise ValueError("Expected a JSON object")
                return self.host_tool(parts[1], payload)
            raise ValueError("Unknown host command")
        session = self.session
        timeout = max(1, min(86400, int(args.get("timeout_s") or 120)))
        pid = unique()
        item = {
            "type": "commandExecution",
            "id": pid,
            "command": cmd,
            "cwd": str(session.cwd),
            "status": "inProgress",
        }
        session.event("item/started", self.turn, item=item)
        if session.host.android:
            policy = self.request.get("sandboxPolicy")
            if not policy or policy.get("type") != "workspaceWrite":
                raise ValueError("Missing Android workspace policy")
            if not android_workspace_matches(session.cwd, policy.get("writableRoots")):
                raise ValueError("Workspace mismatch")
            if self.request.get("approvalPolicy") != "never":
                decision = session.host.request(
                    "item/commandExecution/requestApproval",
                    session.scope(self.turn, itemId=pid, command=cmd),
                    self,
                )
                if decision.get("decision") not in ("accept", "acceptForSession"):
                    session.item(self.turn, dict(item, status="declined"))
                    return "Command declined"
        self._check_cancel()
        image = None
        if name == "fh-image":
            try:
                parts = shlex.split(cmd)
                if len(parts) != 2:
                    raise ValueError("Usage: fh-image 'workspace-relative path'")
                path = Path(parts[1])
                if any(p.startswith(".") and not (i == 0 and p == ".shared-inputs")
                       for i, p in enumerate(path.parts)):
                    raise ValueError("Invalid image path")
                image, size = workspace_image(session.cwd, path)
                code, output = 0, f"Opened image ({size} bytes)"
            except (OSError, ValueError) as exc:
                code, output = 1, f"Cannot open image: {exc}"
        elif session.host.android and os.environ.get("FREEHAND_ISOLATED_SHELL") == "1":
            from isolated import run
            network = not self.scheduled and policy.get("networkAccess") is True
            code, output = run(self, pid, cmd, timeout, network)
        else:
            shared = (self.policy.get("network") in ("domains", "internet") if self.scheduled
                      else session.options.get("permissions") == "shared")
            binding = None
            if name == "fh-env":
                parts = cmd.split(maxsplit=2)
                if len(parts) == 3 and shared and not session.host.android:
                    if parts[1].startswith("@chat:"):
                        secret = self.chat_key(parts[1])
                        if secret:
                            binding = ("CHAT_API_KEY", secret)
                    else:
                        binding = bash_environment(session.options.get("bashScope"), session.cwd, parts[1])
                if binding:
                    cmd = parts[2]
            if name == "fh-env" and not binding:
                code, output = 126, ("Not run. No unique matching chat key in this context."
                                     if len(parts) > 1 and parts[1].startswith("@chat:") else
                                     "Not run. Check fh-env NAME SCRIPT, the key name in credential_list and the active web turn.")
            else:
                code, output = run_command(
                    session.cwd,
                    cmd,
                    timeout,
                    android=session.host.android,
                    network=shared,
                    domains=self.policy.get("domains", []) if self.policy.get("network") == "domains" else None,
                    cancel=self._cancel,
                    binding=binding,
                    output=session.options.get("scheduleStage", "") if self.scheduled else None,
                )
        self._check_cancel()
        session.item(
            self.turn,
            dict(
                item,
                status="completed" if code == 0 else "failed",
                exitCode=code,
                aggregatedOutput=output[-16000:],
            ),
        )
        if image:
            return [{"type": "input_text", "text": output}, image]
        return truncate_middle(output, 40000, None) + f"\n[exit {code}]"

    def host_tool(self, name, arguments, *, browser_text=None):
        server = self.routes.get(name)
        call = unique()
        session = self.session
        item = {
            "id": call,
            "type": "mcpToolCall" if server else "dynamicToolCall",
            "tool": name,
            "arguments": arguments,
            "status": "inProgress",
        }
        if server:
            item["server"] = server
        session.event("item/started", self.turn, item=item)
        if server:
            # Only the browser transport sees the actual text, never the recorded arguments.
            payload = dict(arguments, text=browser_text) if browser_text else arguments
            result = self.servers[server].call("tools/call", {"name": name, "arguments": payload}, timeout=220)
            if server == "shared_browser" and self.browser_secrets:
                for part in result.get("content", []):
                    if part.get("type") == "text":
                        for secret in self.browser_secrets:
                            part["text"] = part["text"].replace(secret, "[redacted]")
            ok = not result.get("isError", False)
            content = result.get("content", [])
            item["result"] = dict(
                result, content=[{k: v for k, v in part.items() if k != "data"} for part in content]
            )
        else:
            result = session.host.request(
                "item/tool/call",
                session.scope(self.turn, callId=call, tool=name, arguments=arguments, namespace=None),
                self,
            )
            ok = result.get("success", False)
            content = result.get("contentItems", [])
            item["contentItems"] = [
                {k: v for k, v in part.items() if k != "data"} if part.get("type") == "image" else part
                for part in content
            ]
            item["success"] = ok
        self._check_cancel()
        session.item(self.turn, dict(item, status="completed" if ok else "failed"))
        images = [
            part
            for part in content
            if part.get("type") == "image"
            and part.get("mimeType") in ("image/png", "image/jpeg", "image/webp", "image/gif")
        ]
        summary = json.dumps(
            {"success": ok, "content": [part for part in content if part.get("type") != "image"]},
            ensure_ascii=False,
        )
        if images:
            # Responses accepts multimodal function_call_output. Sending base64 as ordinary
            # shell output would consume text tokens and the model would not see the frame.
            return [
                {"type": "input_text", "text": summary},
                *[
                    {
                        "type": "input_image",
                        "image_url": "data:" + part["mimeType"] + ";base64," + part["data"],
                    }
                    for part in images
                ],
            ]
        return summary
