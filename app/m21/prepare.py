"""Prepare pinned dependencies for Chrome virtual displays."""
import hashlib
from pathlib import Path
import shutil
import sys
from urllib.request import urlopen
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
CACHE = ROOT.parent / "downloads/m21"
OUT = ROOT.parent / "build/chrome" if "--main" in sys.argv else ROOT / "build"
JIT = "https://jitpack.io/com/github/MuntashirAkon/"
MAVEN = "https://repo.maven.apache.org/maven2/"
LICENSE = "https://raw.githubusercontent.com/google/conscrypt/2.5.3/"
FILES = {
    "adb-src.jar": (JIT + "libadb-android/3.1.1/libadb-android-3.1.1-sources.jar",
                    "db7a5ace384ea64d44be01fe28574f1aaccde97f1336e67e35f56fa7ad998b9c"),
    "spake.aar": (JIT + "spake2-java/spake2-android/2.2.1/spake2-android-2.2.1.aar",
                  "8798fb6c04b5d53a6307ed9481e9afe563227abd4e8b9e917c8514fa850071bb"),
    "cons.aar": (MAVEN + "org/conscrypt/conscrypt-android/2.5.3/conscrypt-android-2.5.3.aar",
                 "551ae4e301c571760d1791e647db6ed1dcb10d34dcae7aa12b67f220f2ce98d1"),
    "bc.jar": (MAVEN + "org/bouncycastle/bcprov-jdk15to18/1.81/bcprov-jdk15to18-1.81.jar",
               "0ef9c4d9536719aaa1c92a7c694d87981fa9d4d64dd9479cc322a08aebbc651e"),
    "annotation.jar": ("https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar",
                       "97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553"),
    "bc-license": ("https://raw.githubusercontent.com/bcgit/bc-java/r1rv81/LICENSE.html",
                   "edbbb10380b1271998b867a2e36b1cbee226e03d438726e1a91f80c5dde11849"),
    "cons-license": (LICENSE + "LICENSE", "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
    "cons-notice": (LICENSE + "NOTICE", "378a858f72823759ec0cff19b32e70b7d355dbf8f5810df484dc5e3d60ea8dbd"),
}


def fetch(offline):
    CACHE.mkdir(parents=True, exist_ok=True)
    for name, (url, digest) in FILES.items():
        dest = CACHE / name
        if dest.exists():
            data = dest.read_bytes()
        elif offline:
            sys.exit(f"Missing {name}. Run python3 app/m21/prepare.py first.")
        else:
            with urlopen(url, timeout=45) as source:
                data = source.read()
        if hashlib.sha256(data).hexdigest() != digest:
            sys.exit(f"Unexpected digest for {name}")
        if not dest.exists():
            dest.write_bytes(data)


def inject_before(source, marker, statement):
    """Fail the build if a pinned vendor hook no longer matches."""
    if source.count(marker) != 1:
        raise ValueError(f"Missing or ambiguous vendor hook: {marker}")
    return source.replace(marker, statement + "\n        " + marker)


def prepare():
    for sub in ("deps", "lib/arm64-v8a", "assets/licenses", "vendor"):
        (OUT / sub).mkdir(parents=True, exist_ok=True)
    for name, so in (("spake", "libspake2.so"), ("cons", "libconscrypt_jni.so")):
        with ZipFile(CACHE / (name + ".aar")) as aar:
            (OUT / f"deps/{name}.jar").write_bytes(aar.read("classes.jar"))
            (OUT / "lib/arm64-v8a" / so).write_bytes(aar.read("jni/arm64-v8a/" + so))
    shutil.copy(CACHE / "bc.jar", OUT / "deps")
    licenses = OUT / "assets/licenses"
    for name in ("bc-license", "cons-license", "cons-notice"):
        shutil.copy(CACHE / name, licenses)
    for name in ("GPL-3", "LGPL-3"):
        shutil.copy(Path("/usr/share/common-licenses") / name, licenses)
    shutil.copy(ROOT / "NOTICE", licenses)

    # Compile only pairing + framing. No discovery, shell, streams or TCP fallback.
    classes = ("AdbProtocol AndroidPubkey ByteArrayNoThrowOutputStream KeyPair "
               "PairingAuthCtx PairingConnectionCtx SslUtils StringCompat")
    with ZipFile(CACHE / "adb-src.jar") as src:
        for name in classes.split():
            code = src.read("io/github/muntashirakon/adb/" + name + ".java").decode()
            if name == "PairingConnectionCtx":
                # This single-use socket belongs to the cancellable loopback probe.
                code = code.replace("new Socket(mHost, mPort)", "LocalLink.pairSocket(mHost, mPort)")
                code = code.replace("Log.d(TAG, theirPeerInfo.toString());", "")
                code = code.replace('Log.d(TAG, "Handshake succeeded.");', "")
                code = inject_before(code, "sslSocket.startHandshake();",
                                     'sslSocket.setSoTimeout(6000);\n        sslSocket.setEnabledProtocols(new String[]{"TLSv1.3"});')
                for marker, stage in (("byte[] keyMaterial = exportKeyingMaterial(", "EXPORT"),
                                      ("PairingAuthCtx pairingAuthCtx = PairingAuthCtx.createAlice(", "EXCHANGE"),
                                      ("// Encrypt PeerInfo", "CONFIRM")):
                    code = inject_before(code, marker, f"LocalLink.pairingStage(LocalLink.Stage.{stage});")
                for field in ("mInputStream", "mOutputStream", "mPairingAuthCtx"):
                    op = "destroy" if field == "mPairingAuthCtx" else "close"
                    call = f"{field}.{op}();"
                    code = code.replace(call, f"if ({field} != null) {call}")
            if name == "SslUtils":
                # Conscrypt can select the client certificate through either JSSE API.
                code = inject_before(code, "    @Override\n            public String[] getServerAliases(",
                                     """    @Override
            public String chooseEngineClientAlias(String[] types, Principal[] issuers,
                                                  javax.net.ssl.SSLEngine engine) {
                return chooseClientAlias(types, issuers, null);
            }
""")
                # The cached context otherwise retains the previous key after unpairing.
                code = code.replace("private static SSLContext sslContext;", "")
                code = code.replace("if (sslContext != null) {\n            return sslContext;\n        }",
                                    "SSLContext sslContext;")
            (OUT / f"vendor/{name}.java").write_text("// M21 local build. Modifications in NOTICE.\n" + code)


if __name__ == "__main__":
    fetch("--offline" in sys.argv)
    if "--offline" in sys.argv:
        prepare()
