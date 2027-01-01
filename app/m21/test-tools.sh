#!/usr/bin/env bash
# Run the same fixtures against the actual classes for each APK.
set -euo pipefail
cp=$1
tests=$2
out=$(mktemp -d build/chrome-tests-XXXXXXXX)
trap 'rm -rf "$out"' EXIT
javac --release 8 -encoding UTF-8 -cp "build/classes:$cp" -d "$out" "$tests"/*.java
java -cp "$out:build/classes:$cp" io.github.muntashirakon.adb.LinkTest
java -cp "$out:build/classes:$cp" dev.androidagent.lab.LinkFailureTest
java -cp "$out:build/classes:$cp" dev.androidagent.lab.DisplayProtocolTest
java -cp "$out:build/classes:$cp" dev.androidagent.lab.ScreenGateTest
java -cp "$out:build/classes:/toolchain/json.jar:$cp" dev.androidagent.lab.StepTest
java -cp "$out:build/classes:/toolchain/json.jar:$cp" dev.androidagent.probe.ForegroundTest
keytool -genkeypair -keystore "$out/test.p12" -storetype PKCS12 -alias test -storepass fixture \
    -dname 'CN=M21 TLS test' -keyalg RSA -keysize 2048 -validity 1
java -cp "$out:build/classes:$cp" io.github.muntashirakon.adb.TlsTest "$out/test.p12"
