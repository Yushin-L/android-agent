#!/usr/bin/env bash
set -euo pipefail
cd /work/m21
android=/toolchain/android-35/android.jar
# All generated code and libraries live in the lab build, outside the app's source tree.
python3 - <<'PY'
import shutil
from pathlib import Path
if Path('build').exists():
    shutil.rmtree('build')
PY
python3 prepare.py --offline
mkdir -p build/{classes,tests,dex} ../artifacts
ks=../artifacts/m21-lab.keystore
if [ ! -e "$ks" ]; then
    keytool -genkeypair -keystore "$ks" -alias lab -storepass android -keypass android \
        -dname 'CN=Android Agent M21 local diagnostic' -keyalg RSA -keysize 2048 -validity 3650
fi
keytool -exportcert -keystore "$ks" -alias lab -storepass android -file build/lab.der
(cd .. && python3 prepare_markdown.py --check && python3 prepare_script.py --check)
python3 integrate.py
python3 -B tests/handoff.py
cp="$android:../downloads/markdown/*:../downloads/script/*:../downloads/m21/annotation.jar:build/deps/*"
javac --release 8 -encoding UTF-8 -cp "$cp" -d build/classes build/app/*.java build/vendor/*.java src/*.java
bash test-tools.sh "$cp" tests
jar cf build/compiled.jar -C build/classes .
java -Xmx1500m -cp /toolchain/r8.jar com.android.tools.r8.D8 --lib "$android" --min-api 31 \
    --output build/dex build/compiled.jar build/deps/*.jar ../downloads/markdown/*.jar ../downloads/script/*.jar
for code in 14 15; do
    sed -e "s/versionCode=\"1\"/versionCode=\"$code\"/" -e "s/0.1-m21/0.$code-m21/" AndroidManifest.xml > build/AndroidManifest.xml
    aapt package -f -M build/AndroidManifest.xml -S build/res -A build/assets -I /toolchain/android-11/android.jar -F build/plain.apk
    (cd build && zip -q -r plain.apk lib && cd dex && zip -q ../plain.apk classes*.dex)
    python3 integrate.py build/plain.apk
    zipalign -f 4 build/plain.apk build/aligned.apk
    apk=../artifacts/android-agent-m21-lab-$code.apk
    apksigner sign --ks "$ks" --ks-pass pass:android --ks-key-alias lab --out "$apk" build/aligned.apk
    apksigner verify --verbose "$apk"
    aapt dump badging "$apk" > build/badging
    grep -E '^(package:|launchable-activity:|native-code:)' build/badging
    sha256sum "$apk"
    python3 tests/package.py "$apk" "$code"
done
