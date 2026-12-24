"""Turn-scoped stdio MCP server for a consented Android Activity intent."""
from contextlib import closing
from http.client import HTTPConnection, HTTPException
import json
import sqlite3
import socket
import sys
import time
import uuid
import re

from pathlib import Path
import skill_repository
from store import Error, transaction

TOOL = {"name":"android_intent",
        "description":"Ask the phone owner to open an Android launcher app or a documented implicit Activity intent. For example use android.intent.action.VIEW with a geo: or https: URI. Omit packageName for the system chooser. A dispatched receipt confirms handoff only, not completion inside the app.",
        "inputSchema":{"type":"object","additionalProperties":False,"required":["kind"],"properties":{
            "kind":{"type":"string","enum":["launch_app","start_activity"]},"packageName":{"type":"string"},
            "action":{"type":"string"},"data":{"type":"string"},"mimeType":{"type":"string"},
            "categories":{"type":"array","items":{"type":"string"}},
            "extras":{"type":"object","description":"Android named extras, each with type (string, boolean, int, long, double, string_array) and value."}}}}


CREDENTIAL_LIST = {"name":"credential_list","description":"List shared API credential names and their allowed HTTPS origins. Metadata only.",
                   "inputSchema":{"type":"object","properties":{},"additionalProperties":False}}
CREDENTIAL_REQUEST = {"name":"credential_request",
    "description":"Call a user-authorized HTTPS API with a named shared credential. Only use the registered origin. Include service-required headers. Do not retry a write with an unknown outcome.",
    "inputSchema":{"type":"object","additionalProperties":False,"required":["credential","url","method"],"properties":{
        "credential":{"type":"string"},"url":{"type":"string"},"method":{"enum":["GET","HEAD","POST","PUT","PATCH","DELETE"],"type":"string"},
        "headers":{"type":"object","additionalProperties":{"type":"string"}},"body":{"type":"string"}}}}


def credential_call(turn, runner, action, args, scheduled=False):
    allowed = CREDENTIAL_REQUEST["inputSchema"]["properties"] if action=="credential_request" else {}
    if not isinstance(args,dict) or set(args)-allowed.keys():
        raise ValueError("인증정보 호출 인자 오류")
    calendar=args.get("credential") in ("google-calendar-personal","shared:google-calendar-personal")
    with closing(HTTPConnection("127.0.0.1",8782,timeout=90 if calendar else 14)) as conn:
        conn.request("POST","/scheduled-turn" if scheduled else "/turn",json.dumps(dict(args,action=action,turn=turn,runner=runner)),{"Content-Type":"application/json"})
        response=conn.getresponse()
        result=json.loads(response.read())
        if response.status==504 and action=="credential_request":
            raise TimeoutError()
        if response.status!=200:
            raise ValueError(result.get("error","공유 인증정보 요청 실패"))
        return json.dumps(result,ensure_ascii=False)


def request_intent(path, turn, runner, args):
    if not isinstance(args,dict) or set(args)-TOOL["inputSchema"]["properties"].keys():
        raise ValueError("인텐트 인자 오류")
    kind=args.get("kind")
    if kind=="launch_app":
        if set(args)!={"kind","packageName"} or not isinstance(args["packageName"],str) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+",args["packageName"]):
            raise ValueError("앱 패키지 이름이 필요합니다.")
    elif kind!="start_activity" or not isinstance(args.get("action"),str) or not re.fullmatch(r"[A-Za-z0-9_.]{1,255}",args["action"]):
        raise ValueError("Android Activity action이 필요합니다.")
    payload=json.dumps(args,ensure_ascii=False,sort_keys=True,allow_nan=False)
    if len(payload.encode())>16384:
        raise ValueError("인텐트 크기 초과")
    request=str(uuid.uuid4())
    with transaction(path) as db:
        if not db.execute("SELECT 1 FROM grants WHERE role='phone'").fetchone():
            raise ValueError("휴대폰 연결이 필요합니다.")
        row=db.execute("""SELECT intent_state,intent_args FROM turns WHERE id=? AND runner=? AND host='web'
                         AND state='running' AND stop=0""",(turn,runner)).fetchone()
        if not row or row["intent_state"] in ("requested","notified","approved","unknown","expired","declined"):
            raise ValueError("새 요청을 실행할 수 없습니다. 대화에서 실행 상태를 확인하세요.")
        if row["intent_state"]=="dispatched" and row["intent_args"]==payload:
            return json.dumps({"status":"dispatched","verification":"dispatch_only"})
        db.execute("""UPDATE turns SET intent_state='requested',intent_request=?,intent_args=?,intent_until=?,rev=rev+1
                      WHERE id=?""",(request,payload,int(time.time())+180,turn))
    db=sqlite3.connect(path,timeout=5)
    try:
        while True:
            row=db.execute("""SELECT intent_state,intent_until FROM turns WHERE id=? AND runner=? AND intent_request=?
                             AND host='web' AND state='running' AND stop=0""",(turn,runner,request)).fetchone()
            if not row:
                raise ValueError("요청이 중단되었습니다.")
            state,expires=row
            if state=="dispatched":
                return json.dumps({"status":state,"verification":"dispatch_only"})
            if state not in ("requested","notified","approved") or time.time()>=expires:
                raise ValueError("휴대폰 인텐트 전달을 확인하지 못했습니다: "+state)
            time.sleep(0.25)
    finally:
        db.close()


def main():
    path,turn,runner=sys.argv[1:4]
    scheduled=sys.argv[4:]==["--scheduled"]
    for line in sys.stdin:
        msg=json.loads(line)
        if "id" not in msg:
            continue
        method=msg.get("method")
        params=msg.get("params",{})
        response={"jsonrpc":"2.0","id":msg["id"]}
        if method=="initialize":
            result={"protocolVersion":params["protocolVersion"],"capabilities":{"tools":{}},
                    "serverInfo":{"name":"paired_phone","version":"1"}}
        elif method=="tools/list":
            result={"tools":[CREDENTIAL_LIST,CREDENTIAL_REQUEST] if scheduled else [TOOL,CREDENTIAL_LIST,CREDENTIAL_REQUEST,skill_repository.SEARCH,skill_repository.INSTALL,skill_repository.PUBLISH]}
        elif method=="ping":
            result={}
        elif method=="tools/call" and scheduled and params.get("name") not in ("credential_list","credential_request"):
            result={"isError":True,"content":[{"type":"text","text":"예약 작업에서 지원하지 않는 도구입니다."}]}
        elif method=="tools/call" and params.get("name") in (TOOL["name"],"credential_list","credential_request","search_skills","install_skill","publish_skill"):
            try:
                if params["name"] in ("search_skills","install_skill","publish_skill"):
                    try:
                        record=skill_repository.call(Path(path),turn,runner,params["name"],params.get("arguments",{}))
                    except (TimeoutError,HTTPException) as error:
                        if params["name"]=="publish_skill":
                            raise ValueError("저장소 응답을 확인할 수 없습니다. 같은 파일과 인자로 재시도하면 게시 결과를 확인할 수 있습니다.") from error
                        raise ValueError("스킬 저장소 응답을 확인할 수 없습니다.") from error
                    except (KeyError,TypeError,OSError) as error:
                        raise ValueError("스킬 저장소 응답 또는 워크스페이스 파일 경로를 확인하세요.") from error
                    text=json.dumps(record,ensure_ascii=False)
                elif params["name"]==TOOL["name"]:
                    text=request_intent(path,turn,runner,params.get("arguments"))
                else:
                    text=credential_call(turn,runner,params["name"],params.get("arguments",{}),scheduled)
                failed=False
            except (OSError,HTTPException) as error:
                text="인증정보 서비스 응답을 확인할 수 없습니다. 쓰기 요청은 다시 보내기 전에 결과를 확인하세요."
                if params["name"]=="credential_request" and isinstance(error,(TimeoutError,socket.timeout)):
                    from activity import CREDENTIAL_TIMEOUT
                    text=CREDENTIAL_TIMEOUT
                failed=True
            except (Error,ValueError) as error:
                text=str(error)
                failed=True
            result={"content":[{"type":"text","text":text}],"isError":failed}
        else:
            response["error"]={"code":-32601,"message":"Unsupported method or tool"}
            result=None
        if result is not None:
            response["result"]=result
        print(json.dumps(response),flush=True)


if __name__=="__main__":
    main()
