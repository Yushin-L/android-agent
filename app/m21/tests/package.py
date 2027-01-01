"""Check the installable artifact, including its separation from the deployed app."""
import re
import sys
from pathlib import Path
from zipfile import ZipFile

badging = Path("build/badging").read_text()
assert "package: name='dev.androidagent.lab'" in badging
assert set(re.findall(r"uses-permission[^:]*: name='([^']+)'", badging)) == {
    "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"}
assert "launchable-activity: name='dev.androidagent.lab.LabActivity'" in badging
with ZipFile(sys.argv[1]) as apk:
    dex = b"".join(apk.read(name) for name in apk.namelist() if name.endswith(".dex"))
    for component in ("LabActivity", "LocalLink", "DisplayProbe", "PairingConnectionCtx"):
        assert ("/" + component + ";").encode() in dex, component
    for forbidden in ("Ldev/androidagent/probe/", "/LinkTest;", "/TlsTest;", "/AdbStream;",
                      "/AbsAdbConnectionManager;", "WRITE_SECURE_SETTINGS"):
        assert forbidden.encode() not in dex, forbidden
    assert {name for name in apk.namelist() if name.endswith(".so")} == {
        "lib/arm64-v8a/libspake2.so", "lib/arm64-v8a/libconscrypt_jni.so"}
    assert not any(name.endswith((".keystore", ".p12", ".pem", ".key")) for name in apk.namelist())
print("PASS isolated package, permissions, launcher, diagnostic classes and ARM64 dependencies")
