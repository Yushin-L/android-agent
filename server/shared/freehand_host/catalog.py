"""Host-only ChatGPT model discovery. Only picker metadata crosses the JSONL boundary."""

import json
import os

if __package__:
    from .upstream import auth
    from .upstream.agent import VERSION
else:
    from upstream import auth
    from upstream.agent import VERSION
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener

API = auth.RESOURCE
CATALOG_URL = API + "/models"
MAX_BYTES = 8 * 1024 * 1024


def credentials(host, refresh=False):
    if host.fixture:
        return None, "none"
    store = host.accounts.store
    if store.has_login():
        token = store.access_token(refresh, timeout=8)
        if not store.has_login():
            raise auth.NeedLogin("ChatGPT plan use is not authorized")
        return token, "chatgpt"
    key = os.environ.get("OPENAI_API_KEY")
    if key and not host.android and not store.active():
        return key, "api_key"
    raise auth.NeedLogin("Sign in on this host")


def api_key_models(payload):
    # Standard API keys only provide IDs. Offer reasoning families with a conservative effort set.
    return {
        "models": [
            {
                "slug": m["id"],
                "visibility": "list",
                "default_reasoning_level": "medium",
                "supported_reasoning_levels": [{"effort": e} for e in ("low", "medium", "high")],
            }
            for m in payload["data"]
            if m.get("id", "").startswith(("gpt-5", "gpt-6", "o3", "o4-"))
            and not any(t in m["id"] for t in ("audio", "realtime", "image", "search", "pro", "transcribe"))
        ]
    }


def normalize(payload):
    """Keep server ordering for equal priorities. Never import instructions or tool definitions."""
    models = []
    seen = set()
    visible = (m for m in payload["models"] if m.get("visibility") == "list" and not m.get("hidden"))
    for row in visible:
        slug = row.get("slug")
        if not isinstance(slug, str) or not slug or slug in seen:
            continue
        levels = {}
        for level in row.get("supported_reasoning_levels") or []:
            effort = level.get("effort")
            if isinstance(effort, str) and effort:
                levels[effort] = level.get("description") or ""
        default = row.get("default_reasoning_level")
        if not levels and not default:
            default = "medium"
            levels[default] = ""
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
        token, kind = credentials(host, refresh)
        headers = {"Accept": "application/json", "User-Agent": f"freehand/{VERSION}"}
        if token:
            headers["Authorization"] = "Bearer " + token
        url = host.fixture + "/models" if host.fixture else CATALOG_URL
        try:
            with build_opener(NoRedirect()).open(Request(url, headers=headers), timeout=6) as response:
                raw = response.read(MAX_BYTES + 1)
            if len(raw) > MAX_BYTES:
                raise ValueError("Model catalog too large")
            payload = json.loads(raw)
            return normalize(api_key_models(payload) if kind == "api_key" else payload)
        except HTTPError as error:
            error.close()
            if error.code != 401 or refresh or kind != "chatgpt":
                raise ValueError("Model catalog unavailable") from None
