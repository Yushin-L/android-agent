import json
import os
import sqlite3
import tempfile
import threading
import unittest
import uuid
from contextlib import closing
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

import credential_broker as broker
from activity import from_items
from github_login import new_session
from phone_tool import credential_call
from server import Handler
from store import initialize, rotate, dispatch, transaction


class SharedCredentialTest(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root=Path(temp.name)
        self.db=root/"shared.sqlite"
        initialize(self.db)
        self.app=self.start(Handler)
        self.app.origin="https://shared.example"
        self.app.db_path=self.db
        self.space,self.chat,self.turn,self.runner=[str(uuid.uuid4()) for _ in range(4)]
        with transaction(self.db) as db:
            self.web={"Cookie":"web_session="+new_session(db),"Origin":self.app.origin}
            self.phone={"Authorization":"Bearer "+rotate(db,"phone")}
            for action, fields in [("space",dict(id=self.space,title="Space")),("chat",dict(id=self.chat,space=self.space,title="Chat")),
                                   ("send",dict(chat=self.chat,id=self.turn,prompt="fixture")),("claim",dict(chat=self.chat,id=self.turn,runner=self.runner))]:
                dispatch(db,"web",dict(action=action,**fields),True)
        self.endpoint=self.start(broker.Handler)
        self.key=os.urandom(32)
        self.file=root/"credentials.sqlite"
        self.pages={}
        self.expected="fixture-first-credential"
        def upstream(url,method,headers,body):
            self.assertEqual(headers["Authorization"],"Bearer "+self.expected)
            self.assertEqual(headers["Notion-Version"],"fixture")
            if method=="POST":self.pages["p1"]=json.loads(body)
            elif method=="PATCH":self.pages["p1"].update(json.loads(body))
            return dict(body=json.dumps({"id":"p1","title":self.pages["p1"]["title"],"echo":self.expected}),httpStatus=200,contentType="application/json")
        self.endpoint.vault=broker.Vault(self.file,self.key,upstream)
        for module,port in [("credential_broker",self.app.server_port),("phone_tool",self.endpoint.server_port)]:
            patcher=patch(module+".HTTPConnection",lambda host,_port,timeout,port=port:HTTPConnection(host,port,timeout=timeout))
            patcher.start();self.addCleanup(patcher.stop)

    def start(self,handler):
        server=ThreadingHTTPServer(("127.0.0.1",0),handler)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        self.addCleanup(server.server_close);self.addCleanup(server.shutdown)
        return server

    def api(self,user,action,**fields):
        with closing(HTTPConnection("127.0.0.1",self.endpoint.server_port)) as conn:
            conn.request("POST","/shared/credentials",json.dumps(dict(action=action,**fields)),dict(user,**{"Content-Type":"application/json"}))
            response=conn.getresponse()
            return response.status,json.loads(response.read())

    def test_scheduled_tools_share_one_allowlist(self):
        for name in ("sample", "other"):
            code, _ = self.api(self.web,"credential_create",name=name,origin="https://api.example.org",
                               header="Authorization",bearer=True,token=self.expected)
            self.assertEqual(code,200)
        with transaction(self.db) as db:
            schedule = str(uuid.uuid4())
            dispatch(db,"web",dict(action="schedule_create",id=schedule,space=self.space,name="test",
                                  prompt="test",repeat="daily",clock="11:00",policy=dict(
                                      network="domains",domains=["api.example.org"],credentials=["sample"])))
            db.execute("INSERT INTO schedule_runs SELECT id,'test',0,0,?,?,policy FROM schedules",
                       (self.chat,self.turn))
        def call(action, **fields):
            return json.loads(credential_call(self.turn,self.runner,action,fields,scheduled=True))
        self.assertEqual([c["name"] for c in call("credential_list")["credentials"]],["sample"])
        req=dict(credential="shared:sample",url="https://api.example.org/v1",method="POST",
                 headers={"Notion-Version":"fixture"},body='{"title":"example"}')
        self.assertEqual(call("credential_request",**req)["httpStatus"],200)
        with self.assertRaisesRegex(ValueError,"도메인"):
            call("credential_request",**dict(req,url="https://other.example.org/v1"))
        with self.assertRaisesRegex(ValueError,"인증정보"):
            call("credential_request",**dict(req,credential="other"))
        from freehand_host.commands import bash_environment
        scope=dict(turn=self.turn, runner=self.runner, space=self.space, scheduled=True)
        with patch("freehand_host.commands.HTTPConnection", lambda host, port, timeout:
                   HTTPConnection(host,self.endpoint.server_port,timeout=timeout)):
            self.assertIsNone(bash_environment(scope,Path(self.space),"other"))
            self.assertEqual(bash_environment(scope,Path(self.space),"sample")[0],"SAMPLE_PAT")

    def test_cross_host_lifecycle(self):
        schema=dict(name="notion",origin="https://api.notion.com",header="Authorization",bearer=True,token=self.expected)
        code,created=self.api(self.web,"credential_create",**schema)
        self.assertEqual(code,200)
        self.assertEqual(self.api(self.phone,"credential_create",**schema)[0],409)
        req=dict(credential="shared:notion",url=schema["origin"]+"/v1/pages",method="POST",headers={"Notion-Version":"fixture"},body='{"title":"from phone"}')
        code,reply=self.api(self.phone,"credential_request",**req)
        self.assertEqual(code,200);self.assertEqual(json.loads(reply["body"])["echo"],"[REDACTED]")
        meta=self.api(self.phone,"credential_list")[1]["credentials"][0]
        self.assertEqual(created,{"revision":meta["revision"]})
        self.assertNotIn("token",meta);self.assertNotIn(self.expected.encode(),self.file.read_bytes())
        self.expected="fixture-rotated-credential"
        self.assertEqual(self.api(self.phone,"credential_replace",name="notion",revision=meta["revision"],token=self.expected)[0],200)
        self.assertEqual(self.api(self.web,"credential_delete",name="notion",revision=meta["revision"])[0],409)
        rows=json.loads(credential_call(self.turn,self.runner,"credential_list",{}))["credentials"]
        self.assertNotEqual(rows[0]["revision"],meta["revision"])
        req.update(method="PATCH",url=req["url"]+"/p1",body='{"title":"edited from Ubuntu"}')
        response=json.loads(credential_call(self.turn,self.runner,"credential_request",req))
        self.assertEqual(json.loads(response["body"])["title"],"edited from Ubuntu")
        with transaction(self.db) as db:
            dispatch(db,"web",dict(action="update",chat=self.chat,id=self.turn,runner=self.runner,state="completed"),True)
        with self.assertRaises(ValueError):credential_call(self.turn,self.runner,"credential_request",req)
        self.assertEqual(self.api(self.web,"credential_delete",name="notion",revision=rows[0]["revision"])[0],200)
        self.assertEqual(self.api(self.phone,"credential_request",**req)[0],404)
        for path in [self.db,self.file]:self.assertNotIn(self.expected.encode(),path.read_bytes())

    def test_bash_keys_available_in_every_workspace(self):
        from freehand_host import commands
        from calendar_events import NAME
        schema=dict(name="demo.api",origin="https://api.example.org",header="Authorization",bearer=True,token=self.expected)
        revision=self.api(self.phone,"credential_create",**schema)[1]["revision"]
        scope=dict(turn=self.turn,runner=self.runner,space=self.space)

        def resolve(name="demo.api",**change):
            with patch.object(commands,"HTTPConnection",lambda host,port,timeout:HTTPConnection(host,self.endpoint.server_port,timeout=timeout)):
                return commands.bash_environment(scope|change, Path((scope|change)["space"]),name)

        self.assertEqual(resolve(),("DEMO_API_PAT",self.expected))
        self.assertEqual(resolve("shared:demo.api"),resolve())
        self.assertIsNone(resolve(NAME))
        self.assertIsNone(resolve("missing"))
        self.assertIsNone(resolve(runner=str(uuid.uuid4())))
        self.assertIsNone(resolve(space=str(uuid.uuid4())))
        self.assertEqual(self.api(self.web,"credential_bash",name="demo.api",revision=revision,variable="CUSTOM_PAT")[0],400)
        other,chat,turn,runner=[str(uuid.uuid4()) for _ in range(4)]
        with transaction(self.db) as db:
            for action,fields in [("space",dict(id=other,title="Other")),("chat",dict(id=chat,space=other,title="Other chat")),
                                  ("send",dict(chat=chat,id=turn,prompt="test")),("claim",dict(chat=chat,id=turn,runner=runner))]:
                dispatch(db,"web",dict(action=action,**fields),True)
        second=dict(turn=turn,runner=runner,space=other)
        self.assertIsNone(resolve(space=other))
        self.assertEqual(resolve(**second),resolve())
        for user in [self.web,self.phone]:
            self.assertEqual(self.api(user,"credential_list")[1]["credentials"][0]["bashVariable"],"DEMO_API_PAT")
            code,response=self.api(user,"bash_environment",name="demo.api",**scope)
            self.assertNotEqual(code,200)
            self.assertNotIn(self.expected,str(response))
        for name in ("demo-api","demo_api","x"*64):
            token="fixture-other-"+name
            self.assertEqual(self.api(self.web,"credential_create",**(schema|dict(name=name,token=token)))[0],200)
            variable="DEMO_API_PAT" if name.startswith("demo") else "X"*64+"_PAT"
            self.assertEqual(resolve(name),(variable,token))
        self.assertEqual(resolve(),("DEMO_API_PAT",self.expected))
        metadata=credential_call(turn,runner,"credential_list",{})
        self.assertIn("DEMO_API_PAT",metadata)
        self.assertNotIn(self.expected,metadata)
        self.assertEqual(self.api(self.web,"credential_replace",name="demo.api",revision=revision,token="rotated-fixture")[0],200)
        self.assertEqual(resolve(),("DEMO_API_PAT","rotated-fixture"))
        self.assertEqual(resolve(**second),resolve())
        with transaction(self.db) as db:db.execute("UPDATE turns SET stop=1 WHERE id=?",(self.turn,))
        self.assertIsNone(resolve())
        rows=self.api(self.phone,"credential_list")[1]["credentials"]
        revision=next(row["revision"] for row in rows if row["name"]=="demo.api")
        self.assertEqual(self.api(self.phone,"credential_delete",name="demo.api",revision=revision)[0],200)
        self.assertIsNone(resolve(**second))

    def test_bash_upgrade_ignores_legacy_grants(self):
        key=dict(name="sample",origin="https://api.example.org",header="Authorization",bearer=True,token=self.expected)
        self.api(self.web,"credential_create",**key)
        with closing(self.endpoint.vault.connect()) as db,db:
            db.execute("CREATE TABLE bash_grants(space TEXT,name TEXT,revision TEXT,variable TEXT)")
            db.execute("INSERT INTO bash_grants SELECT ?,name,revision,'CUSTOM_TOKEN' FROM credentials",(self.space,))
        reopened=broker.Vault(self.file,self.key)
        self.assertEqual(reopened.bash_environment("sample"),dict(variable="SAMPLE_PAT",value=self.expected))
        self.assertEqual(reopened.handle("credential_list",{})["credentials"][0]["bashVariable"],"SAMPLE_PAT")

    def test_authority_and_destination(self):
        for headers in [{},{**self.web,"Origin":"https://different.example"},{"Cookie":self.web["Cookie"]},
                        {"Cookie":"shared="+self.phone["Authorization"][7:],"Origin":self.app.origin}]:
            self.assertEqual(self.api(headers,"credential_list")[0],403)
        with self.assertRaises(ValueError):credential_call(self.turn,"invalid","credential_list",{})
        schema=dict(name="notion",origin="https://api.notion.com",header="Authorization",bearer=True,token=self.expected)
        self.assertEqual(self.api(self.phone,"credential_create",**schema)[0],200)
        req=dict(credential="notion",method="GET",url="https://unregistered.example/page")
        self.assertEqual(self.api(self.web,"credential_request",**req)[0],403)
        req.update(url=schema["origin"]+"/page",headers={"authorization":"override"})
        self.assertEqual(self.api(self.web,"credential_request",**req)[0],400)
        with patch("socket.getaddrinfo",return_value=[(2,1,6,"",("127.0.0.1",443))]):
            with self.assertRaises(broker.Failure):broker.send_https(broker.address(req["url"])[1],"GET",{},None)
        with transaction(self.db) as db:rotate(db,"phone")
        self.assertEqual(self.api(self.phone,"credential_list")[0],403)
        self.assertEqual(self.api(self.web,"credential_list")[0],200)

    def test_notion_activity_round_trip(self):
        self.api(self.web,"credential_create",name="private-alias",origin="https://api.notion.com",
                 header="Authorization",bearer=True,token=self.expected)
        req=dict(credential="shared:private-alias",method="POST",url="https://api.notion.com/v1/search",
                 headers={"Notion-Version":"fixture"},body='{"query":"private title"}')
        def search(url,method,headers,body):
            self.assertEqual(headers["Authorization"],"Bearer "+self.expected)
            return dict(httpStatus=200,contentType="application/json",
                        body=json.dumps(dict(object="list",results=[{"title":"private title"}])))
        self.endpoint.vault.send=search
        reply=credential_call(self.turn,self.runner,"credential_request",req)
        item=dict(type="mcpToolCall",server="paired_phone",tool="credential_request",arguments=req,status="completed",
                  result={"content":[{"type":"text","text":reply}]})
        answer,steps=from_items([item])
        with transaction(self.db) as db:
            dispatch(db,"web",dict(action="update",id=self.turn,chat=self.chat,runner=self.runner,
                                   state="completed",answer=answer,activity=steps),True)
            blocks=dispatch(db,"web",dict(action="read",chat=self.chat,view="conversation"),True)["turns"][0]["blocks"]
        self.assertEqual(blocks,[dict(summary="Notion · 페이지 검색",steps=[dict(at=0,created=0,
            label="Notion · 페이지 검색",result="POST /v1/search · HTTP 200 · 이번 응답 1건",state="HTTP 200")])])

    def test_credential_activity_failures_and_unknown_routes(self):
        page_id=str(uuid.uuid4())
        def record(url,status="completed",**fields):
            item=dict(type="mcpToolCall",server="paired_phone",tool="credential_request",status=status,
                      arguments=dict(method="PATCH",url=url,body="private body",credential="private alias"),**fields)
            return from_items([item])[1][0]
        url="https://api.notion.com/v1/pages/"+page_id+"?cursor=private"
        denied={"content":[{"type":"text","text":json.dumps(dict(httpStatus=403,body="private error"))}]}
        self.assertEqual(record(url,result=denied)["result"],"PATCH /v1/pages/{id} · HTTP 403 · 권한 부족")
        self.assertEqual(record(url,status="inProgress")["state"],"inProgress")
        for result in ({}, {"content":[{"type":"text","text":"private error"}]}, dict(denied,isError=True)):
            row=record(url,result=result)
            self.assertEqual(row["state"],"HTTP 응답 미확인")
            self.assertEqual(row["result"],"PATCH /v1/pages/{id} · 요청 결과 미확인")
        for other in ("https://api.notion.com@other.test", "http://api.notion.com"):
            row=record(other+"/v1/pages/"+page_id,result=denied)
            self.assertEqual(row["label"],"인증된 API 요청")
            self.assertEqual(row["result"],"PATCH · HTTP 403 · 권한 부족")
        other=record("https://api.notion.com.other.test/v1/pages/"+page_id,result=denied)
        self.assertEqual(other["label"],"api.notion.com.other.test · PATCH /v1/pages/{…}")

    def test_generic_service_list_and_private_path(self):
        req=dict(method="GET",url="https://api.example.org/v2/projects/private-team/issues?token=private-query",
                 credential="private-alias")
        self.api(self.web,"credential_create",name="private-alias",origin="https://api.example.org",
                 header="Authorization",bearer=True,token=self.expected)
        def upstream(url,method,headers,body):
            self.assertEqual(headers["Authorization"],"Bearer "+self.expected)
            return dict(httpStatus=200,contentType="application/json",body='[{"title":"private response"},{}]')
        self.endpoint.vault.send=upstream
        reply=credential_call(self.turn,self.runner,"credential_request",req)
        item=dict(type="mcpToolCall",server="paired_phone",tool="credential_request",arguments=req,status="completed",
                  result={"content":[{"type":"text","text":reply}]})
        step=from_items([item])[1][0]
        expected="api.example.org · GET /v2/projects/{…}/issues"
        self.assertEqual(step,dict(at=0,created=0,label=expected,result=expected+" · HTTP 200 · 이번 응답 2건",state="HTTP 200"))

    def test_write_timeout_has_no_http_receipt_or_retry(self):
        self.api(self.web,"credential_create",name="private-alias",origin="https://api.notion.com",
                 header="Authorization",bearer=True,token=self.expected)
        args=dict(method="POST",url="https://api.notion.com/v1/pages",credential="private-alias")
        with patch.object(self.endpoint.vault,"send",side_effect=TimeoutError()) as send:
            with self.assertRaises(TimeoutError):
                credential_call(self.turn,self.runner,"credential_request",args)
            send.assert_called_once()
        from activity import CREDENTIAL_TIMEOUT
        item=dict(type="mcpToolCall",server="paired_phone",tool="credential_request",status="failed",arguments=args,
                  result={"content":[{"type":"text","text":CREDENTIAL_TIMEOUT}]})
        row=from_items([item])[1][0]
        self.assertEqual((row["label"],row["state"],row["result"]),
                         ("Notion · 페이지 생성","응답 시간 초과","POST /v1/pages · 응답 시간 초과 · 요청 결과 미확인"))
