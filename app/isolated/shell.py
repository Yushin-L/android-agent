"""Shell syntax and applets for the isolated phone runtime. No subprocess fallback."""

import argparse
import base64
import contextlib
import datetime
import io
import os
from pathlib import Path
import re
import runpy
import shutil
import sys
import time
import traceback
import urllib3


def no_host_hook(hook, *args):
    import dulwich.hooks

    # Host executables cannot operate on virtual paths. Never run repository hooks.
    if os.path.exists(hook.filepath):
        raise dulwich.hooks.HookError("Native Git hooks are unsupported")
    if hook.name == "commit-msg":
        return args[0]


def tokens(script):
    word, quote, active = "", "", False
    i = 0
    while i < len(script):
        ch = script[i]
        i += 1
        if ch == quote:
            quote = ""
        elif ch == "\\" and quote != "'":
            if i == len(script):
                raise ValueError("Trailing backslash")
            if script[i] != "\n":
                word += script[i]
                active = True
            i += 1
        elif ch == "$" and quote != "'":
            var = re.match(r"\{([A-Za-z_]\w*)\}|([A-Za-z_]\w*)", script[i:])
            if not var:
                if script[i : i + 1] in ("(", "{"):
                    raise ValueError("Unsupported substitution")
                word += ch
            else:
                word += os.getenv(var[1] or var[2], "")
                i += len(var[0])
            active = True
        elif quote:
            word += ch
        elif ch in "'\"":
            quote = ch
            active = True
        elif ch == "#" and not active:
            i = script.find("\n", i)
            if i == -1:
                break
        elif ch.isspace() or ch in ";|&<>":
            if active:
                yield False, word
                word, active = "", False
            if ch == "\n":
                yield True, ";"
            elif not ch.isspace():
                if script[i : i + 1] == ch and ch in "|&>":
                    ch += ch
                    i += 1
                if ch == "&":
                    raise ValueError("Background processes are unavailable")
                yield True, ch
        elif ch == "`":
            raise ValueError("Unsupported substitution")
        else:
            word += ch
            active = True
    if quote:
        raise ValueError("Unclosed quote")
    if active:
        yield False, word
    yield True, ";"


def curl(args):
    parser = argparse.ArgumentParser(prog="curl", allow_abbrev=False, add_help=False)
    parser.add_argument("url")
    parser.add_argument("-X", "--request")
    parser.add_argument("-o", "--output")
    parser.add_argument("-H", "--header", action="append", default=[])
    parser.add_argument("-F", "--form", action="append", default=[])
    parser.add_argument("-u", "--user")
    parser.add_argument("-f", "--fail", action="store_true")
    parser.add_argument("-s", "--silent", action="store_true")
    parser.add_argument("-S", "--show-error", action="store_true")
    parser.add_argument("-L", "--location", action="store_true")
    parser.add_argument("-T", "--upload-file")
    parser.add_argument("-d", "--data", "--data-binary")
    parser.add_argument("--max-time", type=float, default=120)
    a = parser.parse_args(args)
    if not a.url.lower().startswith("https://"):
        raise ValueError("HTTPS URL required")
    headers = {k.strip(): v.strip() for k, v in (s.split(":", 1) for s in a.header)}
    if a.user:
        headers["Authorization"] = "Basic " + base64.b64encode(a.user.encode()).decode()
    body = None
    if a.upload_file:
        body = Path(a.upload_file).read_bytes()
    elif a.form:
        fields = []
        for entry in a.form:
            k, v = entry.split("=", 1)
            fields.append((k, (Path(v[1:]).name, Path(v[1:]).read_bytes()) if v.startswith("@") else v))
        body, headers["Content-Type"] = urllib3.encode_multipart_formdata(fields)
    elif a.data is not None:
        body = Path(a.data[1:]).read_bytes() if a.data.startswith("@") else a.data.encode()
    method = a.request or ("PUT" if a.upload_file else "POST" if body is not None else "GET")
    # Never replay a write on transport failure or redirect.
    redirects = a.location and method == "GET" and not headers and body is None
    retries = urllib3.Retry(total=3, connect=0, read=0, other=0, redirect=3) if redirects else False
    with urllib3.PoolManager() as pool:
        response = pool.request(
            method,
            a.url,
            body=body,
            headers=headers,
            redirect=redirects,
            retries=retries,
            timeout=a.max_time,
            decode_content=False,
        )
        if a.fail and response.status >= 400:
            print("HTTP", response.status, file=sys.stderr)
            return 22
        if a.output:
            Path(a.output).write_bytes(response.data)
        else:
            sys.stdout.buffer.write(response.data)


def dispatch(argv):
    while argv and re.match(r"^[A-Za-z_]\w*=", argv[0]):
        key, value = argv.pop(0).split("=", 1)
        os.environ[key] = value
    if not argv:
        return
    cmd, *args = argv
    if cmd in ("python", "python3"):
        if args in (["--version"], ["-V"]):
            print("Python", sys.version.split()[0])
            return
        sys.argv = args or ["-"]
        if not args or args[0] in ("-", "-c"):
            source = args[1] if args and args[0] == "-c" else sys.stdin.read()
            if args and args[0] == "-c":
                sys.argv = ["-c"] + args[2:]
            exec(compile(source, "<command>", "exec"), {"__name__": "__main__"})
        elif args[0] == "-m":
            sys.argv = args[1:]
            runpy.run_module(args[1], run_name="__main__", alter_sys=True)
        else:
            script = Path(args[0])
            sys.path.insert(0, str(script.absolute().parent))
            exec(
                compile(script.read_bytes(), str(script), "exec"),
                {"__name__": "__main__", "__file__": str(script)},
            )
    elif cmd == "git":
        import dulwich.cli
        import dulwich.pack
        import dulwich.hooks

        # The virtual filesystem has logical file numbers, never pass them to mmap.
        dulwich.pack.has_mmap = False
        dulwich.hooks.ShellHook.execute = no_host_hook
        if args[:1] == ["--version"]:
            print("Dulwich", ".".join(map(str, dulwich.__version__)))
        else:
            return dulwich.cli.main(["--no-pager", *args])
    elif cmd == "curl":
        return curl(args)
    elif cmd == "cd":
        os.chdir(args[0] if args else "/work")
        os.environ["PWD"] = os.getcwd()
    elif cmd == "pwd":
        print(os.getcwd())
    elif cmd == "export":
        for arg in args:
            key, value = arg.split("=", 1)
            os.environ[key] = value
    elif cmd == "echo":
        print(*args[1:], end="") if args[:1] == ["-n"] else print(*args)
    elif cmd == "printf":
        sys.stdout.write(args[0].replace(r"\n", "\n").replace(r"\t", "\t") % tuple(args[1:]))
    elif cmd == "ls":
        for path in [p for p in args if not p.startswith("-")] or ["."]:
            for entry in sorted(os.listdir(path)):
                print(entry)
    elif cmd in ("mkdir", "touch", "rm"):
        flags = {flag for arg in args if arg.startswith("-") for flag in arg[1:]}
        for path in (Path(a) for a in args if not a.startswith("-")):
            if cmd == "mkdir":
                path.mkdir(parents="p" in flags, exist_ok="p" in flags)
            elif cmd == "touch":
                path.touch()
            elif path.is_dir() and flags.intersection("rR"):
                shutil.rmtree(path)
            else:
                path.unlink(missing_ok="f" in flags)
    elif cmd in ("cp", "mv"):
        (shutil.copy if cmd == "cp" else shutil.move)(*args)
    elif cmd in ("cat", "head", "tail", "wc", "grep"):
        count = 10
        if cmd in ("head", "tail") and args[:1] == ["-n"]:
            count = int(args[1])
            args = args[2:]
        option = args.pop(0) if cmd in ("grep", "wc") and args else ""
        data = b"".join(Path(a).read_bytes() for a in args) if args else sys.stdin.buffer.read()
        lines = data.splitlines(True)
        if cmd == "wc":
            print(data.count(b"\n") if option == "-l" else len(data))
        elif cmd == "grep":
            selected = [line for line in lines if re.search(option.encode(), line)]
            sys.stdout.buffer.write(b"".join(selected))
            return int(not selected)
        else:
            sys.stdout.buffer.write(
                data if cmd == "cat" else b"".join(lines[:count] if cmd == "head" else lines[-count:])
            )
    elif cmd == "sleep":
        time.sleep(float(args[0]))
    elif cmd == "id":
        print("uid=%d" % os.getuid())
    elif cmd == "date":
        print(datetime.datetime.now().astimezone().isoformat())
    elif cmd == "uname":
        print(" ".join(os.uname()) if "-a" in args else os.uname().sysname)
    elif cmd in ("true", "false"):
        return int(cmd == "false")
    else:
        print("Unavailable in isolated shell:", cmd, file=sys.stderr)
        return 127


def invoke(args, incoming):
    source = io.TextIOWrapper(io.BytesIO(incoming), encoding="utf-8")
    target, errors = io.BytesIO(), io.BytesIO()
    output = io.TextIOWrapper(target, encoding="utf-8", write_through=True)
    error = io.TextIOWrapper(errors, encoding="utf-8", write_through=True)
    old = sys.stdin, sys.argv
    sys.stdin = source
    try:
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(error):
            try:
                code = dispatch(args) or 0
            except SystemExit as exc:
                code = exc.code if isinstance(exc.code, int) else int(exc.code is not None)
            except Exception:
                traceback.print_exc(limit=5)
                code = 1
        return code, target.getvalue(), errors.getvalue()
    finally:
        sys.stdin, sys.argv = old


def execute(command):
    code, output, incoming, skip = 0, bytearray(), b"", False
    args, redirect, destination = [], "", None
    try:
        for special, token in tokens(command):
            if not special:
                if redirect == "<":
                    if not skip:
                        incoming = Path(token).read_bytes()
                elif redirect:
                    destination = (token, redirect)
                else:
                    args.append(token)
                redirect = ""
                continue
            if redirect:
                raise ValueError("Missing redirect target")
            if token in ("<", ">", ">>"):
                redirect = token
                continue
            if args and not skip:
                code, data, errors = invoke(args, incoming)
                output.extend(errors)
                if destination:
                    with open(destination[0], "ab" if destination[1] == ">>" else "wb") as f:
                        f.write(data)
                    data = b""
                if token == "|":
                    incoming = data
                else:
                    output.extend(data)
                    incoming = b""
            if token != "|":
                skip = (token == "&&" and code != 0) or (token == "||" and code == 0)
            args, destination = [], None
    except Exception as exc:
        code = 2
        output.extend(str(exc).encode())
    return int(code), bytes(output)
