#!/bin/bash
# 機械的ガード（影・insets・プレビュー存在・版数同期・マニフェスト）
# ＋ CycleLogic / ReportSender の JVM テスト
# (ReportSender は android.jar に対してコンパイルする)
set -e
cd "$(dirname "$0")/.."
bash tests/check-flat-buttons.sh
bash tests/check-compose-insets.sh
bash tests/check-screen-previews.sh
# 版数同期: README 見出しと app/build.gradle が一致すること
V_GRADLE="$(grep -o 'versionName "[^"]*"' app/build.gradle | cut -d'"' -f2)"
V_README="$(grep -o '^# 周期リマインダー (v[^)]*)' README.md | sed 's/.*(v//;s/)//')"
if [ "$V_GRADLE" != "$V_README" ]; then
  echo "VERSION MISMATCH: gradle=$V_GRADLE README=$V_README" >&2
  exit 1
fi
echo "version stamps in sync: $V_GRADLE"
# マニフェストのコンポーネントは完全修飾であること
if grep -E 'android:name="\.' app/src/main/AndroidManifest.xml; then
  echo "RELATIVE COMPONENT NAME IN MANIFEST" >&2
  exit 1
fi
echo "manifest components fully qualified"
TC="${ANDROID_TOOLCHAIN:-$HOME/workspace/android-toolchain}"
if [ -z "$JAVA_HOME" ] && [ -x "$TC/jdk/bin/javac" ]; then
  export JAVA_HOME="$TC/jdk"
fi
if [ -n "$JAVA_HOME" ]; then
  PATH="$JAVA_HOME/bin:$PATH"
fi
OUT=tests/build; rm -rf "$OUT"; mkdir -p "$OUT"
javac -encoding UTF-8 -d "$OUT" \
  app/src/main/java/io/github/khys/cyclereminder/CycleLogic.java \
  tests/CycleLogicTest.java
java -cp "$OUT" CycleLogicTest

# ReportSender の純ロジック (android.jar に対してコンパイル、JVM 実行)
AJAR="$TC/sdk/platforms/android-36/android.jar"
javac -encoding UTF-8 -cp "$AJAR:$OUT" -d "$OUT" \
  app/src/main/java/io/github/khys/cyclereminder/ReportLog.java \
  app/src/main/java/io/github/khys/cyclereminder/ReportSender.java \
  tests/ReportSenderTest.java
java -cp "$OUT:$AJAR" ReportSenderTest
