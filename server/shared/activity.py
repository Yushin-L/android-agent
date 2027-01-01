"""Presentation of observed Codex items. Outputs are excerpts; never serialize call arguments."""
import json
import re
from urllib.parse import urlsplit

LIMIT=2048
CREDENTIAL_TIMEOUT = "응답 시간 초과 · 요청 결과 미확인"

# Public route templates from the installed Notion skill. Never display a raw URL.
NOTION_OPERATIONS = {
    ("GET", "/v1/users/me"): "연결 계정 확인",
    ("POST", "/v1/search"): "페이지 검색",
    ("GET", "/v1/pages/{id}"): "페이지 조회",
    ("GET", "/v1/pages/{id}/markdown"): "페이지 본문 읽기",
    ("GET", "/v1/blocks/{id}"): "블록 조회",
    ("GET", "/v1/blocks/{id}/children"): "하위 블록 조회",
    ("GET", "/v1/databases/{id}"): "데이터베이스 조회",
    ("GET", "/v1/data_sources/{id}"): "데이터 소스 조회",
    ("POST", "/v1/data_sources/{id}/query"): "데이터 소스 검색",
    ("POST", "/v1/pages"): "페이지 생성",
    ("PATCH", "/v1/pages/{id}"): "페이지 수정",
    ("PATCH", "/v1/blocks/{id}/children"): "하위 블록 추가",
}
NOTION_ID = re.compile(r"(?<=/)(?:[a-fA-F0-9]{32}|[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12})(?=/|$)")

def json_object(value):
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except (ValueError, RecursionError):
            return {}
    return value if isinstance(value, dict) else {}

# A segment outside this public API vocabulary may be a user slug, ID or signed token.
ROUTE_WORDS = frozenset("""
api rest graphql search query list create update delete get add send batch users me profile
repos issues pulls comments commits branches contents releases orgs projects tasks tickets
channels conversations messages files folders documents pages blocks children databases
data_sources markdown events calendars meetings contacts items records tables rows sheets
spreadsheets values drive drives metadata objects uploads downloads attachments members
status jobs runs models completions responses embeddings chat mail labels threads history
""".split())


def credential_operation(args):
    method = args.get("method")
    if method not in ("GET", "HEAD", "POST", "PATCH", "PUT", "DELETE"):
        return "인증된 API 요청", ""
    url = args.get("url")
    if not isinstance(url, str) or len(url) > 4096 or not url.isascii() or not re.fullmatch(
        r"https://[a-z0-9.-]+(?::443)?(?:[/?][^\x00-\x20\x7f\\#]*)?", url, re.I
    ):
        return "인증된 API 요청", method
    parsed = urlsplit(url)
    host = parsed.hostname
    if host == "api.notion.com" and "{" not in parsed.path:
        route = NOTION_ID.sub("{id}", parsed.path)
        operation = NOTION_OPERATIONS.get((method, route))
        if operation:
            return "Notion · " + operation, method + " " + route
    segments = [part for part in parsed.path.split("/") if part]
    public = [part if part in ROUTE_WORDS or re.fullmatch(r"v[0-9]{1,2}", part) else "{…}"
              for part in segments[:12]]
    if len(segments) > 12:
        public.append("…")
    route = method + " /" + "/".join(public)
    return (host + " · " + route)[:96], host + " · " + route


def credential_step(item, at):
    label, request = credential_operation(json_object(item.get("arguments")))
    details = [request]
    state = item.get("status")
    if state not in ("inProgress", "started"):
        state = "HTTP 응답 미확인"
        result = json_object(item.get("result"))
        error = json_object(item.get("error"))
        for part in result.get("content") or []:
            if not isinstance(part, dict) or part.get("type") != "text":
                continue
            text = part.get("text")
            if text == CREDENTIAL_TIMEOUT:
                state = "응답 시간 초과"
                break
            if item.get("status") == "failed" or result.get("isError") or error:
                if text in ("예약에 허용되지 않은 도메인입니다.", "예약에 허용되지 않은 인증정보입니다.",
                            "등록된 공유 인증정보가 없습니다.", "예약 권한을 확인하지 못했습니다.",
                            "예약 실행 전 Google 캘린더를 연결해 주세요.", "예약 실행 전에 Google 캘린더 재연결이 필요합니다."):
                    state = "호출 중단"
                    details.append(text)
                    break
                continue
            response = json_object(text)
            code = response.get("httpStatus")
            if type(code) is not int or not 100 <= code <= 599:
                continue
            state = f"HTTP {code}"
            details.append(state)
            explanation = {401:"인증 실패", 403:"권한 부족", 404:"대상을 찾을 수 없음", 429:"요청 한도 초과"}.get(code)
            if explanation:
                details.append(explanation)
            if 200 <= code < 300 and isinstance(response.get("body"), str):
                try:
                    body = json.loads(response["body"])
                except (ValueError, RecursionError):
                    body = None
                args=json_object(item.get("arguments"))
                if isinstance(body,dict) and args.get("credential") in ("google-calendar-personal","shared:google-calendar-personal"):
                    outcomes={"authorization_required":"Google 연결 승인 대기","verified":"일정 재조회 확인",
                              "already_exists":"기존 일정 확인","written_unverified":"저장됨 · 재조회 미확인",
                              "write_unknown":"저장 결과 미확인"}
                    outcome=body.get("status")
                    if isinstance(outcome,str) and outcome in outcomes:
                        state=outcomes[outcome]
                        details.append(state)
                if isinstance(body, dict):
                    body = next((body[k] for k in ("results", "items") if isinstance(body.get(k), list)), None)
                if isinstance(body, list):
                    details.append(f"이번 응답 {len(body)}건")
            break
        if error.get("message") == CREDENTIAL_TIMEOUT:
            state = "응답 시간 초과"
        if state in ("HTTP 응답 미확인", "응답 시간 초과"):
            details.append(CREDENTIAL_TIMEOUT if state == "응답 시간 초과" else "요청 결과 미확인")
    return dict(at=at, label=label, result=" · ".join(filter(None, details)), state=state, created=0)


BROWSER_ACTIONS = {
    "tabs":"탭 목록 확인", "frame":"화면 캡처", "navigate":"페이지 열기", "new":"새 탭 열기",
    "select":"탭 전환", "closeTab":"탭 닫기", "move":"포인터 이동", "click":"클릭",
    "drag":"드래그", "scroll":"스크롤", "text":"텍스트 입력", "key":"키 입력",
    "downloads":"다운로드 목록", "download":"다운로드 저장", "upload":"외부 첨부 검토 요청", "openFile":"작업 공간 문서 열기", "read_page":"페이지 읽기", "find":"요소 찾기",
}
BROWSER_ROLES = {"searchbox":"검색창", "textbox":"입력란", "combobox":"입력 상자", "button":"버튼",
                 "link":"링크", "checkbox":"체크박스", "heading":"제목", "tab":"탭", "option":"선택 항목"}
BROWSER_PREFIX = "브라우저 · "


def browser_action(args, receipt):
    op=args.get("op")
    label=BROWSER_ACTIONS.get(op,"브라우저 동작") if isinstance(op,str) else "브라우저 동작"
    if op=="navigate":
        try:
            url=urlsplit(str(args.get("url","")))
            host=url.hostname or ""
            if url.scheme in ("http","https") and re.fullmatch(r"[a-z0-9.-]{1,60}",host):
                return host+" 열기"
        except ValueError:
            pass
    if op=="find":
        role=args.get("role")
        label=BROWSER_ROLES.get(role,"요소")+" 찾기" if isinstance(role,str) else label
        if isinstance(receipt.get("matches"),list):
            count=len(receipt["matches"])
            label+=f" ({count}개"+(" 이상)" if receipt.get("truncated") else ")")
    if op=="key" and args.get("key") in ("Enter","Tab","Escape","Backspace","Delete","Space","Home","End"):
        return args["key"]
    return label


def browser_step(item,at):
    args=json_object(item.get("arguments"))
    result=json_object(item.get("result"))
    report={}
    for part in result.get("content") or []:
        if isinstance(part,dict) and part.get("type")=="text":
            report=json_object(part.get("text"))
            break
    state=item.get("status") or ""
    if result.get("isError") or item.get("error") or "failedStep" in report:
        state="failed"
    elif not report and state=="completed":
        state="결과 미확인"
    actions=[]
    detail=""
    if args.get("op")=="batch":
        requested=args.get("actions")
        requested=requested if isinstance(requested,list) else []
        completed=report.get("completed")
        for index,receipt in enumerate(completed[:8] if isinstance(completed,list) else []):
            if not isinstance(receipt,dict):
                continue
            original=json_object(requested[index]) if index<len(requested) else {}
            args_for_step=original if original.get("op")==receipt.get("op") else receipt
            actions.append(browser_action(args_for_step,receipt))
        done=len(actions)
        failed=report.get("failedStep")
        if type(failed) is int and 1<=failed<=len(requested):
            actions.append(browser_action(json_object(requested[failed-1]),{})+" 실패")
            detail=f"{failed}번째 단계에서 중단 · {done}단계 완료"
        elif done:
            detail=f"{done}단계 완료"
        if not actions:
            actions=["묶음 실행"]
            if 1<=len(requested)<=8:
                first=browser_action(json_object(requested[0]),{})
                suffix=f" 등 {len(requested)}단계 요청" if len(requested)>1 else " 요청"
                actions=[first+suffix]
    else:
        actions=[browser_action(args,report)]
        if args.get("op")=="read_page" and isinstance(report.get("text"),str):
            detail=f"{len(report['text']):,}자 읽음"+(" · 일부만 표시" if report.get("truncated") else "")
    label=BROWSER_PREFIX+" → ".join(actions)
    if len(label)>96:
        label=BROWSER_PREFIX+(actions[-1]+" · 앞 "+str(len(actions)-1)+"단계")
    return dict(at=at,label=label,result="\n".join([*actions,detail]).rstrip() if len(actions)>1 else detail,state=state,created=0)


def excerpt(value, limit=LIMIT):
    if not isinstance(value,str):
        value=json.dumps(value,ensure_ascii=False)
    value=re.sub(r"(?i)\bbearer\s+[^\s\x22,}]+","Bearer [숨김]",value)
    value=re.sub(r'(?i)((?:api[_-]?key|access[_-]?token|authorization|client_secret|password)["\s:=]+)[^\s",}]+',r'\1[숨김]',value)
    value=re.sub(r"(?i)\b(?:github_pat_|gh[pousr]_|sk-|AIza)[\w-]{12,}", "[숨김]", value)
    if len(value)<=limit:
        return value
    suffix="\n… (일부)"
    return value[:max(0,limit-len(suffix))]+suffix[:limit]

def step(item,at):
    kind=item.get("type","")
    labels={"commandExecution":"명령 실행","fileChange":"파일 변경","mcpToolCall":"도구 호출","dynamicToolCall":"도구 호출",
            "webSearch":"웹 검색","imageGeneration":"이미지 생성","collabAgentToolCall":"에이전트 호출"}
    if kind not in labels:return None
    label=labels[kind]
    output=""
    created=0
    if kind=="commandExecution":
        actions={a.get("type") for a in item.get("commandActions",[]) if isinstance(a,dict)}
        if len(actions)==1:
            label={"listFiles":"파일 목록 확인","read":"파일 읽기","search":"검색"}.get(next(iter(actions)),label)
        output=item.get("aggregatedOutput") or ""
        if SENSITIVE_COMMAND.search(str(item.get("command") or "")):
            output="인증정보 보호를 위해 출력을 숨겼습니다."
        if item.get("exitCode") is not None:output="종료 코드 "+str(item["exitCode"])+("\n"+output if output else "")
    elif kind=="fileChange":
        changes=item.get("changes") or []
        output="\n".join(c.get("path","") for c in changes)
        if item.get("status")=="completed":
            created=len({c.get("path") for c in changes if (c.get("kind") or {}).get("type")=="add"})
    elif kind in ("mcpToolCall","dynamicToolCall"):
        label=str(item.get("tool") or label)[:96]
        if kind=="mcpToolCall" and label=="browser" and item.get("server")=="shared_browser":
            return browser_step(item,at)
        if kind=="mcpToolCall" and label=="credential_request" and item.get("server")=="paired_phone":
            return credential_step(item,at)
        if not re.search("credential|secret|token|auth",label,re.I):
            result=item.get("result") or {}
            content=result.get("content",[]) if isinstance(result,dict) else []
            output="\n".join(str(c.get("text",""))[:LIMIT] for c in (content or item.get("contentItems") or []) if isinstance(c,dict) and c.get("type") in ("text","inputText"))
            if not output and item.get("error"):output=item["error"]
            if label=="publish_skill" and item.get("server")=="paired_phone":
                report=json_object(output)
                label="스킬 저장소 게시"
                if report.get("status") in ("published","already_published"):
                    action="게시" if report["status"]=="published" else "이미 게시됨"
                    label=f"{report.get('name','')} · 버전 {report.get('revision')} · 파일 {report.get('fileCount')}개 {action}"
                elif isinstance(result,dict) and result.get("isError"):
                    return dict(at=at,label=label,result=excerpt(output),state="failed",created=0)
    elif kind=="webSearch":output=item.get("query") or ""
    status=item.get("status") or ("completed" if item.get("success") is True else "failed" if item.get("success") is False else "")
    return dict(at=at,label=label,result=excerpt(output),state=str(status)[:40],created=created)

def from_items(items):
    messages=[]
    steps=[]
    at=0
    for item in items:
        if item.get("type")=="agentMessage":
            text=item.get("text") or ""
            if messages:at+=2
            messages.append(text)
            at+=len(text)
        else:
            record=step(item,at)
            if record and len(steps)<512:steps.append(record)
    return "\n\n".join(messages),steps

def blocks(row,steps,shared):
    answer=row["answer"]
    if not steps:
        # Earlier clients recorded receipts without positions or output text.
        steps=[dict(at=len(answer),label=t["type"],result="",state=t["phase"],created=0) for t in row["tools"]]
        if not steps:
            steps=[dict(at=len(answer),label="명령 실행",result="종료 코드 "+str(f["exitCode"]),state="completed",created=0)
                   for f in row["facts"] if "exitCode" in f]
    if not steps and not shared:return []
    groups=[]
    start=0
    for record in steps:
        end=max(start,min(record["at"],len(answer)))
        if end>start:
            if answer[start:end].strip():groups.append({"text":answer[start:end]})
            start=end
        if not groups or "steps" not in groups[-1]:groups.append({"steps":[]})
        groups[-1]["steps"].append(record)
    if shared:
        if not groups or "steps" not in groups[-1]:groups.append({"steps":[]})
        groups[-1]["shared"]=shared
    if answer[start:].strip():groups.append({"text":answer[start:]})
    for g in groups:
        if "steps" not in g:continue
        records=g["steps"]
        if any(r["label"].startswith(BROWSER_PREFIX) for r in records):
            first=records[0]
            title=first["label"]
            remaining=len(records)-1+bool(g.get("shared"))
            if title.startswith(BROWSER_PREFIX):
                # A batch receipt has one line per action followed by its outcome.
                # Its label alone can omit the first action when the batch is long.
                actions=first["result"].splitlines()[:-1]
                if actions:
                    title=BROWSER_PREFIX+actions[0]
                    if not remaining:
                        remaining=len(actions)-1
            g["summary"]=title+(f" 외 {remaining}단계" if remaining else "")
            continue
        created=sum(r["created"] for r in records)
        parts=[]
        if created:parts.append(f"파일 {created}개 생성")
        if g.get("shared"):parts.append(f"파일 {g['shared']}개 공유")
        remaining=sum(not r["created"] for r in records)
        if not parts:g["summary"]=f"{records[0]['label']}"+(f" 외 {len(records)-1}단계" if len(records)>1 else "")
        else:g["summary"]=", ".join(parts)+(f" 외 {remaining}단계" if remaining else "")
    return groups


# Detailed receipts stay out of normal conversation polling. Indexes identify the
# compact activity entries in this same update, never a model-generated message.
def log_details(items):
    out=[]
    index=0
    for item in items:
        kind=item.get("type")
        record={k:item[k] for k in ("startedMs","endedMs") if k in item}
        if kind in ("modelCall","modelRetry"):
            record.update(kind=kind,state=item.get("status",""))
            for k in ("model","inputTokens","outputTokens","httpStatus","attempt","waitMs"):
                if item.get(k) is not None:
                    record[k]=item[k]
        elif step(item,0) and index<512:
            record["index"]=index
            index+=1
            if kind=="commandExecution":
                record["command"]=item.get("command","")
                if type(item.get("exitCode")) is int:
                    record["exitCode"]=item["exitCode"]
                if item.get("aggregatedOutput"):
                    record["output"]=item["aggregatedOutput"]
                    if len(record["output"])>=16000:
                        record["limited"]=True
        else:
            continue
        out.append(record)
    return out


SENSITIVE_COMMAND=re.compile(
    r"(?i)(?:\bfh-env\b|bearer\s|(?:password|secret|token|api[_-]?key|authorization|cookie|passwd)"
    r"|(?:^|\s)(?:-u|--user|--header|-H)\s|://[^/\s]+@|-----BEGIN .*PRIVATE KEY)"
)


def save_log(db,key,entries):
    from store import require
    require(isinstance(entries,list),"실행 로그 형식 오류")
    # Do not let large tool responses prevent the final state from being saved.
    budget=256_000
    cleaned=[]
    for raw in entries[:1024]:
        require(isinstance(raw,dict),"실행 단계 형식 오류")
        row={k:raw[k] for k in ("startedMs","endedMs","index","exitCode","inputTokens","outputTokens",
                                 "httpStatus","waitMs","attempt")
             if type(raw.get(k)) is int and abs(raw[k])<10**14}
        if raw.get("kind") in ("modelCall","modelRetry"):
            row.update(kind=raw["kind"],state=str(raw.get("state",""))[:40])
            if isinstance(raw.get("model"),str):
                row["model"]=excerpt(raw["model"],128)
        elif "index" not in row:
            continue
        for flag in ("private","limited"):
            if raw.get(flag) is True:
                row[flag]=True
        command=raw.get("command")
        if isinstance(command,str) and command:
            if row.get("private") or SENSITIVE_COMMAND.search(command):
                row["private"]=True
            elif budget>=8:
                row["command"]=excerpt(command,min(4096,budget))
                budget-=len(row["command"])
                if isinstance(raw.get("output"),str) and budget>=8:
                    row["output"]=excerpt(raw["output"],min(16000,budget))
                    budget-=len(row["output"])
            else:
                row["limited"]=True
        cleaned.append(row)
    db.execute("INSERT OR REPLACE INTO execution_logs VALUES(?,?)",
               (key,json.dumps(cleaned,ensure_ascii=False)))


def execution_log(db,turn,now):
    from store import conversation_files, public
    key=turn["id"]
    record=public(turn)
    conversation_files(db,record)
    inputs={f["id"] for f in record["files"]}
    events=[dict(e) for e in db.execute("SELECT kind,state,stamp FROM turn_events WHERE turn=? ORDER BY rowid",(key,))]
    files=[dict(f,input=f["id"] in inputs) for f in db.execute(
        """SELECT f.id,f.path,f.version FROM file_versions f JOIN turn_files x ON x.file=f.id
           WHERE x.turn=? ORDER BY f.path,f.version""",(key,))]
    saved=db.execute("SELECT details FROM execution_logs WHERE turn=?",(key,)).fetchone()
    details=json.loads(saved[0]) if saved else []
    indexed={r["index"]:r for r in details if "index" in r}
    timeline=[r for r in details if "kind" in r]
    steps=json.loads(turn["activity"] or "[]")
    if not steps:
        steps=[s for group in blocks(record,[],0) for s in group.get("steps",[])]
    for index,step_record in enumerate(steps):
        item=dict(step_record,**indexed.get(index,{}))
        if item.get("private"):
            item["result"]="인증정보 보호를 위해 명령과 출력을 숨겼습니다."
            item.pop("output",None)
        elif "output" in item:
            item["result"]=item.pop("output")
        timeline.append(item)
    timeline.sort(key=lambda item:item.get("startedMs") or item.get("endedMs") or 10**15)
    return dict(state=turn["state"],host=turn["host"],prompt=record["prompt"],events=events,
                entries=timeline,files=files,now=now,rev=turn["rev"],
                failure=excerpt(turn["answer"]) if turn["state"] in ("unknown","failed") else "")
