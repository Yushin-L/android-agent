#!/usr/bin/env python3
"""One-shot Android Agent sign-in for a PC. Requires Python 3, no extra packages."""
import secrets
import socket
import sys
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlencode, urlsplit

# Filled from the server's configured HTTPS origin when downloading this file.
ORIGIN = "__SHARED_ORIGIN__"


class Callback(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass  # The request URL contains a short-lived code.

    def setup(self):
        super().setup()
        self.connection.settimeout(3)

    def do_GET(self):
        try:
            url = urlsplit(self.path)
            if (
                self.headers.get("Host") != self.server.address
                or url.scheme
                or url.netloc
                or url.path != "/auth/callback"
                or len(self.path) > 16384
            ):
                return self.send_error(404)
            query = parse_qs(url.query, keep_blank_values=True, max_num_fields=16)
            fields = {}
            for key in ("state", "code", "client_id", "error", "iss"):
                if key in query:
                    (value,) = query[key]
                    if not value or len(value) > 4096 or not value.isascii() or not value.isprintable():
                        raise ValueError()
                    fields[key] = value
            if not fields.get("state", "").startswith(self.server.listener + "."):
                raise ValueError()
            if ("code" in fields) == ("error" in fields):
                raise ValueError()
            if fields.get("iss", "https://auth.openai.com") != "https://auth.openai.com":
                raise ValueError()
        except ValueError:
            return self.send_error(400)
        # Fragments are not sent in the HTTP request. The original web tab verifies
        # the state, removes the fragment and POSTs only to its own signed-in session.
        self.send_response(303)
        self.send_header("Location", self.server.page + "#" + urlencode(fields))
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", "0")
        self.end_headers()
        self.server.received = True


class Listener(HTTPServer):
    allow_reuse_address = False

    def __init__(self, origin):
        super().__init__(("127.0.0.1", 0), Callback)
        self.address = "127.0.0.1:" + str(self.server_port)
        self.page = origin + "/shared/connect.html"
        self.listener = secrets.token_urlsafe(16)
        self.start = self.page + "#" + urlencode({"port": self.server_port, "listener": self.listener})
        self.received = False
        self.timeout = 0.5

    def server_bind(self):
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()

    def handle_error(self, request, client_address):
        pass  # Never print request details, including on disconnect.


def main():
    if not ORIGIN.startswith("https://"):
        sys.exit("Download freehand_login.py from your Android Agent HTTPS site.")
    with Listener(ORIGIN) as listener:
        print("Android Agent | " + ORIGIN)
        print("이 창을 열어 두고 웹에 로그인한 브라우저에서 10분 안에 승인하세요.")
        print("브라우저가 열리지 않으면 다음 주소를 같은 PC에서 여세요.")
        print(listener.start, flush=True)
        deadline = time.monotonic() + 600
        webbrowser.open(listener.start, new=2)
        while time.monotonic() < deadline:
            listener.handle_request()
            if listener.received:
                print("브라우저에서 연결 결과를 확인하세요.")
                return
    sys.exit("시간이 만료되었습니다. 도우미를 다시 실행하세요.")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit("로그인을 중단했습니다.")
