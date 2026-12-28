"""One GitHub CLI profile for the owner's interactive Ubuntu sandboxes."""

import errno
import os
import stat
import tempfile

from library import folder_fd
from store import ident


def legacy_login(root, space):
    limit = 256 * 1024
    with folder_fd(root, space, [".config", "gh"]) as directory:
        fd = os.open("hosts.yml", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
        with os.fdopen(fd, "rb") as source:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > limit:
                return None
            data = source.read(limit + 1)
    if not data or len(data) > limit:
        return None
    import yaml

    try:
        # BaseLoader preserves usernames such as "on" and never constructs Python objects.
        hosts = yaml.load(data, Loader=yaml.BaseLoader)
    except (yaml.YAMLError, RecursionError, ValueError):
        return None
    if not isinstance(hosts, dict) or set(hosts) != {"github.com"}:
        return None
    account = hosts["github.com"]
    if not isinstance(account, dict):
        return None
    user = account.get("user")
    if not isinstance(user, str) or not user:
        return None
    users = account.get("users", {})
    if not isinstance(users, dict) or (users and set(users) != {user}):
        return None
    return user.casefold(), info.st_mtime_ns, data


def prepare(root, db):
    """Called under server.lock. An existing directory also records an explicit logout."""
    shared = root / "github-cli"
    try:
        info = shared.lstat()
    except FileNotFoundError:
        pass
    else:
        if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.geteuid():
            raise RuntimeError("Invalid shared GitHub CLI directory")
        shared.chmod(0o700)
        return shared

    newest = None
    for row in db.execute("SELECT id FROM spaces WHERE id NOT IN (SELECT id FROM removed_spaces) ORDER BY id"):
        try:
            login = legacy_login(root, ident(dict(row), "id"))
        except OSError as error:
            if error.errno in (errno.ENOENT, errno.ENOTDIR, errno.ELOOP):
                continue
            # A workspace may contain an unreadable file or a socket.
            login = None
        if login is None or (newest and login[0] != newest[0]):
            # Never select between accounts or report the contents of a credentials file.
            newest = None
            break
        if not newest or login[1] > newest[1]:
            newest = login

    with tempfile.TemporaryDirectory(dir=root, prefix=".github-cli-") as staging:
        if newest:
            fd = os.open(os.path.join(staging, "hosts.yml"), os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as dest:
                dest.write(newest[2])
        os.rename(staging, shared)
    return shared
