import concurrent.futures
from datetime import datetime
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch
import uuid

import schedules
from store import Error, dispatch, initialize, rotate, transaction


def uid():
    return str(uuid.uuid4())


def stamp(value):
    return int(datetime.fromisoformat(value).timestamp())


class Schedules(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.db = Path(tmp.name) / "shared.sqlite"
        initialize(self.db)
        self.space, self.key = uid(), uid()
        self.now = stamp("2026-12-11T09:59:00+09:00")  # Friday
        self.slot = self.now + 60
        self.call("space", id=self.space, title="IT")
        self.fields = dict(id=self.key, space=self.space, name="IT 뉴스", prompt="전날 뉴스", clock="10:00", repeat="daily")

    def call(self, action, role="web", **fields):
        with patch("store.time.time", return_value=self.now), transaction(self.db) as db:
            return dispatch(db, role, {"action": action, **fields})

    def create(self, **fields):
        return self.call("schedule_create", **{**self.fields, **fields})

    def tick(self, when):
        with transaction(self.db) as db:
            schedules.tick(db, when)

    def history(self):
        return self.call("schedule_history", id=self.key)["runs"]

    def chat_source(self, draft):
        source, chat = uid(), uid()
        self.call("chat", id=chat, space=self.space, title="test")
        with transaction(self.db) as db:
            db.execute("""INSERT INTO turns(id,chat,host,origin,prompt,answer,state,stamp)
                          VALUES(?,?,'web','web','q',?,'completed',?)""",
                       (source, chat, "검토해 주세요.\n```schedule\n" + json.dumps(draft) + "\n```", self.now))
        return dict(chatTurn=source, space=self.space)

    def test_chat_create_and_run_once_with_durable_receipt(self):
        source = self.chat_source(dict(op="create",name="Daily",prompt="report",repeat="daily",clock="10:00",
                                       policy=dict(network="domains",domains=["api.example.org"],credentials=["fixture"],
                                                   directories=["news"],files="edit"),runNow=True))
        preview = self.call("schedule_preview",**source)
        self.assertEqual(preview["schedule"]["next_at"], self.slot)
        self.assertTrue(preview["runNow"])
        self.assertEqual(self.call("schedule_list")["schedules"], [])
        with self.assertRaises(Error):
            self.call("schedule_create",role="phone",**source)
        with self.assertRaises(Error):
            self.call("schedule_run",**source)
        with patch("store.time.time", return_value=self.now), transaction(self.db) as db:
            result = dispatch(db, "phone", dict(action="schedule_create",**source), True)
        # Client-supplied fields must never replace the reviewed message.
        self.assertEqual(self.call("schedule_create",policy=dict(files="full"),**source), result)
        self.assertEqual(self.call("schedule_preview",**source), result)
        receipt = result["receipt"]
        self.assertEqual(receipt["id"], source["chatTurn"])
        self.assertEqual(len(self.call("schedule_history",id=receipt["id"])["runs"]),1)
        data = self.call("schedule_result",id=receipt["id"],turn=receipt["turn"])
        self.assertEqual(data["policy"],preview["schedule"]["policy"])
        self.assertEqual(data["policy"]["files"],"edit")
        self.assertEqual(data["schedule"]["next_at"],self.slot)

    def test_chat_one_time_override_and_edit(self):
        initial = self.create(policy=dict(network="internet",credentials=["fixture"],browser=True,minutes=20))
        source = self.chat_source(dict(op="run",id=self.key,rev=1,policy=dict(minutes=30,files="full")))
        run = self.call("schedule_run",**source)["receipt"]
        data = self.call("schedule_result",id=self.key,turn=run["turn"])
        self.assertEqual(data["policy"]["minutes"],30)
        self.assertEqual(data["schedule"],initial)
        with transaction(self.db) as db:
            guide = schedules.guide(db,self.space,self.now)
            self.assertIn(run["turn"],guide)
            self.assertIn("runNow",guide)
            self.assertIn("fixture",guide)
        edit = self.chat_source(dict(op="edit",id=self.key,rev=1,policy=dict(calls=50),runNow=True))
        with self.assertRaises(Error):
            self.call("schedule_edit",**edit)
        self.assertEqual(self.call("schedule_history",id=self.key)["schedule"],initial)
        self.call("cancel",chat=data["run"]["chat"],id=run["turn"])
        with patch("schedules.queue",side_effect=Error(409,"fixture")),self.assertRaises(Error):
            self.call("schedule_edit",**edit)
        self.assertEqual(self.call("schedule_history",id=self.key)["schedule"],initial)
        updated = self.call("schedule_edit",**edit)["receipt"]
        data = self.call("schedule_result",id=self.key,turn=updated["turn"])
        self.assertEqual(data["policy"],dict(initial["policy"],calls=50))
        self.assertEqual(data["schedule"]["rev"],2)
        self.assertEqual(data["schedule"]["prompt"],initial["prompt"])
        self.assertEqual(self.call("schedule_edit",**edit)["receipt"],updated)
        self.assertEqual(len(self.history()),2)

    def test_chat_requires_matching_space_revision_and_supported_fields(self):
        self.create()
        other = uid()
        self.call("space",id=other,title="other")
        source = self.chat_source(dict(op="edit",id=self.key,rev=1,policy=dict(minutes=45)))
        with self.assertRaises(Error):
            self.call("schedule_preview",chatTurn=source["chatTurn"],space=other)
        bad = self.chat_source(dict(op="edit",id=self.key,rev=1,policy=dict(domains=["*"],network="domains")))
        with self.assertRaises(Error):
            self.call("schedule_preview",**bad)
        self.call("schedule_preview",**source)
        for rev, op in enumerate(("pause","resume","delete"),1):
            request=self.chat_source(dict(op=op,id=self.key,rev=rev))
            result=self.call("schedule_"+op,**request)
            self.assertEqual(result["receipt"]["op"],op)
            if rev==1:
                with self.assertRaises(Error):
                    self.call("schedule_edit",**source)
        self.assertEqual(self.call("schedule_list")["schedules"],[])

    def test_permissions_survive_edit_and_restart_per_occurrence(self):
        selected = dict(network="domains", domains=["API.Example.org"], credentials=["sample"],
                        files="edit", directories=["reports"], minutes=30, calls=50)
        row = self.create(policy=selected)
        self.assertEqual(row["policy"]["domains"], ["api.example.org"])
        run = self.call("schedule_run", id=self.key, rev=1, request=uid())
        self.call("schedule_edit", rev=1, policy={}, **self.fields)
        initialize(self.db)
        with transaction(self.db) as db:
            self.assertEqual(schedules.run_policy(db, run["turn"]), row["policy"])
            db.execute("UPDATE turns SET state='completed' WHERE id=?", (run["turn"],))
        self.tick(self.slot)
        self.assertEqual(self.call("schedule_result", id=self.key, turn=run["turn"])["policy"], row["policy"])
        with transaction(self.db) as db:
            turn = db.execute("SELECT turn FROM schedule_runs WHERE occurrence=?", (str(self.slot),)).fetchone()[0]
            self.assertEqual(schedules.run_policy(db, turn), schedules.policy({}))

    def test_invalid_policy_rejected(self):
        for p in [dict(files="write"), dict(browser=1), dict(browser=True), dict(credentials=["k"]),
                  dict(network="domains", domains=["*.example.org"]), dict(network="domains", domains=[]),
                  dict(directories=["a/../b"]), dict(directories=["skills"]), dict(credentials="test"),
                  dict(calls=True), dict(minutes=0), dict(calls=201), dict(extra=1)]:
            with self.subTest(p=p), self.assertRaises(Error):
                self.create(policy=p)

    def test_shared_api_requires_owner_for_writes_and_honors_revocation(self):
        from github_login import new_session
        from server import Handler

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        server.db_path, server.origin = self.db, "https://fixture.test"
        self.addCleanup(server.server_close)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        with transaction(self.db) as db:
            session, phone = new_session(db), rotate(db, "phone")

        def post(action, cookie, fields, origin=server.origin):
            client = HTTPConnection("127.0.0.1", server.server_port, timeout=5)
            try:
                client.request("POST", "/shared/api", json.dumps(dict(action=action, **fields)),
                               {"Origin": origin, "Content-Type": "application/json", "Cookie": cookie})
                response = client.getresponse()
                return response.status, json.loads(response.read())
            finally:
                client.close()

        owner, paired = "web_session=" + session, "shared=" + phone
        self.assertEqual(post("schedule_list", "", {})[0], 401)
        self.assertEqual(post("schedule_create", owner, self.fields, "https://other.test")[0], 403)
        self.assertEqual(post("schedule_create", paired, self.fields)[0], 403)
        self.assertEqual(post("schedule_create", owner, self.fields)[0], 200)
        status, data = post("schedule_list", paired, {})
        self.assertEqual(status, 200)
        self.assertEqual([s["id"] for s in data["schedules"]], [self.key])
        with transaction(self.db) as db:
            rotate(db, "phone")
        self.assertEqual(post("schedule_history", paired, {"id": self.key})[0], 401)

    def test_restart_coalesces_to_last_local_day_and_preserves_workspace(self):
        with transaction(self.db) as db:
            db.execute("INSERT INTO web_model_settings VALUES(?,?,?)", (self.space, "fixture", "high"))
        self.assertEqual(self.create()["next_at"], self.slot)
        self.tick(self.slot - 1)
        self.assertEqual(self.history(), [])
        initialize(self.db)
        late = stamp("2026-12-15T11:35:00+09:00")
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(self.tick, [late] * 8))
        run, = self.history()
        self.assertEqual(run["due"], stamp("2026-12-15T10:00:00+09:00"))
        self.assertEqual(self.call("list")["chats"], [])
        result, = self.call("read", chat=run["chat"])["turns"]
        self.assertIn("2026-12-14", result["prompt"])
        self.assertEqual(result["host"], "web")
        with transaction(self.db) as db:
            self.assertEqual(tuple(db.execute("SELECT model,effort FROM turn_models").fetchone()), ("fixture", "high"))
            self.assertEqual(db.execute("SELECT space FROM chats").fetchone()[0], self.space)
        for action in ("send", "delete", "followup"):
            with self.assertRaises(Error):
                self.call(action, chat=run["chat"], id=uid(), prompt="other")

    def test_notice_policies_offline_delivery_and_shared_reads(self):
        expected = set()
        for policy, state, answer, alert in [
            ("all", "completed", "완료", True), ("attention", "completed", "완료", False),
            ("attention", "failed", "", True), ("off", "failed", "", False),
            ("important", "completed", "변화 없음", False),
            ("important", "completed", "[중요] 새 버전 발표 · 공식 출처", True),
            ("important", "unknown", "", True),
        ]:
            row = self.create(id=uid(), notify=policy)
            run = self.call("schedule_run", id=row["id"], rev=1, request=uid())
            with transaction(self.db) as db:
                db.execute("UPDATE turns SET state=?,answer=? WHERE id=?", (state, answer, run["turn"]))
            if alert:
                expected.add(run["turn"])
        initialize(self.db)

        def phone(action, **fields):
            with transaction(self.db) as db:
                return dispatch(db, "phone", dict(action=action, **fields), True)

        for _ in range(2):
            self.assertEqual({n["turn"] for n in phone("inbox", schedules=True)["notices"]}, expected)
        phone("schedule_delivered", turns=list(expected))
        self.assertEqual(phone("inbox", schedules=True)["notices"], [])
        self.assertEqual(self.call("list")["scheduleUnread"], len(expected))
        for turn in expected:
            self.call("schedule_seen", turn=turn)
            self.call("schedule_seen", turn=turn)
        self.assertEqual(phone("inbox", schedules=True)["activeNotices"], [])
        self.assertEqual(self.call("list")["scheduleUnread"], 0)

    def test_log_is_scoped_sanitized_and_available_on_old_turns(self):
        from activity import save_log
        self.create()
        run = self.call("schedule_run", id=self.key, rev=1, request=uid())
        target = dict(chat=run["chat"], id=run["turn"])
        snapshot = self.call("execution_log", **target)
        self.assertEqual(snapshot["entries"], [])
        self.assertTrue(self.call("execution_log", rev=snapshot["rev"], **target)["unchanged"])
        chat = uid()
        self.call("chat", id=chat, space=self.space, title="other")
        with self.assertRaises(Error):
            self.call("execution_log", chat=chat, id=run["turn"])
        steps = [dict(at=0, label="명령 실행", result="private response", state="failed", created=0),
                 dict(at=0, label="웹 검색", result="query", state="completed", created=0)]
        with transaction(self.db) as db:
            db.execute("UPDATE turns SET activity=?,state='failed',rev=rev+1 WHERE id=?", (json.dumps(steps), run["turn"]))
        self.assertEqual(self.call("execution_log", **target)["entries"][1]["result"], "query")
        with transaction(self.db) as db:
            save_log(db, run["turn"], [dict(index=0, command="curl -H 'Authorization: Bearer secret'",
                                            output="private response", arguments="ignore me"),
                                      dict(kind="modelRetry", attempt=2, waitMs=3000, httpStatus=429)])
            raw = db.execute("SELECT details FROM execution_logs WHERE turn=?", (run["turn"],)).fetchone()[0]
            for private in ("secret","private response","ignore me"):
                self.assertNotIn(private, raw)
        log = self.call("execution_log", role="phone", **target)
        self.assertNotIn("private response", str(log))
        self.assertEqual(next(r for r in log["entries"] if r.get("kind")=="modelRetry")["attempt"], 2)

    def test_paired_native_writes_and_run_continuation(self):
        with transaction(self.db) as db:
            dispatch(db, "phone", dict(action="schedule_create", **self.fields), True)
        run = self.call("schedule_run", id=self.key, rev=1, request=uid())
        fields = dict(id=self.key, turn=run["turn"], request=uid())
        with self.assertRaises(Error):
            self.call("schedule_continue", **fields)
        with transaction(self.db) as db:
            db.execute("UPDATE turns SET state='completed',answer='보고서' WHERE id=?", (run["turn"],))
        for _ in range(2):
            next_chat = self.call("schedule_continue", **fields)
        self.assertEqual(len(self.call("list")["chats"]), 1)
        receipt, = self.call("read", chat=next_chat["chat"])["turns"]
        self.assertEqual((receipt["state"], receipt["answer"]), ("record", "보고서"))
        self.assertNotEqual(receipt["id"], run["turn"])
        with self.assertRaises(Error):
            self.call("execution_log", chat=next_chat["chat"], id=receipt["id"])
        with self.assertRaises(Error):
            self.call("schedule_result", id=self.key, turn=receipt["id"])

    def test_manual_retries_busy_unknown_and_independent_chats(self):
        row = self.create()
        request = dict(id=self.key, rev=row["rev"], request=uid())
        run = self.call("schedule_run", **request)
        self.assertEqual(self.call("schedule_run", **request), run)
        self.assertEqual(self.call("schedule_list")["schedules"][0]["next_at"], self.slot)
        with self.assertRaises(Error):
            self.call("schedule_run", id=self.key, rev=1, request=uid())
        with transaction(self.db) as db:
            db.execute("UPDATE turns SET state='unknown' WHERE id=?", (run["turn"],))
        self.tick(self.slot)
        self.assertEqual(len(self.history()), 1)
        self.call("acknowledge", id=run["turn"], chat=run["chat"])
        self.tick(self.slot)
        current, old = self.history()
        self.assertNotEqual(current["chat"], old["chat"])
        self.assertEqual(old["state"], "unresolved")
        self.assertEqual(self.call("schedule_run", **request)["turn"], old["turn"])

    def test_pause_resume_edit_tombstone_and_owner_only(self):
        row = self.create()
        self.assertEqual(self.create(), row)
        with self.assertRaises(Error):
            self.create(prompt="changed")
        other = uid()
        self.call("space", id=other, title="other")
        self.assertEqual(self.call("schedule_list", role="phone", space=other)["schedules"], [])
        with self.assertRaises(Error):
            self.call("schedule_edit", **{**self.fields, "space": other, "rev": 1})
        for action in ("create", "pause", "run", "delete", "edit"):
            with self.assertRaises(Error) as error:
                self.call("schedule_"+action, role="phone", rev=1, **self.fields)
            self.assertEqual(error.exception.status, 403)
        paused = self.call("schedule_pause", id=self.key, rev=1)
        self.assertIsNone(paused["next_at"])
        self.now += 86400
        self.tick(self.now)
        self.assertFalse(self.history())
        with self.assertRaises(Error):
            self.call("schedule_resume", id=self.key, rev=1)
        edit = self.call("schedule_edit", **{**self.fields, "rev": 2, "repeat": "weekdays"})
        self.assertFalse(edit["enabled"])
        resumed = self.call("schedule_resume", id=self.key, rev=edit["rev"])
        self.assertEqual(resumed["next_at"], self.slot + 3*86400)
        self.call("schedule_delete", id=self.key, rev=resumed["rev"])
        with self.assertRaises(Error):
            self.create()
        self.create(id=uid())
        self.call("remove_space", space=self.space)
        self.tick(self.now + 86400)
        self.assertEqual(self.call("schedule_list")["schedules"], [])
        with transaction(self.db) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM turns").fetchone()[0], 0)

    def test_once_weekly_and_invalid_registration(self):
        for invalid in [dict(clock="25:00"), dict(clock="12:61"), dict(zone="bad/zone"),
                        dict(repeat="weekly", day="8"), dict(repeat="once", day="2026-12-10"),
                        dict(repeat="once", day="2026-02-31"), dict(prompt="shared-file:"+uid())]:
            with self.subTest(invalid=invalid), self.assertRaises(Error):
                self.create(**invalid)
        self.assertEqual(self.create(id=uid(), repeat="weekly", day="1")["next_at"], self.slot + 3*86400)
        self.create(repeat="once", day="2026-12-11")
        self.tick(self.slot)
        run, = self.history()
        self.call("cancel", chat=run["chat"], id=run["turn"])
        self.tick(self.slot + 86400)
        self.assertEqual(len(self.history()), 1)
        self.assertFalse(self.call("schedule_history", id=self.key)["schedule"]["enabled"])

    def test_dst_missing_and_ambiguous_local_times(self):
        row = dict(zone="America/New_York", repeat="weekly", day="7", clock="02:30")
        self.assertEqual(schedules.next_time(row, stamp("2026-03-07T09:00:00-05:00")),
                         stamp("2026-03-15T02:30:00-04:00"))
        row.update(repeat="daily", clock="01:30")
        first = stamp("2026-11-01T01:30:00-04:00")
        self.assertEqual(schedules.next_time(row, first - 1), first)
        self.assertEqual(schedules.next_time(row, first), stamp("2026-11-02T01:30:00-05:00"))

    def test_queue_limits_schedules_without_blocking_chat(self):
        from server import run_web_queue

        for _ in range(3):
            s = self.create(id=uid())
            self.call("schedule_run", id=s["id"], rev=s["rev"], request=uid())
        chat = uid()
        self.call("chat", id=chat, space=self.space, title="interactive")
        self.call("send", id=uid(), chat=chat, prompt="hello")
        live, release, stop = [], threading.Event(), threading.Event()
        ready = threading.Event()

        def hold(path, workspaces, turn):
            live.append(turn["chat"])
            if len(live) >= 3:
                ready.set()
            release.wait(5)

        with patch("server.execute", side_effect=hold), patch("server.reconcile"), patch("schedules.tick"):
            worker = threading.Thread(target=run_web_queue, args=(self.db, self.db.parent / "workspaces", stop))
            worker.start()
            try:
                self.assertTrue(ready.wait(3))
                self.assertIn(chat, live)
                self.assertEqual(len(live), 3)
            finally:
                stop.set()
                release.set()
                worker.join(5)

    def test_invalid_saved_reference_does_not_leave_empty_chat_or_stop_others(self):
        self.create()
        self.create(id=uid())
        with transaction(self.db) as db:
            db.execute("UPDATE schedules SET prompt=? WHERE id=?", ("shared-file:"+uid(), self.key))
        self.tick(self.slot)
        failed = self.call("schedule_history", id=self.key)
        self.assertFalse(failed["schedule"]["enabled"])
        self.assertTrue(failed["schedule"]["last_error"])
        self.assertFalse(failed["runs"])
        with transaction(self.db) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM chats").fetchone()[0], 1)
            self.assertEqual(db.execute("SELECT count(*) FROM turns").fetchone()[0], 1)
