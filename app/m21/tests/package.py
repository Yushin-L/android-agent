"""Inspect both installable packages. No production key, agent data or main-screen service."""
import hashlib
import io
import re
import sys
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED

badging = Path("build/badging").read_text()
assert f"package: name='dev.androidagent.lab' versionCode='{sys.argv[2]}'" in badging
assert set(re.findall(r"uses-permission[^:]*: name='android.permission.([^']+)'", badging)) == {
    "INTERNET", "ACCESS_NETWORK_STATE", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_SPECIAL_USE",
    "FOREGROUND_SERVICE_DATA_SYNC", "POST_NOTIFICATIONS", "WAKE_LOCK", "RECEIVE_BOOT_COMPLETED"}
assert "launchable-activity: name='dev.androidagent.lab.LabActivity'" in badging
with ZipFile(sys.argv[1]) as apk:
    assert len(apk.namelist()) == len(set(apk.namelist()))
    dex = b"".join(apk.read(name) for name in apk.namelist() if name.endswith(".dex"))
    for component in ("LabActivity", "LabChat", "ChromeProgress", "LocalLink", "LinkFailure", "DisplayProbe", "PairingConnectionCtx", "Bridge",
                      "ChromeDisplay", "DisplayChannel", "DisplayProtocol", "ScreenGate", "ScreenStatus", "ConsoleActivity", "Session", "AgentService", "Recovery$Check"):
        assert ("/" + component + ";").encode() in dex, component
    for forbidden in ("dev.androidagent.probe.files", "/LinkTest;", "/LinkFailureTest;", "/DisplayProtocolTest;", "/ScreenGateTest;", "/TlsTest;", "/StepTest;", "/ForegroundTest;", "/AdbStream;",
                      "/AbsAdbConnectionManager;", "WRITE_SECURE_SETTINGS"):
        assert forbidden.encode() not in dex, forbidden
    assert hashlib.sha256(Path("build/lab.der").read_bytes()).hexdigest().encode() in dex
    for name in ("libspake2", "libconscrypt_jni", "libfreehand", "libisolated"):
        assert "lib/arm64-v8a/" + name + ".so" in apk.namelist()
    assert all(i.compress_type == ZIP_STORED for i in apk.infolist() if i.filename.startswith("isolated/"))
    assert not any(name.endswith((".keystore", ".p12", ".pem", ".key")) for name in apk.namelist())
    data = apk.read("assets/freehand-runtime.zip")
    assert hashlib.sha256(data).hexdigest() == apk.read("assets/freehand-runtime.sha256").decode().strip()
    runtime = ZipFile(io.BytesIO(data))
    assert runtime.read("host/m21_handoff.py") == Path("m21_handoff.py").read_bytes()
    assert b"from m21_handoff import ChromeAgent as HostAgent" in runtime.read("host/host.py")
    assert runtime.read("host/engine.py") == Path("/host/engine.py").read_bytes()
print("PASS isolated package, permissions, launcher, lab worker, FreeHand runtime and ARM64 dependencies")
