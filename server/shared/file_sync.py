"""Current working tree index. Historical file versions never imply current membership."""
import os
import stat
import uuid

import library
from store import require

HISTORY_LIMIT=32


def retired_file(db,space,path):
    return db.execute("""SELECT id,hash FROM file_versions f WHERE space=? AND path=?
        AND EXISTS(SELECT 1 FROM sync_retired WHERE file=f.id) ORDER BY version DESC LIMIT 1""",
        (space,path)).fetchone()


def compact_deletions(db,space):
    # Reuse the immutable file version for both the deleted path and its hash.
    # Keep directory/skip markers: there is no file version to reconstruct them from.
    db.execute("""INSERT OR IGNORE INTO sync_retired SELECT f.id FROM sync_nodes n
        JOIN file_versions f ON f.id=substr(n.token,2) AND n.space=f.space AND n.path=f.path
        AND n.hash=f.hash WHERE n.space=? AND n.kind='gone'""",(space,))
    db.execute("""DELETE FROM sync_nodes WHERE space=? AND kind='gone'
        AND substr(token,2) IN (SELECT file FROM sync_retired)""",(space,))


def ubuntu_busy(db, space):
    return db.execute("""SELECT 1 FROM turns t JOIN chats c ON c.id=t.chat
        WHERE c.space=? AND t.host='web' AND t.state IN ('running','approval') LIMIT 1""",(space,)).fetchone() is not None


def idle_ubuntu(db, space):
    require(not ubuntu_busy(db,space),"Ubuntu 작업이 끝나면 파일 동기화를 다시 시도합니다",409)


def file_signature(info):
    return str((info.st_dev,info.st_ino,info.st_mtime_ns,info.st_ctime_ns,info.st_size))


def node(root,db,space,path,fd,name):
    cached=db.execute("SELECT * FROM sync_nodes WHERE space=? AND path=?",(space,path)).fetchone()
    try:info=os.stat(name,dir_fd=fd,follow_symlinks=False)
    except FileNotFoundError:info=None
    if info is None:
        return absent(db,space,path)
    retired=retired_file(db,space,path) if not cached else None
    if stat.S_ISDIR(info.st_mode):
        kind,signature,digest="dir",str((info.st_dev,info.st_ino)),""
        token=cached["token"] if cached and cached["signature"]==signature else str(uuid.uuid4())
    elif stat.S_ISREG(info.st_mode) and info.st_nlink==1:
        kind="file"
        signature=file_signature(info)
        if cached and cached["signature"]==signature:
            token,digest=cached["token"],cached["hash"]
        else:
            deleted=retired["id"] if retired else cached["token"][1:] if cached and cached["kind"]=="gone" else None
            rev=library.snapshot(root,db,space,path,fd,name,deleted)
            token,digest=rev["id"],rev["hash"]
    else:
        kind,token,signature,digest="skip","skip","",""
    if token and (not cached or (cached["token"],cached["signature"])!=(token,signature)):
        if retired:db.execute("DELETE FROM sync_retired WHERE file=?",(retired["id"],))
        db.execute("INSERT OR REPLACE INTO sync_nodes VALUES(?,?,?,?,?,?)",(space,path,kind,token,signature,digest))
    return dict(kind=kind,token=token,hash=digest)


def current(root,db,space,path):
    *parents,name=library.parts(path)
    try:
        with library.folder_fd(root,space,parents) as fd:return node(root,db,space,path,fd,name)
    except (FileNotFoundError,NotADirectoryError):
        return absent(db,space,path)


def absent(db,space,path):
    cached=db.execute("SELECT kind,token,hash FROM sync_nodes WHERE space=? AND path=?",(space,path)).fetchone()
    if cached and cached["kind"]=="gone":
        return dict(kind="gone",token=cached["token"],hash=cached["hash"])
    if not cached:
        retired=retired_file(db,space,path)
        if retired:return dict(kind="gone",token="-"+retired["id"],hash=retired["hash"])
    rev=db.execute("SELECT id,hash FROM file_versions WHERE space=? AND path=? ORDER BY version DESC LIMIT 1",(space,path)).fetchone()
    token="-"+(cached["token"] if cached else rev[0]) if cached or rev else ""
    digest=cached["hash"] if cached else rev["hash"] if rev else ""
    if token:db.execute("INSERT OR REPLACE INTO sync_nodes VALUES(?,?,'gone',?,'',?)",(space,path,token,digest))
    return dict(kind="gone",token=token,hash=digest)


def missing_bases(root,db,data):
    """Only an offline/local file missing from the live tree needs a deletion fence."""
    space=library.check_space(db,data)
    idle_ubuntu(db,space)
    paths=data.get("paths")
    require(isinstance(paths,list) and 0<len(paths)<=128,"paths")
    result={}
    for path in paths:
        row=current(root,db,space,path)
        require(row["kind"]=="gone","동기화 중 파일이 변경되었습니다",409)
        if row["token"]:result[path]=row
    return {"nodes":result}


def incremental(db,space,version,rows):
    require(isinstance(version,str) and len(version)<=64,"version")
    head=db.execute("SELECT seq,version FROM sync_versions WHERE space=? ORDER BY seq DESC LIMIT 1",(space,)).fetchone()
    if not head or db.execute("SELECT 1 FROM sync_changes WHERE space=? AND seq IS NULL LIMIT 1",(space,)).fetchone():
        compact_deletions(db,space)
        token=uuid.uuid4().hex
        seq=db.execute("INSERT INTO sync_versions(space,version) VALUES(?,?)",(space,token)).lastrowid
        db.execute("UPDATE sync_changes SET seq=? WHERE space=? AND seq IS NULL",(seq,space))
        db.execute("""DELETE FROM sync_versions WHERE seq IN
            (SELECT seq FROM sync_versions WHERE space=? ORDER BY seq DESC LIMIT -1 OFFSET ?)""",(space,HISTORY_LIMIT))
    else:
        token=head["version"]
    if version==token:return {"version":token,"unchanged":True}
    base=db.execute("SELECT seq FROM sync_versions WHERE space=? AND version=?",(space,version)).fetchone()
    if not base:return {"version":token,"full":True,"nodes":rows}
    changed,removed={},[]
    for (path,) in db.execute("SELECT path FROM sync_changes WHERE space=? AND seq>?",(space,base[0])):
        if path in rows:changed[path]=rows[path]
        else:removed.append(path)
    return {"version":token,"from":version,"nodes":changed,"removed":removed}


def manifest(root,db,data,observe=None):
    space=library.check_space(db,data)
    idle_ubuntu(db,space)
    rows={}
    def walk(fd,parent):
        if observe:observe(fd,parent)
        for name in os.listdir(fd):
            if name.startswith("."):continue
            path=parent+name
            try:library.parts(path)
            except library.Error:continue
            rows[path]=node(root,db,space,path,fd,name)
            if rows[path]["kind"]=="dir":
                sub=os.open(name,os.O_DIRECTORY|os.O_NOFOLLOW|os.O_RDONLY,dir_fd=fd)
                try:walk(sub,path+"/")
                finally:os.close(sub)
    with library.folder_fd(root,space,[]) as fd:walk(fd,"")
    if "version" in data:
        for (path,) in db.execute("SELECT path FROM sync_nodes WHERE space=? AND kind!='gone'",(space,)).fetchall():
            if path not in rows:absent(db,space,path)
        return incremental(db,space,data["version"],rows)
    for (path,) in db.execute("SELECT path FROM sync_nodes WHERE space=? UNION SELECT path FROM file_versions WHERE space=?",(space,space)).fetchall():
        if path not in rows:rows[path]=absent(db,space,path)
    return {"nodes":rows}


def check_base(root,db,data):
    space=library.check_space(db,data)
    idle_ubuntu(db,space)
    row=current(root,db,space,data["path"])
    require(data.get("base")==row["token"] and row["kind"]!="skip","파일이 변경되었습니다. 동기화를 다시 시도해 주세요",409)
    return row


def mutate(root,db,data):
    row=check_base(root,db,data)
    space,path=data["space"],data["path"]
    *parents,name=library.parts(path)
    with library.folder_fd(root,space,parents) as fd:
        if data["action"]=="sync_mkdir":
            require(row["kind"]=="gone","같은 이름의 항목이 있습니다",409)
            os.mkdir(name,0o700,dir_fd=fd)
        elif row["kind"]=="dir":
            try:os.rmdir(name,dir_fd=fd)
            except OSError:raise library.Error(409,"비어 있는 폴더만 삭제할 수 있습니다") from None
        elif row["kind"]=="file":os.unlink(name,dir_fd=fd)
        return node(root,db,space,path,fd,name)


def rename(root,db,data):
    space=library.check_space(db,data)
    idle_ubuntu(db,space)
    *parents,name=library.parts(data.get("path"))
    names=library.parts(data.get("name"))
    require(len(names)==1,"이름만 입력해 주세요")
    new=names[0]
    with library.folder_fd(root,space,parents) as fd:
        old=node(root,db,space,data["path"],fd,name)
        require(old["kind"] in ("file","dir") and old["token"]==data.get("base"),"항목이 변경되었습니다",409)
        dest="/".join([*parents,new])
        require(node(root,db,space,dest,fd,new)["kind"]=="gone","같은 이름의 항목이 있습니다",409)
        os.rename(name,new,src_dir_fd=fd,dst_dir_fd=fd)
        absent(db,space,data["path"])
        node(root,db,space,dest,fd,new)
        return {"path":dest}


def selected_roots(paths):
    """Apply a selection to each subtree only once, regardless of selection order."""
    require(isinstance(paths,list) and paths,"항목을 선택해 주세요")
    for path in paths:library.parts(path)
    selected=set(paths)
    for path in dict.fromkeys(paths):
        *parents,name=path.split("/")
        if not any("/".join(parents[:i+1]) in selected for i in range(len(parents))):
            yield parents,name,path


def move(root,db,data):
    """Move selected roots into an existing directory without overwriting entries."""
    space=library.check_space(db,data)
    idle_ubuntu(db,space)
    target=data.get("target")
    directory=library.parts(target,folder=True)
    sources=[]
    names=set()
    for parents,name,path in selected_roots(data.get("paths")):
        require(target!=path and not target.startswith(path+"/"),"폴더를 자기 자신이나 하위 폴더로 이동할 수 없습니다",409)
        require(name not in names,"선택한 항목의 이름이 겹칩니다 · "+name,409)
        names.add(name)
        if parents!=directory:sources.append((parents,name,path))
    moved=[]
    with library.folder_fd(root,space,directory) as dest:
        for parents,name,path in sources:
            new="/".join([*directory,name])
            library.parts(new)
            require(current(root,db,space,path)["kind"] in ("file","dir"),"원래 위치에서 항목을 찾을 수 없습니다 · "+path,409)
            require(node(root,db,space,new,dest,name)["kind"]=="gone","대상 폴더에 같은 이름이 있습니다 · "+name,409)
        try:
            for parents,name,path in sources:
                with library.folder_fd(root,space,parents) as src:
                    os.rename(name,name,src_dir_fd=src,dst_dir_fd=dest)
                moved.append((parents,name,path))
                absent(db,space,path)
                node(root,db,space,"/".join([*directory,name]),dest,name)
        except Exception:
            for parents,name,_ in reversed(moved):
                with library.folder_fd(root,space,parents) as src:
                    os.rename(name,name,src_dir_fd=dest,dst_dir_fd=src)
            raise
    return {"paths":["/".join([*directory,name]) for _,name,_ in moved]}


def folder_info(root,db,data,remove=False):
    return removal_info(root,db,dict(data,paths=[data.get("path")]),remove,folder_only=True)


def removal_info(root,db,data,remove=False,folder_only=False):
    """Confirm all roots and descendants against a single version fingerprint."""
    import hashlib
    import json
    space=library.check_space(db,data)
    idle_ubuntu(db,space)
    roots=list(selected_roots(data.get("paths")))
    rows=[]
    def visit(fd,prefix):
        entries=sorted(os.listdir(fd))
        if entries:
            require(os.access(".",os.W_OK|os.X_OK,dir_fd=fd),"하위 항목을 삭제할 권한이 없습니다 · "+prefix,409)
        for entry in entries:
            require(not entry.startswith("."),"숨김 항목이 있는 폴더는 삭제할 수 없습니다 · "+prefix,409)
            child=prefix+"/"+entry
            library.parts(child)
            row=node(root,db,space,child,fd,entry)
            require(row["kind"] in ("dir","file"),"공유 범위를 벗어난 항목이 들어 있는 폴더입니다",409)
            rows.append((child,row["token"]))
            if row["kind"]=="dir":
                descend(fd,entry,child)
    def descend(fd,entry,prefix):
        child=os.open(entry,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW,dir_fd=fd)
        try:visit(child,prefix)
        finally:os.close(child)
    for parents,name,path in roots:
        with library.folder_fd(root,space,parents) as fd:
            top=node(root,db,space,path,fd,name)
            if folder_only:require(top["kind"]=="dir","폴더가 변경되었습니다",409)
            require(top["kind"] in ("dir","file"),"삭제할 항목이 변경되었습니다 · "+path,409)
            rows.append((path,top["token"]))
            if top["kind"]=="dir":descend(fd,name,path)
    key=hashlib.sha256(json.dumps(rows).encode()).hexdigest()
    if remove:
        require(data.get("base")==key,"항목이 변경되었습니다. 다시 확인해 주세요",409)
        stage_removal(root,db,space,roots,rows)
    return {"token":key,"count":len(rows)-len(roots),"paths":[path for _,_,path in roots]}


def stage_removal(root,db,space,roots,rows):
    """Keep the originals recoverable until every rename and index update succeeds."""
    import shutil
    staged=[]
    with library.folder_fd(root,space,[]) as dest:
        hidden=".sync-deleted-"+uuid.uuid4().hex
        os.mkdir(hidden,0o700,dir_fd=dest)
        stage=os.open(hidden,os.O_DIRECTORY|os.O_RDONLY|os.O_NOFOLLOW,dir_fd=dest)
        try:
            for parents,name,_ in roots:
                key=str(len(staged))
                with library.folder_fd(root,space,parents) as src:
                    os.rename(name,key,src_dir_fd=src,dst_dir_fd=stage)
                staged.append((parents,name,key))
            for child,_ in rows:absent(db,space,child)
        except Exception:
            for parents,name,key in reversed(staged):
                with library.folder_fd(root,space,parents) as src:
                    os.rename(key,name,src_dir_fd=stage,dst_dir_fd=src)
            os.rmdir(hidden,dir_fd=dest)
            raise
        finally:
            os.close(stage)
        shutil.rmtree(root/"workspaces"/space/hidden)
