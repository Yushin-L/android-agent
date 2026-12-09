"""Search, install and publish skill packages for the current web workspace."""
import ctypes
import errno
import hashlib
import json
import os
import re
import socket
import ssl
import stat
import tempfile
import uuid
from contextlib import closing
from http.client import HTTPSConnection
from pathlib import Path

from library import folder_fd, parts
from store import require, transaction

CONFIG = Path("/run/shared-skill-repository")
TLS_HOST = "skills.android-agent.140.245.79.96.sslip.io"
PACKAGE_LIMIT = 256 * 1024
SEARCH = {"name":"search_skills","description":"Search the server skill repository when the user asks to find or download a reusable skill. Results include the revision and hash for installation.",
          "inputSchema":{"type":"object","additionalProperties":False,"required":["query"],"properties":{
              "query":{"type":"string","maxLength":256},"cursor":{"type":"string","maxLength":64}}}}
INSTALL = {"name":"install_skill","description":"On the user's request, copy the selected search result and supporting files into the current workspace. Uses the exact revision and hash. For an explicit re-download or update, set reinstall=true to back up the whole previous directory before replacing its contents.",
           "inputSchema":{"type":"object","additionalProperties":False,"required":["skillId","revision","packageHash"],"properties":{
               "skillId":{"type":"string"},"revision":{"type":"integer","minimum":1},"packageHash":{"type":"string"},"reinstall":{"type":"boolean"}}}}


PUBLISH = {"name":"publish_skill","description":"Publish a workspace skills/ directory to the owner's repository when the user requests it. Inspect the directory and list all reusable supporting files to include. SKILL.md is always included. Installed skills retain their package metadata and base revision. For an older untracked copy, pass the selected skillId and expectedRevision only after confirming the target. On a conflict, report it.",
           "inputSchema":{"type":"object","additionalProperties":False,"required":["directory","files"],"properties":{
               "directory":{"type":"string","description":"Single directory name under skills/."},
               "files":{"type":"array","items":{"type":"string"},"maxItems":32,"description":"Complete list of supporting text paths to publish, relative to this directory. Use [] for a standalone SKILL.md."},
               "name":{"type":"string","description":"Repository slug for a new skill if different from the directory name."},
               "description":{"type":"string","maxLength":512},"tags":{"type":"array","items":{"type":"string","maxLength":64},"maxItems":32},
               "skillId":{"type":"string"},"expectedRevision":{"type":"integer","minimum":1}}}}


def fetch(op, payload):
    try:
        token=(CONFIG/("publish-token" if op=="upload" else "token")).read_text().strip()
        repository=(CONFIG/"repository-id").read_text().strip()
        context=ssl.create_default_context(cafile=str(CONFIG/"ca.crt"))
    except OSError:
        raise ValueError("공유 웹의 스킬 저장소 연결 설정이 필요합니다.") from None
    require(token and repository,"스킬 저장소 설정을 확인하세요.")
    if op=="upload":
        require(payload.get("repositoryId",repository)==repository,"연결된 스킬 저장소가 변경됐습니다.",403)
        payload=dict(payload,repositoryId=repository)
    # Kubernetes DNS for transport; certificate and SNI use the existing authenticated hostname.
    with closing(HTTPSConnection(TLS_HOST,8080,context=context,timeout=8)) as conn:
        conn._create_connection=lambda address,timeout,source_address=None: socket.create_connection(
            ("skills.android-agent-download.svc.cluster.local",address[1]),timeout,source_address)
        auth = "SkillPublisher " if op=="upload" else "SkillReader "
        conn.request("POST","/android-agent-skills/"+op,json.dumps(payload,ensure_ascii=False).encode(),
                     {"Authorization":auth+token,"Content-Type":"application/json"})
        response=conn.getresponse()
        raw=response.read(1024*1024+1)
        require(len(raw)<=1024*1024,"스킬 응답이 너무 큽니다.")
        if op=="upload" and response.status!=200:
            code=json.loads(raw).get("error")
            messages={"SKILL_NAME_EXISTS":"같은 이름의 스킬이 있습니다. 저장소에서 검색해 갱신할 항목과 버전을 확인하세요.",
                      "INVALID_SKILL_ARGUMENTS":"스킬 설명·태그·실행 메타데이터의 형식을 확인하세요.",
                      "REPOSITORY_QUOTA":"저장소 용량 한도에 도달했습니다."}
            require(False,messages.get(code,"스킬 게시 권한 또는 저장소 제한을 확인하세요."),response.status)
        require(response.status==200,"스킬 저장소 접근 권한 또는 요청한 버전을 확인하세요.",response.status)
        data=json.loads(raw)
        require(isinstance(data,dict) and data.get("repositoryId")==repository,"연결된 스킬 저장소가 변경됐습니다.",403)
        return data


def workspace(db,turn,runner):
    row=db.execute("""SELECT c.space FROM turns t JOIN chats c ON c.id=t.chat
        WHERE t.id=? AND t.runner=? AND t.host='web' AND t.state='running' AND t.stop=0
        AND c.id NOT IN (SELECT id FROM deleted_chats) AND c.space NOT IN (SELECT id FROM removed_spaces)""",(turn,runner)).fetchone()
    require(row,"활성 웹 턴에서만 스킬 저장소를 사용할 수 있습니다.",403)
    return row[0]


def publish_copy(stage,parent,name):
    # renameat2 is available on the Linux web host. Never replace even an empty local directory.
    move=ctypes.CDLL(None,use_errno=True).renameat2
    if move(-100,os.fsencode(stage),parent,name.encode(),1)==0:return True
    code=ctypes.get_errno()
    if code==errno.EEXIST:return False
    raise OSError(code,os.strerror(code))


def existing_matches(fd,files):
    # Compare through no-follow descriptors; an existing symlink or special file is a conflict.
    seen=set()
    def visit(parent,prefix):
        for name in os.listdir(parent):
            path=prefix+name
            mode=os.stat(name,dir_fd=parent,follow_symlinks=False).st_mode
            if stat.S_ISDIR(mode) and any(f.startswith(path+"/") for f in files):
                sub=os.open(name,os.O_DIRECTORY|os.O_NOFOLLOW,dir_fd=parent)
                try:
                    if not visit(sub,path+"/"):return False
                finally:os.close(sub)
            elif stat.S_ISREG(mode) and path in files:
                handle=os.open(name,os.O_RDONLY|os.O_NONBLOCK|os.O_NOFOLLOW,dir_fd=parent)
                with os.fdopen(handle,"rb") as stream:
                    if not stat.S_ISREG(os.fstat(handle).st_mode) or stream.read(len(files[path])+1)!=files[path]:return False
                seen.add(path)
            else:return False
        return True
    return visit(fd,"") and seen==files.keys()


def remember_origin(db, space, directory, result):
    db.execute("INSERT OR REPLACE INTO workspace_skill_origins VALUES(?,?,?,?,?,?)",
               (space,directory,result["repositoryId"],result["skillId"],result["revision"],result["packageHash"]))


def origin(db, space, directory):
    row=db.execute("SELECT repository,skill,revision,hash FROM workspace_skill_origins WHERE space=? AND directory=?",
                   (space,directory)).fetchone()
    return tuple(row) if row else None


def read_text(root, space, directory, path):
    names=path.split("/")
    with folder_fd(root,space,["skills",directory,*names[:-1]]) as parent:
        fd=os.open(names[-1],os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=parent)
        with os.fdopen(fd,"rb") as stream:
            info=os.fstat(fd)
            require(stat.S_ISREG(info.st_mode) and info.st_nlink==1,"스킬의 일반 파일만 게시할 수 있습니다.")
            data=stream.read(131073)
    require(len(data)<=131072 and b"\0" not in data,"스킬 파일 형식 또는 크기를 확인하세요.")
    return data.decode("utf-8")


def publish(db_path, space, turn, runner, args, remote):
    require(not set(args)-PUBLISH["inputSchema"]["properties"].keys(),"스킬 게시 인자 오류")
    directory=args.get("directory")
    require(len(parts(directory))==1,"skills/ 안의 폴더 이름이 필요합니다.")
    paths=args.get("files")
    require(isinstance(paths,list) and len(paths)<=32 and all(isinstance(p,str) and len(p)<=180 and
            re.fullmatch(r"[A-Za-z0-9_-]+(?:[./][A-Za-z0-9_-]+)*",p) for p in paths),"게시할 파일 목록을 확인하세요.")
    paths=sorted(set(paths)|{"SKILL.md"})
    require(len(paths)<=32,"스킬당 파일은 최대 32개입니다.")
    with transaction(db_path) as db:
        initial=origin(db,space,directory)
    target=args.get("skillId")
    revision=args.get("expectedRevision")
    if "skillId" in args or "expectedRevision" in args:
        require(isinstance(target,str) and str(uuid.UUID(target))==target and type(revision) is int and revision>0,
                "갱신할 저장소 스킬 ID와 기준 버전이 필요합니다.")
        require(not initial or (target,revision)==initial[1:3],"설치한 스킬의 기준 버전과 다릅니다.",409)
    if initial:
        target,revision=initial[1:3]
    base=None
    if target:
        base=remote("inspect",{"skillId":target,"revision":revision})
        require(base.get("deleted") is False and base["skillId"]==target and base["revision"]==revision and
                (not initial or (base["repositoryId"],base["packageHash"])==(initial[0],initial[3])) and
                hashlib.sha256(base["content"].encode()).hexdigest()==base["packageHash"],"스킬 원본이 변경되었습니다.",409)
        package=json.loads(base["content"])
    else:
        try:
            package=json.loads(read_text(db_path.parent,space,directory,"manifest.json"))
            require(isinstance(package,dict) and "files" not in package,"manifest.json 형식을 확인하세요.")
        except FileNotFoundError:
            package={}
    name=args.get("name",package.get("name",directory))
    require(isinstance(name,str) and len(name)<=64 and re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*",name),
            "저장소용 영문 소문자·숫자·하이픈 이름(name)이 필요합니다.")
    require(not base or package["name"]==name,"기존 스킬 이름이 다릅니다.")
    files={}
    size=0
    for path in paths:
        files[path]=read_text(db_path.parent,space,directory,path)
        size+=len(files[path].encode())
        require(size<=PACKAGE_LIMIT,"스킬 패키지가 너무 큽니다.")
    require(files["SKILL.md"].strip(),"SKILL.md에 스킬 설명이 필요합니다.")
    package.update(schemaVersion=1,name=name,description=args.get("description",package.get("description",name)),
                   tags=args.get("tags",package.get("tags",[])),files=files)
    require(not package.get("entrypoint") or package["entrypoint"] in files,"실행 파일(entrypoint)을 게시 목록에 넣어 주세요.")
    content=json.dumps(package,sort_keys=True,ensure_ascii=False,separators=(",",":"))
    require(len(content.encode())<=PACKAGE_LIMIT,"스킬 패키지가 너무 큽니다.")
    digest=hashlib.sha256(content.encode()).hexdigest()
    with transaction(db_path) as db:
        workspace(db,turn,runner)
        require(origin(db,space,directory)==initial,"작업 중 로컬 스킬의 기준 버전이 변경되었습니다.",409)
    if base and package==json.loads(base["content"]):
        head=remote("inspect",{"skillId":target})
        require(head.get("deleted") is False and head["revision"]==revision and head["packageHash"]==base["packageHash"],
                "저장소 버전이 변경되었습니다. 변경 내용을 확인하세요.",409)
        result=base
        status="already_published"
    else:
        payload=dict(content=content,packageHash=digest,expectedRevision=revision or 0)
        if base:
            payload.update(skillId=target,repositoryId=base["repositoryId"])
        identity=json.dumps([space,directory,target,revision,digest],ensure_ascii=False).encode()
        payload["requestId"]=hashlib.sha256(identity).hexdigest()
        result=remote("upload",payload)
        if result.get("status")=="conflict":
            raise ValueError(f"저장소의 현재 버전은 {result['currentRevision']}입니다. 변경 내용을 확인한 뒤 병합하세요.")
        require(result.get("status")=="ready" and result["revision"]==(revision or 0)+1 and
                result["packageHash"]==digest and (not target or result["skillId"]==target),"스킬 게시 결과를 확인하세요.")
        status="published"
    with transaction(db_path) as db:
        # Preserve any install or publication that changed the local binding while the API was in flight.
        if origin(db,space,directory)==initial and db.execute("SELECT 1 FROM spaces WHERE id=?",(space,)).fetchone():
            remember_origin(db,space,directory,result)
    return dict(status=status,name=name,skillId=result["skillId"],revision=result["revision"],
                packageHash=result["packageHash"],fileCount=len(files))


def call(db_path,turn,runner,tool,args,remote=fetch):
    require(isinstance(args,dict),"스킬 인자 오류")
    with transaction(db_path) as db:space=workspace(db,turn,runner)
    if tool=="publish_skill":
        return publish(db_path,space,turn,runner,args,remote)
    if tool=="search_skills":
        require(set(args)<={"query","cursor"} and isinstance(args.get("query"),str) and len(args["query"])<=256
                and isinstance(args.get("cursor",""),str) and len(args.get("cursor",""))<=64,"검색어를 확인하세요.")
        found=remote("search",dict(args,limit=20))
        with transaction(db_path) as db:workspace(db,turn,runner)
        return {"skills":[{k:s[k] for k in ("skillId","revision","packageHash","name","description","runtime","tags")}
                          for s in found["skills"]],"nextCursor":found["nextCursor"]}
    reinstall=args.get("reinstall",False)
    require(tool=="install_skill" and type(reinstall) is bool and set(args)-{"reinstall"}=={"skillId","revision","packageHash"} and
            isinstance(args["skillId"],str) and str(uuid.UUID(args["skillId"]))==args["skillId"] and
            type(args["revision"]) is int and args["revision"]>0 and isinstance(args["packageHash"],str)
            and re.fullmatch("[0-9a-f]{64}",args["packageHash"]),"검색 결과의 ID·버전·해시가 필요합니다.")
    response=remote("inspect",{k:args[k] for k in ("skillId","revision")})
    require(response.get("deleted") is False and all(response.get(k)==args[k] for k in ("skillId","revision","packageHash")),"선택한 스킬 버전을 확인하세요.")
    content=response["content"].encode()
    require(len(content)<=PACKAGE_LIMIT and hashlib.sha256(content).hexdigest()==args["packageHash"],"스킬 패키지가 변경됐습니다.")
    package=json.loads(content)
    name,files=package["name"],package["files"]
    require(package["schemaVersion"]==1 and isinstance(name,str) and len(name)<=64 and re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*",name)
            and isinstance(files,dict) and 1<=len(files)<=32 and isinstance(files.get("SKILL.md"),str)
            and files["SKILL.md"].strip(),"스킬 설명서가 올바르지 않습니다.")
    backup=None
    # Stage outside all model-writable workspaces, on the same persistent filesystem.
    with tempfile.TemporaryDirectory(dir=db_path.parent,prefix=".skill-install-") as staging:
        stage=Path(staging)/name
        stage.mkdir(mode=0o700)
        encoded={}
        for path,value in files.items():
            require(len(path)<=180 and re.fullmatch(r"[A-Za-z0-9_-]+(?:[./][A-Za-z0-9_-]+)*",path)
                    and isinstance(value,str) and "\0" not in value,"스킬 파일 형식 오류")
            encoded[path]=value.encode()
            require(len(encoded[path])<=131072,"스킬 파일이 너무 큽니다.")
            target=stage/path
            target.parent.mkdir(parents=True,exist_ok=True)
            with target.open("xb") as out:out.write(encoded[path])
        with transaction(db_path) as db:
            require(workspace(db,turn,runner)==space,"작업 공간이 변경됐습니다.")
            with folder_fd(db_path.parent,space,["skills"],True) as parent:
                installed=publish_copy(stage,parent,name)
                if not installed:
                    fd=os.open(name,os.O_DIRECTORY|os.O_NOFOLLOW,dir_fd=parent)
                    try:
                        matches=existing_matches(fd,encoded)
                    finally:
                        os.close(fd)
                    if not matches:
                        require(reinstall,"같은 이름의 로컬 스킬 내용이 다릅니다. 기존 사본을 보존했습니다.",409)
                        backup_name=f"{name}-{uuid.uuid4().hex}"
                        with folder_fd(db_path.parent,space,["skill-backups"],True) as backups:
                            require(publish_copy(stage,backups,backup_name),"백업 경로가 이미 사용 중입니다.",409)
                            # Publish and retain the old tree in a single atomic directory exchange.
                            exchange=ctypes.CDLL(None,use_errno=True).renameat2
                            if exchange(backups,backup_name.encode(),parent,name.encode(),2)!=0:
                                code=ctypes.get_errno()
                                raise OSError(code,os.strerror(code))
                            backup="skill-backups/"+backup_name
            remember_origin(db,space,name,response)
    result={"status":"installed" if installed else "already_present","path":f"skills/{name}/SKILL.md",
            "revision":args["revision"],"packageHash":args["packageHash"],"runtime":package.get("runtime","instructions")}
    if backup:
        result.update(status="reinstalled",backupPath=backup)
    return result
