"""Read-only document endpoint for the Chrome controller on its private service port."""
import hmac
import os
import re
import stat
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import browser_access
import library
from preview import preview_bytes
from store import Error, ident, require

MEMORY_RESOURCE_LIMIT = 50 * 1024 * 1024
IMAGES = {".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".jfif": "image/jpeg",
          ".gif": "image/gif", ".webp": "image/webp", ".avif": "image/avif", ".bmp": "image/bmp"}
HTML = {".htm", ".html"}
ASSETS = {**IMAGES, ".css": "text/css", ".js": "text/javascript", ".woff": "font/woff", ".woff2": "font/woff2"}


VIDEO_TYPES = {".mp4": "video/mp4", ".m4v": "video/mp4", ".webm": "video/webm"}


def send_video(handler, blob, name, window=None):
    mime = VIDEO_TYPES.get(Path(name).suffix.lower())
    require(mime, "지원하지 않는 동영상 형식입니다.", 415)
    with blob.open("rb") as stream:
        size = os.fstat(stream.fileno()).st_size
        start, end, status = 0, size - 1, 200
        header = handler.headers.get("Range")
        if header is not None:
            match = re.fullmatch(r"bytes=(\d{0,18})-(\d{0,18})", header.strip(), re.ASCII)
            if match and any(match.groups()):
                first, last = match.groups()
                start = int(first) if first else max(0, size - int(last))
                if first and last:
                    end = min(end, int(last))
                # Playwright buffers fulfilled ranges. Limit only the private
                # Chrome bridge, leaving direct browser playback unchanged.
                if window and first:
                    end=min(end,start+window-1)
                status = 206 if start <= end else 416
            else:
                status = 416
        length = max(0, end - start + 1) if status != 416 else 0
        handler.send_response(status)
        handler.send_header("Content-Type", mime)
        handler.send_header("Accept-Ranges", "bytes")
        if status == 206:
            handler.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        elif status == 416:
            handler.send_header("Content-Range", f"bytes */{size}")
        handler.send_header("Content-Length", str(length))
        handler.send_header("Cache-Control", "private, no-store")
        handler.send_header("X-Content-Type-Options", "nosniff")
        handler.send_header("Content-Security-Policy", "sandbox; default-src 'none'")
        handler.send_header("Cross-Origin-Resource-Policy", "same-origin")
        try:
            handler.end_headers()
            stream.seek(start if length else 0)
            while length:
                block = stream.read(min(length, 128 * 1024))
                if not block:
                    break
                handler.wfile.write(block)
                length -= len(block)
        except (BrokenPipeError, ConnectionResetError):
            pass


def document_version(path, query):
    with browser_access.read_access(path) as db:
        chat = ident(query, "chat")
        row = db.execute("""SELECT space FROM chats WHERE id=? AND id NOT IN (SELECT id FROM deleted_chats)
            AND space NOT IN (SELECT id FROM removed_spaces)""", (chat,)).fetchone()
        require(row, "대화를 찾을 수 없습니다.", 404)
        return row["space"], library.revision(db, {"space": row["space"], "id": query.get("id")})


def read_document(path, query, space, version):
    name = Path(version["path"])
    blob = library.objects(path.parent) / version["hash"]
    ext = name.suffix.lower()
    if "asset" in query:
        require(ext in HTML or ext in {".md", ".markdown"}, "문서 리소스가 아닙니다.", 404)
        asset = query["asset"]
        parents = list(name.parts[:-1])
        if ext not in HTML:
            # Markdown images resolve relative to the document, within its workspace.
            segments = asset.split("/")
            require(len(asset) <= 1024, "이미지 경로 오류")
            for segment in segments[:-1]:
                if segment == "..":
                    require(parents, "작업 공간 밖의 이미지입니다.", 404)
                    parents.pop()
                else:
                    parents.extend(library.parts(segment))
            leaf, = library.parts(segments[-1])
        else:
            *folders, leaf = library.parts(asset)
            parents.extend(folders)
        mime = (ASSETS if ext in HTML else IMAGES).get(Path(leaf).suffix.lower())
        require(mime, "지원하지 않는 리소스입니다.", 415)
        with library.folder_fd(path.parent, space, parents) as fd:
            raw = os.open(leaf, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
            with os.fdopen(raw, "rb") as stream:
                meta = os.fstat(raw)
                require(stat.S_ISREG(meta.st_mode) and meta.st_nlink == 1 and meta.st_size <= MEMORY_RESOURCE_LIMIT,
                        "리소스를 열 수 없습니다.", 400)
                data = stream.read(MEMORY_RESOURCE_LIMIT + 1)
                require(len(data) <= MEMORY_RESOURCE_LIMIT, "리소스가 너무 큽니다.", 413)
                return mime, data
    if not version['size'] and ext in HTML:
        return "text/html; charset=utf-8", "<p>내용이 없는 파일입니다.</p>".encode()
    if not version['size']:
        return "application/json", b'{"kind":"empty"}'
    if ext in HTML or ext in IMAGES:
        require(blob.stat().st_size <= MEMORY_RESOURCE_LIMIT, "미리보기 크기를 초과했습니다. 다운로드해서 열어 주세요.", 413)
        return IMAGES.get(ext, "text/html; charset=utf-8"), blob.read_bytes()
    return "application/json", preview_bytes(blob, version["path"], int(query.get("page", 1)))


class DocumentHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        try:
            parts = urlsplit(self.path)
            token = browser_access.TOKEN.read_text().strip()
            require(token and not self.headers.get("Origin") and
                    hmac.compare_digest(self.headers.get("Authorization", "").encode(), ("Bearer " + token).encode()),
                    "브라우저 서비스 권한 필요", 403)
            require(parts.path == "/document", "경로 오류", 404)
            query = {k: v[0] for k, v in parse_qs(parts.query).items()}
            path = self.server.db_path
            space, version = document_version(path, query)
            if query.get("attachment") == "1":
                import shutil
                with (library.objects(path.parent)/version["hash"]).open("rb") as source:
                    self.send_response(200)
                    self.send_header("Content-Type","application/octet-stream")
                    self.send_header("Cache-Control","no-store")
                    self.send_header("Content-Length",str(version["size"]))
                    self.end_headers()
                    try:
                        shutil.copyfileobj(source,self.wfile,128*1024)
                    except (BrokenPipeError, ConnectionResetError):
                        pass
                    return
            if query.get("media") == "1":
                return send_video(self, library.objects(path.parent) / version["hash"], version["path"], window=2*1024*1024)
            mime, data = read_document(path, query, space, version)
            status = 200
        except Error as error:
            status, mime, data = error.status, "text/plain; charset=utf-8", str(error).encode()
        except (OSError, ValueError):
            status, mime, data = 404, "text/plain; charset=utf-8", "파일을 열 수 없습니다.".encode()
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass


def document_server(address, path):
    server = ThreadingHTTPServer(address, DocumentHandler)
    server.db_path = path
    return server
