"""One private installation per owner. Host transcripts stay with their Codex runtime."""
import json
import hashlib
import re
import secrets
import sqlite3
import time
import uuid
from contextlib import contextmanager

OPEN = ("queued", "phone_request", "notified", "running", "approval", "unknown")
FINAL = ("completed", "failed", "cancelled", "expired")
SCHEMA = """
CREATE TABLE IF NOT EXISTS grants(role TEXT PRIMARY KEY, digest TEXT UNIQUE);
CREATE TABLE IF NOT EXISTS phone_pairing(id INTEGER PRIMARY KEY CHECK(id=1),digest TEXT NOT NULL,expires INTEGER NOT NULL,remaining INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS web_sessions(digest TEXT PRIMARY KEY,expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS oauth_flows(state TEXT PRIMARY KEY,binding TEXT NOT NULL,verifier TEXT NOT NULL,expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS spaces(id TEXT PRIMARY KEY,title TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS workspace_skill_origins(
 space TEXT REFERENCES spaces(id) ON DELETE CASCADE, directory TEXT NOT NULL, repository TEXT NOT NULL,
 skill TEXT NOT NULL, revision INTEGER NOT NULL, hash TEXT NOT NULL, PRIMARY KEY(space,directory));
CREATE TABLE IF NOT EXISTS removed_spaces(id TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS chat_undo(chat TEXT PRIMARY KEY REFERENCES chats(id) ON DELETE CASCADE, expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS deleted_chats(id TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS chats(id TEXT PRIMARY KEY,space TEXT NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,title TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS turns(seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT UNIQUE,chat TEXT REFERENCES chats(id) ON DELETE CASCADE,
 host TEXT, origin TEXT, prompt TEXT, answer TEXT DEFAULT '', state TEXT, stamp INTEGER, rev INTEGER DEFAULT 1, runner TEXT DEFAULT '', native TEXT DEFAULT '',facts TEXT DEFAULT '[]',stop INTEGER DEFAULT 0);
CREATE TABLE IF NOT EXISTS web_model_settings(space TEXT PRIMARY KEY REFERENCES spaces(id) ON DELETE CASCADE,
 model TEXT NOT NULL,effort TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS execution_logs(
 turn TEXT PRIMARY KEY REFERENCES turns(id) ON DELETE CASCADE, details TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS turn_models(turn TEXT PRIMARY KEY REFERENCES turns(id) ON DELETE CASCADE,
 model TEXT NOT NULL,effort TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS turn_events(
 turn TEXT NOT NULL REFERENCES turns(id) ON DELETE CASCADE,
 kind TEXT NOT NULL, state TEXT NOT NULL, stamp INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS turn_event_lookup ON turn_events(turn);
CREATE TABLE IF NOT EXISTS bindings(chat TEXT REFERENCES chats(id) ON DELETE CASCADE,host TEXT,session TEXT,seen INTEGER DEFAULT 0,
 PRIMARY KEY(chat,host),UNIQUE(host,session));
CREATE INDEX IF NOT EXISTS turns_by_chat ON turns(chat,seq);
CREATE INDEX IF NOT EXISTS final_replies_by_chat ON turns(chat,stamp DESC,seq DESC)
 WHERE state IN ('completed','record') AND answer!='';
CREATE TABLE IF NOT EXISTS followups(
 seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT UNIQUE NOT NULL,chat TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
 parent TEXT NOT NULL REFERENCES turns(id) ON DELETE CASCADE,host TEXT NOT NULL,prompt TEXT NOT NULL,
 delivery TEXT NOT NULL DEFAULT 'waiting');
CREATE INDEX IF NOT EXISTS followups_by_chat ON followups(chat,seq);
CREATE UNIQUE INDEX IF NOT EXISTS active ON turns(chat) WHERE state IN ('queued','phone_request','notified','running','approval','unknown');
"""


class Error(Exception):
    def __init__(self, status, message):
        self.status = status
        super().__init__(message)


def require(condition, message, status=400):
    if not condition:
        raise Error(status, message)


def string(data, name, limit):
    value = data.get(name)
    require(isinstance(value, str) and 0 < len(value) <= limit and value.strip(), name)
    return value


def ident(data, name):
    value = string(data, name, 36)
    try:
        require(str(uuid.UUID(value)) == value, name)
    except ValueError:
        raise Error(400, name)
    return value


@contextmanager
def transaction(path):
    db = sqlite3.connect(path, timeout=10)
    db.row_factory = sqlite3.Row
    try:
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("BEGIN IMMEDIATE")
        yield db
        db.commit()
    finally:
        db.close()


def initialize(path):
    with transaction(path) as db:
        import library
        import calendar_authority
        import schedules
        db.executescript(SCHEMA+library.SCHEMA+calendar_authority.SCHEMA+schedules.SCHEMA)
        db.execute("BEGIN IMMEDIATE")
        for table in ("schedules", "schedule_runs"):
            if "policy" not in {row["name"] for row in db.execute(f"PRAGMA table_info({table})")}:
                db.execute(f"ALTER TABLE {table} ADD COLUMN policy TEXT NOT NULL DEFAULT '{{}}'")
        if "notify" not in {row["name"] for row in db.execute("PRAGMA table_info(schedules)")}:
            db.execute("ALTER TABLE schedules ADD COLUMN notify TEXT NOT NULL DEFAULT 'all'")
        if "battery" not in {row["name"] for row in db.execute("PRAGMA table_info(turns)")}:
            db.execute("ALTER TABLE turns ADD COLUMN battery TEXT NOT NULL DEFAULT ''")
            db.execute("ALTER TABLE turns ADD COLUMN battery_until INTEGER NOT NULL DEFAULT 0")
            db.execute("ALTER TABLE turns ADD COLUMN battery_result TEXT")

        if "intent_state" not in {row["name"] for row in db.execute("PRAGMA table_info(turns)")}:
            for column in ("intent_state TEXT NOT NULL DEFAULT ''","intent_request TEXT","intent_args TEXT","intent_until INTEGER NOT NULL DEFAULT 0"):
                db.execute("ALTER TABLE turns ADD COLUMN "+column)

        db.execute("DROP TABLE IF EXISTS invites")
        db.execute("DELETE FROM grants WHERE role='web'")
        if "tools" not in {row["name"] for row in db.execute("PRAGMA table_info(turns)")}:
            db.execute("ALTER TABLE turns ADD COLUMN tools TEXT NOT NULL DEFAULT '[]'")
        if "activity" not in {row["name"] for row in db.execute("PRAGMA table_info(turns)")}:
            db.execute("ALTER TABLE turns ADD COLUMN activity TEXT")
        columns={r["name"] for r in db.execute("PRAGMA table_info(turns)")}
        if "harness" not in columns:
            db.execute("ALTER TABLE turns ADD COLUMN harness TEXT NOT NULL DEFAULT 'codex'")
        if "runner_seen" not in columns:
            db.execute("ALTER TABLE turns ADD COLUMN runner_seen INTEGER NOT NULL DEFAULT 0")
        if "compacting" not in columns:
            db.execute("ALTER TABLE turns ADD COLUMN compacting INTEGER NOT NULL DEFAULT 0")
        # Install after column migrations. State changes can also originate from the MCP worker.
        for trigger,operation,condition,kind,column in (
                ("received","INSERT","NEW.state!='record'","turn","state"),
                ("phase","UPDATE OF state","NEW.state!=OLD.state","turn","state"),
                ("intent","UPDATE OF intent_state","NEW.intent_state!=OLD.intent_state","intent","intent_state")):
            db.execute(f"""CREATE TRIGGER IF NOT EXISTS history_{trigger} AFTER {operation} ON turns
                WHEN {condition} BEGIN INSERT INTO turn_events VALUES
                (NEW.id,'{kind}',NEW.{column},CAST(strftime('%s','now') AS INTEGER)); END""")


def cancel_intent_requests(db):
    db.execute("UPDATE turns SET intent_state='expired',rev=rev+1 WHERE intent_state IN ('requested','notified','approved')")


def rotate(db, role):
    require(role=="phone","role")
    cancel_intent_requests(db)
    token = secrets.token_urlsafe(32)
    db.execute("INSERT OR REPLACE INTO grants VALUES(?,?)", (role, digest(token)))
    return token


def digest(token):
    return hashlib.sha256(token.encode()).hexdigest()


def issue_phone_code(db):
    code = f"{secrets.randbelow(1000000):06d}"
    db.execute("INSERT OR REPLACE INTO phone_pairing VALUES(1,?,?,5)",
               (digest(code), int(time.time()) + 300))
    return code


def exchange_phone_code(db, code):
    row = db.execute("SELECT * FROM phone_pairing WHERE id=1 AND expires>? AND remaining>0",
                     (int(time.time()),)).fetchone()
    if not row:
        return None
    if not secrets.compare_digest(row["digest"], digest(code)):
        db.execute("UPDATE phone_pairing SET remaining=remaining-1 WHERE id=1")
        return None
    db.execute("DELETE FROM phone_pairing")
    db.execute("UPDATE turns SET state='cancelled',rev=rev+1 WHERE host='phone' AND state IN ('queued','phone_request','notified')")
    db.execute("UPDATE followups SET delivery='cancelled' WHERE host='phone' AND delivery IN ('waiting','next')")
    return rotate(db, "phone")


def authenticate(db, token):
    row = db.execute("SELECT role FROM grants WHERE digest=? AND role='phone'", (digest(token),)).fetchone()
    require(row, "로그인이 필요합니다", 401)
    return row[0]


def one(db, sql, args):
    row = db.execute(sql, args).fetchone()
    require(row, "항목을 찾을 수 없습니다", 404)
    return row


# Link format written by the web and phone composers.
ATTACHMENT_LINK = re.compile(r"(?:^\[[^\n]*? v\d+|\[(?:[^\[\]\n]|\[[^\]\n]*\])*)\]\(shared-file:([0-9a-f-]{36})\)", re.MULTILINE)

def conversation_files(db,row):
    from library import REF
    ids=list(dict.fromkeys(REF.findall(row["prompt"])))
    files={}
    if ids:
        params=",".join("?" for _ in ids)
        for f in db.execute(f"""SELECT f.id,f.path,f.version FROM turn_files x JOIN file_versions f ON f.id=x.file
                                WHERE x.turn=? AND x.file IN ({params})""",(row["id"],*ids)):
            files[f["id"]]=dict(f)
    row["files"]=[files[key] for key in ids if key in files]
    row["prompt"]=ATTACHMENT_LINK.sub(lambda m:"" if m.group(1) in files else m.group(),row["prompt"]).strip()


def public(row):
    result = {k: row[k] for k in ("seq","id","chat","host","origin","prompt","answer","state","stamp","rev")}
    result["compacting"]=bool(row["compacting"])
    if "runnerAge" in row.keys():
        result["runnerAge"]=row["runnerAge"]
    result["tools"]=json.loads(row["tools"])
    result["stop"] = bool(row["stop"])
    result["facts"] = json.loads(row["facts"])
    result["intentState"]=row["intent_state"]
    result["intentRequest"]=row["intent_request"]
    if row["battery_result"]:
        result["facts"].append(json.loads(row["battery_result"]))
    return result


def purge_expired_chats(db,now):
    db.execute("DELETE FROM chats WHERE id IN (SELECT chat FROM chat_undo WHERE expires<=?)",(now,))


def promote_followup(db,chat):
    """Start the oldest unsubmitted message once its conversation is free."""
    if db.execute("SELECT 1 FROM turns WHERE chat=? AND state IN (?,?,?,?,?,?)",(chat,*OPEN)).fetchone():
        return
    row=db.execute("SELECT * FROM followups WHERE chat=? AND delivery IN ('waiting','next') ORDER BY seq LIMIT 1",(chat,)).fetchone()
    if not row:
        return
    db.execute("DELETE FROM followups WHERE id=?",(row["id"],))
    dispatch(db,row["host"],dict(action="send",chat=chat,id=row["id"],prompt=row["prompt"]))
    db.execute("UPDATE followups SET parent=? WHERE chat=? AND delivery IN ('waiting','next')",(row["id"],chat))
    db.execute("UPDATE turns SET rev=rev+1 WHERE id=?",(row["parent"],))


def dispatch(db, role, data, native=False):
    action = data.get("action")
    harness = "freehand" if native and data.get("harness") == "freehand" else "codex"
    binding_host = role + "/freehand" if harness == "freehand" else role
    now = int(time.time())
    purge_expired_chats(db,now)
    db.execute("UPDATE turns SET state='expired',stamp=?,rev=rev+1 WHERE state IN ('phone_request','notified') AND stamp<?", (now,now-600))
    db.execute("UPDATE turns SET intent_state='expired',rev=rev+1 WHERE intent_state IN ('requested','notified','approved') AND (intent_until<=? OR stop=1 OR state!='running')",(now,))
    if action in ("list","inbox"):
        for candidate in db.execute("""SELECT DISTINCT f.chat FROM followups f WHERE f.delivery IN ('waiting','next')
                AND NOT EXISTS(SELECT 1 FROM turns WHERE chat=f.chat AND state IN (?,?,?,?,?,?))
                AND f.chat NOT IN (SELECT id FROM deleted_chats)""",OPEN).fetchall():
            promote_followup(db,candidate["chat"])
    if action in ("revoke","disconnect_phone"):
        require((action=="revoke" and role=="phone") or (action=="disconnect_phone" and role=="web"),"연결 해제 권한 필요",403)
        role="phone"
        cancel_intent_requests(db)
        db.execute("UPDATE followups SET delivery='cancelled' WHERE host='phone' AND delivery IN ('waiting','next')")
        db.execute("DELETE FROM phone_pairing")
        db.execute("DELETE FROM grants WHERE role=?", (role,))
        db.execute("UPDATE turns SET state='cancelled',rev=rev+1 WHERE (host=? OR origin=?) AND state IN ('queued','phone_request','notified')",(role,role))
        return {}
    if isinstance(action, str) and action.startswith("schedule_"):
        import schedules
        return schedules.handle(db,role,data,now,native)
    if action == "remove_space":
        require(role=="web" or (role=="phone" and native),"연결 권한 필요",403)
        space=ident(data,"space")
        require(not db.execute("""SELECT 1 FROM turns t JOIN chats c ON t.chat=c.id
            WHERE c.space=? AND t.state IN (?,?,?,?,?,?) LIMIT 1""",(space,*OPEN)).fetchone(),
            "진행 상태를 먼저 확인해 주세요",409)
        # Keep file versions and history. The tombstone also fences delayed phone publications.
        db.execute("INSERT OR IGNORE INTO removed_spaces VALUES(?)",(space,))
        db.execute("UPDATE schedules SET enabled=0,next_at=NULL,rev=rev+1 WHERE space=? AND enabled=1",(space,))
        return {}
    if action == "list":
        result = {"role":role, "phoneConnected":bool(db.execute("SELECT 1 FROM grants WHERE role='phone'").fetchone()), "spaces":[dict(r) for r in db.execute("SELECT s.*,m.model,m.effort FROM spaces s LEFT JOIN web_model_settings m ON m.space=s.id WHERE s.id NOT IN (SELECT id FROM removed_spaces) ORDER BY s.rowid")],
                "chats":[dict(r) for r in db.execute("""SELECT c.*,t.state,t.host,t.stamp,t.seq AS lastSeq,t.rev AS lastRev,? - t.runner_seen AS runnerAge,reply.stamp AS lastResponseAt,
                (SELECT prompt FROM turns WHERE chat=c.id AND prompt!='' ORDER BY seq LIMIT 1) AS firstPrompt
                FROM chats c
                LEFT JOIN turns t ON t.seq=(SELECT max(seq) FROM turns WHERE chat=c.id)
                LEFT JOIN turns reply ON reply.seq=(
                    SELECT seq FROM turns WHERE chat=c.id AND state IN ('completed','record') AND answer!=''
                    ORDER BY stamp DESC,seq DESC LIMIT 1)
                WHERE c.id NOT IN (SELECT id FROM deleted_chats) AND c.space NOT IN (SELECT id FROM removed_spaces)
                AND c.id NOT IN (SELECT chat FROM schedule_runs)
                ORDER BY reply.stamp DESC,
                    (SELECT max(rowid) FROM turn_events WHERE turn=reply.id AND kind='turn' AND state='completed') DESC,
                    reply.seq DESC,c.rowid DESC""",(now,))]}
        result["scheduleUnread"]=db.execute("SELECT count(*) FROM unread_schedules").fetchone()[0]
        for chat in result["chats"]:
            if chat["firstPrompt"]:
                title=" ".join(ATTACHMENT_LINK.sub("",chat["firstPrompt"]).split())
                chat["firstPrompt"]=(title[:47].rstrip()+"…" if len(title)>48 else title) or None
        if native and role=="phone":
            sessions=dict(db.execute("SELECT chat,session FROM bindings WHERE host='phone'"))
            if harness=="freehand":
                sessions.update(db.execute("SELECT chat,session FROM bindings WHERE host=?", (binding_host,)))
            for c in result["chats"]:
                if c["id"] in sessions:c["phoneSession"]=sessions[c["id"]]
            if "catalogVersion" in data:
                # This app catalog drives widget and mirror selection. Elapsed
                # runner age changes every second and belongs to the live inbox.
                for c in result["chats"]:c.pop("runnerAge",None)
                version=digest(json.dumps(result,sort_keys=True))
                if data["catalogVersion"]==version:return {"catalogVersion":version,"unchanged":True}
                result["catalogVersion"]=version
        return result
    if action == "register_phone_chat":
        require(native and role=="phone","폰 연결 필요",403)
        space, chat, session = ident(data,"space"), ident(data,"id"), ident(data,"session")
        one(db,"SELECT id FROM chats WHERE id=? AND id NOT IN (SELECT id FROM deleted_chats) AND space=? AND space NOT IN (SELECT id FROM removed_spaces)",(chat,space))
        if harness=="freehand":
            db.execute("""INSERT OR IGNORE INTO bindings(chat,host,session,seen)
                          SELECT chat,?,session,seen FROM bindings WHERE chat=? AND host=?""",(binding_host,chat,role))
        db.execute("INSERT OR IGNORE INTO bindings(chat,host,session) VALUES(?,?,?)",(chat,binding_host,session))
        binding=db.execute("SELECT session FROM bindings WHERE chat=? AND host=?",(chat,binding_host)).fetchone()
        if binding and binding[0]!=session and data.get("previousSession")==binding[0]:
            require(not db.execute("SELECT 1 FROM turns WHERE chat=? AND host='phone' AND state IN (?,?,?,?,?,?)",(chat,*OPEN)).fetchone(),
                    "실행 중인 폰 대화입니다",409)
            require(not db.execute("SELECT 1 FROM bindings WHERE host=? AND session=?",(binding_host,session)).fetchone(),"세션 충돌",409)
            db.execute("UPDATE bindings SET session=?,seen=0 WHERE chat=? AND host=?",(session,chat,binding_host))
            return {"id":chat}
        require(binding and binding[0]==session,"세션 충돌",409)
        return {"id":chat}
    if action in ("space","create_workspace"):
        key, title = ident(data,"id"), string(data,"title",120)
        require(not db.execute("SELECT 1 FROM removed_spaces WHERE id=?",(key,)).fetchone(),"삭제된 쓰레드입니다",410)
        if action=="space" and role=="phone":
            one(db,"SELECT id FROM spaces WHERE id=?",(key,))
        db.execute("INSERT OR IGNORE INTO spaces VALUES(?,?)", (key,title))
        require(one(db,"SELECT title FROM spaces WHERE id=?",(key,))[0]==title,"ID 충돌",409)
        if action=="create_workspace":
            dispatch(db,role,{"action":"chat","id":ident(data,"chat"),"space":key,"title":"새 대화"},native)
        return {"id":key}
    if action == "chat":
        space, key, title = ident(data,"space"), ident(data,"id"), string(data,"title",120)
        one(db,"SELECT id FROM spaces WHERE id=? AND id NOT IN (SELECT id FROM removed_spaces)",(space,))
        require(not db.execute("SELECT 1 FROM deleted_chats WHERE id=?",(key,)).fetchone(),"삭제된 대화입니다",410)
        db.execute("INSERT OR IGNORE INTO chats VALUES(?,?,?)",(key,space,title))
        row=one(db,"SELECT * FROM chats WHERE id=?",(key,))
        require((row["space"],row["title"])==(space,title),"ID 충돌",409)
        return {"id":key}
    if action == "inbox":
        require(native and role=="phone","폰 연결 필요",403)
        from file_sync import ubuntu_busy
        inbox=[]
        for item in db.execute("""SELECT t.*,c.space,? - runner_seen AS runnerAge FROM turns t JOIN chats c ON c.id=t.chat WHERE
            (host='phone' AND state IN ('queued','phone_request','notified','running','approval','unknown'))
            OR (? AND intent_state IN ('requested','notified')) ORDER BY seq""",(now,data.get("intents") is True)):
            row=public(item)
            row["deferWorkspaceSync"]=ubuntu_busy(db,item["space"])
            inbox.append(row)
            if row["state"]=="running":
                row["hasFollowup"]=bool(db.execute("SELECT 1 FROM followups WHERE parent=? AND delivery='waiting' LIMIT 1",(row["id"],)).fetchone())
        result={"turns":inbox}
        if data.get("schedules") is True:
            result["notices"]=[dict(r) for r in db.execute("""SELECT * FROM unread_schedules
                WHERE delivered=0 ORDER BY seq LIMIT 10""")]
            result["activeNotices"]=[r[0] for r in db.execute("SELECT turn FROM unread_schedules ORDER BY seq DESC LIMIT 100")]
        return result
    chat = ident(data,"chat")
    if action in ("send","followup","import","delete") and db.execute(
            "SELECT 1 FROM schedule_runs WHERE chat=?", (chat,)).fetchone():
        raise Error(409,"예약 실행 기록은 일반 대화와 별도로 관리합니다.")
    if action=="undo_delete":
        require(db.execute("SELECT 1 FROM chat_undo u JOIN chats c ON c.id=u.chat WHERE u.chat=? AND c.space NOT IN (SELECT id FROM removed_spaces)",(chat,)).fetchone(),"실행 취소 시간이 지났습니다",409)
        db.execute("DELETE FROM chat_undo WHERE chat=?",(chat,))
        db.execute("DELETE FROM deleted_chats WHERE id=?",(chat,))
        return {}
    if action=="delete" and db.execute("SELECT 1 FROM deleted_chats WHERE id=?",(chat,)).fetchone():
        pending=db.execute("SELECT expires FROM chat_undo WHERE chat=?",(chat,)).fetchone()
        return dict(pending) if pending else {}
    one(db,"SELECT id FROM chats WHERE id=? AND id NOT IN (SELECT id FROM deleted_chats) AND space NOT IN (SELECT id FROM removed_spaces)",(chat,))
    if action == "import":
        require(native and role=="phone","폰에서 기록을 선택해 주세요",403)
        rows=data.get("records")
        require(isinstance(rows,list) and len(rows)<=40,"records")
        for r in rows:
            require(isinstance(r,dict) and r.get("role") in ("user","agent"),"record")
            text=string(r,"text",12000)
            key=str(uuid.uuid5(uuid.UUID(chat),string(r,"id",200)))
            previous=db.execute("SELECT chat FROM turns WHERE id=?",(key,)).fetchone()
            if previous:
                require(previous[0]==chat,"기록 충돌",409)
                continue
            require(not db.execute("SELECT 1 FROM turns WHERE chat=? AND state!='record' LIMIT 1",(chat,)).fetchone(),
                    "이미 진행 중인 대화입니다. 처음 선택한 기록을 사용해 주세요",409)
            db.execute("INSERT INTO turns(id,chat,host,origin,prompt,answer,state,stamp) VALUES(?,?,'phone','phone',?,?,'record',?)",
                       (key,chat,text if r["role"]=="user" else "",text if r["role"]=="agent" else "",now))
        return {}
    if action=="followup":
        message=ident(data,"id")
        parent=ident(data,"parent")
        prompt=string(data,"prompt",8000)
        previous=db.execute("SELECT chat,host,prompt FROM followups WHERE id=? UNION ALL SELECT chat,host,prompt FROM turns WHERE id=?",(message,message)).fetchone()
        if previous:
            require(tuple(previous)==(chat,role,prompt),"요청 ID 충돌",409)
            return {"id":message}
        turn=one(db,"SELECT state,host,stop FROM turns WHERE chat=? AND id=?",(chat,parent))
        if turn["state"] not in OPEN:
            return dispatch(db,role,dict(action="send",chat=chat,id=message,prompt=prompt))
        require(turn["state"]!="unknown","먼저 실행 결과를 확인해 주세요.",409)
        from library import referenced
        referenced(db,one(db,"SELECT space FROM chats WHERE id=?",(chat,))[0],prompt)
        db.execute("INSERT INTO followups(id,chat,parent,host,prompt) VALUES(?,?,?,?,?)",(message,chat,parent,role,prompt))
        db.execute("UPDATE turns SET rev=rev+1 WHERE id=?",(parent,))
        return {"id":message}
    if action == "read":
        after=data.get("after",0)
        require(type(after) is int and after>=0,"after")
        # Include the boundary turn again: its body/revision can change in place.
        boundary_rev=data.get("afterRev",-1)
        require(type(boundary_rev) is int,"afterRev")
        rows=[public(r) for r in db.execute("SELECT * FROM turns WHERE chat=? AND seq>=? AND (seq!=? OR rev!=?) ORDER BY seq",(chat,after,after,boundary_rev))]
        if not rows:return {"turns":[]}
        by_id={row["id"]:row for row in rows}
        for row in rows:
            row["events"]=[]
            row["followups"]=[dict(f) for f in db.execute("SELECT id,prompt,delivery FROM followups WHERE parent=? ORDER BY seq",(row["id"],))]
        for receipt in db.execute("""SELECT a.source,a.receipt FROM schedule_chat_actions a
                JOIN turns t ON a.source=t.id WHERE t.chat=? AND t.seq>=?""",(chat,after)):
            if receipt["source"] in by_id:
                by_id[receipt["source"]]["scheduleReceipt"]=json.loads(receipt["receipt"])
        for event in db.execute("""SELECT e.* FROM turns t JOIN turn_events e ON e.turn=t.id
                                 WHERE t.chat=? AND t.seq>=? ORDER BY e.rowid""",(chat,after)):
            if event["turn"] not in by_id:continue
            by_id[event["turn"]]["events"].append({k:event[k] for k in ("kind","state","stamp")})
        for row in rows:
            if data.get("view")=="conversation":
                conversation_files(db,row)
                from library import referenced
                for message in row["followups"]:
                    refs=referenced(db,one(db,"SELECT space FROM chats WHERE id=?",(chat,))[0],message["prompt"])
                    message["files"]=[{k:f[k] for k in ("id","path","version")} for f in refs]
                    if refs:
                        ids={f["id"] for f in refs}
                        message["prompt"]=ATTACHMENT_LINK.sub(lambda m:"" if m.group(1) in ids else m.group(),message["prompt"]).strip()
                from activity import blocks
                saved=db.execute("SELECT activity FROM turns WHERE id=?",(row["id"],)).fetchone()[0]
                inputs={f["id"] for f in row["files"]}
                shared=sorted({f["path"] for f in db.execute("""SELECT f.id,f.path FROM turn_files x
                        JOIN file_versions f ON f.id=x.file WHERE x.turn=?""",(row["id"],)) if f["id"] not in inputs})
                row["blocks"]=blocks(row,json.loads(saved or "[]"),len(shared))
                for block in row["blocks"]:
                    if block.get("shared"):block["paths"]=shared[:25]
                continue
            row["files"]=[dict(f) for f in db.execute("""SELECT f.id,f.path,f.version FROM file_versions f
                 JOIN turn_files x ON x.file=f.id WHERE x.turn=?""",(row["id"],))]
        return {"turns":rows}
    if action == "delete":
        require(not db.execute("SELECT 1 FROM turns WHERE chat=? AND state IN (?,?,?,?,?,?)",(chat,*OPEN)).fetchone(),"진행 상태를 먼저 확인해 주세요",409)
        db.execute("INSERT INTO deleted_chats VALUES(?)",(chat,))
        if data.get("undoable") is True:
            db.execute("INSERT INTO chat_undo VALUES(?,?)",(chat,now+12))
            return {"expires":now+12}
        db.execute("DELETE FROM chats WHERE id=?",(chat,))
        return {}
    key=ident(data,"id")
    if action == "relay":
        require(role=="phone" and native and data.get("host")=="phone","폰 연결 필요",403)
    if action in ("send","relay"):
        origin="web" if action=="relay" else role
        prompt=string(data,"prompt",8000)
        from library import referenced
        refs=referenced(db,one(db,"SELECT space FROM chats WHERE id=?",(chat,))[0],prompt)
        host=data.get("host",role)
        require(host==role,"메시지를 보낸 기기에서 실행합니다",409)
        previous=db.execute("SELECT * FROM turns WHERE id=?",(key,)).fetchone()
        if previous:
            require((previous["chat"],previous["host"],previous["origin"],previous["prompt"])==(chat,host,origin,prompt),"요청 ID 충돌",409)
            return public(previous)
        require(not db.execute("SELECT 1 FROM followups WHERE id=?",(key,)).fetchone(),"추가 메시지 ID 충돌",409)
        state="phone_request" if host=="phone" and origin=="web" else "queued"
        try:
            db.execute("INSERT INTO turns(id,chat,host,origin,prompt,state,stamp) VALUES(?,?,?,?,?,?,?)",(key,chat,host,origin,prompt,state,now))
        except sqlite3.IntegrityError:
            raise Error(409,"이 대화의 앞선 요청을 확인해 주세요")
        if host=="web":
            db.execute("""INSERT INTO turn_models SELECT ?,m.model,m.effort FROM chats c
                       JOIN web_model_settings m ON m.space=c.space WHERE c.id=?""",(key,chat))
        db.executemany("INSERT OR IGNORE INTO turn_files VALUES(?,?)",[(key,f["id"]) for f in refs])
        return public(one(db,"SELECT * FROM turns WHERE id=?",(key,)))
    turn=one(db,"SELECT * FROM turns WHERE id=? AND chat=?",(key,chat))
    state=turn["state"]
    if action=="execution_log":
        one(db,"""SELECT 1 FROM schedule_runs r JOIN schedules s ON s.id=r.schedule
                  WHERE r.turn=? AND r.chat=? AND s.deleted=0""",(key,chat))
        if data.get("rev")==turn["rev"] and state in OPEN and state!="unknown":
            return {"unchanged":True,"now":now}
        from activity import execution_log
        return execution_log(db,turn,now)
    if action in ("intent_notice","intent_review","intent_allow","intent_decline","intent_receipt"):
        require(role=="phone" and native,"폰 앱에서 확인해 주세요",403)
        require(ident(data,"request")==turn["intent_request"] and turn["host"]=="web" and state=="running"
                and not turn["stop"] and turn["intent_until"]>now,"요청 만료",409)
        if action=="intent_receipt":
            target=data.get("outcome")
            require(target in ("dispatched","unavailable","failed","unknown"),"실행 결과 오류")
            if turn["intent_state"]==target:
                return {}
            require(turn["intent_state"]=="approved","휴대폰 승인 필요",409)
        else:
            require(turn["intent_state"] in ("requested","notified"),"이미 처리한 요청",409)
            if action=="intent_review":
                return {"intent":json.loads(turn["intent_args"])}
            target={"intent_notice":"notified","intent_allow":"approved","intent_decline":"declined"}[action]
        db.execute("UPDATE turns SET intent_state=?,stamp=?,rev=rev+1 WHERE id=?",(target,now,key))
        return {}
    if action in ("take_followup","finish_followup"):
        require(native and role==turn["host"] and ident(data,"runner")==turn["runner"],"실행 기기 권한이 필요합니다",403)
        if action=="finish_followup":
            delivery=data.get("delivery")
            require(delivery in ("delivered","next","uncertain"),"추가 메시지 상태 오류")
            mid=ident(data,"message")
            changed=db.execute("UPDATE followups SET delivery=? WHERE id=? AND parent=? AND delivery='sending'",(delivery,mid,key)).rowcount
            if changed:
                db.execute("UPDATE turns SET rev=rev+1 WHERE id=?",(key,))
                if state not in OPEN:promote_followup(db,chat)
            return {}
        if state!="running" or turn["stop"] or turn["prompt"].strip()=="/compact":
            return {}
        message=db.execute("SELECT * FROM followups WHERE parent=? AND delivery IN ('waiting','next','sending') ORDER BY seq LIMIT 1",(key,)).fetchone()
        if not message or message["delivery"]!="waiting" or message["host"]!=role or message["prompt"].strip()=="/compact":
            return {}
        from library import input_files
        space=one(db,"SELECT space FROM chats WHERE id=?",(chat,))[0]
        files=input_files(db,space,message["prompt"])
        db.execute("UPDATE followups SET delivery='sending' WHERE id=?",(message["id"],))
        db.execute("UPDATE turns SET rev=rev+1 WHERE id=?",(key,))
        return {"id":message["id"],"prompt":message["prompt"],"files":files}
    if action=="acknowledge":
        require(state=="unknown","결과 미상 요청만 정리할 수 있습니다",409)
        db.execute("UPDATE turns SET state='unresolved',rev=rev+1,stamp=? WHERE id=?",(now,key))
        promote_followup(db,chat)
        return {}
    if action=="cancel":
        if state in ("running","approval"):
            db.execute("UPDATE turns SET stop=1,rev=rev+1 WHERE id=? AND stop=0",(key,))
            return {}
        require(state in ("queued","phone_request","notified"),"실행 상태를 확인해 주세요",409)
        db.execute("UPDATE turns SET state='cancelled',rev=rev+1,stamp=? WHERE id=?",(now,key))
        promote_followup(db,chat)
        return {}
    if action in ("approve","decline","notified"):
        require(role=="phone" and turn["host"]=="phone","폰에서 확인해 주세요",403)
        require(state in ("notified","phone_request"),"요청이 만료되었거나 이미 처리되었습니다",409)
        target={"approve":"queued","decline":"cancelled","notified":"notified"}[action]
        if target!=state:
            db.execute("UPDATE turns SET state=?,rev=rev+1 WHERE id=?",(target,key))
            if target=="cancelled":promote_followup(db,chat)
        return {}
    require(native and role==turn["host"],"실행 기기 권한이 필요합니다",403)
    runner=ident(data,"runner")
    if action=="claim":
        require(state=="queued","이미 접수한 요청입니다",409)
        db.execute("UPDATE turns SET state='running',runner=?,stamp=?,runner_seen=?,harness=?,rev=rev+1 WHERE id=?",(runner,now,now,harness,key))
        if harness=="freehand":
            # Fork the pre-M11 session at its watermark. The old image retains its own binding for rollback.
            db.execute("""INSERT OR IGNORE INTO bindings(chat,host,session,seen)
                          SELECT chat,?,session,seen FROM bindings WHERE chat=? AND host=?""",(binding_host,chat,role))
        binding=db.execute("SELECT * FROM bindings WHERE chat=? AND host=?",(chat,binding_host)).fetchone()
        history=[public(r) for r in db.execute("SELECT * FROM turns WHERE chat=? AND seq>? AND seq<? AND trim(prompt) != '/compact' ORDER BY seq",(chat,binding["seen"] if binding else 0,turn["seq"]))]
        for item in history:
            additions=[m[0] for m in db.execute("SELECT prompt FROM followups WHERE parent=? AND delivery='delivered' ORDER BY seq",(item["id"],))]
            if additions:item["prompt"]="\n\n".join([item["prompt"],*additions])
        from library import input_files, previous_images
        space=one(db,"SELECT space FROM chats WHERE id=?",(chat,))[0]
        files=input_files(db,space,turn["prompt"])
        prior=[]
        if turn["prompt"].strip()!="/compact" and not any(f["image"] for f in files):
            prior=previous_images(db,space,chat,turn["seq"])
        model=db.execute("SELECT model,effort FROM turn_models WHERE turn=?",(key,)).fetchone()
        import schedules
        policy=schedules.run_policy(db,key)
        scheduled=policy is not None
        return {"session":binding["session"] if binding else "", "history":history,"files":files,"previousImages":prior,"modelSettings":dict(model) if model else None,"scheduled":scheduled,"schedulePolicy":policy,"scheduleGuide":schedules.guide(db,space,now) if not scheduled and harness=="freehand" else ""}
    require(runner==turn["runner"] and state in ("running","approval","unknown"),"실행 식별자가 다릅니다",409)
    binding_host = role + "/freehand" if turn["harness"]=="freehand" else role
    if action=="bind":
        session=ident(data,"session")
        db.execute("INSERT OR IGNORE INTO bindings(chat,host,session) VALUES(?,?,?)",(chat,binding_host,session))
        require(one(db,"SELECT session FROM bindings WHERE chat=? AND host=?",(chat,binding_host))[0]==session,"세션 충돌",409)
        return {}
    require(action=="update","지원하지 않는 요청")
    target=data.get("state")
    require(target in ("running","approval","unknown","completed","cancelled","failed"),"state")
    answer=data.get("answer","")
    require(isinstance(answer,str) and len(answer)<=1000000,"answer")
    native_id=data.get("native","")
    require(isinstance(native_id,str) and len(native_id)<=200,"native")
    require(not turn["native"] or native_id==turn["native"],"턴 충돌",409)
    facts=data.get("facts",json.loads(turn["facts"]))
    require(isinstance(facts,list) and len(facts)<=128,"facts")
    for fact in facts:
        require(isinstance(fact,dict),"fact")
        if set(fact)=={"batteryPercent","charging"}:
            require(role=="phone" and type(fact["batteryPercent"]) is int and 0<=fact["batteryPercent"]<=100 and type(fact["charging"]) is bool,"battery")
        elif set(fact)=={"exitCode"}:
            require(type(fact["exitCode"]) is int,"exitCode")
        else:
            require(set(fact)=={"file"} and isinstance(fact["file"],str) and len(fact["file"])<=255
                    and "/" not in fact["file"] and chr(0) not in fact["file"],"file reference")
    # The 0.43.9 phone may still send log data on ordinary updates. Ignore it.
    if "runLog" in data and db.execute("SELECT 1 FROM schedule_runs WHERE turn=? AND chat=?",(key,chat)).fetchone():
        from activity import save_log
        save_log(db,key,data["runLog"])
    if "activity" in data:
        steps=data["activity"]
        require(isinstance(steps,list) and len(steps)<=512,"activity")
        for step in steps:
            require(isinstance(step,dict) and set(step)=={"at","label","state","result","created"}
                    and type(step["at"]) is int and 0<=step["at"]<=1000000
                    and type(step["created"]) is int and 0<=step["created"]<=1000000
                    and all(isinstance(step[k],str) and len(step[k])<=limit for k,limit in (("label",96),("result",2048),("state",40))),"activity step")
        db.execute("UPDATE turns SET activity=? WHERE id=?",(json.dumps(steps,ensure_ascii=False),key))
    if "tools" in data:
        tools=data["tools"]
        require(role=="phone" and isinstance(tools,list) and len(tools)<=128,"tool receipts")
        for tool in tools:
            require(isinstance(tool,dict) and set(tool)=={"type","phase"} and isinstance(tool["type"],str)
                    and re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_.-]{0,95}",tool["type"])
                    and tool["phase"] in ("started","returned"),"tool receipt")
        db.execute("UPDATE turns SET tools=? WHERE id=?",(json.dumps(tools),key))
    compacting=data.get("compacting",bool(turn["compacting"]))
    require(type(compacting) is bool,"compacting")
    db.execute("UPDATE turns SET state=?,answer=?,stamp=?,runner_seen=?,compacting=?,native=?,facts=?,rev=rev+1 WHERE id=?",
               (target,answer,now,now,compacting and target=="running",native_id,json.dumps(facts),key))
    if target in FINAL:
        promote_followup(db,chat)
    if target in FINAL and native_id and turn["prompt"].strip()!="/compact":
        db.execute("UPDATE bindings SET seen=? WHERE chat=? AND host=?",(turn["seq"],chat,binding_host))
    return {}
