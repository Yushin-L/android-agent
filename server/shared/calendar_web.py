"""Browser-only settings and Google consent endpoints hosted by the credential broker."""
import json
from contextlib import closing
from html import escape
from urllib.parse import parse_qs, urlencode, urlsplit

from calendar_events import CalendarError, ensure
from calendar_oauth import DESKTOP_REDIRECT, PREFIX


def redirect(h,target):
    h.send_response(303)
    h.send_header("Location",target)
    h.send_header("Cache-Control","no-store")
    h.send_header("Referrer-Policy","no-referrer")
    h.send_header("Content-Length","0")
    h.end_headers()


def page(h,status,body):
    html=('<!doctype html><html lang="ko"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
          '<title>Google 캘린더 연결</title><link rel="stylesheet" href="/shared/shared.css"><main class="calendarConnection">'
          '<h1>Google 캘린더 연결</h1><p>웹과 Android의 모든 작업 공간에서 같은 캘린더를 사용합니다.</p>'+body+'<p><a href="/shared/">대화로 돌아가기</a></p></main></html>').encode()
    h.send_response(status)
    h.send_header("Content-Type","text/html; charset=utf-8")
    h.send_header("Content-Security-Policy","default-src 'none'; style-src 'self'; form-action 'self' https://accounts.google.com; frame-ancestors 'none'; base-uri 'none'")
    # Native form POSTs need the origin; the ticket and callback query must stay private.
    h.send_header("Referrer-Policy","strict-origin")
    h.send_header("Cache-Control","no-store")
    h.send_header("Content-Length",str(len(html)))
    h.end_headers()
    h.wfile.write(html)


def manual_page(h,cal,ctx,ticket):
    app=cal.saved_app(ctx)
    if h.command=="GET":
        if app:
            return approval_form(h,cal.begin(ctx,ticket,app))
        return page(h,200,
            '<p>Google Cloud에서 Calendar API를 사용 설정한 프로젝트의 데스크톱 앱 정보를 입력하세요.</p>'
            '<p><a target="_blank" rel="noreferrer" href="https://console.cloud.google.com/auth/clients">Google Cloud 클라이언트 열기</a></p>'
            '<form method="post" autocomplete="off"><input type="hidden" name="action" value="start">'
            '<p><label>데스크톱 클라이언트 ID<br><input required name="client" maxlength="256" autocapitalize="none" spellcheck="false"></label></p>'
            '<p><label>클라이언트 시크릿<br><input required type="password" name="secret" maxlength="256" autocomplete="off"></label></p>'
            '<button>연결 시작</button></form>')
    ensure(h.headers.get("Origin")==cal.origin,"출처 확인 실패",403)
    length=int(h.headers.get("Content-Length",0))
    ensure(h.headers.get_content_type()=="application/x-www-form-urlencoded" and 0<length<=16384,"연결 입력 형식을 확인하세요.")
    form=parse_qs(h.rfile.read(length).decode(),max_num_fields=5)
    def field(key):
        items=form.get(key,[])
        ensure(len(items)==1 and items[0],"연결 정보를 확인하세요.")
        return items[0].strip()
    if field("action")=="start":
        return approval_form(h,cal.begin(ctx,ticket,[field("client"),field("secret")]))
    ensure(field("action")=="finish","연결 작업을 확인하세요.")
    returned=urlsplit(field("response"))
    ensure(returned.scheme=="http" and returned.netloc==urlsplit(DESKTOP_REDIRECT).netloc and
           returned.path in ("","/") and not returned.fragment,"Google 승인 후 주소창의 로컬 주소 전체를 붙여넣으세요.")
    params=parse_qs(returned.query,max_num_fields=24)
    ensure(params.get("state")==[field("state")],"이 연결 화면에서 시작한 승인 주소를 사용하세요.",403)
    codes=params.get("code",[])
    ensure(len(codes)==1 or params.get("error")==["access_denied"],"Google 승인 결과를 확인하세요.")
    def bound(space):
        ensure(space==ctx["space"],"승인 작업 공간을 확인하세요.",403)
        return ctx
    return redirect(h,cal.finish(field("state"),codes[0] if len(codes)==1 else "",bound,manual_ticket=ticket))


def approval_form(h,url):
    state=parse_qs(urlsplit(url).query)["state"][0]
    return page(h,200,
        '<p><a target="_blank" rel="noopener noreferrer" href="'+escape(url,quote=True)+'">새 탭에서 Google 승인하기</a></p>'
        '<p id="urlHelp">승인 뒤 새 탭에 연결 오류가 표시될 수 있습니다. 그 탭의 주소창에서 '
        +escape(DESKTOP_REDIRECT)+'로 시작하는 전체 주소를 복사해 여기에 붙여넣으세요.</p>'
        '<form method="post" autocomplete="off"><input type="hidden" name="action" value="finish">'
        '<input type="hidden" name="state" value="'+escape(state,quote=True)+'">'
        '<p><label>승인 후 돌아온 주소<br><input name="response" type="password" aria-describedby="urlHelp" autocomplete="off" required></label></p>'
        '<button>인증정보 등록</button></form>')


def handle(h,authorize):
    url=urlsplit(h.path)
    cal=getattr(h.server,"calendar",None)
    try:
        ensure(cal,"Google 캘린더 연결을 사용하려면 운영 설정이 필요합니다.",503)
        def context(space):
            ctx=authorize(h.headers,{"calendarSpace":space})
            ensure(ctx["origin"]==cal.origin,"공유 웹과 Google 콜백 도메인이 일치해야 합니다.",503)
            return ctx
        params=parse_qs(url.query)
        get=lambda k:params.get(k,[""])[0]
        if h.command=="GET" and url.path==PREFIX+"status":
            info=cal.metadata(context(get("space")))
            body=json.dumps({"status":info["status"],"account":info["account"]}).encode()
            h.send_response(200)
            h.send_header("Content-Type","application/json")
            h.send_header("Cache-Control","no-store")
            h.send_header("Content-Length",str(len(body)))
            h.end_headers()
            h.wfile.write(body)
            return
        if h.command=="GET" and url.path==PREFIX+"callback":
            try:
                target=cal.finish(get("state"),get("code"),context)
            except (CalendarError,ValueError,OSError):
                # Drop the authorization code from the address bar even on failure.
                target=PREFIX+"notice"
            return redirect(h,target)
        if h.command=="GET" and url.path==PREFIX+"notice":
            return page(h,400,"<p>Google 승인을 완료하지 못했습니다. 계정과 권한을 확인한 뒤 대화의 연결 링크를 다시 여세요.</p>")
        if cal.desktop and url.path in (PREFIX+"connect",PREFIX+"desktop"):
            ticket=get("ticket")
            if ticket:
                with closing(cal.vault.connect()) as db:j=cal.job(db,ticket)
                ctx=context(j["space"])
            else:
                ensure(url.path==PREFIX+"desktop","대화에서 받은 연결 링크를 사용하세요.")
                ctx=context(get("space"))
            return manual_page(h,cal,ctx,ticket)
        if h.command=="GET" and url.path==PREFIX+"connect":
            with closing(cal.vault.connect()) as db:j=cal.job(db,get("ticket"))
            return redirect(h,cal.begin(context(j["space"]),j["ticket"]))
        ensure(url.path==PREFIX+"manage","경로 오류",404)
        ctx=context(get("space"))
        if h.command=="POST":
            ensure(h.headers.get("Origin")==cal.origin,"출처 확인 실패",403)
            length=int(h.headers.get("Content-Length",0))
            ensure(0<length<=256,"연결 작업을 확인하세요.")
            action=parse_qs(h.rfile.read(length).decode()).get("action",[""])[0]
            if action=="connect":
                if cal.desktop:return redirect(h,PREFIX+"desktop?"+urlencode({"space":ctx["space"]}))
                return redirect(h,cal.begin(ctx))
            ensure(action=="disconnect","연결 작업을 확인하세요.")
            cal.disconnect(ctx)
            return redirect(h,PREFIX+"manage?"+urlencode({"space":ctx["space"]}))
        info=cal.metadata(ctx)
        status={"connected":"연결됨","reconnect":"재연결 필요","disconnected":"연결 전"}[info["status"]]
        form='<form method="post">'
        if info["status"]!="connected":form+='<button name="action" value="connect">Google 계정 연결</button>'
        if info["account"]:form+='<p>연결을 해제하면 모든 작업 공간에서 대기 중인 캘린더 요청도 취소됩니다.</p><button name="action" value="disconnect">모든 작업 공간에서 연결 해제</button>'
        return page(h,200,'<p>'+escape(info["account"] or "개인 기본 캘린더")+' · '+status+'</p>'+form+'</form>')
    except (CalendarError,ValueError,OSError) as exc:
        return page(h,getattr(exc,"status",502),"<p>"+escape(str(exc) if isinstance(exc,CalendarError) else "연결을 확인할 수 없습니다.")+"</p>")
