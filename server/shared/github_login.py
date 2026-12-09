"""Single-owner browser login. GitHub credentials are read only by the HTTP service."""
import base64
import hashlib
import json
import secrets
import time
from http.client import HTTPException
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener

from store import Error, digest, require, transaction

CALLBACK = "/shared/auth/github/callback"
SESSION_SECONDS = 8 * 3600
FLOW_SECONDS = 600


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def github_json(request):
    try:
        with build_opener(NoRedirect()).open(request, timeout=10) as response:
            body = response.read(65537)
            require(len(body) <= 65536, "GitHub 응답 오류", 502)
            result = json.loads(body)
            require(isinstance(result, dict), "GitHub 응답 오류", 502)
            return result
    except (OSError, HTTPException, ValueError):
        raise Error(502, "GitHub에 연결할 수 없습니다") from None


class GithubLogin:
    def __init__(self, client_id, secret, owner, origin):
        self.client_id = client_id
        self.secret = secret
        self.owner = owner
        self.callback = origin + CALLBACK

    @classmethod
    def configured(cls, origin, directory=Path("/run/shared-github")):
        values = [(directory / name).read_text().strip() for name in ("client-id", "client-secret", "owner-id")]
        if not all(values) or not values[2].isascii() or not values[2].isdigit():
            raise ValueError("GitHub 로그인 설정을 확인하세요")
        return cls(values[0], values[1], int(values[2]), origin)

    def begin(self, db):
        state, binding, verifier = (secrets.token_urlsafe(32) for _ in range(3))
        now = int(time.time())
        db.execute("DELETE FROM oauth_flows WHERE expires<=?", (now,))
        require(db.execute("SELECT count(*) FROM oauth_flows").fetchone()[0] < 512, "잠시 후 다시 시도해 주세요", 429)
        db.execute("INSERT INTO oauth_flows VALUES(?,?,?,?)", (digest(state), digest(binding), verifier, now+FLOW_SECONDS))
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        query = urlencode(dict(client_id=self.client_id, redirect_uri=self.callback, scope="", state=state,
                               code_challenge=challenge, code_challenge_method="S256", allow_signup="false"))
        return "https://github.com/login/oauth/authorize?" + query, binding

    def finish(self, path, state, binding, code):
        require(0 < len(state) <= 128 and 0 < len(binding) <= 128, "로그인을 다시 시작해 주세요", 403)
        with transaction(path) as db:
            row = db.execute("SELECT verifier FROM oauth_flows WHERE state=? AND binding=? AND expires>?",
                             (digest(state), digest(binding), int(time.time()))).fetchone()
            require(row, "로그인을 다시 시작해 주세요", 403)
            db.execute("DELETE FROM oauth_flows WHERE state=?", (digest(state),))
        require(0 < len(code) <= 512, "GitHub 로그인이 취소되었습니다", 403)
        form = urlencode(dict(client_id=self.client_id, client_secret=self.secret, redirect_uri=self.callback,
                              code=code, code_verifier=row[0])).encode()
        headers = {"Accept":"application/json", "User-Agent":"android-agent-shared"}
        token = github_json(Request("https://github.com/login/oauth/access_token", data=form, headers=headers)).get("access_token")
        require(isinstance(token, str) and token.isascii() and token.isprintable() and 0 < len(token) <= 4096,
                "GitHub 로그인을 확인할 수 없습니다", 403)
        user = github_json(Request("https://api.github.com/user", headers={**headers, "Authorization":"Bearer "+token}))
        require(type(user.get("id")) is int and user["id"] == self.owner, "허용된 소유자 계정으로 로그인해 주세요", 403)
        with transaction(path) as db:
            return new_session(db)


def new_session(db):
    secret = secrets.token_urlsafe(32)
    now = int(time.time())
    db.execute("DELETE FROM web_sessions WHERE expires<=?", (now,))
    db.execute("INSERT INTO web_sessions VALUES(?,?)", (digest(secret), now+SESSION_SECONDS))
    return secret


def web_authenticated(db, token):
    return bool(token and db.execute("SELECT 1 FROM web_sessions WHERE digest=? AND expires>?",
                                     (digest(token), int(time.time()))).fetchone())
