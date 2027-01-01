"""Bind the display worker to this APK's application ID and signing certificate at build time."""
import hashlib
from pathlib import Path
import xml.etree.ElementTree as ET


def generate(out, manifest, certificate):
    package = ET.parse(manifest).getroot().attrib["package"]
    assert package in {"dev.androidagent.lab", "dev.androidagent.probe"}
    lab = package == "dev.androidagent.lab"
    peer = "AndroidAgent-M21" if lab else "AndroidAgent-Chrome"
    digest = hashlib.sha256(certificate.read_bytes()).hexdigest()
    (out / "vendor/Signer.java").write_text(f"""package dev.androidagent.lab;
public final class Signer {{
    public static final String APPLICATION_ID = "{package}";
    public static final String PEER = "{peer}";
    public static final boolean STANDALONE = {str(lab).lower()};
    static final String SHA256 = "{digest}";
}}
""")


if __name__ == "__main__":
    generate(Path("build/chrome"), Path("AndroidManifest.xml"), Path("build/chrome.der"))
