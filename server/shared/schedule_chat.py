"""Review a persisted FreeHand suggestion in chat. Model output alone never mutates a schedule."""
import json
import re

from store import ident, one, require
import schedules


def draft_from_chat(db, source, space):
    row = one(db, """SELECT t.answer FROM turns t JOIN chats c ON c.id=t.chat
                     WHERE t.id=? AND c.space=? AND t.state='completed'
                     AND c.id NOT IN (SELECT id FROM deleted_chats)
                     AND c.space NOT IN (SELECT id FROM removed_spaces)
                     AND c.id NOT IN (SELECT chat FROM schedule_runs)""", (source, space))
    blocks = re.findall(r"(?ms)^ {0,3}```schedule[ \t]*\r?\n(.*?)^ {0,3}```[ \t]*\r?$", row["answer"])
    require(len(blocks) == 1, "예약 제안 하나를 다시 요청해 주세요.")
    try:
        draft = json.loads(blocks[0])
    except (ValueError, RecursionError):
        draft = None
    require(isinstance(draft, dict), "예약 제안 형식을 확인해 주세요.")
    return draft


def merge_policy(previous, updates):
    require(isinstance(updates, dict), "예약 권한 형식 오류")
    combined = {**previous, **updates}
    if combined["network"] != "domains" and "domains" not in updates:
        combined["domains"] = []
    if combined["network"] != "internet" and "browser" not in updates:
        combined["browser"] = False
    if combined["network"] == "search" and "credentials" not in updates:
        combined["credentials"] = []
    return schedules.policy(combined)


def plan(db, source, space, draft, now):
    op = draft.get("op")
    require(op in ("create", "edit", "pause", "resume", "delete", "run"), "지원하지 않는 예약 제안입니다.")
    allowed = {"op"}
    if op != "create":
        allowed.update(("id", "rev"))
    if op in ("create", "edit"):
        allowed.update((*schedules.FIELDS, "notify", "runNow"))
    if op in ("create", "edit", "run"):
        allowed.add("policy")
    require(draft.keys() <= allowed, "지원하지 않는 항목이 있습니다. 예약 제안을 다시 요청해 주세요.")
    require(type(draft.get("runNow", False)) is bool, "즉시 실행 선택 오류")
    run = op == "run" or draft.get("runNow", False)
    if op == "create":
        require(not db.execute("SELECT 1 FROM schedules WHERE id=?", (source,)).fetchone(),
                "이미 처리된 예약입니다. 예약 목록을 확인해 주세요.", 409)
        current = dict(id=source, space=space, zone="Asia/Seoul", day="", enabled=True,
                       notify="all", policy=schedules.policy({}))
    else:
        current = schedules.public(schedules.schedule(db, ident(draft, "id")))
        require(current["space"] == space, "다른 작업 공간의 예약입니다.", 403)
        require(type(draft.get("rev")) is int and draft["rev"] == current["rev"],
                "예약이 변경됐습니다. 최신 설정으로 다시 요청해 주세요.", 409)
    if run or op == "delete":
        require(not schedules.busy(db, current["id"]), "진행 중인 회차를 먼저 확인해 주세요.", 409)
    proposed = {**current, **draft, "policy": merge_policy(current["policy"], draft.get("policy", {}))}
    if op in ("create", "edit"):
        require(proposed["notify"] in ("all","attention","important","off"), "알림 설정 오류")
        proposed.update(zip(schedules.FIELDS, schedules.settings(db, space, proposed)))
        proposed["next_at"] = schedules.next_time(proposed, now) if proposed["enabled"] else None
    if op in ("resume", "pause"):
        require(bool(current["enabled"]) == (op == "pause"), "이미 처리된 예약입니다.", 409)
        proposed["next_at"] = schedules.next_time(current, now) if op == "resume" else None
    return dict(schedule=proposed, previous=current["policy"], runNow=run, op=op)


def handle(db, role, data, now, native):
    # Native phones reuse their existing schedule action allowlist. Always rebuild the
    # confirmed request from the original answer and the same schedule revision.
    preview = data["action"] == "schedule_preview"
    require(preview or role == "web" or (role == "phone" and native), "예약 변경 권한이 필요합니다.", 403)
    source, space = ident(data, "chatTurn"), ident(data, "space")
    draft = draft_from_chat(db, source, space)
    op = draft.get("op")
    require(preview or data["action"] == "schedule_" + str(op), "예약 동작이 일치하지 않습니다.", 409)
    receipt = db.execute("SELECT receipt FROM schedule_chat_actions WHERE source=?", (source,)).fetchone()
    if receipt:
        return {"receipt": json.loads(receipt[0])}
    review = plan(db, source, space, draft, now)
    if preview:
        return review

    target = review["schedule"]
    if op != "run":
        request = dict(target, action=data["action"])
        target = schedules.handle(db, role, request, now, native)
    result = dict(op=op, id=target["id"], name=review["schedule"]["name"])
    if review["runNow"]:
        # Both mutations share the outer transaction. A failed queue rolls back the edit.
        row = dict(target, policy=json.dumps(target["policy"]))
        schedules.queue(db, row, now, now, source)
        result["turn"] = schedules.run_info(db, row["id"], source)["turn"]
    db.execute("INSERT INTO schedule_chat_actions VALUES(?,?)", (source, json.dumps(result)))
    db.execute("UPDATE turns SET rev=rev+1 WHERE id=?", (source,))
    return {"receipt": result}
