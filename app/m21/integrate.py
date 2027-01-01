"""Assemble the isolated lab from the verified ARM64 release payload and local sources."""
import hashlib
from identity import generate
import io
import shutil
import sys
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED

base = Path("../artifacts/android-agent-0.43.18-freehand-arm64.apk")
expected = "cc96245e505230781c907bf90f04a9497d7bb44901ade8b0d9cb46b1b9682ff4"
if hashlib.sha256(base.read_bytes()).hexdigest() != expected:
    sys.exit("M21 needs the verified 0.43.18 ARM64 APK")
out = Path("build")
with ZipFile(base) as apk:
    if len(sys.argv) > 1:
        with ZipFile(sys.argv[1], "a") as target:
            for name in apk.namelist():
                if name.startswith(("lib/arm64-v8a/", "isolated/")):
                    target.writestr(name, apk.read(name), ZIP_STORED)
        sys.exit()
    for name in apk.namelist():
        if name.startswith("assets/"):
            apk.extract(name, out)
    runtime = out / "assets/freehand-runtime.zip"
    with ZipFile(io.BytesIO(runtime.read_bytes())) as old, ZipFile(runtime, "w") as new:
        for entry in old.infolist():
            data = old.read(entry)
            if entry.filename == "host/engine.py":
                data = Path("/host/engine.py").read_bytes()
            if entry.filename == "host/host.py":
                data = Path("/host/host.py").read_bytes()
            new.writestr(entry, data)
        new.writestr("host/m21_handoff.py", Path("m21_handoff.py").read_bytes())
    runtime.with_suffix(".sha256").write_text(hashlib.sha256(runtime.read_bytes()).hexdigest() + "\n")

shutil.copytree("../res", out / "res")
for font in ("Regular", "Medium", "SemiBold"):
    shutil.copy(out / f"assets/fonts/Pretendard-{font}.otf", out / f"res/font/pretendard_{font.lower()}.otf")
shutil.copytree("../src/dev/androidagent/probe", out / "app")
p = out / "app/WorkspaceProvider.java"
p.write_text(p.read_text().replace("dev.androidagent.probe.files", "dev.androidagent.lab.files"))
p = out / "app/AgentLifetime.java"
p.write_text(p.read_text().replace("local?NativeInteractionActivity.class:SharedChatActivity.class",
                                  "dev.androidagent.lab.LabActivity.class").replace(
                                      '.setContentTitle("Android Agent")', '.setContentTitle("Android Agent · M21")'))
generate(out, Path("AndroidManifest.xml"), out / "lab.der")
