#!/usr/bin/env bash
# Фазовая сборка RELEASE (подписанный APK) на слабом хосте.
# Возобновление: START_PHASE=r8 bash run_build_rel.sh
set -u
cd /opt/workspace/android/JBVpnApp || exit 1
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME=/opt/android-sdk
GRADLE=/opt/gradle/gradle-8.11.1/bin/gradle
LOG=build_rel.log
START_PHASE="${START_PHASE:-manifest}"

BASE="-XX:CompressedClassSpaceSize=64m -XX:ReservedCodeCacheSize=24m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 \
-XX:-UsePerfData -XX:ActiveProcessorCount=1 -Xss512k -Dfile.encoding=UTF-8"
JVM_COMPILE="-Xmx512m -XX:MaxMetaspaceSize=288m -XX:MaxDirectMemorySize=16m $BASE"
JVM_R8="-Xmx760m -XX:MaxMetaspaceSize=192m -XX:MaxDirectMemorySize=64m -XX:SoftRefLRUPolicyMSPerMB=0 $BASE"
JVM_PKG="-Xmx896m -XX:MaxMetaspaceSize=256m -XX:MaxDirectMemorySize=192m $BASE"

PHASES=(
  "manifest|$JVM_COMPILE|:app:processReleaseManifest :app:processReleaseResources :app:generateReleaseBuildConfig"
  "compile|$JVM_COMPILE|:app:compileReleaseKotlin"
  "javac|$JVM_COMPILE|:app:compileReleaseJavaWithJavac"
  "r8|$JVM_R8|:app:minifyReleaseWithR8 :app:mergeReleaseJavaResource :app:mergeReleaseNativeLibs"
  "package|$JVM_PKG|:app:packageRelease"
  "assemble|$JVM_PKG|:app:assembleRelease"
)

skip=1; status=0
for entry in "${PHASES[@]}"; do
  IFS='|' read -r name jvm tasks <<< "$entry"
  if [ "$skip" = "1" ] && [ "$name" != "$START_PHASE" ]; then
    echo "=== PHASE $name SKIPPED (resume at $START_PHASE) ===" >> "$LOG"; continue
  fi
  skip=0
  echo "" >> "$LOG"; echo "=== PHASE $name : $tasks ===" >> "$LOG"
  # shellcheck disable=SC2086
  "$GRADLE" $tasks --no-daemon --console=plain -Dorg.gradle.jvmargs="$jvm" >> "$LOG" 2>&1
  status=$?
  echo "PHASE $name EXIT=$status $(date -Is)" >> "$LOG"
  if [ $status -ne 0 ]; then echo "PHASE $name FAILED (resume: START_PHASE=$name)" >> "$LOG"; break; fi
done
echo "EXIT=$status $(date -Is)" > build_rel.status
exit $status
