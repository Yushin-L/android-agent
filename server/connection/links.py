"""Seven-day device grants. Only token hashes persist; SDP remains short-lived memory."""
import hashlib
import re
import secrets
import sqlite3
import threading
import time

WEEK = 7 * 86400
HEX = re.compile(r'^[a-f0-9]{64}$')
ID = re.compile(r'^[a-f0-9]{32}$')


class LinkError(Exception):
    def __init__(self, status, message):
        self.status, self.message = status, message


class Links:
    def __init__(self, path=':memory:', clock=time.time):
        self.clock, self.lock, self.mail = clock, threading.Lock(), {}
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.execute('CREATE TABLE IF NOT EXISTS links(id TEXT PRIMARY KEY, phone TEXT NOT NULL, web TEXT NOT NULL, expires INTEGER NOT NULL)')
        self.db.commit()

    @staticmethod
    def digest(value):
        return hashlib.sha256(value.encode()).hexdigest()

    def handle(self, data, validate, config):
        with self.lock:
            now = int(self.clock())
            self.db.execute('DELETE FROM links WHERE expires<=?', (now,))
            self.db.commit()
            self.mail = {k: v for k, v in self.mail.items() if v['deadline'] > now}
            action, ident = data.get('action'), data.get('link')
            if not isinstance(ident, str) or not ID.fullmatch(ident):
                raise LinkError(400, '연결 정보를 확인해 주세요.')
            if action == 'link_register':
                phone, web, expires = data.get('phone'), data.get('web'), data.get('expires')
                if (not isinstance(phone, str) or not HEX.fullmatch(phone) or not isinstance(web, str)
                    or not HEX.fullmatch(web) or phone == web or type(expires) is not int
                    or not now < expires <= now + WEEK):
                    raise LinkError(400, '기기 등록 정보를 확인해 주세요.')
                existing = self.db.execute('SELECT phone,web,expires FROM links WHERE id=?', (ident,)).fetchone()
                row = (self.digest(phone), self.digest(web), expires)
                if existing:
                    if existing != row:
                        raise LinkError(409, '이미 등록된 연결입니다.')
                else:
                    if self.db.execute('SELECT count(*) FROM links').fetchone()[0] >= 256:
                        raise LinkError(503, '등록 가능한 기기 수를 초과했습니다.')
                    self.db.execute('INSERT INTO links VALUES(?,?,?,?)', (ident, *row)); self.db.commit()
                return {'ok': True, 'expires': expires}
            role, token = data.get('role'), data.get('token')
            if role not in ('phone', 'web') or not isinstance(token, str) or not HEX.fullmatch(token):
                raise LinkError(403, '기기 연결 권한이 없습니다.')
            row = self.db.execute('SELECT phone,web,expires FROM links WHERE id=?', (ident,)).fetchone()
            if row is None or not secrets.compare_digest(row[0 if role == 'phone' else 1], self.digest(token)):
                raise LinkError(403, '기기 연결이 만료되었거나 해제되었습니다. 새 코드로 연결하세요.')
            if action == 'link_revoke':
                self.db.execute('DELETE FROM links WHERE id=?', (ident,)); self.db.commit(); self.mail.pop(ident, None)
                return {'ok': True}
            if action == 'link_config':
                return config('relay')
            if action == 'link_offer':
                if role != 'web': raise LinkError(403, '허용되지 않은 요청입니다.')
                offer = validate(data.get('offer'), 'offer')
                if offer['mode'] != 'relay': raise LinkError(400, '중계 연결만 지원합니다.')
                self.mail[ident] = {'offer': offer, 'answer': None, 'deadline': now + 120}
                return {'ok': True}
            if action == 'link_answer':
                if role != 'phone': raise LinkError(403, '허용되지 않은 요청입니다.')
                answer = validate(data.get('answer'), 'answer'); box = self.mail.get(ident)
                if box is None or any(answer[k] != box['offer'][k] for k in ('session', 'mode', 'created', 'expires')):
                    raise LinkError(409, '현재 연결에 해당하는 응답이 아닙니다.')
                if box['answer'] is not None and box['answer'] != answer: raise LinkError(409, '이미 응답한 연결입니다.')
                box['answer'] = answer
                return {'ok': True}
            if action == 'link_poll':
                box = self.mail.get(ident)
                return {'expires': row[2], 'offer': box['offer'] if box and role == 'phone' else None,
                        'answer': box['answer'] if box and role == 'web' else None}
            raise LinkError(400, '지원하지 않는 요청입니다.')
