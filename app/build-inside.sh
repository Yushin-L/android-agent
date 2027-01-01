#!/usr/bin/env bash
set -euo pipefail
cd /work
# Remove only generated outputs so an old runtime cannot leak into the APK.
rm -rf build/classes build/dex build/stage build/chrome build/assets
mkdir -p build/classes build/dex build/stage/lib/arm64-v8a artifacts results
android_jar=/toolchain/android-35/android.jar
test -f "$android_jar"
python3 prepare_android_sdk.py --jar "$android_jar"
python3 prepare_markdown.py --check
python3 prepare_script.py --check
if [ ! -f artifacts/debug.keystore ]; then
  keytool -genkeypair -keystore artifacts/debug.keystore -storepass android -keypass android -alias probe -dname 'CN=Android Agent Diagnostic' -keyalg RSA -keysize 2048 -validity 3650
fi
keytool -exportcert -keystore artifacts/debug.keystore -alias probe -storepass android -file build/chrome.der
python3 m21/prepare.py --main --offline
python3 m21/identity.py
chrome_cp="$android_jar:downloads/markdown/*:downloads/script/*:downloads/m21/annotation.jar:build/chrome/deps/*"
javac --release 8 -encoding UTF-8 -classpath "$chrome_cp" -d build/classes src/dev/androidagent/probe/*.java m21/src/*.java build/chrome/vendor/*.java
bash m21/test-tools.sh "$chrome_cp" m21/tests
jar cf build/classes.jar -C build/classes .
java -Xmx1500m -cp /toolchain/r8.jar com.android.tools.r8.D8 --lib "$android_jar" --min-api 29 --output build/dex build/classes.jar downloads/markdown/*.jar downloads/script/*.jar build/chrome/deps/*.jar
# Debian's ARM64 aapt cannot parse API 35's resource table. This UI only uses
# API <= 26 resources; link API 30 resources while retaining targetSdk=35.
# Package the existing licensed font assets as Android font resources as well,
# so framework-owned dialog/menu TextViews inherit the same family.
rm -rf build/resources
cp -R res build/resources
cp assets/fonts/Pretendard-Regular.otf build/resources/font/pretendard_regular.otf
cp assets/fonts/Pretendard-Medium.otf build/resources/font/pretendard_medium.otf
cp assets/fonts/Pretendard-SemiBold.otf build/resources/font/pretendard_semibold.otf
test -s assets/freehand-runtime.zip
sha256sum -c <(sed "s|$|  assets/freehand-runtime.zip|" assets/freehand-runtime.sha256)
cp -R assets build/assets
cp -R build/chrome/assets/. build/assets/
cp build/chrome/lib/arm64-v8a/*.so build/stage/lib/arm64-v8a/
python3 -B m21/tests/handoff.py
aapt package -f -M AndroidManifest.xml -S build/resources -A build/assets -I /toolchain/android-11/android.jar -F build/probe-unsigned.apk
python3 - <<'PY'
import gzip,json,zipfile
from pathlib import Path
with zipfile.ZipFile('build/probe-unsigned.apk') as apk:
    data=apk.read('assets/android-sdk.index')
    assert data==Path('assets/android-sdk.index').read_bytes()
    assert json.loads(gzip.decompress(data))['api']==35
print('PASS packaged SDK index name/content')
PY
cp payload/freehand/{libfreehand,libpython3.14,libcrypto_python,libssl_python,libsqlite3_python}.so build/stage/lib/arm64-v8a/
cp build/dex/classes*.dex build/stage/
(cd build/stage && zip -q -r ../probe-unsigned.apk classes*.dex lib)
if [ "${M18_ISOLATED:-0}" = 1 ]; then
  # Keep the packaged interpreter and the host on the same revision.
  python3 - <<'PYZIP'
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED
with ZipFile("payload/isolated.zip") as guest, ZipFile("build/probe-unsigned.apk", "a") as apk:
    for source in Path("isolated").glob("*.py"):
        assert guest.read(str(source)) == source.read_bytes(), source
    for entry in guest.namelist():
        assert entry.startswith(("isolated/", "lib/arm64-v8a/lib"))
        apk.writestr(entry, guest.read(entry), ZIP_STORED)
PYZIP
fi
zipalign -f 4 build/probe-unsigned.apk build/probe-aligned.apk
apksigner sign --ks artifacts/debug.keystore --ks-pass pass:android --key-pass pass:android --ks-key-alias probe --out artifacts/android-agent-m11-freehand-arm64.apk build/probe-aligned.apk
apksigner verify --verbose artifacts/android-agent-m11-freehand-arm64.apk
aapt dump badging artifacts/android-agent-m11-freehand-arm64.apk > results/apk-badging.txt
sha256sum artifacts/android-agent-m11-freehand-arm64.apk build/stage/lib/arm64-v8a/*.so > results/sha256.txt
