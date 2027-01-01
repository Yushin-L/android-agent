"""Stage pinned CPython for Android ARM64 and the same FreeHand host used on Ubuntu."""

import argparse
import hashlib
import platform
import shutil
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path

BASE = Path(__file__).resolve().parent
PYTHON = "python-3.14.9-aarch64-linux-android.tar.gz"
NDK = "android-ndk-r27d-linux.zip"
HASHES = {
    PYTHON: "e2601ffefb36bd34f49e8743d7ba3dad793bb4478fe879d45773311868b85cc5",
    NDK: "601246087a682d1944e1e16dd85bc6e49560fe8b6d61255be2829178c8ed15d9",
}


def verify(path, digest):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    if h.hexdigest() != digest:
        raise ValueError(f"SHA-256 mismatch for {path.name}")


def add_host(z, host):
    for f in sorted(host.rglob("*")):
        if f.is_file() and "__pycache__" not in f.parts and f.suffix != ".pyc":
            z.write(f, "host/" + str(f.relative_to(host)))
    z.write(BASE / "m21/m21_handoff.py", "host/m21_handoff.py")


def refresh_host(host):
    """Keep an already prepared Android interpreter, replacing the complete host tree."""
    dest = BASE / "assets/freehand-runtime.zip"
    verify(dest, dest.with_suffix(".sha256").read_text().strip())
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        new = Path(tmp) / dest.name
        with zipfile.ZipFile(dest) as old, zipfile.ZipFile(new,"w",zipfile.ZIP_DEFLATED) as z:
            for name in old.namelist():
                if not name.startswith("host/"):
                    z.writestr(name,old.read(name))
            add_host(z,host)
        new.replace(dest)
    dest.with_suffix(".sha256").write_text(hashlib.sha256(dest.read_bytes()).hexdigest() + "\n")


def stage(archive, ndk, host):
    verify(archive, HASHES[PYTHON])
    verify(ndk, HASHES[NDK])
    native = BASE / "payload/freehand"
    native.mkdir(parents=True, exist_ok=True)
    dest = BASE / "assets/freehand-runtime.zip"
    with tempfile.TemporaryDirectory() as folder:
        tmp = Path(folder)
        with zipfile.ZipFile(tmp / "runtime.zip", "w", zipfile.ZIP_DEFLATED) as z, tarfile.open(
            archive
        ) as tar:
            for entry in tar:
                name = entry.name.removeprefix("./prefix/lib/")
                if not entry.isfile():
                    continue
                if name in (
                    "libpython3.14.so",
                    "libcrypto_python.so",
                    "libssl_python.so",
                    "libsqlite3_python.so",
                ):
                    (native / name).write_bytes(tar.extractfile(entry).read())
                if name.startswith("python3.14/") and not {
                    "test",
                    "tests",
                    "__pycache__",
                    "idlelib",
                    "tkinter",
                }.intersection(Path(name).parts):
                    z.writestr("lib/" + name, tar.extractfile(entry).read())
            add_host(z, host)
        if platform.machine() in ("aarch64", "arm64"):
            # Native AArch64 GCC/ld only emit the small launcher. All startup objects and libc
            # symbols come from the pinned Android NDK, with no dependency on the build host ABI.
            with zipfile.ZipFile(ndk) as z:
                for name in ("crtbegin_dynamic.o", "crtend_android.o", "libc.so"):
                    (tmp / name).write_bytes(
                        z.read(
                            "android-ndk-r27d/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/29/"
                            + name
                        )
                    )
            subprocess.run(
                ["cc", "-fPIC", "-ffreestanding", "-c", BASE / "freehand_main.c", "-o", tmp / "main.o"],
                check=True,
            )
            subprocess.run(
                [
                    "ld.gold",
                    "-pie",
                    "-e",
                    "_start",
                    "--dynamic-linker",
                    "/system/bin/linker64",
                    "-z",
                    "noexecstack",
                    "-z",
                    "relro",
                    "-z",
                    "now",
                    "-z",
                    "max-page-size=16384",
                    tmp / "crtbegin_dynamic.o",
                    tmp / "main.o",
                    "-L" + str(native),
                    "-lpython3.14",
                    tmp / "libc.so",
                    tmp / "crtend_android.o",
                    "--allow-shlib-undefined",
                    "-o",
                    native / "libfreehand.so",
                ],
                check=True,
            )
        else:
            if platform.system() != "Linux" or platform.machine() != "x86_64":
                raise ValueError("Build the APK payload on Linux ARM64 or x86_64")
            subprocess.run(
                ["unzip", "-q", ndk, "android-ndk-r27d/toolchains/llvm/*", "-d", tmp], check=True
            )
            cc = (
                tmp
                / "android-ndk-r27d/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
            )
            subprocess.run(
                [
                    cc,
                    BASE / "freehand_main.c",
                    "-L" + str(native),
                    "-lpython3.14",
                    "-Wl,-z,max-page-size=16384",
                    "-o",
                    native / "libfreehand.so",
                ],
                check=True,
            )
        shutil.copyfile(tmp / "runtime.zip", dest)
    dest.with_suffix(".sha256").write_text(hashlib.sha256(dest.read_bytes()).hexdigest() + "\n")


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--python", type=Path, default=BASE / "downloads" / PYTHON)
    p.add_argument("--ndk", type=Path, default=BASE / "downloads" / NDK)
    p.add_argument("--refresh-host", action="store_true")
    args = p.parse_args()
    host = BASE.parent / "server/shared/freehand_host"
    if args.refresh_host:
        refresh_host(host)
    else:
        stage(args.python, args.ndk, host)
