"""Constrained Google Calendar API operations. All resource paths target primary."""
import datetime as dt
import hashlib
import json
import re
from urllib.parse import parse_qs, urlencode, urlsplit
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

NAME = "google-calendar-personal"
BASE = "https://www.googleapis.com/calendar/v3/calendars/primary"
FIELDS = "id,summary,start,end,location,status,htmlLink,etag,recurrence,recurringEventId,eventType,attendees,attendeesOmitted"
PUBLIC = ("id","summary","start","end","location","status","htmlLink")
SCOPES = {"openid","https://www.googleapis.com/auth/calendar.events.owned",
          "https://www.googleapis.com/auth/calendar.calendars.readonly"}


class CalendarError(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def ensure(condition, message, status=400):
    if not condition:
        raise CalendarError(message, status)


def instant(value):
    try:
        parsed = dt.datetime.fromisoformat(value.replace("Z","+00:00"))
        if "T" not in value or parsed.tzinfo is None:
            raise ValueError()
        return parsed
    except (AttributeError, ValueError, TypeError):
        raise CalendarError("시각에는 날짜와 UTC 오프셋을 포함하세요.") from None


def point(value):
    ensure(isinstance(value,dict),"시작·종료 형식을 확인하세요.")
    if set(value)=={"date"}:
        try:
            return dt.date.fromisoformat(value["date"])
        except (TypeError,ValueError):
            raise CalendarError("종일 일정 날짜를 확인하세요.") from None
    ensure("dateTime" in value and set(value)<={"dateTime","timeZone"},"시각 형식을 확인하세요.")
    if "timeZone" in value:
        try: ZoneInfo(value["timeZone"])
        except (TypeError,ValueError,ZoneInfoNotFoundError): raise CalendarError("시간대를 확인하세요.") from None
    return instant(value["dateTime"])


def plan(data):
    parsed=urlsplit(data.get("url",""))
    headers=data.get("headers",{})
    ensure(isinstance(headers,dict) and all(k.lower() in ("accept","content-type") and
           isinstance(v,str) and v.lower() in ("application/json","application/json; charset=utf-8")
           for k,v in headers.items()),"Google 캘린더 요청 헤더를 확인하세요.")
    ensure(parsed.scheme=="https" and parsed.netloc=="www.googleapis.com" and not parsed.fragment,"기본 캘린더의 허용된 작업만 사용할 수 있습니다.")
    root=urlsplit(BASE).path
    method=data.get("method")
    query=parse_qs(parsed.query,keep_blank_values=True)
    ensure(all(len(v)==1 for v in query.values()),"중복된 조회 조건입니다.")
    query={k:v[0] for k,v in query.items()}
    path=parsed.path
    event_id=path.removeprefix(root+"/events/")
    single=path.startswith(root+"/events/") and re.fullmatch(r"[a-zA-Z0-9_-]{1,1024}",event_id)
    if method=="GET":
        ensure(not data.get("body"),"조회 본문은 사용할 수 없습니다.")
        if path==root and not query:return {"op":"calendar"}
        if single and not query:return {"op":"get","id":event_id}
        ensure(path==root+"/events" and set(query)=={"timeMin","timeMax"},"기간 시작·종료를 지정하세요.")
        ensure(instant(query["timeMax"])>instant(query["timeMin"]),"종료가 시작보다 늦어야 합니다.")
        return {"op":"list",**query}
    ensure(not query and ((method=="POST" and path==root+"/events") or (method=="PATCH" and single)),
           "기본 캘린더 일정 등록·변경만 가능합니다.")
    try: body=json.loads(data.get("body",""))
    except (ValueError,TypeError):raise CalendarError("일정 본문을 확인하세요.") from None
    ensure(isinstance(body,dict) and body and set(body)<={"summary","start","end","location"},"허용되지 않은 일정 필드입니다.")
    for key in ("summary","location"):
        if key in body:ensure(isinstance(body[key],str) and len(body[key])<=1024 and (key!="summary" or body[key].strip()),"제목·장소를 확인하세요.")
    for key in ("start","end"):
        if key in body:point(body[key])
    if method=="POST":ensure({"summary","start","end"}<=body.keys(),"제목·시작·종료가 필요합니다.")
    if "start" in body and "end" in body:check_range(body)
    return {"op":"create","fields":body} if method=="POST" else {"op":"update","id":event_id,"fields":body}


def check_range(event):
    start,end=point(event["start"]),point(event["end"])
    ensure(type(start) is type(end) and end>start,"종료가 시작보다 늦어야 합니다. 종일 일정의 종료일은 포함되지 않습니다.")


def equivalent(event,fields):
    for k,v in fields.items():
        if k in ("start","end"):
            if point(event.get(k,{}))!=point(v):return False
        elif event.get(k,"")!=v:return False
    return True


def public(event):
    return {k:event[k] for k in PUBLIC if k in event}


def events(api, bounds):
    token=None
    seen=set()
    while True:
        query=dict(bounds,singleEvents="true",orderBy="startTime",maxResults=20,
                   fields="nextPageToken,items(id,summary,start,end,location,status,htmlLink)")
        if token:query["pageToken"]=token
        page=api("GET",BASE+"/events?"+urlencode(query))
        yield from page.get("items",[])
        token=page.get("nextPageToken")
        if not token:return
        ensure(token not in seen,"캘린더 페이지 조회를 완료하지 못했습니다.",502)
        seen.add(token)


def execute(api, task, request_id, calendar):
    op=task["op"]
    if op=="calendar":return calendar
    if op=="list":
        return {"items":[public(e) for e in events(api,{k:task[k] for k in ("timeMin","timeMax")})]}
    if op=="get":return public(api("GET",BASE+"/events/"+task["id"]+"?fields="+FIELDS))
    fields=task["fields"]
    event_id=task.get("id") or hashlib.sha256(request_id.encode()).hexdigest()
    url=BASE+"/events/"+event_id
    def fetch():return api("GET",url+"?fields="+FIELDS)
    if op=="create":
        zone=ZoneInfo(calendar["timeZone"])
        bounds=[]
        for k in ("start","end"):
            when=point(fields[k])
            if not isinstance(when,dt.datetime):when=dt.datetime.combine(when,dt.time(),zone)
            bounds.append(when.isoformat())
        expected={"location":"",**fields}
        for candidate in events(api,dict(zip(("timeMin","timeMax"),bounds))):
            if candidate.get("status")!="cancelled" and equivalent(candidate,expected):
                found=api("GET",BASE+"/events/"+candidate["id"]+"?fields="+FIELDS)
                if found.get("status")!="cancelled" and equivalent(found,expected):
                    return {"status":"already_exists","event":public(found)}
        method,target,body,headers="POST",BASE+"/events",dict(fields,id=event_id),{}
    else:
        current=fetch()
        ensure(not any(current.get(k) for k in ("recurrence","recurringEventId","attendees","attendeesOmitted"))
               and current.get("eventType","default")=="default" and current.get("status")!="cancelled",
               "참석자·반복·특수 일정은 변경할 수 없습니다.")
        check_range(dict(current,**fields))
        if equivalent(current,fields):return {"status":"verified","event":public(current)}
        method,target,body,headers="PATCH",url,fields,{"If-Match":current["etag"]}
    try:
        saved=api(method,target+"?fields=id",body,headers)
        ensure(saved.get("id")==event_id,"저장 응답을 확인할 수 없습니다.",502)
    except CalendarError as exc:
        if exc.status<500 and exc.status!=409:raise
        try: found=fetch()
        except CalendarError:return {"status":"write_unknown","id":event_id}
        if found.get("status")!="cancelled" and equivalent(found,fields):return {"status":"verified","event":public(found)}
        return {"status":"write_unknown","id":event_id}
    try:found=fetch()
    except CalendarError:return {"status":"written_unverified","id":event_id}
    return {"status":"verified" if found.get("status")!="cancelled" and equivalent(found,fields) else "written_unverified","event":public(found)}
