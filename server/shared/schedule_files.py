"""Publish an unattended run's staged files only after validating the whole output set."""
import json
import os
from pathlib import Path
import stat
import tempfile

from library import folder_fd, parts, publish_scheduled, snapshot
from store import Error, require

RESERVED = {"agents.md", "skills", "skill.md", "shared-results"}


def allowed(path, policy):
    names = parts(path)
    require(not any(n.casefold() in RESERVED for n in names), "보호된 파일 경로입니다.")
    roots = policy["directories"]
    require(not roots or any(path.startswith(root + "/") for root in roots),
            "쓰기 허용 폴더 밖의 파일입니다. " + path, 403)
    return names


def identity(info):
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "일반 파일만 변경할 수 있습니다.")
    return [info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns]


def baseline_path(stage):
    # Outside the writable sandbox mount. Retain across worker restarts.
    return stage.with_name(stage.name + ".baseline")


def capture(root, space, stage, policy):
    if policy["files"] == "create":
        return
    before = {}
    with folder_fd(root, space, []) as workspace:
        for parent, dirs, files, fd in os.fwalk(".", dir_fd=workspace):
            dirs[:] = [d for d in dirs if not d.startswith(".") and d.casefold() not in RESERVED]
            if policy["directories"]:
                roots = [d + "/" for d in policy["directories"]]
                dirs[:] = [d for d in dirs if any(root.startswith(prefix) or prefix.startswith(root)
                          for root in roots for prefix in [str(Path(parent) / d) + "/"])]
            for name in files:
                path = str(Path(parent) / name)
                try:
                    allowed(path, policy)
                    before[path] = identity(os.stat(name, dir_fd=fd, follow_symlinks=False))
                except (FileNotFoundError, Error):
                    continue
    baseline_path(stage).write_text(json.dumps(before))


def same_contents(fd, name, staged):
    raw = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
    with os.fdopen(raw, "rb") as current, staged.open("rb") as candidate:
        if identity(os.fstat(raw))[2] != staged.stat().st_size:
            return False
        while True:
            block = current.read(65536)
            if block != candidate.read(65536):
                return False
            if not block:
                return True


def outputs(stage, policy):
    writes, deletes = [], []
    def failed(error):
        raise error
    for parent, dirs, files, fd in os.fwalk(stage, onerror=failed):
        for name in dirs:
            require(stat.S_ISDIR(os.stat(name, dir_fd=fd, follow_symlinks=False).st_mode),
                    "출력 폴더 링크는 지원하지 않습니다.")
        for name in files:
            path = str((Path(parent) / name).relative_to(stage))
            info = identity(os.stat(name, dir_fd=fd, follow_symlinks=False))
            if path == ".delete.json":
                require(policy["files"] == "full", "파일 삭제 권한이 없습니다.", 403)
                require(info[2] <= 65536, "삭제 목록이 너무 큽니다.")
                deletes = json.loads((stage / path).read_text())
                require(isinstance(deletes, list) and all(isinstance(d, str) for d in deletes),
                        "삭제할 파일 경로 목록이 필요합니다.")
            else:
                writes.append(path)
    require(len(set(writes + deletes)) == len(writes + deletes), "출력과 삭제 경로가 중복됩니다.")
    for path in writes + deletes:
        allowed(path, policy)
    return writes, deletes


def current(root, space, path):
    *parents, name = parts(path)
    try:
        with folder_fd(root, space, parents) as fd:
            return identity(os.stat(name, dir_fd=fd, follow_symlinks=False))
    except FileNotFoundError:
        return None


def publish(root, db, space, stage, policy):
    writes, deletes = outputs(stage, policy)
    create = policy["files"] == "create"
    before = {} if create else json.loads(baseline_path(stage).read_text())
    changes = []
    for path in writes + deletes:
        actual = current(root, space, path)
        conflict = "실행 중 파일이 변경됐습니다. " + path
        if not create:
            require(actual == before.get(path), conflict, 409)
        if path in deletes:
            require(actual is not None, "삭제할 파일을 찾지 못했습니다. " + path)
        elif actual:
            *parents, name = parts(path)
            with folder_fd(root, space, parents) as fd:
                if same_contents(fd, name, stage / path):
                    continue
            if create:
                # Keep the original numbered-name behavior for standalone reports only.
                require(len(writes) == 1, "여러 결과물의 경로가 겹칩니다. 파일 수정 권한 또는 새 폴더가 필요합니다. " + path, 409)
                saved, skipped = publish_scheduled(root, space, stage)
                require(not skipped, "예약 결과 파일을 저장하지 못했습니다.")
                return saved, []
        changes.append(path)

    # Preserve previous versions before changing or removing any existing file.
    for path in changes:
        if path in before:
            *parents, name = parts(path)
            with folder_fd(root, space, parents) as fd:
                snapshot(root, db, space, path, fd, name)
    for path in changes:
        require(current(root, space, path) == before.get(path), "실행 중 파일이 변경됐습니다. " + path, 409)
    if changes:
        apply_changes(root, space, stage, changes, deletes, before)
    return writes, deletes


def apply_changes(root, space, stage, changes, deletes, before):
    # No blind replacement. Move each old file aside, then create its successor
    # exclusively. A racing editor's new file always wins, including on rollback.
    backups = Path(tempfile.mkdtemp(prefix=".schedule-backup-", dir=root))
    undo = []
    try:
        for i, path in enumerate(changes):
            *parents, name = parts(path)
            with folder_fd(root, space, parents, create=True) as fd:
                saved = backups / str(i)
                conflict = "저장 중 파일이 변경됐습니다. " + path
                if path in before:
                    require(identity(os.stat(name, dir_fd=fd, follow_symlinks=False)) == before[path],
                            conflict, 409)
                    os.rename(name, saved, src_dir_fd=fd)
                    undo.append((path, saved, None))
                    # rename changes ctime, but not inode, size or mtime.
                    require(identity(saved.lstat())[:-1] == before[path][:-1], conflict, 409)
                if path not in deletes:
                    source = stage / path
                    source.chmod(0o600)
                    os.link(source, name, dst_dir_fd=fd, follow_symlinks=False)
                    undo.append((path, None, source))
        for path, saved, source in undo:
            if saved:
                require(identity(saved.lstat())[:-1] == before[path][:-1],
                        "저장 중 원본이 변경됐습니다. " + path, 409)
    except BaseException:
        for path, saved, source in reversed(undo):
            *parents, name = parts(path)
            try:
                with folder_fd(root, space, parents) as fd:
                    if saved:
                        os.link(saved, name, dst_dir_fd=fd, follow_symlinks=False)
                        saved.unlink()
                    elif os.path.samestat(source.lstat(), os.stat(name, dir_fd=fd, follow_symlinks=False)):
                        os.unlink(name, dir_fd=fd)
            except OSError:
                # A concurrent replacement must not be overwritten. Keep any
                # unrecovered original outside the workspace for manual recovery.
                continue
        if not any(backups.iterdir()):
            backups.rmdir()
        raise
    for _, saved, source in undo:
        (saved or source).unlink()
    backups.rmdir()
