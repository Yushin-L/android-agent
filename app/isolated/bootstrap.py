"""Start from the signed APK. Extensions are extracted by the Android installer."""

import sys
from importlib.machinery import ExtensionFileLoader, ModuleSpec


def setup():
    native = sys.argv[1]
    from extensions import modules

    class Extensions:
        @staticmethod
        def find_spec(name, path=None, target=None):
            if name in modules:
                filename = native + "/libguest_" + name + ".so"
                return ModuleSpec(name, ExtensionFileLoader(name, filename), origin=filename)

    sys.meta_path.insert(0, Extensions)


def check_storage(private_dir):
    import os

    # The parent checked this exact directory before handing over the channel.
    # Android may hide its mount entirely from isolated UIDs.
    if not os.path.isabs(private_dir) or private_dir == "/":
        raise ValueError("Invalid private directory")
    try:
        fd = os.open(private_dir, os.O_RDONLY | os.O_DIRECTORY)
    except (PermissionError, FileNotFoundError):
        return
    os.close(fd)
    raise RuntimeError("Private app data is accessible")


def check_network():
    import errno
    import socket

    for family in (socket.AF_INET, socket.AF_INET6):
        try:
            direct = socket.socket(family, socket.SOCK_STREAM)
        except OSError as exc:
            if exc.errno not in (errno.EACCES, errno.EPERM, errno.EAFNOSUPPORT):
                raise
        else:
            direct.close()
            raise RuntimeError("Direct network is accessible")


def start():
    # Check the sandbox before reading any command, key or workspace content.
    import os
    fd = int(sys.argv[2])
    stage = "EXTENSIONS"
    try:
        setup()
        stage = "STORAGE"
        check_storage(sys.argv[3])
        stage = "NETWORK"
        check_network()
        sys.argv = ["isolated"]
        stage = "IMPORT"
        from guest import main

        stage = "CHANNEL"
        main(fd)
    except BaseException:
        # Use only fixed codes. Exception text can contain command data or paths.
        data = b'{"op":"failed","stage":"' + stage.encode("ascii") + b'"}'
        try:
            os.write(fd, len(data).to_bytes(4, "big") + data)
        except OSError:
            pass
