"""Android workspace shell worker. Never pass untrusted script text to an app-UID shell.

Use a small grammar and directory-relative file descriptors. Each system utility receives
only validated scalar parameters and already-open data streams, never a file operand.
"""

import contextlib
import os
import shlex
import shutil
import stat
import subprocess
import sys
from pathlib import PurePosixPath

DIRECTORY = os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW
SHELL = "/system/bin/sh"
GUIDE = """Android workspace commands: pwd, cd, ls, mkdir [-p], touch, rm, cp, mv, cat, echo, printf,
sleep, true, false, wc [-l|-c], head/tail [-n COUNT], uname [-a], date, id.
Use relative file names, >, >>, <, &&, || or ;. No expansions, pipes or arbitrary programs.
Use fh-call for structured file, network and device operations."""


class Workspace:
    def __init__(self):
        self.root = os.open(".", DIRECTORY)
        self.here = ()

    def parts(self, value):
        path = PurePosixPath(value)
        if path.is_absolute() or not value:
            raise ValueError()
        parts = list(self.here)
        for component in path.parts:
            if component == "..":
                if not parts:
                    raise ValueError()
                parts.pop()
            else:
                parts.append(component)
        return tuple(parts)

    @contextlib.contextmanager
    def directory(self, parts, create=False):
        with contextlib.ExitStack() as stack:
            fd = self.root
            for part in parts:
                if create:
                    with contextlib.suppress(FileExistsError):
                        os.mkdir(part, 0o700, dir_fd=fd)
                fd = os.open(part, DIRECTORY, dir_fd=fd)
                stack.callback(os.close, fd)
            yield fd

    @contextlib.contextmanager
    def parent(self, name):
        parts = self.parts(name)
        if not parts:
            raise ValueError()
        with self.directory(parts[:-1]) as fd:
            yield fd, parts[-1]

    def file(self, name, mode):
        flags = os.O_RDONLY if mode == "rb" else os.O_WRONLY | os.O_CREAT | os.O_APPEND
        with self.parent(name) as (fd, leaf):
            handle = os.open(leaf, flags | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600, dir_fd=fd)
        try:
            info = os.fstat(handle)
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ValueError()
            if mode == "wb":
                os.ftruncate(handle, 0)
            return os.fdopen(handle, mode)
        except BaseException:
            os.close(handle)
            raise

    def execute(self, words):
        with contextlib.ExitStack() as files:
            argv = []
            src, out = None, sys.stdout.buffer
            it = iter(words)
            for word in it:
                if word in ("<", ">", ">>"):
                    path = next(it, "")
                    if word == "<":
                        src = files.enter_context(self.file(path, "rb"))
                    else:
                        out = files.enter_context(self.file(path, "wb" if word == ">" else "ab"))
                else:
                    argv.append(word)
            if not argv:
                raise ValueError()
            cmd, *args = argv
            if cmd == "pwd" and not args:
                out.write(("/" + "/".join(self.here) + "\n").encode())
            elif cmd in ("ls", "cd") and len(args) <= 1:
                parts = self.parts(args[0] if args else ".")
                with self.directory(parts) as fd:
                    if cmd == "ls":
                        for entry in sorted(os.listdir(fd)):
                            out.write(os.fsencode(entry) + b"\n")
                    else:
                        self.here = parts
            elif cmd == "mkdir" and args[:1] == ["-p"] and len(args) == 2:
                with self.directory(self.parts(args[1]), True):
                    pass
            elif cmd in ("mkdir", "rm") and len(args) == 1:
                with self.parent(args[0]) as (fd, leaf):
                    if cmd == "rm":
                        os.unlink(leaf, dir_fd=fd)
                    else:
                        os.mkdir(leaf, 0o700, dir_fd=fd)
            elif cmd == "touch" and len(args) == 1:
                with self.file(args[0], "ab") as handle:
                    os.utime(handle)
            elif cmd == "mv" and len(args) == 2:
                with self.parent(args[0]) as (a, old), self.parent(args[1]) as (b, new):
                    if not stat.S_ISREG(os.stat(old, dir_fd=a, follow_symlinks=False).st_mode):
                        raise ValueError()
                    os.replace(old, new, src_dir_fd=a, dst_dir_fd=b)
            elif cmd == "cp" and len(args) == 2:
                with self.file(args[0], "rb") as source, self.file(args[1], "ab") as dest:
                    if os.path.samestat(os.fstat(source.fileno()), os.fstat(dest.fileno())):
                        raise ValueError()
                    dest.truncate(0)
                    shutil.copyfileobj(source, dest)
            elif cmd == "cat" and (args or src):
                if not args:
                    if os.path.samestat(os.fstat(src.fileno()), os.fstat(out.fileno())):
                        raise ValueError()
                    shutil.copyfileobj(src, out)
                for name in args:
                    with self.file(name, "rb") as source:
                        if out is not sys.stdout.buffer and os.path.samestat(
                            os.fstat(source.fileno()), os.fstat(out.fileno())
                        ):
                            raise ValueError()
                        shutil.copyfileobj(source, out)
            else:
                options = []
                if cmd in ("head", "tail", "wc"):
                    if cmd == "wc" and args[:1] in (["-l"], ["-c"]):
                        options = [args.pop(0)]
                    elif cmd != "wc" and len(args) >= 2 and args[0] == "-n" and args[1].isdigit():
                        options, args = args[:2], args[2:]
                    if len(args) == 1:
                        src = files.enter_context(self.file(args.pop(), "rb"))
                if src and os.path.samestat(os.fstat(src.fileno()), os.fstat(out.fileno())):
                    raise ValueError()
                if not (
                    cmd == "echo"
                    or (cmd == "printf" and args and not args[0].startswith("-"))
                    or (cmd in ("true", "false", "date", "id") and not args)
                    or (cmd == "uname" and args in ([], ["-a"]))
                    or (cmd == "sleep" and len(args) == 1 and args[0].isdigit())
                    or (cmd in ("head", "tail", "wc") and src and not args)
                ):
                    raise ValueError()
                out.flush()
                # Fixed command names, no eval. Positional parameters cannot change the grammar.
                return subprocess.run(
                    [SHELL, "-c", cmd + ' "$@"', cmd, *options, *args],
                    stdin=src or subprocess.DEVNULL,
                    stdout=out,
                    env={"PATH": "/system/bin", "LANG": "C.UTF-8"},
                ).returncode
            return 0

    def run(self, script):
        if "\n" in script:
            raise ValueError()
        lexer = shlex.shlex(script, posix=True, punctuation_chars=True)
        lexer.whitespace_split = True
        lexer.commenters = ""
        status, previous, words = 0, ";", []
        for token in [*lexer, ";"]:
            if token in (";", "&&", "||"):
                if previous == ";" or (previous == "&&") == (status == 0):
                    status = self.execute(words)
                words, previous = [], token
            elif token in ("|", "&", "(", ")"):
                raise ValueError()
            else:
                words.append(token)
        return status


if __name__ == "__main__":
    sys.stdout = open(1, "w", encoding="utf-8", closefd=False)
    sys.stderr = open(2, "w", encoding="utf-8", closefd=False)
    os.umask(0o077)
    try:
        sys.exit(Workspace().run(sys.argv[1]))
    except (OSError, ValueError):
        print("Command unsupported or path inaccessible. " + GUIDE, file=sys.stderr)
        sys.exit(126)
