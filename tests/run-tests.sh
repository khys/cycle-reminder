#!/bin/bash
# CycleLogic の JVM テスト (Android SDK 不要、JDK のみ)
set -e
cd "$(dirname "$0")/.."
TC="${ANDROID_TOOLCHAIN:-$HOME/workspace/android-toolchain}"
if [ -z "$JAVA_HOME" ] && [ -x "$TC/jdk/bin/javac" ]; then
  export JAVA_HOME="$TC/jdk"
fi
if [ -n "$JAVA_HOME" ]; then
  PATH="$JAVA_HOME/bin:$PATH"
fi
OUT=tests/build; rm -rf "$OUT"; mkdir -p "$OUT"
javac -encoding UTF-8 -d "$OUT" app/src/main/java/io/github/khys/cyclereminder/CycleLogic.java tests/CycleLogicTest.java
java -cp "$OUT" CycleLogicTest

# ReportSender の純ロジック (android.jar に対してコンパイル、JVM 実行)
AJAR="$TC/sdk/platforms/android-36/android.jar"
javac -encoding UTF-8 -cp "$AJAR:$OUT" -d "$OUT" \
  app/src/main/java/io/github/khys/cyclereminder/ReportLog.java \
  app/src/main/java/io/github/khys/cyclereminder/ReportSender.java \
  tests/ReportSenderTest.java
java -cp "$OUT:$AJAR" ReportSenderTest
