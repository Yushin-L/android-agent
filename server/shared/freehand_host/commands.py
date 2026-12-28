"""Workspace processes with bounded output. Never retry a failed sandbox launch outside it."""

import base64
from contextlib import closing, ExitStack
from http.client import HTTPConnection, HTTPException
import json
import os
import re
from urllib.parse import quote
import selectors
import signal
import stat
import subprocess
import sys
import time
from pathlib import Path


def android_workspace_matches(cwd, roots):
    # The app uses getFilesDir(), while the session stores a resolved path.
    # Compare directory identities, but always execute in the original session cwd.
    if not isinstance(roots, list) or len(roots) != 1 or not isinstance(roots[0], str):
        return False
    root = Path(roots[0])
    if not root.is_absolute() or ".." in root.parts:
        return False
    try:
        session = cwd.lstat()
        return stat.S_ISDIR(session.st_mode) and os.path.samestat(session, root.stat())
    except (OSError, ValueError):
        return False


def bash_environment(scope, cwd, name):
    """Resolve the selected shared key for this web turn only."""
    name = name.removeprefix("shared:")
    if not scope or scope.get("space") != cwd.name or not re.fullmatch(r"[a-z][a-z0-9._-]{0,63}", name):
        return None
    try:
        with closing(HTTPConnection("127.0.0.1", 8782, timeout=5)) as conn:
            conn.request("POST", "/internal/bash-environment", json.dumps(dict(scope, name=name)),
                         {"Content-Type": "application/json"})
            response = conn.getresponse()
            if response.status != 200:
                return None
            data = json.loads(response.read(20000))
            variable, value = data["variable"], data["value"]
            if (re.fullmatch(r"[A-Z][A-Z0-9_]{0,63}_PAT", variable)
                    and re.fullmatch(r"[!-~]{8,8192}", value)):
                return variable, value
    except (OSError, HTTPException, ValueError, KeyError, TypeError):
        pass
    return None


def scheduled_mounts(root, output, stack):
    """Pin the files before launch. Never follow workspace symlinks as mount sources."""
    if not isinstance(output, str) or not re.fullmatch(r"\.schedule-[0-9a-f]{32}", output):
        raise ValueError("Missing scheduled output path")

    def pin(name, parent=None, flags=os.O_PATH):
        fd = os.open(name, flags | os.O_NOFOLLOW, dir_fd=parent)
        stack.callback(os.close, fd)
        return fd

    directory = os.O_DIRECTORY | os.O_RDONLY
    home = pin(root, flags=directory)
    mounts, fds = ["--tmpfs", root], []
    for entry in os.listdir(home):
        if entry.startswith(".") and entry != ".shared-inputs":
            continue
        fd = pin(entry, home)
        mode = os.fstat(fd).st_mode
        if stat.S_ISREG(mode) or stat.S_ISDIR(mode):
            fds.append(fd)
            mounts.extend(["--ro-bind-fd", str(fd), root + "/" + entry])
    # The runner creates this private directory next to workspaces/, outside the user tree.
    dest = pin(Path(root).parent.parent / output, flags=directory)
    mounts.extend(["--bind-fd", str(dest), "/output", "--remount-ro", root])
    return mounts, (*fds, dest)


def ubuntu(cwd, argv, network, *, binding=None, output=None, domains=None, **pipes):
    if __package__:
        from .egress import Proxy
    else:
        from egress import Proxy
    root = str(cwd.resolve(strict=True))
    env = dict(
        HOME=root,
        LANG="C.UTF-8",
        GH_CONFIG_DIR=root + "/.config/gh",
        PATH="/usr/local/bin:/usr/bin:/bin:" + root + "/.local/bin",
        TERM="xterm-256color",
        HISTFILE="/dev/null",
        PS1=r"\w \$ ",
    )
    if binding:
        env[binding[0]] = binding[1]
    args = [
        "/usr/bin/bwrap",
        "--unshare-all",
        "--die-with-parent",
        "--cap-drop",
        "ALL",
        "--ro-bind",
        "/usr",
        "/usr",
        "--symlink",
        "usr/bin",
        "/bin",
        "--symlink",
        "usr/lib",
        "/lib",
        "--symlink",
        "usr/lib64",
        "/lib64",
        "--dev",
        "/dev",
        "--tmpfs",
        "/tmp",
        "--dir",
        "/proc",
        "--ro-bind",
        "/etc/ssl/certs",
        "/etc/ssl/certs",
        "--ro-bind",
        "/etc/passwd",
        "/etc/passwd",
        "--ro-bind",
        "/etc/group",
        "/etc/group",
    ]
    proxy = Proxy(domains) if network else None
    stack = ExitStack()
    fds = ()
    try:
        if output is not None:
            mounts, fds = scheduled_mounts(root, output, stack)
            args.extend(mounts)
        else:
            args.extend(["--bind", root, root])
            shared = os.getenv("FREEHAND_GH_CONFIG_DIR")
            if network and shared:
                fd = os.open(shared, os.O_PATH | os.O_DIRECTORY | os.O_NOFOLLOW)
                stack.callback(os.close, fd)
                fds = (fd,)
                args.extend(["--bind-fd", str(fd), "/run/gh"])
                env.update(GH_CONFIG_DIR="/run/gh", GH_NO_UPDATE_NOTIFIER="1", GIT_CONFIG_COUNT="2")
                for index, host in enumerate(("github.com", "gist.github.com")):
                    env[f"GIT_CONFIG_KEY_{index}"] = f"credential.https://{host}.helper"
                    env[f"GIT_CONFIG_VALUE_{index}"] = "!gh auth git-credential"
        args.extend(["--chdir", root])
        if proxy:
            args.extend(
                [
                    "--ro-bind",
                    proxy.temp.name,
                    "/run/proxy",
                    "--ro-bind",
                    str(Path(__file__).with_name("egress.py")),
                    "/run/bridge.py",
                    "--",
                    "/usr/bin/python3",
                    "-I",
                    "/run/bridge.py",
                ]
            )
        else:
            args.append("--")
        return subprocess.Popen(args + argv, cwd="/", env=env, pass_fds=fds, start_new_session=True, **pipes), proxy
    except BaseException:
        if proxy:
            proxy.close()
        raise
    finally:
        stack.close()


def stop(process):
    if process.returncode is not None:
        return
    try:
        os.killpg(process.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass
    process.wait()


def run_command(cwd, command, timeout, *, android=False, network=False, cancel=None, binding=None, output=None, domains=None):
    cwd = Path(cwd)
    pipes = dict(stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    proxy = None
    if binding and (android or not network):
        raise ValueError("Bash credentials require a shared Ubuntu turn")
    if android:
        env = {
            k: os.environ[k]
            for k in ("PYTHONHOME", "LD_LIBRARY_PATH", "ANDROID_ROOT", "ANDROID_DATA")
            if k in os.environ
        }
        env.update(HOME=str(cwd), PATH="/system/bin", LANG="C.UTF-8")
        worker = str(Path(__file__).with_name("phone_shell.py"))
        process = subprocess.Popen(
            [sys.executable, "-B", "-s", "-P", worker, command],
            cwd=cwd,
            env=env,
            start_new_session=True,
            **pipes
        )
    else:
        process, proxy = ubuntu(cwd, ["/bin/bash", "--noprofile", "--norc", "-c", command], network, binding=binding, output=output, domains=domains, **pipes)
    deadline = time.monotonic() + timeout
    output = bytearray()
    truncated = False
    masks = set()
    if binding:
        value = binding[1]
        masks = {value.encode(), quote(value, safe="").encode(), json.dumps(value)[1:-1].encode(),
                 base64.b64encode(value.encode())}
    # Keep enough overlap to mask values split across reads or the output cutoff.
    limit = 64000 + max(map(len, masks), default=0)

    def captured():
        data = bytes(output)
        for mask in sorted(masks, key=len, reverse=True):
            data = data.replace(mask, b"*" * len(mask))
        prefix = "[output truncated]\n" if truncated else ""
        return prefix + data[-64000:].decode(errors="replace")

    try:
        with selectors.DefaultSelector() as poll:
            poll.register(process.stdout, selectors.EVENT_READ)
            while poll.get_map() or process.poll() is None:
                if cancel and cancel.is_set():
                    return 130, "Command cancelled"
                if time.monotonic() >= deadline:
                    return 124, captured() + "\nCommand timed out"
                for key, _ in poll.select(0.05):
                    block = os.read(key.fd, 65536)
                    if not block:
                        poll.unregister(key.fd)
                    output.extend(block)
                    if len(output) > 64000:
                        truncated = True
                        del output[:-limit]
        return process.wait(), captured()
    finally:
        stop(process)
        process.stdout.close()
        if proxy:
            proxy.close()
