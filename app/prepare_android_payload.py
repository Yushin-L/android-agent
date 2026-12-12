#!/usr/bin/env python3
"""Prepare APK-native executables from pinned Termux aarch64 packages."""
import hashlib
import json
import subprocess
import sys
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
downloads = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "downloads"
version = "0.177.1"
packages = [
    (f"c/codex/codex_{version}_aarch64.deb", "07666586bfd459d47c120bf3bd8def3e19968da2a2c397f8fab6f3acb2ba29b0", {
        "bin/codex": "payload/libcodex.so", "bin/codex-code-mode-host": "payload/libcodex-codehost.so",
        "share/doc/codex/LICENSE": "assets/CODEX-LICENSE", "share/doc/codex/NOTICE": "assets/CODEX-NOTICE"}),
    ("o/openssl/openssl_1:3.6.5_aarch64.deb", "a2fb7856875e63ef6b90442752e05974813372c3ca86d2513a78ea43c67a0f8b", {
        "lib/libssl.so.3": "payload/libssl_3.so", "lib/libcrypto.so.3": "payload/libcrypto_3.so"}),
]
files = {}
sources = []
for path, checksum, members in packages:
    deb = downloads / Path(path).name
    if hashlib.sha256(deb.read_bytes()).hexdigest() != checksum:
        raise ValueError(f"{deb.name}: archive SHA-256 mismatch")
    sources.append(dict(url="https://packages.termux.dev/apt/termux-main/pool/main/" + path, sha256=checksum))
    with subprocess.Popen(["ar", "p", str(deb), "data.tar.xz"], stdout=subprocess.PIPE) as ar:
        with tarfile.open(fileobj=ar.stdout, mode="r|xz") as tar:
            for entry in tar:
                relative = entry.name.removeprefix("./data/data/com.termux/files/usr/")
                if relative in members and entry.isfile():
                    files[members[relative]] = tar.extractfile(entry).read()
        if ar.wait() or not set(members.values()) <= files.keys():
            raise ValueError(f"{deb.name}: incomplete package")
original = {path: hashlib.sha256(data).hexdigest() for path, data in files.items()}
# Android extracts lib*.so from the APK. Keep all ELF string lengths and offsets stable.
for path, data in files.items():
    if path.startswith("payload/"):
        for old, new in [(b"libssl.so.3", b"libssl_3.so"), (b"libcrypto.so.3", b"libcrypto_3.so")]:
            if old == b"libssl.so.3" and path.endswith("libcrypto_3.so"):
                continue
            assert data.count(old + b"\0") == 1 and len(old) == len(new)
            data = data.replace(old + b"\0", new + b"\0")
    if path == "payload/libcodex.so":
        for context in [b"androidaarch64codex-code-mode-hostcodex-package.json",
                        b"codex-code-mode-host/opt/homebrew/usr/local"]:
            assert data.count(context) == 1
            data = data.replace(context, context.replace(b"codex-code-mode-host", b"libcodex-codehost.so"))
    dest = ROOT / path
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(data)
    if path.startswith("payload/"):
        dest.chmod(0o755)
record = dict(package="termux-main/codex", version=version, sources=sources, originalSha256=original,
              files={p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in files})
(ROOT / "assets/runtime-provenance.json").write_text(json.dumps(record, indent=2) + "\n")
(ROOT / "assets/ANDROID-INTEGRATION-NOTICE").write_text(
    f"Termux Codex {version} and OpenSSL 3.6.5 (Apache-2.0). Helper and shared-library basenames adapted "
    "for APK extraction. Sources and original/packaged SHA-256 hashes are in runtime-provenance.json.\n")
