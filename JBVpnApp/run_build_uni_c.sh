#!/usr/bin/env bash
set -u
cd /opt/workspace/android/JBVpnApp || exit 1
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME=/opt/android-sdk
GRADLE=/opt/gradle/gradle-8.11.1/bin/gradle
LOG=build_unic.log
JVM="-Xmx896m -XX:MaxMetaspaceSize=288m -XX:MaxDirectMemorySize=192m -XX:CompressedClassSpaceSize=64m -XX:ReservedCodeCacheSize=24m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -XX:ActiveProcessorCount=1 -Xss512k -Dfile.encoding=UTF-8"
echo "=== UNIVERSAL COMPRESSED START $(date -Is) ===" > "$LOG"
"$GRADLE" :app:assembleRelease -PcompressLibs=true --no-daemon --console=plain -Dorg.gradle.jvmargs="$JVM" >> "$LOG" 2>&1
echo "EXIT=$? $(date -Is)" | tee -a "$LOG" > build_unic.status
