"""Compare a signed main APK with its previous release inside the ARM64 builder."""
import hashlib
import io
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from zipfile import ZipFile


def inspect(apk):
    def output(*args):
        return subprocess.check_output([*args, apk], text=True)
    signer = output("apksigner", "verify", "--print-certs")
    cert, = re.findall(r"certificate SHA-256 digest: (\w+)", signer)
    manifest = subprocess.check_output(["aapt", "dump", "xmltree", apk, "AndroidManifest.xml"], text=True)
    alias = manifest.split("E: activity-alias", 1)[1].split("E: receiver", 1)[0]
    assert ".AgentActivity" in alias and ".SharedHomeActivity" in alias and "android.intent.category.LAUNCHER" in alias
    info = output("aapt", "dump", "badging")
    assert info.startswith("package: name='dev.androidagent.probe'")
    assert "sdkVersion:'29'" in info and "native-code: 'arm64-v8a'" in info
    return cert, set(re.findall(r"uses-permission[^:]*: name='([^']+)'", info)), int(re.search(r"versionCode='(\d+)'", info)[1])


previous, candidate = sys.argv[1:]
old_signer, old_permissions, old_version = inspect(previous)
signer, permissions, version = inspect(candidate)
assert version > old_version and old_signer == signer and permissions == old_permissions
subprocess.run(["zipalign", "-c", "4", candidate], check=True)
with ZipFile(previous) as old, ZipFile(candidate) as apk:
    names = set(apk.namelist())
    assert len(names) == len(apk.namelist())
    assert not any(n.endswith((".keystore", ".p12", ".pem", ".key")) for n in names)
    dex = b"".join(apk.read(n) for n in names if n.endswith(".dex"))
    for component in ("LabChat", "ChromeDisplay", "Bridge", "LabActivity", "ConsoleActivity", "AgentService"):
        assert ("/" + component + ";").encode() in dex
    assert signer.encode() in dex and b"dev.androidagent.probe.bridge" in dex
    assert b"dev.androidagent.lab.bridge" not in dex and b"/TlsTest;" not in dex
    for lib in ("libspake2", "libconscrypt_jni"):
        assert "lib/arm64-v8a/" + lib + ".so" in names
    for n in old.namelist():
        if n.startswith(("isolated/", "lib/")):
            assert apk.read(n) == old.read(n), n
    for n in ("NOTICE", "LGPL-3", "GPL-3", "bc-license", "cons-license", "cons-notice"):
        assert apk.read("assets/licenses/" + n)
    data = apk.read("assets/freehand-runtime.zip")
    assert hashlib.sha256(data).hexdigest() == apk.read("assets/freehand-runtime.sha256").decode().strip()
    with ZipFile(io.BytesIO(data)) as runtime:
        assert runtime.read("host/m21_handoff.py") == Path("m21/m21_handoff.py").read_bytes()
    with tempfile.TemporaryDirectory() as folder:
        apk.extract("assets/freehand-runtime.zip", Path(folder) / "build")
        subprocess.run([sys.executable, "-B", str(Path("m21/tests/handoff.py").resolve())], cwd=folder, check=True)
print("PASS main update, matching signer, permissions, launcher, private bridge identity, runtime and isolated payload")
