#!/usr/bin/env python3
"""Ephemeral, bounded six-digit rendezvous for connectivity tests only."""
import json
import os
from pathlib import Path
from turn_credentials import mint
from links import Links, LinkError
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PUBLIC_HOST = os.environ.get('TURN_HOST', '168.107.63.17')
BROWSER_ORIGINS = frozenset(os.environ.get('SIGNAL_ORIGINS', f'http://{PUBLIC_HOST} https://{PUBLIC_HOST}').split())
TTL = 120
MAX_BODY = 110000
TOKEN = re.compile(r'^[a-f0-9]{64}$')
LINK_ACTIONS = ('link_register','link_config','link_offer','link_answer','link_poll','link_revoke')
links = Links(os.environ.get('LINK_DB', ':memory:'))


class Rejected(Exception):
    def __init__(self, status, message):
        self.status, self.message = status, message


def envelope(value, kind):
    now = int(time.time() * 1000)
    if not isinstance(value, dict):
        raise Rejected(400, '연결 정보 형식이 올바르지 않습니다.')
    if (value.get('v') != 1 or value.get('type') != kind or value.get('mode') not in ('direct', 'relay')
            or not re.fullmatch(r'[a-f0-9]{32}', str(value.get('session', '')))
            or type(value.get('created')) is not int or type(value.get('expires')) is not int
            or value['expires'] - value['created'] != 600000
            or value['created'] > now + 30000 or value['expires'] <= now):
        raise Rejected(400, '만료되었거나 지원하지 않는 연결 정보입니다.')
    sdp = value.get('sdp')
    if (not isinstance(sdp, str) or len(sdp) > 100000
            or len(re.findall(r'^m=', sdp, re.M)) != 1
            or not re.search(r'^m=application ', sdp, re.M)
            or not re.search(r'^a=fingerprint:sha-256 ', sdp, re.M)
            or (value['mode'] == 'direct' and re.search(r' typ relay(?: |\r?$)', sdp, re.M))):
        raise Rejected(400, '데이터 연결 시험용 정보만 사용할 수 있습니다.')
    return {k: value[k] for k in ('v', 'type', 'mode', 'session', 'created', 'expires', 'sdp')}


def ice_settings(mode):
    host = os.environ.get('TURN_HOST', '168.107.63.17')
    if mode == 'direct':
        return {'stunUrls': [f'stun:{host}:3478']}
    if mode != 'relay':
        raise Rejected(400, '연결 방식을 확인해 주세요.')
    try:
        secret = Path(os.environ['TURN_SECRET_FILE']).read_text().strip()
        settings = mint(secret, host, lifetime=900)
    except (KeyError, OSError, ValueError):
        raise Rejected(503, '중계 서버 준비 중입니다. 잠시 후 다시 시도해 주세요.')
    settings['turnUrls'].append(f'turn:{host}:3478?transport=tcp')
    return settings


class Rooms:
    def __init__(self, clock=time.monotonic):
        self.clock, self.rooms, self.limits = clock, {}, {}
        self.lock = threading.Lock()

    def handle(self, data, client):
        with self.lock:
            now = self.clock()
            self.rooms = {c: r for c, r in self.rooms.items() if r['deadline'] > now}
            self.limits = {k: v for k, v in self.limits.items() if now - v[0] < 60}
            action = data.get('action')
            if action not in ('config', 'create', 'join', 'answer', 'poll', 'cancel') + LINK_ACTIONS:
                raise Rejected(400, '지원하지 않는 요청입니다.')
            # Includes misses. No spoofable forwarded IP headers; proxy users share this cap.
            for key, maximum in ((('all', 'all'), 3000), ((client, action), 20 if action in ('config', 'create', 'join','link_register','link_offer','link_config') else 600)):
                if key not in self.limits and len(self.limits) >= 4096:
                    raise Rejected(429, '잠시 후 다시 시도해 주세요.')
                start, count = self.limits.get(key, (now, 0))
                if count >= maximum:
                    raise Rejected(429, '요청이 많습니다. 1분 후 다시 시도해 주세요.')
                self.limits[key] = (start, count + 1)
            if action in LINK_ACTIONS:
                return links.handle(data, envelope, ice_settings)
            if action == 'config':
                return ice_settings(data.get('mode'))
            if action == 'create':
                offer = envelope(data.get('offer'), 'offer')
                if len(self.rooms) >= 200:
                    raise Rejected(503, '연결 대기가 많습니다. 잠시 후 다시 시도해 주세요.')
                while True:
                    code = f'{secrets.randbelow(1000000):06d}'
                    if code not in self.rooms:
                        break
                owner = secrets.token_hex(32)
                self.rooms[code] = dict(owner=owner, guest=None, offer=offer, answer=None, deadline=now + TTL)
                return dict(code=code, token=owner, expiresIn=TTL)
            code, token = data.get('code'), data.get('token')
            if not isinstance(code, str) or not re.fullmatch(r'[0-9]{6}', code) or not isinstance(token, str) or not TOKEN.fullmatch(token):
                raise Rejected(400, '6자리 숫자 코드를 확인해 주세요.')
            room = self.rooms.get(code)
            if not room:
                raise Rejected(410, '없거나 만료된 코드입니다. 새 코드를 만들어 주세요.')
            if action == 'join':
                if room['guest'] and not secrets.compare_digest(room['guest'], token):
                    raise Rejected(409, '이미 사용한 코드입니다. 새 코드를 만들어 주세요.')
                if data.get('mode') != room['offer']['mode']:
                    raise Rejected(409, '상대와 같은 연결 방식을 선택해 주세요.')
                room['guest'] = token
                return dict(offer=room['offer'])
            owner = secrets.compare_digest(room['owner'], token)
            guest = room['guest'] is not None and secrets.compare_digest(room['guest'], token)
            if (action == 'poll' and not owner) or (action == 'answer' and not guest) or (action == 'cancel' and not (owner or guest)):
                raise Rejected(403, '이 연결의 접근 권한이 없습니다.')
            if action == 'answer':
                answer = envelope(data.get('answer'), 'answer')
                if any(answer[k] != room['offer'][k] for k in ('session', 'mode', 'created', 'expires')):
                    raise Rejected(409, '현재 시험에 해당하는 응답이 아닙니다.')
                if room['answer'] is not None and room['answer'] != answer:
                    raise Rejected(409, '이미 응답한 연결입니다.')
                room['answer'] = answer
                return dict(ok=True)
            if action == 'poll':
                return dict(answer=room['answer'])
            del self.rooms[code]
            return dict(ok=True)


rooms = Rooms()


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(8)

    def log_message(self, *_):
        pass  # Never log request URL/body, code, token or SDP.

    def reply(self, status, value):
        body = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_GET(self):
        self.reply(200 if self.path == '/health' else 404, {'ok': self.path == '/health'})

    def do_POST(self):
        action, status = 'invalid', 400
        try:
            if self.path != '/android-agent/connection-api':
                raise Rejected(404, 'Not found')
            if self.headers.get('Origin') is not None and self.headers['Origin'] not in BROWSER_ORIGINS:
                raise Rejected(403, '허용되지 않은 요청입니다.')
            if self.headers.get('Content-Type', '').split(';')[0] != 'application/json':
                raise Rejected(415, 'JSON 요청이 필요합니다.')
            length = int(self.headers.get('Content-Length', '0'))
            if not 0 < length <= MAX_BODY:
                raise Rejected(413, '요청 크기를 확인해 주세요.')
            data = json.loads(self.rfile.read(length))
            if not isinstance(data, dict):
                raise ValueError()
            action = data.get('action') if data.get('action') in ('config', 'create', 'join', 'answer', 'poll', 'cancel') + LINK_ACTIONS else 'invalid'
            if action in LINK_ACTIONS and os.environ.get('LINK_REQUIRE_TLS') == '1' and self.headers.get('X-Forwarded-Proto') != 'https':
                raise Rejected(403, '기기 연결은 HTTPS 주소를 사용해 주세요.')
            value = rooms.handle(data, self.client_address[0])
            status = 200
            self.reply(status, value)
        except (Rejected, LinkError) as e:
            status = e.status
            self.reply(status, {'error': e.message})
        except (ValueError, TypeError, TimeoutError):
            self.reply(400, {'error': '요청 형식을 확인해 주세요.'})
        finally:
            if action not in ('poll','link_poll') or status != 200:
                print(json.dumps({'at': int(time.time()), 'action': action, 'status': status}), flush=True)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, *args):
        self.slots = threading.BoundedSemaphore(32)
        super().__init__(*args)
    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except Exception:
            self.slots.release()
            raise
    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.slots.release()
    def service_actions(self):
        with rooms.lock:
            now = rooms.clock()
            rooms.rooms = {c: r for c, r in rooms.rooms.items() if r['deadline'] > now}


if __name__ == '__main__':
    Server(('0.0.0.0', 8080), Handler).serve_forever()
