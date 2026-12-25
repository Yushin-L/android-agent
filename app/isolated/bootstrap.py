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


def start():
    setup()
    # Run before importing any workspace code. Only the signed APK can supply
    # modules at this point. Fail closed if the app UID or network is available.
    import os
    import socket
    import errno

    channel = sys.argv[2]
    try:
        fd = os.open(sys.argv[3], os.O_RDONLY | os.O_DIRECTORY)
    except PermissionError:
        pass
    else:
        os.close(fd)
        raise RuntimeError("Private app data is accessible")
    for family in (socket.AF_INET, socket.AF_INET6):
        try:
            direct = socket.socket(family, socket.SOCK_STREAM)
        except OSError as exc:
            if exc.errno not in (errno.EACCES, errno.EPERM, errno.EAFNOSUPPORT):
                raise
        else:
            direct.close()
            raise RuntimeError("Direct network is accessible")
    sys.argv = ["isolated"]
    from guest import main

    try:
        main(int(channel))
    except BaseException:
        # Do not emit exception arguments from the guest to Android logcat.
        raise SystemExit(126) from None
