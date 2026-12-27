"""Build the optional isolated-shell payload from the same CPython as FreeHand."""

import argparse
import hashlib
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import urllib.request
from zipfile import ZipFile, ZIP_STORED

BASE = Path(__file__).resolve().parent
WHEELS = {
    "pyfakefs-6.3.2-py3-none-any.whl": "20b9889981459dde1fe1548b0e6c298a72c373951f9bd81a3c397ddda8591c55",
    "dulwich-1.2.22-py3-none-any.whl": "3e5b37a2af11e92a8ae17d32ea232175b26bcfd99569dadc17342ef100d2a99a",
    "urllib3-2.8.1-py3-none-any.whl": "12e17a1ecf5a4b92c85b50e43c624b039033bf0ffadb98f77cd8e53fa57b0435",
}


def wheel(filename, sha):
    path = BASE / "downloads" / filename
    if not path.exists():
        name = filename.split("-")[0]
        url = f"https://files.pythonhosted.org/packages/py3/{name[0]}/{name}/{filename}"
        with urllib.request.urlopen(url, timeout=45) as source:
            data = source.read()
        if hashlib.sha256(data).hexdigest() != sha:
            raise ValueError(filename)
        path.parent.mkdir(exist_ok=True)
        path.write_bytes(data)
    if hashlib.sha256(path.read_bytes()).hexdigest() != sha:
        raise ValueError(filename)
    return ZipFile(path)


def build(jni):
    with tempfile.TemporaryDirectory(dir=BASE / "payload") as temp:
        stage = Path(temp)
        libs = stage / "lib/arm64-v8a"
        libs.mkdir(parents=True)
        if platform.machine() in ("arm64", "aarch64"):
            # No host startup objects or glibc symbols. Android resolves bionic at load time.
            subprocess.run(
                [
                    "cc",
                    "-ffreestanding",
                    "-fPIC",
                    "-fno-stack-protector",
                    "-c",
                    "-I" + str(jni),
                    "-I" + str(jni / "linux"),
                    BASE / "isolated.c",
                    "-o",
                    stage / "guest.o",
                ],
                check=True,
            )
            cmd = [
                "ld.gold",
                "-shared",
                "-z",
                "noexecstack",
                "-z",
                "now",
                "-z",
                "relro",
                "-z",
                "max-page-size=16384",
                stage / "guest.o",
            ]
        else:
            cmd = [
                os.environ["ANDROID_CC"],
                "-shared",
                "-fPIC",
                BASE / "isolated.c",
                "-Wl,-z,max-page-size=16384",
            ]
        subprocess.run(
            cmd + ["-L" + str(BASE / "payload/freehand"), "-lpython3.14", "-o", libs / "libisolated.so"],
            check=True,
        )
        modules = []
        # CPython needs encodings before it can import the zlib extension.
        with ZipFile(stage / "guest.zip", "w", ZIP_STORED) as out:
            with ZipFile(BASE / "assets/freehand-runtime.zip") as archive:
                for entry in archive.namelist():
                    if not entry.startswith("lib/python3.14/"):
                        continue
                    path = entry.split("/", 2)[2]
                    if path.endswith(".so"):
                        name = Path(path).name.split(".")[0]
                        if "test" not in name:
                            modules.append(name)
                            (libs / ("libguest_" + name + ".so")).write_bytes(archive.read(entry))
                    elif path.endswith(".py"):
                        out.writestr("isolated/" + path, archive.read(entry))
            out.writestr("isolated/extensions.py", "modules = " + repr(sorted(modules)))
            for filename, digest in WHEELS.items():
                with wheel(filename, digest) as src:
                    for entry in src.namelist():
                        if "tests" not in Path(entry).parts and not entry.endswith("/"):
                            out.writestr("isolated/" + entry, src.read(entry))
            for source in sorted((BASE / "isolated").glob("*.py")):
                out.write(source, "isolated/" + source.name)
            for lib in sorted(libs.iterdir()):
                out.write(lib, str(lib.relative_to(stage)))
        shutil.move(stage / "guest.zip", BASE / "payload/isolated.zip")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--jni", type=Path, default=Path("/usr/lib/jvm/default-java/include"))
    build(parser.parse_args().jni)
