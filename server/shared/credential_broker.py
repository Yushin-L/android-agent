"""Same-origin settings and name-based HTTPS requests. Runs outside the Codex container."""
from contextlib import closing
from http.client import HTTPConnection, HTTPSConnection, HTTPException
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit, quote, quote_plus
import ipaddress
import json
import os
import re
import secrets
import socket
import sqlite3
import ssl
import time
import threading
from calendar_events import NAME, CalendarError
from calendar_oauth import Calendar
import calendar_web

from cryptography.hazmat.primitives.ciphers.aead import AESGCM


CALENDAR_KEY=Path("/run/google-calendar/control-key")


class Failure(CalendarError):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def check(condition, message, status=400):
    if not condition:
        raise Failure(message, status)


def alias(value):
    check(isinstance(value, str) and re.fullmatch(r"[a-z][a-z0-9._-]{0,63}", value), "참조 이름을 확인하세요.")
    return value


def address(value, *, origin=False):
    check(isinstance(value, str) and len(value) <= 4096 and value.isascii()
          and not re.search(r"[\x00-\x20\x7f\\#]", value), "HTTPS 주소를 확인하세요.")
    url = urlsplit(value)
    check(url.scheme == "https" and re.fullmatch(r"[A-Za-z0-9.-]+(?::443)?", url.netloc)
          and url.hostname and not url.hostname.endswith("."), "HTTPS 기본 포트의 서버 주소가 필요합니다.")
    if origin:
        check(url.path in ("", "/") and "?" not in value, "허용 주소에는 서버 이름만 입력하세요.")
    return "https://" + url.hostname, url


def send_https(url, method, headers, body):
    host = url.hostname
    addresses = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
    check(addresses and all(ipaddress.ip_address(item[4][0]).is_global and
          not ipaddress.ip_address(item[4][0]).is_multicast for item in addresses), "공개 HTTPS 서버만 사용할 수 있습니다.")
    # Connect to the checked address. Preserve the registered hostname for TLS and Host.
    family, kind, proto, _, addr = addresses[0]
    with socket.socket(family, kind, proto) as raw, closing(HTTPSConnection(host, timeout=8)) as conn:
        raw.settimeout(8)
        raw.connect(addr)
        conn.sock = ssl.create_default_context().wrap_socket(raw, server_hostname=host)
        conn.request(method, (url.path or "/") + ("?" + url.query if url.query else ""), body=body, headers=headers)
        response = conn.getresponse()
        content = response.read(65537)
        check(len(content) <= 65536, "응답 크기를 초과했습니다.", 502)
        return dict(httpStatus=response.status, contentType=response.getheader("Content-Type", ""), body=content.decode())


class Vault:
    def __init__(self, db, key, send=send_https):
        self.db, self.cipher, self.send = db, AESGCM(key), send
        with closing(self.connect()) as conn:
            conn.execute("""CREATE TABLE IF NOT EXISTS credentials(
                name TEXT PRIMARY KEY, origin TEXT NOT NULL, header TEXT NOT NULL, bearer INTEGER NOT NULL,
                revision TEXT NOT NULL, key_version INTEGER NOT NULL, encrypted_value BLOB NOT NULL,
                updated_at INTEGER NOT NULL)""")

            conn.execute("""CREATE TABLE IF NOT EXISTS bash_grants(
                space TEXT NOT NULL, name TEXT NOT NULL REFERENCES credentials(name) ON DELETE CASCADE,
                revision TEXT NOT NULL, variable TEXT NOT NULL, PRIMARY KEY(space,name), UNIQUE(space,variable))""")

    def connect(self):
        conn = sqlite3.connect(self.db, timeout=5)
        conn.execute("PRAGMA foreign_keys=ON")
        conn.row_factory = sqlite3.Row
        return conn

    @staticmethod
    def aad(name, origin, header, bearer, revision):
        return json.dumps([1, name, origin, header, bool(bearer), revision], separators=(",", ":")).encode()

    def _decrypt(self, row):
        sealed = row["encrypted_value"]
        aad = self.aad(row["name"], row["origin"], row["header"], row["bearer"], row["revision"])
        return self.cipher.decrypt(sealed[:12], sealed[12:], aad).decode()

    def configure_bash(self, space, data):
        name, variable = alias(data.get("name")), data.get("variable")
        check(name != NAME and isinstance(variable, str) and (not variable or
              re.fullmatch(r"[A-Z][A-Z0-9_]{0,47}_(?:PAT|TOKEN|API_KEY)", variable)),
              "환경변수 이름은 영문 대문자로 시작하고 _PAT, _TOKEN, _API_KEY 중 하나로 끝나야 합니다.")
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            check(db.execute("SELECT 1 FROM credentials WHERE name=? AND revision=?",
                             (name, data.get("revision"))).fetchone(), "목록을 새로 여세요.", 409)
            # Older broker versions may rotate a key with foreign key enforcement disabled.
            db.execute("""DELETE FROM bash_grants WHERE space=? AND NOT EXISTS (
                           SELECT 1 FROM credentials c WHERE c.name=bash_grants.name AND c.revision=bash_grants.revision)""",
                       (space,))
            current = db.execute("SELECT variable FROM bash_grants WHERE space=? AND name=?", (space,name)).fetchone()
            check((current[0] if current else "") == data.get("previous"), "허용 설정이 바뀌었습니다. 다시 확인하세요.",409)
            db.execute("DELETE FROM bash_grants WHERE space=? AND name=?", (space,name))
            if variable:
                try:
                    db.execute("INSERT INTO bash_grants VALUES(?,?,?,?)", (space,name,data["revision"],variable))
                except sqlite3.IntegrityError as exc:
                    raise Failure("이미 사용 중인 환경변수 이름입니다.",409) from exc
        return {}

    def bash_environment(self, space, name):
        # Private runner channel only. Public settings and model tools return metadata.
        with closing(self.connect()) as db:
            row = db.execute("""SELECT c.*,g.variable FROM credentials c JOIN bash_grants g ON c.name=g.name
                              WHERE g.space=? AND c.name=? AND c.revision=g.revision""", (space,alias(name))).fetchone()
            check(row and name != NAME, "이 작업 공간에서 허용한 키가 아닙니다.",403)
            return {"variable":row["variable"],"value":self._decrypt(row)}

    def handle(self, action, data, *, bash_space=None):
        if action == "credential_request":
            return self.request(data)
        with closing(self.connect()) as conn, conn:
            if action == "credential_list":
                result = [dict(row) for row in conn.execute("""SELECT c.name,origin,header,bearer,c.revision,updated_at,
                            g.variable AS bashVariable FROM credentials c LEFT JOIN bash_grants g
                            ON c.name=g.name AND c.revision=g.revision AND g.space=? ORDER BY c.name""",(bash_space,))]
                for row in result:
                    row["bearer"] = bool(row["bearer"])
                    if not row["bashVariable"]:
                        del row["bashVariable"]
                return {"credentials": result}
            name = alias(data.get("name"))
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute("SELECT * FROM credentials WHERE name=?", (name,)).fetchone()
            if action == "credential_create":
                check(not row, "같은 이름이 있습니다.", 409)
                check(conn.execute("SELECT count(*) FROM credentials").fetchone()[0] < 100, "등록 한도를 초과했습니다.")
                origin, _ = address(data.get("origin"), origin=True)
                header, bearer = data.get("header"), data.get("bearer")
                check(isinstance(header, str) and re.fullmatch(r"Authorization|X-[a-z0-9-]{1,62}", header, re.I)
                      and isinstance(bearer, bool) and (not bearer or header.lower() == "authorization"), "인증 헤더를 확인하세요.")
            else:
                check(action in ("credential_replace", "credential_delete"), "지원하지 않는 작업입니다.")
                check(row and row["revision"] == data.get("revision"), "항목이 변경되었습니다. 목록을 새로 여세요.", 409)
                if action == "credential_delete":
                    conn.execute("DELETE FROM credentials WHERE name=?", (name,))
                    return {}
                origin, header, bearer = row["origin"], row["header"], bool(row["bearer"])
            token = data.get("token")
            check(isinstance(token, str) and re.fullmatch(r"[!-~]{8,8192}", token), "토큰 형식을 확인하세요.")
            nonce, revision = os.urandom(12), secrets.token_hex(16)
            sealed = nonce + self.cipher.encrypt(nonce, token.encode(), self.aad(name, origin, header, bearer, revision))
            conn.execute("INSERT OR REPLACE INTO credentials VALUES(?,?,?,?,?,1,?,?)",
                         (name, origin, header, bearer, revision, sealed, int(time.time())))
            return {"revision": revision} if action=="credential_create" else {}

    def request(self, data):
        name = data.get("credential")
        name = alias(name.removeprefix("shared:") if isinstance(name, str) else name)
        with closing(self.connect()) as conn:
            row = conn.execute("SELECT * FROM credentials WHERE name=?", (name,)).fetchone()
        check(row, "등록된 공유 인증정보가 없습니다.", 404)
        origin, url = address(data.get("url"))
        check(origin == row["origin"], "등록된 서버 주소와 일치하지 않습니다.", 403)
        method, headers, body = data.get("method"), data.get("headers", {}), data.get("body", "")
        check(method in ("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE"), "HTTP 메서드를 확인하세요.")
        check(isinstance(body, str) and len(body.encode()) <= 65536 and (not body or method not in ("HEAD","GET")), "본문을 확인하세요.")
        check(isinstance(headers, dict) and len(headers) <= 24 and len(json.dumps(headers)) <= 16384, "헤더를 확인하세요.")
        blocked = {"authorization","cookie","host","connection","transfer-encoding","content-length","upgrade","te",
                   "trailer","proxy-authorization","proxy-connection","expect","forwarded",row["header"].lower()}
        for key, value in headers.items():
            check(re.fullmatch(r"[A-Za-z0-9-]+", key) and key.lower() not in blocked
                  and not key.lower().startswith("x-forwarded-") and isinstance(value, str)
                  and re.fullmatch(r"[ -~]*", value), "사용할 수 없는 요청 헤더입니다.")
        token = self._decrypt(row)
        try:
            reply = self.send(url, method, {**headers, row["header"]: ("Bearer " if row["bearer"] else "")+token}, body.encode() if body else None)
        except (TimeoutError, socket.timeout) as error:
            raise Failure("외부 API 응답 시간 초과", 504) from error
        for field in ("contentType", "body"):
            for value in (token, json.dumps(token)[1:-1], quote(token, safe=""), quote_plus(token)):
                reply[field] = reply[field].replace(value, "[REDACTED]")
        return reply


def authorize(headers, scope):
    # Only authentication evidence goes to the existing session authority.
    with closing(HTTPConnection("127.0.0.1", 8781, timeout=4)) as conn:
        forwarded = {k:headers[k] for k in ("Cookie","Authorization","Origin") if headers.get(k)}
        if any(k in scope for k in ("calendar","calendarSpace","grant")):
            forwarded["X-Calendar-Authority"]=CALENDAR_KEY.read_text().strip()
        conn.request("POST", "/internal/credential-access", json.dumps(scope,ensure_ascii=False).encode(), {**forwarded,"Content-Type":"application/json"})
        response = conn.getresponse()
        if response.status>=500:raise CalendarError("로그인 서비스를 확인할 수 없습니다.",503)
        if response.status!=200:
            raise CalendarError("공유 웹에 로그인한 브라우저에서 링크를 다시 여세요.",403)
        return json.loads(response.read())


class Handler(BaseHTTPRequestHandler):
    timeout = 12
    def log_message(self, *args):
        pass

    def do_GET(self):
        if urlsplit(self.path).path.startswith(calendar_web.PREFIX):
            return calendar_web.handle(self,authorize)
        self.send_error(404)

    def do_POST(self):
        if urlsplit(self.path).path.startswith(calendar_web.PREFIX):
            return calendar_web.handle(self,authorize)
        try:
            check(self.path in ("/shared/credentials", "/turn", "/internal/bash-environment"), "경로 오류", 404)
            check(self.headers.get_content_type() == "application/json", "JSON 요청이 필요합니다.", 415)
            length = int(self.headers.get("Content-Length", 0))
            check(0 < length <= 480000, "요청 크기를 확인하세요.", 413)
            data = json.loads(self.rfile.read(length))
            check(isinstance(data, dict), "요청 형식을 확인하세요.")
            action = data.get("action")
            cal=getattr(self.server,"calendar",None)
            named=data.get("credential") in (NAME,"shared:"+NAME)
            context=None
            bash_space=None
            if self.path == "/internal/bash-environment":
                check(self.client_address[0]=="127.0.0.1" and set(data)=={"turn","runner","name","space"},
                      "실행 권한이 없습니다.",403)
                context=authorize({},{"turn":data["turn"],"runner":data["runner"]})
                check(context["space"]==data["space"],"작업 공간이 다릅니다.",403)
            elif self.path == "/turn":
                check(self.client_address[0] == "127.0.0.1" and action in ("credential_list","credential_request"), "권한이 없습니다.", 403)
                scope={"turn":data.pop("turn"),"runner":data.pop("runner")}
                if cal and (named or action=="credential_list"):scope["calendar"]=True
                context=authorize({},scope)
                bash_space=context["space"]
            elif action=="credential_bash" or (action=="credential_list" and "bashSpace" in data):
                bash_space=authorize(self.headers,{"bashSpace":data.get("bashSpace")})["space"]
            elif cal and (named or action=="credential_list" and "space" in data):
                scope={"calendar":"phone","space":data.get("space")}
                if named:
                    check(action=="credential_request" and data.get("turn") and data.get("runner"),"활성 폰 턴 권한이 필요합니다.",403)
                    scope.update(turn=data["turn"],runner=data["runner"])
                context=authorize(self.headers,scope)
            else:
                authorize(self.headers, {})
            if named and cal is None:
                with closing(self.server.vault.connect()) as db:
                    named=not db.execute("SELECT 1 FROM credentials WHERE name=?",(NAME,)).fetchone()
            if self.path=="/internal/bash-environment":
                result=self.server.vault.bash_environment(context["space"],data["name"])
            elif action=="credential_bash":
                result=self.server.vault.configure_bash(bash_space,data)
            elif named:
                check(context and context.get("turn") and action=="credential_request","캘린더 요청에는 활성 턴 권한이 필요합니다.",403)
                check(cal,"Google 캘린더 OAuth 운영 설정이 필요합니다.",503)
                check(context.get("origin")==cal.origin,"Google 캘린더 도메인 설정을 확인하세요.",503)
                value=cal.request(context,data)
                code=202 if value.get("status") in ("authorization_required","ready","notify") else 200
                result=dict(httpStatus=code,contentType="application/json",body=json.dumps(value,ensure_ascii=False))
            else:
                check(not (cal and data.get("name")==NAME and action=="credential_create"),"캘린더 연결 전용 이름입니다.",409)
                result=self.server.vault.handle(action,data,bash_space=bash_space)
                if action=="credential_list" and cal and context:
                    result["credentials"]=[r for r in result["credentials"] if r["name"]!=NAME]+[cal.metadata(context)]
            status = 200
        except (Failure,CalendarError) as error:
            status, result = error.status, {"error":str(error)}
        except (ValueError, KeyError, TypeError):
            status, result = 400, {"error":"요청 또는 응답 형식을 확인하세요."}
        except Exception:
            status, result = 502, {"error":"처리 결과를 확인할 수 없습니다. 쓰기 작업은 대상 서비스에서 확인하세요."}
        body = json.dumps(result).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    os.umask(0o077)
    server = ThreadingHTTPServer(("0.0.0.0",8782), Handler)
    server.vault = Vault("/vault/credentials.sqlite", Path("/run/shared-credential-key/key").read_bytes())
    server.calendar=Calendar.configured(server.vault,lambda scope:authorize({},scope))
    if server.calendar:
        threading.Thread(target=server.calendar.run,daemon=True).start()
    server.serve_forever()
