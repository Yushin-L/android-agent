"""Host-only ChatGPT model discovery. Only picker metadata crosses the JSONL boundary."""

import json
import os
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener

API = "https://api.openai.com/v1"
PLAN = "https://chatgpt.com/backend-api/codex"
# This is the server's catalog compatibility parameter, independent of installed executables.
CATALOG_URL = PLAN + "/models?client_version=0.177.3"
MAX_BYTES = 8 * 1024 * 1024


def credentials(host, refresh=False):
    """Read the existing host login. The legacy broker still owns token rotation."""
    if host.fixture:
        return None, "none", None
    if refresh:
        host.utility.call("account/read", {"refreshToken": True}, timeout=10)
    home = Path(os.environ.get("CODEX_HOME") or Path.home() / ".codex")
    account = json.loads((home / "auth.json").read_text())
    if account.get("OPENAI_API_KEY"):
        return account["OPENAI_API_KEY"], "api_key", None
    tokens = account.get("tokens") or {}
    if not tokens.get("access_token"):
        raise ValueError("Sign in on this host")
    return tokens["access_token"], "chatgpt", tokens.get("account_id")


def normalize(payload):
    """Keep server ordering for equal priorities. Never import instructions or tool definitions."""
    models = []
    seen = set()
    visible = (m for m in payload["models"] if m.get("visibility") == "list" and not m.get("hidden"))
    for row in sorted(visible, key=lambda m: m.get("priority", 2**31)):
        slug = row.get("slug")
        if not isinstance(slug, str) or not slug or slug in seen:
            continue
        levels = {}
        for level in row.get("supported_reasoning_levels") or []:
            effort = level.get("effort")
            if isinstance(effort, str) and effort:
                levels[effort] = level.get("description") or ""
        default = row.get("default_reasoning_level")
        if default not in levels:
            continue
        models.append(
            {
                "id": slug,
                "model": slug,
                "displayName": row.get("display_name") or slug,
                "hidden": False,
                "isDefault": row.get("is_default") is True,
                "defaultReasoningEffort": default,
                "supportedReasoningEfforts": [
                    {"reasoningEffort": effort, "description": description}
                    for effort, description in levels.items()
                ],
            }
        )
        seen.add(slug)
    if not models:
        raise ValueError("No selectable models")
    selected = next((m for m in models if m["model"] == payload.get("default_model")), None)
    if selected is None:
        selected = next((m for m in models if m["isDefault"]), models[0])
    for model in models:
        model["isDefault"] = model is selected
    return models


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def fetch(host):
    for refresh in (False, True):
        token, kind, account_id = credentials(host, refresh)
        # API keys use /v1/models, whose bare IDs don't convey supported efforts.
        # Preserve this separate legacy configuration until its provider is migrated.
        if kind == "api_key":
            return None
        headers = {"Accept": "application/json", "User-Agent": "freehand/0.1.5"}
        if token:
            headers["Authorization"] = "Bearer " + token
        if account_id:
            headers["ChatGPT-Account-Id"] = account_id
        url = host.fixture + "/models" if host.fixture else CATALOG_URL
        try:
            with build_opener(NoRedirect()).open(Request(url, headers=headers), timeout=6) as response:
                raw = response.read(MAX_BYTES + 1)
            if len(raw) > MAX_BYTES:
                raise ValueError("Model catalog too large")
            return normalize(json.loads(raw))
        except HTTPError as error:
            error.close()
            if error.code != 401 or refresh or kind != "chatgpt":
                raise ValueError("Model catalog unavailable") from None
