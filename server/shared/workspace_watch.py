"""Short-lived Linux directory watches accelerate versioned phone requests.

The SQLite index remains authoritative. Each watch belongs to one committed
version and one server process. Losing a watch only costs a full scan.
"""
import ctypes
import os
import struct
import threading
import time
from collections import OrderedDict

import file_sync
import library
from store import transaction

# IN_MODIFY, ATTRIB, CLOSE_WRITE, MOVED_FROM/TO, CREATE, DELETE, DELETE_SELF, MOVE_SELF
MASK = 0x00000FCE
IS_DIR = 0x40000000
EVENT = struct.Struct("iIII")
MAX_AGE = 300
MAX_SPACES = 32
MAX_DIRS = 4096
MAX_CHANGES = 128
_lock = threading.Lock()
_cache = OrderedDict()


class Watch:
    def __init__(self):
        self.fd = -1
        self.dirs = {}
        self.started = time.monotonic()
        self.version = None
        try:
            self.lib = ctypes.CDLL(None, use_errno=True)
            self.fd = self.lib.inotify_init1(os.O_NONBLOCK | os.O_CLOEXEC)
        except (AttributeError, OSError):
            pass

    def close(self):
        if self.fd >= 0:
            os.close(self.fd)
            self.fd = -1

    def add(self, directory, prefix):
        if self.fd < 0:
            return
        # Follow the already validated directory descriptor, never a user symlink.
        wd = self.lib.inotify_add_watch(self.fd, os.fsencode(f"/proc/self/fd/{directory}"), MASK)
        if wd < 0 or wd in self.dirs or len(self.dirs) >= MAX_DIRS:
            self.close()
            return
        self.dirs[wd] = prefix

    def changes(self):
        if self.fd < 0 or time.monotonic()-self.started >= MAX_AGE:
            return None
        result = set()
        try:
            while True:
                buf = os.read(self.fd, 65536)
                if not buf:
                    return None
                offset = 0
                while offset < len(buf):
                    wd, mask, _, size = EVENT.unpack_from(buf, offset)
                    offset += EVENT.size
                    # Includes IN_Q_OVERFLOW, IN_IGNORED and directory moves.
                    if wd not in self.dirs or not size or mask & IS_DIR or mask & ~MASK:
                        return None
                    name = os.fsdecode(buf[offset:offset+size].split(b"\0", 1)[0])
                    offset += size
                    if name.startswith("."):
                        continue
                    path = self.dirs[wd] + name
                    library.parts(path)
                    result.add(path)
                    if len(result) > MAX_CHANGES:
                        return None
        except BlockingIOError:
            return result
        except (OSError, ValueError, library.Error):
            return None


def current_version(db, space, version):
    row = db.execute("SELECT version FROM sync_versions WHERE space=? ORDER BY seq DESC LIMIT 1",
                     (space,)).fetchone()
    return row and row[0] == version and not db.execute(
        "SELECT 1 FROM sync_changes WHERE space=? AND seq IS NULL LIMIT 1", (space,)).fetchone()


def manifest(path, data, authorize, reader):
    with reader(path) as db:
        authorize(db)
        space = library.check_space(db, data)
    key = (path.resolve(), space)
    with _lock:
        watch = _cache.pop(key, None)
    try:
        if watch and watch.version == data["version"]:
            changed = watch.changes()
            if changed is not None:
                with (transaction(path) if changed else reader(path)) as db:
                    authorize(db)
                    library.check_space(db, data)
                    if current_version(db, space, watch.version):
                        if not changed:
                            # No working file is read or published during a running turn.
                            return {"unchanged": True, "version": watch.version}
                        file_sync.idle_ubuntu(db, space)
                        rows = {}
                        for name in sorted(changed):
                            row = file_sync.current(path.parent, db, space, name)
                            if row["kind"] != "gone":
                                rows[name] = row
                        result = file_sync.incremental(db, space, watch.version, rows)
                    else:
                        result = None
                if result:
                    watch.version = result["version"]
                    return result
        if watch:
            watch.close()
        watch = Watch()
        with transaction(path) as db:
            authorize(db)
            result = file_sync.manifest(path.parent, db, data, observe=watch.add)
        watch.version = result["version"]
        return result
    except BaseException:
        if watch:
            watch.close()
        raise
    finally:
        if watch and watch.fd >= 0:
            with _lock:
                old = _cache.pop(key, None)
                if old:
                    old.close()
                _cache[key] = watch
                if len(_cache) > MAX_SPACES:
                    _cache.popitem(last=False)[1].close()
