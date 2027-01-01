"""Per-workspace working files and immutable, content-addressed revisions."""
import hashlib
import os
import re
import shutil
import stat
import tempfile
import uuid
from contextlib import contextmanager
from pathlib import Path

from store import Error, ident, one, require, transaction

REF = re.compile(r"shared-file:([0-9a-f-]{36})")
SCHEMA = """
CREATE TABLE IF NOT EXISTS sync_nodes(space TEXT NOT NULL,path TEXT NOT NULL,kind TEXT NOT NULL,token TEXT NOT NULL,signature TEXT NOT NULL,hash TEXT NOT NULL,PRIMARY KEY(space,path));
CREATE TABLE IF NOT EXISTS sync_versions(
 seq INTEGER PRIMARY KEY AUTOINCREMENT,space TEXT NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,
 version TEXT NOT NULL, UNIQUE(space,version));
CREATE INDEX IF NOT EXISTS sync_recent ON sync_versions(space,seq);
-- Record the last change to a path, including changes observed by file_info
-- or a legacy client between two incremental scans.
CREATE TABLE IF NOT EXISTS sync_changes(
 space TEXT NOT NULL REFERENCES spaces(id) ON DELETE CASCADE,path TEXT NOT NULL,
 seq INTEGER REFERENCES sync_versions(seq) ON DELETE CASCADE,PRIMARY KEY(space,path));
CREATE INDEX IF NOT EXISTS sync_change_seq ON sync_changes(seq,space);
CREATE TRIGGER IF NOT EXISTS sync_changed AFTER INSERT ON sync_nodes
 WHEN EXISTS(SELECT 1 FROM sync_versions WHERE space=NEW.space)
 BEGIN INSERT OR REPLACE INTO sync_changes(space,path,seq) VALUES(NEW.space,NEW.path,NULL); END;
CREATE TABLE IF NOT EXISTS file_versions(
 id TEXT UNIQUE NOT NULL,space TEXT NOT NULL REFERENCES spaces(id),path TEXT NOT NULL,
 version INTEGER NOT NULL,hash TEXT NOT NULL,size INTEGER NOT NULL,source TEXT NOT NULL,
 PRIMARY KEY(space,path,version));
CREATE TABLE IF NOT EXISTS sync_retired(file TEXT PRIMARY KEY REFERENCES file_versions(id) ON DELETE CASCADE);
CREATE TABLE IF NOT EXISTS turn_files(turn TEXT REFERENCES turns(id) ON DELETE CASCADE,
 file TEXT REFERENCES file_versions(id),PRIMARY KEY(turn,file));
"""


def parts(path, folder=False):
    require(isinstance(path,str) and len(path)<=1024,"파일 경로 오류")
    if folder and not path:
        return []
    names=path.split("/")
    require(all(n and not n.startswith(".") and len(n.encode())<=255 and "\\" not in n
                and all(ord(c)>=32 and ord(c)!=127 for c in n) for n in names),"파일 경로 오류")
    return names


@contextmanager
def folder_fd(root, space, names, create=False):
    base=root/"workspaces"
    base.mkdir(exist_ok=True)
    fd=os.open(base,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW)
    try:
        for name in [space,*names]:
            if create or (name==space and not names):
                try:os.mkdir(name,0o700,dir_fd=fd)
                except FileExistsError:pass
            child=os.open(name,os.O_RDONLY|os.O_NOFOLLOW|os.O_DIRECTORY,dir_fd=fd)
            os.close(fd)
            fd=child
        yield fd
    finally:
        os.close(fd)


def check_space(db,data):
    space=ident(data,"space")
    one(db,"SELECT id FROM spaces WHERE id=? AND id NOT IN (SELECT id FROM removed_spaces)",(space,))
    return space


def entries(root,db,data):
    space=check_space(db,data)
    with folder_fd(root,space,parts(data.get("path",""),True)) as fd:
        return {"entries":directory_entries(fd)}


def expanded_tree(root,space,paths):
    require(isinstance(paths,list) and all(isinstance(p,str) for p in paths),"폴더 목록 오류")
    expanded=set(paths)
    pending=[""] if "" in expanded else []
    directories={}
    while pending:
        path=pending.pop()
        try:
            with folder_fd(root,space,parts(path,True)) as fd:
                rows=directory_entries(fd)
        except (FileNotFoundError,NotADirectoryError):
            continue
        directories[path]=rows
        for row in rows:
            child=(path+"/" if path else "")+row["name"]
            if row["folder"] and child in expanded:pending.append(child)
    return {"directories":directories}


def directory_entries(fd):
    rows=[]
    for name in sorted(os.listdir(fd),key=str.casefold):
        if name.startswith("."):continue
        try:
            parts(name)
            info=os.stat(name,dir_fd=fd,follow_symlinks=False)
        except (FileNotFoundError,Error):continue
        directory=stat.S_ISDIR(info.st_mode)
        if directory or (stat.S_ISREG(info.st_mode) and info.st_nlink==1):
            rows.append(dict(name=name,folder=directory,size=info.st_size if not directory else 0))
    return sorted(rows,key=lambda r:not r["folder"])


def search_entries(root,space,query):
    require(isinstance(query,str) and 0<len(query.strip())<=255,"검색어를 확인해 주세요")
    query=query.strip().casefold()
    folders=[""]
    matches=[]
    while folders:
        path=folders.pop()
        try:
            with folder_fd(root,space,parts(path,True)) as fd:
                entries=directory_entries(fd)
        except (FileNotFoundError,NotADirectoryError,PermissionError):
            continue
        for entry in entries:
            relative=(path+"/" if path else "")+entry["name"]
            if len(relative)>1024:continue
            if query in entry["name"].casefold():
                if len(matches)==200:return {"matches":matches,"more":True}
                matches.append(dict(entry,path=relative))
            if entry["folder"]:folders.append(relative)
    return {"matches":matches,"more":False}


def objects(root):
    directory=root/"file-objects"
    directory.mkdir(mode=0o700,exist_ok=True)
    return directory


@contextmanager
def stage_blob(root,stream,size,working=None):
    require(size>=0,"파일 크기가 필요합니다.",411)
    require(size<=shutil.disk_usage(root).free,"저장 공간이 부족합니다.",507)
    h=hashlib.sha256()
    dest=objects(root)
    with tempfile.NamedTemporaryFile(dir=dest) as out:
        left=size
        while left:
            block=stream.read(min(65536,left))
            require(block,"파일 전송 중단")
            h.update(block)
            out.write(block)
            if working is not None:
                working.write(block)
            left-=len(block)
        out.flush()
        yield out.name,h.hexdigest()


def commit_blob(root,staged,key):
    try:os.link(staged,objects(root)/key)
    except FileExistsError:pass


def ingest(root,stream,size):
    with stage_blob(root,stream,size) as (staged,key):
        commit_blob(root,staged,key)
        return key


def record(db,space,path,key,size,source,force=False):
    row=db.execute("SELECT * FROM file_versions WHERE space=? AND path=? ORDER BY version DESC LIMIT 1",
                   (space,path)).fetchone()
    if row and row["hash"]==key and not force:return dict(row)
    number=row["version"]+1 if row else 1
    new=str(uuid.uuid4())
    db.execute("INSERT INTO file_versions VALUES(?,?,?,?,?,?,?)",(new,space,path,number,key,size,source))
    return dict(one(db,"SELECT * FROM file_versions WHERE id=?",(new,)))


def snapshot(root,db,space,path,fd,name,deleted_version=None):
    raw=os.open(name,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=fd)
    with os.fdopen(raw,"rb") as src:
        before=os.fstat(raw)
        require(stat.S_ISREG(before.st_mode) and before.st_nlink==1,"일반 파일만 열 수 있습니다")
        key=ingest(root,src,before.st_size)
        after=os.fstat(raw)
        require(before.st_size==after.st_size and before.st_mtime_ns==after.st_mtime_ns,"변경 중인 파일입니다",409)
        last=db.execute("SELECT id FROM file_versions WHERE space=? AND path=? ORDER BY version DESC LIMIT 1",(space,path)).fetchone() if deleted_version else None
        return record(db,space,path,key,before.st_size,"ubuntu",force=bool(last and last[0]==deleted_version))


def current_file(root,db,space,path):
    import file_sync
    row=file_sync.current(root,db,space,path)
    require(row["kind"]=="file","일반 파일을 찾을 수 없습니다.",404)
    return revision(db,{"space":space,"id":row["token"]})


def publish_download(root,db,space,path,staged,key,size):
    """Atomically publish without replacing a workspace file or linking it to the archive."""
    import file_sync
    *parents,name=parts(path)
    with folder_fd(root,space,parents,True) as fd:
        with staged.open("rb") as source:
            before=os.fstat(source.fileno())
            try:
                os.link(staged,name,dst_dir_fd=fd)
            except FileExistsError:
                version=current_file(root,db,space,path)
                require(version["hash"]==key,"같은 이름의 파일이 수정되어 저장할 수 없습니다.",409)
                return version
            staged.unlink()
            info=os.fstat(source.fileno())
            require(info.st_size==size and info.st_nlink==1 and info.st_mtime_ns==before.st_mtime_ns and
                    info==os.stat(name,dir_fd=fd,follow_symlinks=False),"파일이 바뀌었습니다.",409)
            version=record(db,space,path,key,size,"ubuntu",force=True)
            db.execute("DELETE FROM sync_retired WHERE file IN (SELECT id FROM file_versions WHERE space=? AND path=?)",(space,path))
            db.execute("INSERT OR REPLACE INTO sync_nodes VALUES(?,?,'file',?,?,?)",
                       (space,path,version["id"],file_sync.file_signature(info),key))
            return version


def versions(root,db,data):
    space=check_space(db,data)
    path=data.get("path")
    parts(path)
    if data.get("id"):
        row=revision(db,data)
        require(row["path"]==path,"파일 버전 경로 오류")
    else:
        current=current_file(root,db,space,path)
        # A phone can archive an attachment without changing the working copy.
        # Keep the path lookup's first version tied to the actual working bytes.
        latest=db.execute("SELECT id FROM file_versions WHERE space=? AND path=? ORDER BY version DESC LIMIT 1",
                          (space,path)).fetchone()
        if latest[0]!=current["id"]:
            active=record(db,space,path,current["hash"],current["size"],"ubuntu")
            db.execute("UPDATE sync_nodes SET token=? WHERE space=? AND path=?",(active["id"],space,path))
            db.execute("INSERT OR REPLACE INTO sync_changes VALUES(?,?,NULL)",(space,path))
    return {"versions":[dict(row) for row in db.execute(
        "SELECT id,path,version,source,size FROM file_versions WHERE space=? AND path=? ORDER BY version DESC",(space,path))]}


def revision(db,data):
    return one(db,"SELECT * FROM file_versions WHERE id=? AND space=?",(ident(data,"id"),check_space(db,data)))


def store_upload(root,db,data,key,size,role):
    space=check_space(db,data)
    path=data.get("path")
    *parents,name=parts(path)
    turn=data.get("turn")
    if turn:
        row=one(db,"SELECT t.*,c.space FROM turns t JOIN chats c ON c.id=t.chat WHERE t.id=?",(ident(data,"turn"),))
        require(role=="phone" and row["host"]=="phone" and row["space"]==space and row["runner"]==ident(data,"runner"),
                "턴과 파일의 쓰레드가 다릅니다",403)
        old=db.execute("""SELECT f.* FROM file_versions f JOIN turn_files t ON t.file=f.id
                          WHERE t.turn=? AND f.path=? AND f.hash=?""",(turn,path,key)).fetchone()
        if old:return {"id":old["id"],"version":old["version"]}
    import file_sync
    if data.get("linkOnly")=="1" and turn:
        rev=db.execute("SELECT id,version FROM file_versions WHERE space=? AND path=? AND hash=? ORDER BY version DESC LIMIT 1",(space,path,key)).fetchone()
        if not rev:rev=record(db,space,path,key,size,role)
        db.execute("INSERT OR IGNORE INTO turn_files VALUES(?,?)",(turn,rev["id"]))
        return dict(rev)
    file_sync.idle_ubuntu(db,space)
    if "base" in data:file_sync.check_base(root,db,data)
    with folder_fd(root,space,parents,"base" not in data) as fd:
        try:prior=snapshot(root,db,space,path,fd,name)
        except FileNotFoundError:prior=None
        if not prior or prior["hash"]!=key:
            temp=".upload-"+uuid.uuid4().hex
            with os.fdopen(os.open(temp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600,dir_fd=fd),"wb") as out:
                try:
                    with (objects(root)/key).open("rb") as src:shutil.copyfileobj(src,out)
                    out.flush()
                    os.replace(temp,name,src_dir_fd=fd,dst_dir_fd=fd)
                finally:
                    try:os.unlink(temp,dir_fd=fd)
                    except FileNotFoundError:pass
        result=record(db,space,path,key,size,role,force=prior is None)
        if turn:
            db.execute("INSERT OR IGNORE INTO turn_files VALUES(?,?)",(turn,result["id"]))
            db.execute("UPDATE turns SET rev=rev+1 WHERE id=?",(turn,))
        return {"id":result["id"],"version":result["version"]}


def referenced(db,space,prompt):
    return [revision(db,{"space":space,"id":ref}) for ref in dict.fromkeys(REF.findall(prompt))]


def pinned_path(row):
    return ".shared-inputs/"+row["id"]+"/"+Path(row["path"]).name


def input_files(db,space,prompt):
    return [dict(id=f["id"],space=space,path=pinned_path(f),workingPath=f["path"],size=f["size"],hash=f["hash"],
                 image=Path(f["path"]).suffix.lower() in (".jpg",".jpeg",".png",".webp",".gif",".jfif"))
            for f in referenced(db,space,prompt)]


def previous_images(db,space,chat,seq):
    # A resumed host may already have advanced past an image it received as text only.
    # Only consider submitted user messages, never generated outputs or another chat.
    messages=db.execute("""SELECT seq,0 AS extra,prompt FROM turns
        WHERE chat=? AND seq<? AND state IN ('completed','failed') AND instr(prompt,'shared-file:')
        UNION ALL SELECT t.seq,f.seq,f.prompt FROM followups f JOIN turns t ON t.id=f.parent
        WHERE f.chat=? AND t.seq<? AND f.delivery='delivered' AND instr(f.prompt,'shared-file:')
        ORDER BY 1 DESC,2 DESC""",(chat,seq,chat,seq))
    for message in messages:
        images=[f for f in input_files(db,space,message["prompt"]) if f["image"]]
        if images:
            remaining=24*1024*1024
            result=[]
            for f in images[:10]:
                if f["size"]<=remaining:
                    result.append(f)
                    remaining-=f["size"]
            return result
    return []


def prepare_inputs(root,db,space,prompt):
    return prepare_files(root,space,input_files(db,space,prompt))


def pin_matches(fd,name,row):
    try:
        raw=os.open(name,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=fd)
    except OSError:
        return False
    with os.fdopen(raw,"rb") as src:
        info=os.fstat(raw)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink!=1 or info.st_size!=row["size"]:
            return False
        digest=hashlib.sha256()
        for block in iter(lambda:src.read(131072),b""):
            digest.update(block)
        return digest.hexdigest()==row["hash"]


def prepare_files(root,space,files):
    notes=[]
    for row in files:
        path=row["path"]
        *parents,name=path.split("/")
        with folder_fd(root,space,parents,True) as fd:
            if pin_matches(fd,name,row):
                notes.append(path)
                continue
            tmp=".pin-"+uuid.uuid4().hex
            with os.fdopen(os.open(tmp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600,dir_fd=fd),"wb") as out:
                with (objects(root)/row["hash"]).open("rb") as src:shutil.copyfileobj(src,out)
            os.replace(tmp,name,src_dir_fd=fd,dst_dir_fd=fd)
        notes.append(path)
    return notes


def input_versions(root, space, files):
    """Fingerprint referenced working files so shell-based edits can use the existing archive path."""
    versions = {}
    for item in files:
        path = item["workingPath"]
        *parents, name = parts(path)
        try:
            with folder_fd(root, space, parents) as directory:
                info = os.stat(name, dir_fd=directory, follow_symlinks=False)
                if stat.S_ISREG(info.st_mode):
                    versions[path] = (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)
        except (FileNotFoundError, NotADirectoryError):
            continue
    return versions


def publish_scheduled(root, space, stage):
    """Promote regular files from a finished, private run without replacing user data."""
    published, skipped = [], []
    reserved = {"agents.md", "skill.md", "skills", "shared-results"}

    def failed(error):
        raise error

    for parent, dirs, files, src in os.fwalk(stage, onerror=failed, follow_symlinks=False):
        relative = Path(parent).relative_to(stage)
        for directory in dirs[:]:
            sub = relative / directory
            if (directory.startswith(".") or directory.casefold() in reserved
                    or not stat.S_ISDIR(os.stat(directory, dir_fd=src, follow_symlinks=False).st_mode)):
                dirs.remove(directory)
                skipped.append(str(sub))
        for name in sorted(files):
            path = str(relative / name)
            try:
                *parents, _ = parts(path)
                require(name.casefold() not in reserved, "예약 작업에서 사용할 수 없는 이름입니다")
                info = os.stat(name, dir_fd=src, follow_symlinks=False)
                require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "일반 파일만 저장할 수 있습니다")
                os.chmod(name, 0o600, dir_fd=src)
                with folder_fd(root, space, parents, create=True) as dest:
                    # link(2) refuses even a dangling symlink at the destination. Remove
                    # the staging name before snapshot() checks for hard links.
                    number = 1
                    candidate = name
                    while True:
                        try:
                            os.link(name, candidate, src_dir_fd=src, dst_dir_fd=dest, follow_symlinks=False)
                            break
                        except FileExistsError:
                            number += 1
                            candidate = f"{Path(name).stem} ({number}){Path(name).suffix}"
                            parts(str(relative / candidate))
                    os.unlink(name, dir_fd=src)
                    published.append(str(relative / candidate))
            except (OSError, Error, ValueError):
                skipped.append(path)
    return published, skipped


def archive_outputs(root,db,space,turn,changed):
    """Archive delivered files and link exact versions before marking the turn complete."""
    base=root/"workspaces"/space
    skipped=[]
    for path in sorted(set(changed)):
        try:
            if Path(path).is_absolute():
                path=str(Path(path).relative_to(base))
            *parents,name=parts(path)
            with folder_fd(root,space,parents) as fd:
                file=snapshot(root,db,space,path,fd,name)
            db.execute("INSERT OR IGNORE INTO turn_files VALUES(?,?)",(turn,file["id"]))
        except FileNotFoundError:continue
        except (OSError,Error,ValueError):skipped.append(path)
    return skipped


def mkdir(root,db,data):
    space=check_space(db,data)
    *parents,name=parts(data.get("path"))
    with folder_fd(root,space,parents) as fd:
        try:os.mkdir(name,0o700,dir_fd=fd)
        except FileExistsError:raise Error(409,"같은 이름의 항목이 있습니다") from None
    return {}


def remove_file(root,db,data):
    ref=revision(db,data)
    *parents,name=parts(ref["path"])
    with folder_fd(root,ref["space"],parents) as fd:
        current=snapshot(root,db,ref["space"],ref["path"],fd,name)
        require(current["id"]==ref["id"],"새 버전이 있습니다. 파일 목록에서 다시 열어 주세요",409)
        os.unlink(name,dir_fd=fd)
        import file_sync
        file_sync.absent(db,ref["space"],ref["path"])
    return {}
