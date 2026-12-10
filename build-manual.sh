#!/bin/bash
# Gradleを使わず Android SDK build-tools だけで APK を作るスクリプト
set -e
cd "$(dirname "$0")"
TC="${ANDROID_TOOLCHAIN:-$HOME/workspace/android-toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TC/jdk}"
BT="$TC/sdk/build-tools/34.0.0"
AJAR="$TC/sdk/platforms/android-34/android.jar"
PATH="$JAVA_HOME/bin:$BT:$PATH"
OUT=build-manual; rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/6] aapt2 compile"
aapt2 compile --dir app/src/main/res -o "$OUT/res.zip"
echo "[2/6] aapt2 link"
aapt2 link -o "$OUT/unsigned.apk" -I "$AJAR" --manifest app/src/main/AndroidManifest.xml \
  --java "$OUT/gen" --min-sdk-version 24 --target-sdk-version 34 --version-code 6 --version-name 1.5 "$OUT/res.zip"
echo "[3/6] javac"
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -cp "$AJAR" -d "$OUT/classes" @"$OUT/sources.txt" 2>/dev/null || \
javac -encoding UTF-8 -cp "$AJAR" -d "$OUT/classes" @"$OUT/sources.txt"
echo "[4/6] d8"
d8 --lib "$AJAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
echo "[5/6] package + zipalign"
cp "$OUT/unsigned.apk" "$OUT/withdex.apk"
(cd "$OUT/dex" && zip -q "../withdex.apk" classes.dex)
zipalign -f 4 "$OUT/withdex.apk" "$OUT/aligned.apk"
echo "[6/6] sign"
# 署名鍵は環境変数で差し替え可能。未指定なら ./debug.keystore (無ければ生成) を使う。
#   KEYSTORE=/path/to.keystore KEY_ALIAS=alias KEYSTORE_PASSWORD_FILE=/path/to/password-file
# 鍵を変えると上書きインストールできなくなるため、配布用は常に同じ鍵を使うこと。
KS="${KEYSTORE:-./debug.keystore}"
ALIAS="${KEY_ALIAS:-androiddebugkey}"
if [ -n "${KEYSTORE_PASSWORD_FILE:-}" ]; then
  KS_PASS="$(cat "$KEYSTORE_PASSWORD_FILE")"
else
  KS_PASS="android"
fi
if [ "$KS" = "./debug.keystore" ] && [ ! -f ./debug.keystore ]; then
  keytool -genkeypair -keystore ./debug.keystore -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" 2>/dev/null
fi
apksigner sign --ks "$KS" --ks-key-alias "$ALIAS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out CycleReminder.apk "$OUT/aligned.apk"
apksigner verify --print-certs CycleReminder.apk | head -3
ls -la CycleReminder.apk
