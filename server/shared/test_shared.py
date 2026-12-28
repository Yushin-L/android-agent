import concurrent.futures
import tempfile
import unittest
from urllib.parse import parse_qs, urlsplit
from github_login import GithubLogin, new_session, web_authenticated
import uuid
from pathlib import Path
from unittest.mock import patch

from store import Error, authenticate, dispatch, initialize, exchange_phone_code, issue_phone_code, digest, rotate, transaction
from ubuntu import execute, input_items, reconcile


def uid():
    return str(uuid.uuid4())


class SharedTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path=Path(self.tmp.name)/"db"
        initialize(self.path)
        self.space,self.chat,self.turn,self.runner=uid(),uid(),uid(),uid()
        self.api("space",id=self.space,title="출장")
        self.api("chat",id=self.chat,space=self.space,title="준비")

    def api(self, action, role="web", native=False, **fields):
        with transaction(self.path) as db:
            if "native_turn" in fields:
                fields["native"]=fields.pop("native_turn")
            return dispatch(db,role,dict({"action":action,"chat":self.chat,"id":self.turn},**fields),native)

    def test_schedule_publish_never_replaces_or_follows_workspace_links(self):
        import library, os
        root = self.path.parent
        workspace = root/"workspaces"/self.space
        stage = root/"stage"
        stage.mkdir()
        (workspace/"뉴스").mkdir(parents=True)
        (workspace/"뉴스/소식.html").write_text("prior")
        (workspace/"outside").symlink_to(root)
        (workspace/"news.html").symlink_to(root/"missing")
        for path in ("뉴스/소식.html", "news.html", "outside/leak", ".config/config", "skills/A/file",
                     "AGENTS.md", "shared-results/bad", "hard"):
            (stage/path).parent.mkdir(parents=True, exist_ok=True)
            (stage/path).write_text("new")
        os.link(stage/"hard", stage/"second")
        (stage/"link").symlink_to(root)
        (stage/"file").symlink_to(stage/"hard")
        os.mkfifo(stage/"pipe")
        saved, skipped = library.publish_scheduled(root, self.space, stage)
        self.assertEqual(set(saved), {"뉴스/소식 (2).html", "news (2).html"})
        self.assertTrue(skipped)
        self.assertEqual((workspace/"뉴스/소식.html").read_text(), "prior")
        self.assertEqual((workspace/"뉴스/소식 (2).html").read_text(), "new")
        self.assertTrue((workspace/"news.html").is_symlink())
        self.assertFalse((root/"leak").exists())
        self.assertFalse((workspace/"shared-results").exists())
        self.assertFalse((workspace/"skills").exists())

    def test_upload_requires_length_and_storage_and_cleans_up_partial_bytes(self):
        import io, library
        root=self.path.parent
        with self.assertRaises(Error) as missing:
            library.ingest(root,io.BytesIO(),-1)
        self.assertEqual(missing.exception.status,411)
        with patch("library.shutil.disk_usage") as usage:
            usage.return_value.free=1
            with self.assertRaises(Error) as full:
                library.ingest(root,io.BytesIO(b"ab"),2)
            self.assertEqual(full.exception.status,507)
        with self.assertRaises(Error) as short:
            library.ingest(root,io.BytesIO(b"a"),2)
        self.assertEqual(short.exception.status,400)
        self.assertEqual(list(library.objects(root).iterdir()),[])

    def test_live_compaction_survives_quiet_output(self):
        self.api("send",prompt="작업")
        self.api("claim",native=True,runner=self.runner)
        def update(state,**fields):
            self.api("update",native=True,native_turn="native-turn",runner=self.runner,state=state,**fields)
        update("running",compacting=True)
        original=self.api("read")["turns"][0]
        self.assertTrue(original["compacting"])
        with transaction(self.path) as db:
            # Only the transcript is old. The worker still reports liveness.
            db.execute("UPDATE turns SET stamp=stamp-120 WHERE id=?",(self.turn,))
        head=self.api("list")["chats"][0]
        self.assertLess(head["runnerAge"],5)
        self.assertEqual(head["lastRev"],original["rev"])
        with transaction(self.path) as db:
            db.execute("UPDATE turns SET runner_seen=runner_seen-120 WHERE id=?",(self.turn,))
        self.assertGreaterEqual(self.api("list")["chats"][0]["runnerAge"],120)
        update("running",compacting=False,answer="이어서 실행")
        self.assertFalse(self.api("read")["turns"][0]["compacting"])
        update("running",compacting=True)
        update("failed")
        self.assertFalse(self.api("read")["turns"][0]["compacting"])

    def test_phone_can_claim_sibling_chat_while_web_holds_mirror(self):
        self.api("send",prompt="first")
        self.api("claim",native=True,runner=self.runner)
        sibling=uid()
        self.api("chat",id=sibling,space=self.space,title="second")
        phone_turn=uid()
        self.api("send","phone",True,chat=sibling,id=phone_turn,prompt="second")
        inbox=self.api("inbox","phone",True)["turns"]
        self.assertTrue(next(row for row in inbox if row["id"]==phone_turn)["deferWorkspaceSync"])
        self.api("claim","phone",True,chat=sibling,id=phone_turn,runner=uid())
        self.assertEqual(self.api("read",chat=sibling)["turns"][0]["state"],"running")
        self.api("update",native=True,runner=self.runner,state="completed")
        inbox=self.api("inbox","phone",True)["turns"]
        self.assertFalse(next(row for row in inbox if row["id"]==phone_turn)["deferWorkspaceSync"])

    def test_list_order_tracks_final_responses(self):
        other=uid()
        self.api("chat",id=other,space=self.space,title="다른 대화")
        def order():
            return [c["id"] for c in self.api("list")["chats"]]
        # Final replies in the same second follow completion order, including
        # when the older, first-submitted turn is the last to complete.
        with patch("store.time.time",return_value=1000):
            self.api("send",prompt="first")
            self.api("claim",native=True,runner=self.runner)
            second=uid()
            self.api("send",chat=other,id=second,prompt="second")
            self.api("claim",chat=other,id=second,native=True,runner=self.runner)
            self.api("update",chat=other,id=second,native=True,runner=self.runner,state="completed",answer="two")
            self.api("update",native=True,runner=self.runner,state="completed",answer="one")
        self.assertEqual(order(),[self.chat,other])
        pending=uid()
        self.api("send",chat=other,id=pending,prompt="follow-up")
        self.api("claim",chat=other,id=pending,native=True,runner=self.runner)
        self.api("update",chat=other,id=pending,native=True,runner=self.runner,state="running",answer="partial")
        self.assertEqual(order(),[self.chat,other])
        self.api("update",chat=other,id=pending,native=True,runner=self.runner,state="failed",answer="failure")
        self.assertEqual(order(),[self.chat,other])
        next_turn=uid()
        self.api("send",chat=other,id=next_turn,prompt="again")
        self.api("claim",chat=other,id=next_turn,native=True,runner=self.runner)
        self.api("update",chat=other,id=next_turn,native=True,runner=self.runner,state="completed",answer="done")
        self.assertEqual(order(),[other,self.chat])

    def test_followups_target_the_active_turn_without_replaying(self):
        self.api("send",prompt="initial")
        self.api("claim",native=True,runner=self.runner)
        first,second,third=uid(),uid(),uid()
        for mid,text in [(first,"first"),(first,"first"),(second,"second"),(third,"third")]:
            self.api("followup",id=mid,parent=self.turn,prompt=text)
        with self.assertRaises(Error):self.api("take_followup","phone",True,runner=self.runner)
        message=self.api("take_followup",native=True,runner=self.runner)
        self.assertEqual(message["id"],first)
        self.assertFalse(self.api("take_followup",native=True,runner=self.runner))
        self.api("finish_followup",native=True,runner=self.runner,message=first,delivery="delivered")
        self.assertEqual(self.api("take_followup",native=True,runner=self.runner)["id"],second)
        self.api("finish_followup",native=True,runner=self.runner,message=second,delivery="next")
        self.assertFalse(self.api("take_followup",native=True,runner=self.runner))
        self.api("update",native=True,runner=self.runner,state="completed",answer="done")
        rows=self.api("read",view="conversation")["turns"]
        self.assertEqual([r["id"] for r in rows],[self.turn,second])
        self.assertEqual(rows[0]["followups"][0]["delivery"],"delivered")
        self.assertEqual(rows[1]["followups"][0]["id"],third)
        self.api("followup",id=second,parent=self.turn,prompt="second")
        self.api("cancel",id=second)
        self.assertEqual(self.api("read")["turns"][-1]["id"],third)

    def test_recursive_filename_search_scope_and_result_limit(self):
        from library import search_entries
        root=self.path.parent
        workspace=root/"workspaces"/self.space
        folder=workspace/"자료"/"양식"
        folder.mkdir(parents=True)
        (folder/"연구노트.hwp").write_bytes(b"fixture")
        other=root/"workspaces"/uid()
        other.mkdir()
        (other/"연구노트.txt").touch()
        (workspace/"외부").symlink_to(other,target_is_directory=True)
        (workspace/".연구노트").touch()
        result=search_entries(root,self.space,"연구노트")
        self.assertEqual([r["path"] for r in result["matches"]],["자료/양식/연구노트.hwp"])
        self.assertFalse(result["more"])
        for i in range(201):(folder/f"TEST-{i}").touch()
        result=search_entries(root,self.space,"test-")
        self.assertEqual(len(result["matches"]),200)
        self.assertTrue(result["more"])

    def test_phone_workspace_removal_fences_publications(self):
        session=uid()
        registration=dict(space=self.space,id=self.chat,session=session,workspaceTitle="출장",title="준비")
        self.api("register_phone_chat","phone",True,**registration)
        self.api("send",prompt="fixture")
        with self.assertRaises(Error):self.api("remove_space","phone",True,space=self.space)
        self.api("claim",native=True,runner=self.runner)
        self.api("update",native=True,runner=self.runner,state="completed",answer="kept")
        other=uid()
        self.api("space",id=other,title="출장")
        with self.assertRaises(Error):self.api("remove_space","phone",space=self.space)
        for _ in range(2):self.api("remove_space","phone",True,space=self.space)
        self.assertEqual([w["id"] for w in self.api("list")["spaces"]],[other])
        self.assertFalse(self.api("list")["chats"])
        with self.assertRaises(Error):self.api("register_phone_chat","phone",True,**registration)
        with self.assertRaises(Error):self.api("space",id=self.space,title="출장")
        with self.assertRaises(Error):self.api("read")
        with transaction(self.path) as db:
            self.assertEqual(db.execute("SELECT answer FROM turns WHERE id=?",(self.turn,)).fetchone()[0],"kept")

    def test_individual_chat_deletion_and_retries(self):
        sibling=uid()
        self.api("chat",id=sibling,space=self.space,title="준비")
        self.api("send",prompt="busy")
        with self.assertRaises(Error) as busy:self.api("delete","phone",True)
        self.assertEqual(busy.exception.status,409)
        self.api("cancel")
        self.api("delete","phone",True)
        self.api("delete")  # Repeat after losing the first response.
        self.assertEqual([c["id"] for c in self.api("list")["chats"]],[sibling])
        with self.assertRaises(Error) as stale:self.api("chat",id=self.chat,space=self.space,title="준비")
        self.assertEqual(stale.exception.status,410)
        with self.assertRaises(Error):self.api("create_workspace",id=self.space,chat=self.chat,title="출장")
        with self.assertRaises(Error):self.api("register_phone_chat","phone",True,space=self.space,id=self.chat,session=uid())
        self.api("delete",chat=sibling)
        result=self.api("list","phone",True)
        self.assertEqual(result["chats"],[])
        self.assertEqual([w["id"] for w in result["spaces"]],[self.space])
        self.api("chat",space=self.space,id=uid(),title="새 대화")

    def test_browser_reconcile_only_finishes_orphans(self):
        import browser_access
        orphan=uid()
        self.api("send",prompt="test")
        self.api("claim",native=True,runner=self.runner)
        self.api("update",native=True,runner=self.runner,state="running",answer="")
        report={"trackedTurns":[orphan,self.turn]}
        with patch.object(browser_access,"remote",return_value=report) as remote:
            browser_access.reconcile_browser(self.path)
            self.assertEqual([c.args[0] for c in remote.call_args_list],
                             [{"op":"prune","removed":[]},{"op":"finish","turn":orphan}])
        self.api("update",native=True,runner=self.runner,state="approval",answer="")
        with patch.object(browser_access,"remote",return_value={"trackedTurns":[]}) as remote:
            browser_access.reconcile_browser(self.path)
            self.assertEqual(remote.call_args.args[0],{"op":"protect","turn":self.turn,"chat":self.chat})
        self.api("update",native=True,runner=self.runner,state="completed",answer="done",native_turn="t1")
        with patch.object(browser_access,"remote",return_value={"trackedTurns":[self.turn]}) as remote:
            browser_access.reconcile_browser(self.path)
            self.assertEqual(remote.call_args.args[0],{"op":"finish","turn":self.turn})

    def test_browser_activity_in_collapsed_conversation(self):
        import json
        from activity import from_items, blocks
        def call(args,output=None,status="completed"):
            result={"content":[{"type":"text","text":json.dumps(output)}]} if output is not None else None
            return dict(type="mcpToolCall",server="shared_browser",tool="browser",status=status,
                        arguments=args,result=result)
        actions=[{"op":"find","role":"searchbox","query":"private-query"},{"op":"click","ref":"private-ref"},
                 {"op":"text","text":"private-input"},{"op":"key","key":"Enter"}]
        batch={"op":"batch","actions":actions}
        receipts=[{"op":"find","matches":[{"ref":"private-ref"}]}, {"op":"click"},{"op":"text"},{"op":"key"}]
        calls=[dict(type="commandExecution",status="completed"),call(
            {"op":"navigate","url":"https://user:private@www.naver.com/private-path?q=private"},
            {"url":"https://www.naver.com/"}),call(batch,{"completed":receipts}),
            call({"op":"read_page"},{"text":"private-page","truncated":False})]
        answer,steps=from_items(calls)
        view=blocks(dict(answer=answer,tools=[],facts=[]),steps,0)[0]
        self.assertEqual(view["summary"],"명령 실행 외 3단계")
        self.assertEqual(view["steps"],steps)
        row=dict(answer=answer,tools=[],facts=[])
        self.assertEqual(blocks(row,steps[2:3],0)[0]["summary"],"브라우저 · 검색창 찾기 (1개) 외 3단계")
        self.assertEqual(blocks(row,steps[2:],0)[0]["summary"],"브라우저 · 검색창 찾기 (1개) 외 1단계")
        self.assertEqual(blocks(row,steps[3:],0)[0]["summary"],"브라우저 · 페이지 읽기")
        self.assertIn("클릭 → 텍스트 입력 → Enter",view["steps"][2]["label"])
        self.assertIn("4단계 완료",steps[2]["result"])
        self.assertEqual(steps[3]["result"],"12자 읽음")
        self.assertNotIn("private",json.dumps(view,ensure_ascii=False))
        failed=call(batch,{"completed":receipts[:1],"failedStep":2,"error":"private-error"})
        failedstep=from_items([failed])[1][0]
        self.assertEqual(failedstep["state"],"failed")
        self.assertIn("클릭 실패",failedstep["label"])
        self.assertNotIn("텍스트 입력",failedstep["label"])
        self.assertIn("2번째 단계에서 중단",failedstep["result"])
        pending=from_items([call(batch,status="inProgress")])[1][0]
        self.assertIn("4단계 요청",pending["label"])
        self.assertNotIn("완료",pending["result"])
        unknown=from_items([call({"op":"read_page"})])[1][0]
        self.assertEqual(unknown["state"],"결과 미확인")

    def test_tool_groups_and_delete_grace(self):
        from activity import from_items,blocks
        answer,steps=from_items([dict(type="agentMessage",text="먼저🍏"),dict(type="commandExecution",commandActions=[dict(type="read")],
            status="completed",exitCode=0,aggregatedOutput="first"),dict(type="fileChange",status="completed",changes=[{"path":"new","kind":{"type":"add"}}]),
            dict(type="agentMessage",text="완료")])
        view=blocks(dict(answer=answer,tools=[],facts=[]),steps,1)
        self.assertEqual([v.get("text","TOOLS").strip() for v in view],["먼저🍏","TOOLS","완료"])
        self.assertEqual(view[1]["summary"],"파일 1개 생성, 파일 1개 공유 외 1단계")
        self.assertIn("first",view[1]["steps"][0]["result"])
        self.api("send",prompt="기록")
        self.api("cancel")
        self.api("delete",undoable=True)
        with self.assertRaises(Error):self.api("read")
        self.api("undo_delete")
        self.assertEqual(self.api("read")["turns"][0]["prompt"],"기록")
        self.api("delete",undoable=True)
        with transaction(self.path) as db:db.execute("UPDATE chat_undo SET expires=0")
        self.assertEqual(self.api("list")["chats"],[])
        with self.assertRaises(Error):self.api("undo_delete")
        with transaction(self.path) as db:self.assertIsNone(db.execute("SELECT id FROM chats WHERE id=?",(self.chat,)).fetchone())

    def test_server_catalog_is_authoritative(self):
        space,chat=uid(),uid()
        with self.assertRaises(Error):self.api("space","phone",True,id=space,title="폰 기록")
        with self.assertRaises(Error):self.api("create_workspace","phone",True,id=space,chat=self.chat,title="충돌")
        self.assertNotIn(space,[r["id"] for r in self.api("list")["spaces"]])
        for _ in range(2):self.api("create_workspace","phone",True,id=space,chat=chat,title="출장")
        self.assertEqual(self.api("list")["spaces"],self.api("list","phone",True)["spaces"])
        self.assertEqual(len(self.api("list")["chats"]),2)
        self.api("remove_space",space=space)
        with self.assertRaises(Error):self.api("create_workspace","phone",True,id=space,chat=chat,title="출장")
        self.assertEqual([r["id"] for r in self.api("list","phone",True)["spaces"]],[self.space])

    def test_replace_missing_phone_binding(self):
        old,new=uid(),uid()
        register=dict(space=self.space,id=self.chat,workspaceTitle="출장",title="준비")
        self.api("register_phone_chat","phone",True,session=old,**register)
        self.assertNotIn("phoneSession",self.api("list")["chats"][0])
        self.assertEqual(self.api("list","phone",True)["chats"][0]["phoneSession"],old)
        with self.assertRaises(Error):self.api("register_phone_chat","phone",True,session=new,previousSession=uid(),**register)
        self.api("send","phone",prompt="fixture")
        with self.assertRaises(Error):self.api("register_phone_chat","phone",True,session=new,previousSession=old,**register)
        self.api("claim","phone",True,runner=self.runner)
        self.api("update","phone",True,runner=self.runner,state="completed")
        for _ in range(2):self.api("register_phone_chat","phone",True,session=new,previousSession=old,**register)
        with transaction(self.path) as db:
            self.assertEqual(tuple(db.execute("SELECT session,seen FROM bindings WHERE chat=? AND host='phone'",(self.chat,)).fetchone()),(new,0))

    def test_recursive_shared_folder_removal(self):
        import file_sync,library
        root=self.path.parent
        folder=root/"workspaces"/self.space/"자료"
        folder.mkdir(parents=True)
        file=folder/"사진.txt"
        file.write_text("first")
        with transaction(self.path) as db:
            args=dict(space=self.space,path="자료")
            initial=file_sync.folder_info(root,db,args)
            original=file_sync.current(root,db,self.space,"자료/사진.txt")["token"]
            file.write_text("second")
            with self.assertRaises(Error):file_sync.folder_info(root,db,dict(args,base=initial["token"]),True)
            self.assertTrue(file.exists())
            current=file_sync.folder_info(root,db,args)
            file_sync.folder_info(root,db,dict(args,base=current["token"]),True)
            self.assertFalse(folder.exists())
            self.assertEqual(file_sync.manifest(root,db,args)["nodes"]["자료/사진.txt"]["kind"],"gone")
            self.assertEqual(library.revision(db,dict(space=self.space,id=original))["size"],5)

    def test_batch_removal(self):
        import file_sync,library
        root=self.path.parent
        tree=root/"workspaces"/self.space
        (tree/"자료").mkdir(parents=True)
        (tree/"자료/파일").write_text("old")
        (tree/"파일").write_text("keep")
        args=dict(space=self.space,paths=["자료/파일","자료","파일","파일"])
        with transaction(self.path) as db:
            def preview(paths):
                return file_sync.removal_info(root,db,dict(args,paths=paths))
            def remove(info):
                return file_sync.removal_info(root,db,dict(args,base=info["token"]),True)
            for invalid in ([],[""],["../파일"],[".git"],["파일","missing"]):
                with self.assertRaises(Error):preview(invalid)
            initial=preview(args["paths"])
            self.assertEqual(initial["paths"],["자료","파일"])
            self.assertEqual(initial["count"],1)
            original=file_sync.current(root,db,self.space,"자료/파일")["token"]
            (tree/"자료/파일").write_text("changed")
            with self.assertRaises(Error):remove(initial)
            self.assertEqual((tree/"파일").read_text(),"keep")
            (tree/"자료"/"link").symlink_to(tree/"파일")
            with self.assertRaises(Error):preview(args["paths"])
            (tree/"자료"/"link").unlink()
            (tree/"자료"/".hidden").touch()
            with self.assertRaises(Error):preview(args["paths"])
            (tree/"자료"/".hidden").unlink()
            current=preview(args["paths"])
            rename=file_sync.os.rename
            def fail_second(src,dst,**kwargs):
                if src=="파일":raise OSError("fixture")
                return rename(src,dst,**kwargs)
            with patch.object(file_sync.os,"rename",side_effect=fail_second):
                with self.assertRaises(OSError):remove(current)
            self.assertEqual((tree/"자료/파일").read_text(),"changed")
            self.assertEqual((tree/"파일").read_text(),"keep")
            remove(current)
            self.assertEqual(list(tree.iterdir()),[])
            nodes=file_sync.manifest(root,db,args)["nodes"]
            for path in args["paths"]:self.assertEqual(nodes[path]["kind"],"gone")
            self.assertEqual(library.revision(db,dict(space=self.space,id=original))["size"],3)

    def test_multi_move(self):
        import file_sync,library
        from unittest.mock import patch
        root=self.path.parent
        tree=root/"workspaces"/self.space
        (tree/"a"/"empty").mkdir(parents=True)
        (tree/"a"/"nested.txt").write_text("old content")
        (tree/"b").write_text("B")
        (tree/"dest").mkdir()
        with transaction(self.path) as db:
            def move(paths,target="dest"):
                return file_sync.move(root,db,dict(space=self.space,target=target,paths=paths))
            def manifest():
                return file_sync.manifest(root,db,dict(space=self.space))["nodes"]
            pinned=manifest()["a/nested.txt"]["token"]
            for target in ("a/empty","../another","a"):
                with self.assertRaises(Error):move(["a","b"],target)
            (tree/"dest"/"b").write_text("keep me")
            with self.assertRaises(Error):move(["a","b"])
            self.assertTrue((tree/"a").is_dir())
            self.assertEqual((tree/"dest"/"b").read_text(),"keep me")
            (tree/"dest"/"b").unlink()
            rename=file_sync.os.rename
            def fail_second(src,dst,**kwargs):
                if src=="b":raise OSError("fixture")
                return rename(src,dst,**kwargs)
            with patch.object(file_sync.os,"rename",side_effect=fail_second):
                with self.assertRaises(OSError):move(["a","b"])
            self.assertTrue((tree/"a"/"nested.txt").is_file())
            self.assertFalse((tree/"dest"/"a").exists())
            self.assertEqual(move(["a/nested.txt","a","b"])["paths"],["dest/a","dest/b"])
            self.assertEqual(move(["dest/b"])["paths"],[])
            rows=manifest()
            self.assertEqual(rows["a/nested.txt"]["kind"],"gone")
            self.assertEqual(rows["dest/a/empty"]["kind"],"dir")
            self.assertEqual(rows["dest/a/nested.txt"]["hash"],library.revision(db,dict(space=self.space,id=pinned))["hash"])
            self.assertEqual(move(["dest/a"],"")["paths"],["a"])
            with self.assertRaises(Error):move([""])
            with self.assertRaises(Error):move(["/absolute"])

    def test_worktree_scope_and_concurrent_writes(self):
        import file_sync,library,io
        root=self.path.parent
        other=uid()
        self.api("space",id=other,title="다른 공간")
        path="보고서.md"
        args=dict(space=self.space,path=path)
        with transaction(self.path) as db:
            def upload(space,text,base):
                key=library.ingest(root,io.BytesIO(text),len(text))
                return library.store_upload(root,db,dict(space=space,path=path,base=base),key,len(text),"web")["id"]
            first=upload(self.space,b"1","")
            sibling=upload(other,b"other","")
            actual=library.revision(db,dict(space=other,id=sibling))
            self.assertEqual(actual["path"],path)
            second=upload(self.space,b"2",first)
            with self.assertRaises(Error):upload(self.space,b"stale",first)
            with self.assertRaises(Error):file_sync.rename(root,db,dict(args,base=first,name="new.md"))
            file_sync.mutate(root,db,dict(args,base=second,action="sync_remove"))
            gone=file_sync.manifest(root,db,args)["nodes"][path]
            self.assertEqual(gone["kind"],"gone")
            with self.assertRaises(Error):upload(self.space,b"stale",second)
            (root/"workspaces"/self.space/path).write_bytes(b"2")
            restored=file_sync.manifest(root,db,args)["nodes"][path]
            self.assertNotEqual(restored["token"],second)
            file_sync.rename(root,db,dict(args,base=restored["token"],name="new.md"))
            self.assertEqual((root/"workspaces"/other/path).read_bytes(),b"other")
            self.assertEqual(library.revision(db,dict(space=self.space,id=first))["size"],1)
            with self.assertRaises(Error):library.revision(db,dict(space=other,id=first))
    def test_manifest_compression_is_negotiated_and_idle_response_stays_small(self):
        import gzip,json,threading
        from http.client import HTTPConnection
        from http.server import ThreadingHTTPServer
        from server import Handler
        server=ThreadingHTTPServer(("127.0.0.1",0),Handler)
        server.db_path,server.origin=self.path,"https://fixture.test"
        self.addCleanup(server.server_close)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        self.addCleanup(server.shutdown)
        with transaction(self.path) as db:phone=rotate(db,"phone")
        tree=self.path.parent/"workspaces"/self.space
        tree.mkdir(parents=True)
        for i in range(40):(tree/("fixture-%d"%i)).write_text(str(i))
        def request(accept,encoding=None,**fields):
            client=HTTPConnection("127.0.0.1",server.server_port,timeout=5)
            try:
                body=json.dumps(dict(action="file_manifest",space=self.space,**fields))
                client.request("POST","/shared/api",body,{"Accept-Encoding":accept,
                               "Content-Type":"application/json","Authorization":"Bearer "+phone})
                response=client.getresponse()
                raw=response.read()
                self.assertEqual(response.status,200)
                self.assertEqual(response.getheader("Content-Encoding"),encoding)
                self.assertEqual(response.getheader("Vary"),"Accept-Encoding")
                self.assertEqual(int(response.getheader("Content-Length")),len(raw))
                return len(raw),json.loads(gzip.decompress(raw) if encoding else raw)
            finally:client.close()
        size,legacy=request("identity")
        self.assertEqual(request("br, gzip;q=0"),(size,legacy))
        compressed,decoded=request("br, gzip","gzip")
        self.assertLess(compressed,size)
        self.assertEqual(decoded,legacy)
        _,page=request("gzip","gzip",version="")
        size,reply=request("gzip",version=page["version"])
        self.assertLess(size,100)
        self.assertTrue(reply["unchanged"])

    def test_native_catalog_version_ignores_elapsed_time_only(self):
        def catalog(version=""):
            return self.api("list","phone",True,harness="freehand",catalogVersion=version)
        self.api("send",prompt="first")
        self.api("claim",native=True,runner=self.runner)
        initial=catalog()
        version=initial["catalogVersion"]
        with transaction(self.path) as db:
            db.execute("UPDATE turns SET runner_seen=runner_seen-90 WHERE id=?",(self.turn,))
        self.assertEqual(catalog(version),dict(unchanged=True,catalogVersion=version))
        self.assertIn("runnerAge",self.api("list","phone",True)["chats"][0])
        self.assertIn("chats",self.api("list",catalogVersion=version))
        self.api("update",native=True,runner=self.runner,state="completed",answer="done")
        self.assertNotEqual(catalog(version)["catalogVersion"],version)

    def test_incremental_manifest_and_retired_deletion_recovery(self):
        import file_sync,library,json
        root=self.path.parent
        tree=root/"workspaces"/self.space
        tree.mkdir(parents=True)
        for i in range(80):(tree/str(i)).write_text(str(i))
        def page(version):
            with transaction(self.path) as db:
                return file_sync.manifest(root,db,dict(space=self.space,version=version))
        first=page("")
        token=first["version"]
        self.assertTrue(first["full"])
        self.assertEqual(len(first["nodes"]),80)
        self.assertEqual(page(token),dict(version=token,unchanged=True))
        self.assertLess(len(json.dumps(page(token))),100)
        (tree/"0").write_text("edited")
        (tree/"1").unlink()
        (tree/"2").rename(tree/"moved")
        with transaction(self.path) as db:
            # Another reader can discover a change before the next phone poll.
            old=file_sync.manifest(root,db,dict(space=self.space))["nodes"]
        update=page(token)
        self.assertEqual(set(update["nodes"]),{"0","moved"})
        self.assertEqual(set(update["removed"]),{"1","2"})
        self.assertEqual(page(token),update)
        initialize(self.path)
        self.assertTrue(page(update["version"])["unchanged"])
        with transaction(self.path) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM sync_retired").fetchone()[0],2)
            self.assertEqual(file_sync.manifest(root,db,dict(space=self.space))["nodes"],old)
            bases=file_sync.missing_bases(root,db,dict(space=self.space,paths=["1","new"]))
            self.assertEqual(bases["nodes"],{"1":old["1"]})
            with self.assertRaises(Error):file_sync.missing_bases(root,db,dict(space=self.space,paths=["../1"]))
            with self.assertRaises(Error):file_sync.missing_bases(root,db,dict(space=self.space,paths=["0"]))
            original=first["nodes"]["1"]["token"]
            self.assertEqual(library.revision(db,dict(space=self.space,id=original))["size"],1)
        (tree/"1").write_text("1")
        restored=page(token)
        self.assertNotEqual(restored["nodes"]["1"]["token"],original)
        self.assertEqual(restored["removed"],["2"])
        other=uid()
        self.api("space",id=other,title="other")
        with transaction(self.path) as db:
            self.assertTrue(file_sync.manifest(root,db,dict(space=other,version=token))["full"])
            self.assertEqual(db.execute("SELECT count(*) FROM sync_retired").fetchone()[0],1)
        with patch.object(file_sync,"HISTORY_LIMIT",2):
            (tree/"0").write_text("another")
            reset=page(token)
            self.assertTrue(reset["full"])
            self.assertNotIn("2",reset["nodes"])
            with transaction(self.path) as db:
                self.assertEqual(db.execute("SELECT count(*) FROM sync_versions WHERE space=?",(self.space,)).fetchone()[0],2)
                self.assertEqual(db.execute("PRAGMA foreign_key_check").fetchall(),[])

    def test_file_revisions_and_turn_ownership(self):
        import io, library
        root=self.path.parent
        target={"space":self.space,"path":"자료/보고]서.txt"}
        def upload(data,**extra):
            with transaction(self.path) as db:
                blob=library.ingest(root,io.BytesIO(data),len(data))
                return library.store_upload(root,db,dict(target,**extra),blob,len(data),"phone")
        first=upload(b"first")
        self.assertEqual(first,upload(b"first"))
        second=upload(b"second")
        prompt="첨부 확인\n[보고]서.txt v1](shared-file:"+first["id"]+")"
        self.api("send","phone",prompt=prompt)
        claim=self.api("claim","phone",True,runner=self.runner)
        self.assertEqual(claim["files"][0]["id"],first["id"])
        with transaction(self.path) as db:
            pinned=library.prepare_inputs(root,db,self.space,prompt)[0]
            self.assertEqual((root/"workspaces"/self.space/pinned).read_bytes(),b"first")
            self.assertEqual([v["id"] for v in library.versions(root,db,target)["versions"]],[second["id"],first["id"]])
        with self.assertRaises(Error):upload(b"third",turn=self.turn,runner=uid())
        third=upload(b"third",turn=self.turn,runner=self.runner)
        self.assertEqual(third,upload(b"third",turn=self.turn,runner=self.runner))
        self.api("update","phone",True,runner=self.runner,state="completed")
        self.assertEqual({f["id"] for f in self.api("read")["turns"][0]["files"]},{first["id"],third["id"]})
        shown=self.api("read",view="conversation")["turns"][0]
        self.assertEqual(shown["prompt"],"첨부 확인")
        self.assertEqual([f["id"] for f in shown["files"]],[first["id"]])
        self.assertEqual(self.api("read")["turns"][0]["prompt"],prompt)
        self.api("delete")
        with transaction(self.path) as db:self.assertEqual(library.revision(db,dict(target,id=first["id"]))["version"],1)
        for bad in ["../escape",".shared-inputs/x","/absolute","a//b"]:
            with self.assertRaises(Error):upload(b"x",path=bad)
        (root/"workspaces"/self.space/"link").symlink_to(root)
        with self.assertRaises(OSError):upload(b"x",path="link/secret")

    def test_grants_and_import(self):
        other=Path(self.tmp.name)/"other"
        initialize(other)
        with transaction(other) as db:
            stranger=rotate(db,"phone")
        with transaction(self.path) as db:
            key=rotate(db,"phone")
            self.assertEqual(authenticate(db,key),"phone")
            with self.assertRaises(Error):authenticate(db,stranger)
            dispatch(db,"phone",{"action":"revoke"})
            with self.assertRaises(Error):authenticate(db,key)
        records=[dict(role="user",text="선택한 기록",id="legacy1")]
        for _ in range(2):self.api("import","phone",True,records=records)
        self.assertEqual(len(self.api("read")["turns"]),1)
        self.api("delete")
        self.assertFalse(self.api("list")["chats"])

    def test_phone_pairing(self):
        def exchange(code):
            with transaction(self.path) as db:
                return exchange_phone_code(db, code)
        with transaction(self.path) as db:
            old = rotate(db, "phone")
            with patch("secrets.randbelow", return_value=42):
                self.assertEqual(issue_phone_code(db), "000042")
        for _ in range(5):
            self.assertIsNone(exchange("000000"))
        self.assertIsNone(exchange("000042"))
        with transaction(self.path) as db:
            self.assertEqual(authenticate(db, old), "phone")
            expired = issue_phone_code(db)
            db.execute("UPDATE phone_pairing SET expires=0")
        self.assertIsNone(exchange(expired))
        with transaction(self.path) as db:
            code = issue_phone_code(db)
        with concurrent.futures.ThreadPoolExecutor() as pool:
            tokens = [t for t in pool.map(exchange, [code, code]) if t]
        self.assertEqual(len(tokens), 1)
        with transaction(self.path) as db:
            self.assertEqual(authenticate(db, tokens[0]), "phone")
            with self.assertRaises(Error):
                authenticate(db, old)

    def test_upgrade_keeps_device_and_shared_data(self):
        with transaction(self.path) as db:
            phone=rotate(db,"phone")
            db.execute("INSERT INTO grants VALUES('web',?)",(digest("legacy-key"),))
            db.execute("CREATE TABLE invites(digest TEXT PRIMARY KEY,expires INTEGER)")
        initialize(self.path)
        with transaction(self.path) as db:
            self.assertEqual(authenticate(db,phone),"phone")
            with self.assertRaises(Error):authenticate(db,"legacy-key")
            self.assertEqual(db.execute("SELECT count(*) FROM chats").fetchone()[0],1)
            web=new_session(db)
            dispatch(db,"web",{"action":"disconnect_phone"})
            self.assertTrue(web_authenticated(db,web))
            with self.assertRaises(Error):authenticate(db,phone)

    def test_github_login(self):
        import base64
        import hashlib
        github=GithubLogin("client","secret",123,"https://example.org")
        def begin():
            with transaction(self.path) as db:
                url,binding=github.begin(db)
                params=parse_qs(urlsplit(url).query)
                self.assertEqual(params["redirect_uri"],[github.callback])
                return params["state"][0],binding,params["code_challenge"][0]
        state,binding,challenge=begin()
        with self.assertRaises(Error):github.finish(self.path,state,"other","code")
        calls=[]
        def provider(request):
            calls.append(request.full_url)
            if len(calls)==1:
                verifier=parse_qs(request.data.decode())["code_verifier"][0]
                self.assertEqual(challenge,base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("="))
                return {"access_token":"test-only"}
            self.assertEqual(request.get_header("Authorization"),"Bearer test-only")
            return {"id":123}
        with patch("github_login.github_json",side_effect=provider):
            token=github.finish(self.path,state,binding,"code")
            with self.assertRaises(Error):github.finish(self.path,state,binding,"code")
        self.assertEqual(len(calls),2)
        with transaction(self.path) as db:
            self.assertTrue(web_authenticated(db,token))
            db.execute("UPDATE web_sessions SET expires=0")
            self.assertFalse(web_authenticated(db,token))
        for owner in (987,None):
            state,binding,_=begin()
            with patch("github_login.github_json",side_effect=[{"access_token":"test-only"},{"id":owner}]),self.assertRaises(Error):
                github.finish(self.path,state,binding,"code")
        state,binding,_=begin()
        with transaction(self.path) as db:db.execute("UPDATE oauth_flows SET expires=0")
        with self.assertRaises(Error):github.finish(self.path,state,binding,"code")

    def test_concurrent_send(self):
        def send(role):
            try:return self.api("send",role,prompt="same",id=uid())["origin"]
            except Error as e:return e.status
        with concurrent.futures.ThreadPoolExecutor() as pool:
            result=list(pool.map(send,["web","phone"]))
        self.assertIn(409,result)
        self.assertEqual(len(self.api("read")["turns"]),1)

    def test_existing_workspace_new_chat(self):
        args=dict(space=self.space,id=uid(),session=uid(),title="대화 2",workspaceTitle="출장")
        with self.assertRaises(Error):self.api("register_phone_chat","phone",True,**args)
        self.api("chat","phone",True,space=self.space,id=args["id"],title=args["title"])
        for _ in range(2):
            self.api("register_phone_chat","phone",True,**args)
        with self.assertRaises(Error):
            self.api("send",host="phone",prompt="잘못된 실행 위치")
        self.api("send","phone",chat=args["id"],prompt="계속")
        self.assertEqual(self.api("claim","phone",True,chat=args["id"],runner=self.runner)["session"],args["session"])
        self.assertEqual(len(self.api("list")["spaces"]),1)

    def test_intent_denial_expiry_and_disconnect(self):
        self.api("send",prompt="폰 지도")
        self.api("claim",native=True,runner=self.runner)
        request_id=uid()
        def request():
            with transaction(self.path) as db:
                db.execute("UPDATE turns SET intent_state='requested',intent_request=?,intent_until=strftime('%s','now')+180 WHERE id=?",(request_id,self.turn,))
        request()
        self.api("intent_decline","phone",True,request=request_id)
        with self.assertRaises(Error): self.api("intent_receipt","phone",True,request=request_id,outcome="dispatched")
        request()
        with transaction(self.path) as db:
            db.execute("UPDATE turns SET intent_until=0 WHERE id=?",(self.turn,))
        with self.assertRaises(Error): self.api("intent_allow","phone",True,request=request_id)
        request()
        self.api("intent_allow","phone",True,request=request_id)
        with self.assertRaises(Error): self.api("intent_receipt","phone",False,request=request_id,outcome="dispatched")
        self.api("revoke","phone")
        self.assertEqual(self.api("read")["turns"][0]["intentState"],"expired")
        self.assertEqual(self.api("read")["turns"][0]["facts"],[])

    def test_phone_history_survives_restart_and_delete(self):
        self.api("send","phone",prompt="도구 사용")
        self.api("claim","phone",True,runner=self.runner)
        tools=[{"type":"commandExecution","phase":"returned"}]
        with self.assertRaises(Error):
            self.api("update","phone",True,runner=self.runner,state="running",tools=[dict(tools[0],args="raw")])
        for state in ("approval","running","running","completed"):
            self.api("update","phone",True,runner=self.runner,state=state,tools=tools)
        initialize(self.path)
        row=self.api("read")["turns"][0]
        self.assertEqual(row["tools"],tools)
        self.assertEqual([e["state"] for e in row["events"]],["queued","running","approval","running","completed"])
        self.api("delete")
        with transaction(self.path) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM turn_events").fetchone()[0],0)

    def test_phone_gate(self):
        sent=self.api("relay","phone",True,prompt="폰에서 확인",host="phone")
        self.assertEqual(self.api("relay","phone",True,prompt="폰에서 확인",host="phone"),sent)
        with self.assertRaises(Error):self.api("approve")
        with self.assertRaises(Error):self.api("claim","phone",True,runner=self.runner)
        self.api("notified","phone",True)
        self.api("approve","phone")
        with self.assertRaises(Error):self.api("approve","phone")
        self.api("claim","phone",True,runner=self.runner)
        with self.assertRaises(Error):self.api("claim","phone",True,runner=self.runner)
        self.api("update","phone",True,runner=self.runner,state="unknown")
        with self.assertRaises(Error):self.api("send",id=uid(),prompt="다시")
        with self.assertRaises(Error):self.api("update","phone",True,runner=uid(),state="completed")

    def test_relay_and_interrupt(self):
        with self.assertRaises(Error):self.api("relay","web",True,host="phone",prompt="확인")
        item=self.api("relay","phone",True,host="phone",prompt="확인")
        self.assertEqual((item["host"],item["origin"],item["state"]),("phone","web","phone_request"))
        self.api("approve","phone")
        self.api("claim","phone",True,runner=self.runner)
        self.api("cancel")
        self.assertTrue(self.api("read")["turns"][-1]["stop"])
        self.api("update","phone",True,runner=self.runner,state="unknown")
        self.api("acknowledge")
        self.assertEqual(self.api("read")["turns"][-1]["state"],"unresolved")
        self.api("send",prompt="다른 요청",id=uid())

    def test_receipts_and_file_metadata(self):
        self.api("send","phone",prompt="배터리")
        self.api("claim","phone",True,runner=self.runner)
        with self.assertRaises(Error):self.api("update","phone",True,runner=self.runner,state="completed",facts=[{"file":"/private/file"}])
        facts=[{"batteryPercent":70,"charging":False},{"file":"report.md"}]
        self.api("update","phone",True,runner=self.runner,state="completed",facts=facts)
        self.assertEqual(self.api("read")["turns"][0]["facts"],facts)

    def test_expiry_decline_revoke(self):
        self.api("relay","phone",True,prompt="폰 요청",host="phone")
        self.api("decline","phone")
        self.assertEqual(self.api("read")["turns"][-1]["state"],"cancelled")
        self.turn=uid()
        self.api("relay","phone",True,prompt="폰 요청",host="phone")
        with transaction(self.path) as db:db.execute("UPDATE turns SET stamp=0 WHERE id=?",(self.turn,))
        with self.assertRaises(Error):self.api("approve","phone")
        self.assertEqual(self.api("read")["turns"][-1]["state"],"expired")
        self.turn=uid()
        self.api("relay","phone",True,prompt="폰 요청",host="phone")
        self.api("disconnect_phone","web")
        self.assertEqual(self.api("read")["turns"][-1]["state"],"cancelled")

    def test_two_hosts_resume(self):
        self.api("send",prompt="후보 목록")
        self.api("claim",native=True,runner=self.runner)
        session=uid()
        self.api("bind",native=True,runner=self.runner,session=session)
        self.api("update",native=True,runner=self.runner,state="running",answer="사과")
        pc=self.api("read")["turns"][0]
        self.api("update",native=True,runner=self.runner,state="completed",answer="사과, 배",**{"native_turn":"t1"})
        # The native turn must be persisted before the per-host cursor advances.
        self.turn=uid()
        self.api("send","phone",prompt="두 번째는?")
        claim=self.api("claim","phone",True,runner=self.runner)
        self.assertIn("사과, 배",input_items(claim["history"],"두 번째는?")[0]["text"])
        phone=uid()
        self.api("bind","phone",True,runner=self.runner,session=phone)
        self.api("update","phone",True,runner=self.runner,state="completed",answer="배 확인",native_turn="t2")
        self.turn=uid()
        self.api("send",prompt="확인 결과 정리")
        claim=self.api("claim",native=True,runner=self.runner)
        self.assertEqual(claim["session"],session)
        self.assertEqual([r["answer"] for r in claim["history"]],["배 확인"])
        self.assertEqual(len(self.api("read",after=pc["seq"])["turns"]),3)
        reconcile(self.path,Path(self.tmp.name))
        self.assertEqual(self.api("read")["turns"][-1]["state"],"unknown")


if __name__=="__main__":
    unittest.main()
