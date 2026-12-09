"""Private versioned skill repositories. Separate credentials and DB from feedback."""
import hashlib
import http.client
import json
import os
import re
import secrets
import socket
import sqlite3
import socketserver
import ssl
import time
import unicodedata
import uuid
from urllib.parse import urlsplit
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

PREFIX = '/android-agent-skills/'
MAX_PACKAGE = 262144
MAX_REQUEST = 600000


class Error(Exception):
    def __init__(self, code, status=400):
        self.code, self.status = code, status


def digest(text):
    return hashlib.sha256(text.encode('utf-8')).hexdigest()


def require(ok, code='INVALID_SKILL_ARGUMENTS'):
    if not ok:
        raise Error(code)


def integer(value, low=1, high=2147483647):
    require(type(value) is int and low <= value <= high)
    return value


def text(value, limit):
    require(type(value) is str and len(value) <= limit)
    return value


def validate(content, expected_hash):
    text(content, MAX_PACKAGE)
    require(len(content.encode('utf-8')) <= MAX_PACKAGE, 'SKILL_PACKAGE_TOO_LARGE')
    require(digest(content) == expected_hash, 'SKILL_PACKAGE_CHANGED')
    p = json.loads(content)
    allowed = {'schemaVersion', 'name', 'description', 'tags', 'files', 'runtime', 'entrypoint', 'inputSchema', 'requiredCapabilities', 'sources', 'appVersionAssumptions'}
    require(type(p) is dict and not p.keys() - allowed and type(p.get('schemaVersion')) is int and p['schemaVersion'] == 1)
    require(re.fullmatch(r'[a-z0-9]+(?:-[a-z0-9]+)*', text(p['name'], 64)) is not None)
    require(text(p['description'], 512).strip())
    require(type(p['tags']) is list and len(p['tags']) <= 32)
    for tag in p['tags']:
        text(tag, 64)
    files = p['files']
    require(type(files) is dict and 1 <= len(files) <= 32)
    require(type(files.get('SKILL.md')) is str and files['SKILL.md'].strip())
    for name, value in files.items():
        require(len(name) <= 180 and re.fullmatch(r'[A-Za-z0-9_-]+(?:[./][A-Za-z0-9_-]+)*', name) and '..' not in name, 'INVALID_SKILL_PATH')
        require(type(value) is str and '\0' not in value and len(value.encode('utf-8')) <= 131072, 'INVALID_SKILL_FILE')
    if 'entrypoint' in p:
        require(type(p['entrypoint']) is str and p['entrypoint'] in files and type(p.get('runtime')) is str and p['runtime'] and type(p.get('inputSchema')) is dict)
    if 'requiredCapabilities' in p:
        require(type(p['requiredCapabilities']) is list and len(p['requiredCapabilities']) <= 32)
        for cap in p['requiredCapabilities']:
            require(type(cap) is dict)
            text(cap['id'], 128)
            integer(cap['version'], 0)
    return p


def normalized(value):
    return unicodedata.normalize('NFC', value).lower()


class FeedbackIdentity:
    """Validate the shared bearer through the existing auth service on every request."""
    def __init__(self, url, cafile, connect_host=None):
        self.url=urlsplit(url)
        require(self.url.scheme=='https' and self.url.hostname and not self.url.username and not self.url.query, 'INVALID_IDENTITY_ENDPOINT')
        self.context=ssl.create_default_context(cafile=cafile)
        self.connect_host=connect_host

    def __call__(self, auth):
        connection=http.client.HTTPSConnection(self.url.hostname,self.url.port or 443,timeout=8,context=self.context)
        if self.connect_host:
            # Connect through cluster service DNS, retaining the certificate's actual TLS hostname.
            connection._create_connection=lambda address,timeout,source_address=None: socket.create_connection((self.connect_host,address[1]),timeout,source_address)
        try:
            connection.request('POST',self.url.path,b'{}',{'Content-Type':'application/json','Authorization':auth})
            response=connection.getresponse()
            data=response.read(16385)
            if response.status in (401,403):raise Error('UNAUTHORIZED',401)
            if response.status!=200 or len(data)>16384:raise Error('IDENTITY_UNAVAILABLE',503)
            identity=json.loads(data)
            require(identity.get('schemaVersion')==1 and 'skills' in identity.get('scopes',[]),'SKILLS_SCOPE_REQUIRED')
            identity['ownerId']=str(uuid.UUID(identity['ownerId']))
            return identity
        except Error:
            raise
        except Exception:
            raise Error('IDENTITY_UNAVAILABLE',503)
        finally:
            connection.close()


class Backend:
    def __init__(self, root, identity=None, reader_config=None):
        self.reader_config = reader_config
        self.identity=identity
        self.root = Path(root)
        self.root.mkdir(parents=True, exist_ok=True)
        self.path = self.root / 'skills.sqlite'
        self.db = sqlite3.connect(self.path)
        self.db.row_factory = sqlite3.Row
        self.db.executescript('''
        PRAGMA foreign_keys=ON;
        PRAGMA journal_mode=WAL;
        PRAGMA synchronous=FULL;
        CREATE TABLE IF NOT EXISTS repositories(id TEXT PRIMARY KEY, created REAL NOT NULL);
        CREATE TABLE IF NOT EXISTS devices(tokenHash TEXT PRIMARY KEY, repository TEXT NOT NULL REFERENCES repositories(id));
        CREATE TABLE IF NOT EXISTS pairs(codeHash TEXT PRIMARY KEY, repository TEXT NOT NULL REFERENCES repositories(id), expires REAL NOT NULL);
        CREATE TABLE IF NOT EXISTS skills(repository TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL, deleted INTEGER NOT NULL, name TEXT NOT NULL, description TEXT NOT NULL, tags TEXT NOT NULL, searchText TEXT NOT NULL, compatibility TEXT NOT NULL, created REAL NOT NULL, updated REAL NOT NULL, PRIMARY KEY(repository,id));
        CREATE TABLE IF NOT EXISTS revisions(repository TEXT NOT NULL, skill TEXT NOT NULL, revision INTEGER NOT NULL, content TEXT NOT NULL, packageHash TEXT NOT NULL, deleted INTEGER NOT NULL, created REAL NOT NULL, PRIMARY KEY(repository,skill,revision));
        CREATE TABLE IF NOT EXISTS mutations(repository TEXT NOT NULL, request TEXT NOT NULL, payloadHash TEXT NOT NULL, result TEXT NOT NULL, created REAL NOT NULL, PRIMARY KEY(repository,request));
        CREATE TABLE IF NOT EXISTS terms(repository TEXT NOT NULL, term TEXT NOT NULL, skill TEXT NOT NULL, PRIMARY KEY(repository,term,skill));
        ''')
        os.chmod(self.path, 0o600)
        self.attempts = []

    def pair_code(self, repository=None):
        require(self.identity is None,'USE_SHARED_SERVER_CONNECTION')
        with self.db:
            if repository is None:
                repository = str(uuid.uuid4())
                self.db.execute('INSERT INTO repositories VALUES (?,?)', (repository, time.time()))
            require(self.db.execute('SELECT 1 FROM repositories WHERE id=?', (repository,)).fetchone(), 'REPOSITORY_NOT_FOUND')
            code = secrets.token_urlsafe(24)
            self.db.execute('INSERT INTO pairs VALUES (?,?,?)', (digest(code), repository, time.time() + 86400))
        return {'repositoryId': repository, 'code': code}

    def authenticate(self, auth):
        require(type(auth) is str and auth.startswith('Bearer '), 'UNAUTHORIZED')
        if self.identity is not None:
            identity=self.identity(auth)
            require('skills' in identity.get('scopes',[]),'SKILLS_SCOPE_REQUIRED')
            repo=str(uuid.UUID(identity['ownerId']))
            with self.db:
                self.db.execute('INSERT OR IGNORE INTO repositories VALUES (?,?)',(repo,time.time()))
            return repo
        row = self.db.execute('SELECT repository FROM devices WHERE tokenHash=?', (digest(auth[7:]),)).fetchone()
        if not row:
            raise Error('UNAUTHORIZED', 401)
        return row[0]

    @staticmethod
    def summary(row):
        return {'scope': 'repository', 'skillId': row['id'], 'revision': row['revision'], 'name': row['name'], 'description': row['description'], 'tags': json.loads(row['tags']), 'deleted': bool(row['deleted']), 'createdAt': row['created'], 'updatedAt': row['updated'], **json.loads(row['compatibility'])}

    def current(self, repo, skill):
        row = self.db.execute('SELECT * FROM skills WHERE repository=? AND id=?', (repo, text(skill, 64))).fetchone()
        if not row:
            raise Error('SKILL_NOT_FOUND', 404)
        return row

    def revision(self, repo, skill, revision):
        row = self.db.execute('SELECT * FROM revisions WHERE repository=? AND skill=? AND revision=?', (repo, skill, integer(revision))).fetchone()
        if not row:
            raise Error('SKILL_REVISION_NOT_FOUND', 404)
        validate(row['content'], row['packageHash'])
        return row

    def index(self, repo, skill, value, deleted):
        self.db.execute('DELETE FROM terms WHERE repository=? AND skill=?', (repo, skill))
        if deleted:
            return
        # Indexed Unicode character bigrams work with Korean partial terms; verify full terms after intersection.
        value = normalized(value)
        terms = set(value) | {value[i:i+2] for i in range(len(value)-1)}
        self.db.executemany('INSERT INTO terms VALUES (?,?,?)', ((repo, term, skill) for term in sorted(terms)))

    def handle(self, action, auth, a):
        require(type(a) is dict)
        if self.identity is not None and action in ('pair','revoke'):
            raise Error('USE_SHARED_SERVER_CONNECTION')
        if action == 'pair':
            require(set(a) == {'code'})
            now = time.time()
            self.attempts = [t for t in self.attempts if t > now - 60]
            require(len(self.attempts) < 10, 'PAIR_RATE_LIMIT')
            self.attempts.append(now)
            with self.db:
                row = self.db.execute('SELECT * FROM pairs WHERE codeHash=? AND expires>?', (digest(text(a['code'], 128)), now)).fetchone()
                require(row, 'INVALID_PAIR_CODE')
                token = secrets.token_urlsafe(48)
                self.db.execute('INSERT INTO devices VALUES (?,?)', (digest(token), row['repository']))
                self.db.execute('DELETE FROM pairs WHERE codeHash=?', (row['codeHash'],))
            return {'status': 'ready', 'token': token, 'repositoryId': row['repository']}
        publisher = isinstance(auth, str) and auth.startswith('SkillPublisher ')
        if publisher or (isinstance(auth, str) and auth.startswith('SkillReader ')):
            token = auth.split(' ', 1)[1]
            if self.reader_config is None or not re.fullmatch(r'[a-f0-9]{64}', token):
                raise Error('UNAUTHORIZED', 401)
            try:
                key = 'publish-token-sha256' if publisher else 'token-sha256'
                expected = (self.reader_config / key).read_text().strip()
                repo = str(uuid.UUID((self.reader_config / 'repository-id').read_text().strip()))
            except (OSError, ValueError):
                raise Error('UNAUTHORIZED', 401) from None
            if not secrets.compare_digest(digest(token), expected):
                raise Error('UNAUTHORIZED', 401)
            if publisher and action != 'upload':
                raise Error('UPLOAD_ONLY_REPOSITORY', 403)
            if not publisher and (action not in ('search', 'inspect') or a.get('includeDeleted')):
                raise Error('READ_ONLY_REPOSITORY', 403)
            if action == 'inspect' and self.current(repo, a['skillId'])['deleted']:
                raise Error('SKILL_NOT_FOUND', 404)
        else:
            repo = self.authenticate(auth)
        if action == 'revoke':
            require(not a)
            with self.db:
                self.db.execute('DELETE FROM devices WHERE tokenHash=?', (digest(auth[7:]),))
            return {'status': 'ready'}
        if action == 'status':
            require(not a)
            return {'status': 'ready', 'repositoryId': repo, 'scope': 'repository', 'schemaVersion': 1}
        if action == 'receipt':
            require(set(a) == {'requestId'})
            row = self.db.execute('SELECT result FROM mutations WHERE repository=? AND request=?', (repo, text(a['requestId'], 128))).fetchone()
            return json.loads(row[0]) if row else {'status': 'not_found', 'requestId': a['requestId']}
        if action == 'search':
            require(not set(a) - {'query', 'cursor', 'limit', 'includeDeleted'})
            query = normalized(text(a.get('query', ''), 256)).strip()
            cursor = text(a.get('cursor', ''), 64)
            limit = integer(a.get('limit', 20), 1, 50)
            include_deleted = a.get('includeDeleted', False)
            require(type(include_deleted) is bool)
            words = query.split()
            sql = 'SELECT * FROM skills s WHERE repository=? AND id>?'
            params = [repo, cursor]
            if not include_deleted:
                sql += ' AND deleted=0'
            if words and not include_deleted:
                grams = sorted({w[i:i+2] for w in words for i in range(max(1,len(w)-1))})[:64]
                for gram in grams:
                    sql += ' AND EXISTS(SELECT 1 FROM terms t WHERE t.repository=s.repository AND t.skill=s.id AND t.term=?)'
                    params.append(gram)
            # Search only stored index text; no package downloads or parsing on this path.
            for word in words:
                sql += ' AND instr(searchText,?)>0'
                params.append(word)
            rows = self.db.execute(sql + ' ORDER BY id LIMIT ?', params + [limit+1]).fetchall()
            return {'status': 'read', 'repositoryId': repo, 'skills': [self.summary(r) for r in rows[:limit]], 'nextCursor': rows[limit-1]['id'] if len(rows)>limit else ''}
        if action in ('inspect', 'versions'):
            require(not set(a) - ({'skillId', 'revision'} if action == 'inspect' else {'skillId'}))
            current = self.current(repo, a['skillId'])
            if action == 'versions':
                rows = self.db.execute('SELECT revision,packageHash,deleted,created FROM revisions WHERE repository=? AND skill=? ORDER BY revision', (repo, current['id'])).fetchall()
                return {'status': 'read', 'repositoryId': repo, 'skillId': current['id'], 'versions': [dict(r) for r in rows]}
            row = self.revision(repo, current['id'], a.get('revision', current['revision']))
            return {'status': 'read', 'scope': 'repository', 'repositoryId': repo, 'skillId': current['id'], 'revision': row['revision'], 'packageHash': row['packageHash'], 'content': row['content'], 'deleted': bool(current['deleted']), 'verification': 'unverified_on_this_device'}
        require(action in ('upload', 'remove', 'restore'), 'OPERATION_UNSUPPORTED')
        require(a.get('repositoryId') == repo, 'REPOSITORY_CHANGED')
        allowed = {'requestId', 'skillId', 'expectedRevision', 'repositoryId'} | ({'content', 'packageHash'} if action=='upload' else {'revision'} if action=='restore' else set())
        require(not set(a)-allowed)
        request = text(a['requestId'], 128)
        require(re.fullmatch(r'[A-Za-z0-9_-]{8,128}', request))
        payload = digest(json.dumps({'action':action,'arguments':a}, sort_keys=True, ensure_ascii=False, separators=(',', ':')))
        with self.db:
            self.db.execute('BEGIN IMMEDIATE')
            prior = self.db.execute('SELECT * FROM mutations WHERE repository=? AND request=?', (repo, request)).fetchone()
            if prior:
                require(prior['payloadHash'] == payload, 'REQUEST_ID_CONFLICT')
                return json.loads(prior['result'])
            require(self.db.execute('SELECT count(*) FROM mutations WHERE repository=? AND created>?', (repo,time.time()-86400)).fetchone()[0]<1000, 'REPOSITORY_WRITE_LIMIT')
            skill = a.get('skillId')
            current = self.current(repo, skill) if skill else None
            expected = integer(a['expectedRevision'], 0)
            if expected != (current['revision'] if current else 0):
                result = {'status':'conflict','currentRevision':current['revision'] if current else 0}
                if publisher:
                    result['repositoryId'] = repo
            else:
                require(current is not None or action=='upload', 'SKILL_NOT_FOUND')
                if not current:
                    require(self.db.execute('SELECT count(*) FROM skills WHERE repository=?', (repo,)).fetchone()[0]<1000, 'REPOSITORY_SKILL_LIMIT')
                revision = expected+1
                require(revision<=256, 'REPOSITORY_REVISION_LIMIT')
                if action=='upload':
                    require(current is None or not current['deleted'], 'SKILL_REMOVED')
                    content, package_hash = a['content'], a['packageHash']
                else:
                    old = self.revision(repo, skill, a['revision'] if action=='restore' else expected)
                    content, package_hash = old['content'], old['packageHash']
                package = validate(content, package_hash)
                if publisher and not current and self.db.execute(
                    'SELECT 1 FROM skills WHERE repository=? AND name=? AND deleted=0', (repo, package['name'])
                ).fetchone():
                    raise Error('SKILL_NAME_EXISTS', 409)
                require(self.db.execute('SELECT coalesce(sum(length(cast(content AS BLOB))),0) FROM revisions WHERE repository=?', (repo,)).fetchone()[0]+len(content.encode())<=256*1024*1024, 'REPOSITORY_QUOTA')
                skill = skill or str(uuid.uuid4())
                now = time.time()
                deleted = action=='remove'
                search_text = normalized(' '.join([package['name'],package['description'],' '.join(package['tags']),package['files']['SKILL.md']]))
                self.db.execute('INSERT OR REPLACE INTO skills VALUES (?,?,?,?,?,?,?,?,?,?,?)', (repo,skill,revision,int(deleted),package['name'],package['description'],json.dumps(package['tags'],ensure_ascii=False),search_text,json.dumps({'runtime':package.get('runtime','instructions'),'requiredCapabilities':package.get('requiredCapabilities',[]),'packageHash':package_hash,'excerpt':package['files']['SKILL.md'][:160]},ensure_ascii=False),current['created'] if current else now,now))
                self.db.execute('INSERT INTO revisions VALUES (?,?,?,?,?,?,?)', (repo,skill,revision,content,package_hash,int(deleted),now))
                self.index(repo,skill,search_text,deleted)
                result = {'status':'ready','repositoryId':repo,'skillId':skill,'revision':revision,'packageHash':package_hash,'deleted':deleted}
            result['requestId'] = request
            self.db.execute('INSERT INTO mutations VALUES (?,?,?,?,?)', (repo,request,payload,json.dumps(result),time.time()))
        return result

    def backup(self, target):
        target = Path(target)
        require(not target.exists(), 'BACKUP_TARGET_EXISTS')
        dest = sqlite3.connect(target)
        try:
            self.db.backup(dest)
        finally:
            dest.close()
        os.chmod(target, 0o600)
        return digest_file(target)

    def verify(self):
        require(self.db.execute('PRAGMA integrity_check').fetchone()[0]=='ok','BACKUP_CORRUPT')
        for r in self.db.execute('SELECT content,packageHash FROM revisions'):
            validate(r['content'],r['packageHash'])
        for r in self.db.execute('SELECT * FROM skills'):
            latest=self.revision(r['repository'],r['id'],r['revision'])
            require(latest['deleted']==r['deleted'],'BACKUP_CORRUPT')
        return {'repositories':self.db.execute('SELECT count(*) FROM repositories').fetchone()[0], 'revisions':self.db.execute('SELECT count(*) FROM revisions').fetchone()[0]}


def digest_file(path):
    h=hashlib.sha256()
    with open(path,'rb') as f:
        for block in iter(lambda:f.read(65536),b''):
            h.update(block)
    return h.hexdigest()


def serve():
    identity=FeedbackIdentity(os.environ['FEEDBACK_IDENTITY_URL'],os.environ['FEEDBACK_CA'],os.environ.get('FEEDBACK_CONNECT_HOST'))
    backend=Backend(os.environ['STATE_DIR'],identity,Path('/run/skill-reader'))
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args):
            pass  # No tokens, requests or private package text in HTTP logs.
        def do_POST(self):
            self.connection.settimeout(40)
            try:
                require(self.path.startswith(PREFIX),'NOT_FOUND')
                length=int(self.headers.get('Content-Length','0'))
                require(0<length<=MAX_REQUEST,'REQUEST_TOO_LARGE')
                raw=self.rfile.read(length)
                require(len(raw)==length)
                result=backend.handle(self.path[len(PREFIX):],self.headers.get('Authorization',''),json.loads(raw))
                code=200
            except Error as e:
                code,result=e.status,{'error':e.code}
            except (ValueError,KeyError,TypeError,UnicodeError):
                code,result=400,{'error':'INVALID_SKILL_ARGUMENTS'}
            except Exception:
                code,result=500,{'error':'SKILLS_SERVER_ERROR'}
            body=json.dumps(result,ensure_ascii=False).encode()
            self.send_response(code);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)
    class Server(HTTPServer):
        def server_bind(self):
            # Startup must not depend on reverse DNS, including network-isolated recovery.
            socketserver.TCPServer.server_bind(self)
            self.server_name='skills'
            self.server_port=self.server_address[1]
    http=Server(('0.0.0.0',8080),Handler)
    tls=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain('/secrets/tls.crt','/secrets/tls.key')
    http.socket=tls.wrap_socket(http.socket,server_side=True)
    http.serve_forever()


if __name__=='__main__':
    serve()
