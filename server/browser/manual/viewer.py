"""Owner-only noVNC viewer for a separate human-operated Chrome desktop."""
import asyncio
from pathlib import Path
import os

from aiohttp import ClientError, ClientSession, ClientTimeout, DummyCookieJar, WSMsgType, web

PREFIX = '/shared/manual-chrome/'
ASSETS = Path('/usr/share/novnc')
ORIGIN = os.environ['PUBLIC_ORIGIN']
AUTH = os.environ.get('OWNER_CHECK', 'http://shared-codex:8781/shared/manual-owner')
DESKTOP = os.environ.get('DESKTOP_HOST', 'manual-chrome.android-agent-browser.svc.cluster.local')


async def startup(app):
    app['auth'] = ClientSession(cookie_jar=DummyCookieJar(), timeout=ClientTimeout(total=3))


async def shutdown(app):
    await app['auth'].close()


async def owner(request):
    token = request.cookies.get('web_session')
    if not token or request.headers.get('Authorization'):
        return False
    try:
        async with request.app['auth'].get(AUTH, cookies={'web_session': token}, allow_redirects=False) as response:
            return response.status == 204
    except (ClientError, TimeoutError):
        raise web.HTTPServiceUnavailable(text='소유자 로그인을 확인할 수 없습니다.')


async def socket(request):
    if request.headers.get('Origin') != ORIGIN:
        raise web.HTTPForbidden()
    if not await owner(request):
        raise web.HTTPUnauthorized()
    ws = web.WebSocketResponse(protocols=['binary'], max_msg_size=256 * 1024, compress=False)
    if not ws.can_prepare(request).ok:
        raise web.HTTPBadRequest()
    try:
        reader, writer = await asyncio.wait_for(asyncio.open_connection(DESKTOP, 5901), 4)
    except (OSError, TimeoutError):
        raise web.HTTPServiceUnavailable(text='Chrome에 연결할 수 없습니다.')
    tasks = []
    try:
        await ws.prepare(request)

        async def from_desktop():
            while chunk := await reader.read(64 * 1024):
                await ws.send_bytes(chunk)

        async def to_desktop():
            async for msg in ws:
                if msg.type != WSMsgType.BINARY:
                    return
                writer.write(msg.data)
                await writer.drain()

        async def check_session():
            while True:
                await asyncio.sleep(5)
                if not await owner(request):
                    return

        tasks = [asyncio.create_task(f()) for f in (from_desktop, to_desktop, check_session)]
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        writer.close()
        await ws.close()
    return ws


async def files(request):
    name = request.match_info['file']
    if not await owner(request):
        if not name:
            raise web.HTTPFound('/shared/')
        raise web.HTTPUnauthorized()
    if not name:
        raise web.HTTPFound(PREFIX + 'vnc.html?autoconnect=1&resize=remote&path=shared/manual-chrome/socket')
    path = (ASSETS / name).resolve()
    if not path.is_relative_to(ASSETS) or not path.is_file() or (name != 'vnc.html' and
            name.split('/')[0] not in {'app', 'core', 'vendor'}):
        raise web.HTTPNotFound()
    return web.FileResponse(path, headers={'Cache-Control':'private, no-store',
        'Referrer-Policy':'no-referrer','X-Content-Type-Options':'nosniff',
        'Content-Security-Policy':"default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; connect-src 'self' " + ORIGIN.replace('https://','wss://') + "; frame-ancestors 'self'; object-src 'none'; base-uri 'self'"})


app = web.Application()
app.on_startup.append(startup)
app.on_cleanup.append(shutdown)
async def canonical(request):
    raise web.HTTPFound(PREFIX)


app.router.add_get(PREFIX.rstrip('/'), canonical)
app.router.add_get(PREFIX + 'socket', socket)
app.router.add_get(PREFIX + '{file:.*}', files)
web.run_app(app, port=8090, access_log=None)
