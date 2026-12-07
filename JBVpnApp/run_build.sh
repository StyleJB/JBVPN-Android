#!/usr/bin/env bash
# Фазовая сборка на хосте с жёстким лимитом RAM (~600-650 МБ на build-JVM).
#
# Зачем по фазам: один длинный JVM копит metaspace (AGP+Kotlin+D8) и упирается
# в commit-бюджет хоста -> OOM-killer. Каждая фаза — отдельный свежий JVM со
# своим heap/metaspace/direct, поэтому пик = максимум по фазе, а не сумма.
# Возобновление: START_PHASE=dex-ext bash run_build.sh  (пропустит пройденные).
#
# Роли памяти (выяснено по логам):
#   * Kotlin-компиляция — нужен metaspace (классы Compose/AGP);
#   * D8 mergeExtDexDebug — нужен Java heap И прямые буферы (mmap dex-архивов);
#   * -XX:ActiveProcessorCount=1 — потоки не плодятся, пик ниже.
set -u
cd /opt/workspace/android/JBVpnApp || exit 1
export JAVA_HOME=/opt/jdk
GRADLE=/opt/gradle/gradle-8.11.1/bin/gradle
LOG=build.log
START_PHASE="${START_PHASE:-compile}"

BASE="-XX:CompressedClassSpaceSize=64m -XX:ReservedCodeCacheSize=24m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 \
-XX:-UsePerfData -XX:ActiveProcessorCount=1 -Xss512k -Dfile.encoding=UTF-8"
JVM_COMPILE="-Xmx512m -XX:MaxMetaspaceSize=288m -XX:CompressedClassSpaceSize=48m -XX:ReservedCodeCacheSize=24m -XX:MaxDirectMemorySize=16m $BASE"
JVM_DEX="-Xmx448m -XX:MaxMetaspaceSize=128m -XX:MaxDirectMemorySize=192m -XX:SoftRefLRUPolicyMSPerMB=0 $BASE"

# Монитор памяти: раз в 5 с free + RSS наших JVM.
(
  for i in $(seq 1 1200); do
    printf '%s ' "$(date +%H:%M:%S)"
    free -m | awk '/^Mem:/{printf "used=%sMB avail=%sMB ", $3, $7}'
    awk '/^CommitLimit/{cl=$2} /^Committed_AS/{ca=$2} END{printf "CL=%dMB CAS=%dMB ", cl/1024, ca/1024}' /proc/meminfo
    ps -eo rss,pid,comm | awk '/[j]ava/{printf "java(pid=%s,rss=%sMB) ", $2, int($1/1024)}'
    echo
    sleep 5
  done
) > mem.log 2>&1 &
MON=$!

: > "$LOG"
echo "START $(date -Is) start_phase=$START_PHASE" > build.status

PHASES=(
  "manifest|$JVM_COMPILE|:app:processDebugManifest :app:processDebugResources :app:generateDebugBuildConfig"
  "compile|$JVM_COMPILE|:app:compileDebugKotlin"
  "javac|$JVM_COMPILE|:app:compileDebugJavaWithJavac"
  "dex-app|$JVM_DEX|:app:dexBuilderDebug :app:mergeDebugGlobalSynthetics :app:mergeDebugJavaResource :app:processDebugJavaRes"
  "dex-ext|$JVM_DEX|:app:mergeExtDexDebug"
  "dex-merge-proj|$JVM_DEX|:app:mergeProjectDexDebug :app:mergeDebugNativeDebugMetadata"
  "dex-merge-lib|$JVM_DEX|:app:mergeLibDexDebug"
  "package|$JVM_DEX|:app:packageDebug"
  "assemble|$JVM_DEX|:app:assembleDebug"
)

skip=1
status=0
for entry in "${PHASES[@]}"; do
  IFS='|' read -r name jvm tasks <<< "$entry"
  if [ "$skip" = "1" ] && [ "$name" != "$START_PHASE" ]; then
    echo "=== PHASE $name SKIPPED (resume at $START_PHASE) ===" >> "$LOG"
    continue
  fi
  skip=0
  echo "" >> "$LOG"
  echo "=== PHASE $name : $tasks ===" >> "$LOG"
  # shellcheck disable=SC2086
  "$GRADLE" $tasks --no-daemon --console=plain \
      -Dorg.gradle.jvmargs="$jvm" >> "$LOG" 2>&1
  status=$?
  echo "PHASE $name EXIT=$status $(date -Is)" >> "$LOG"
  if [ $status -ne 0 ]; then
    echo "PHASE $name FAILED — останавливаюсь (возобновить: START_PHASE=$name)" >> "$LOG"
    break
  fi
done

kill $MON 2>/dev/null
echo "EXIT=$status $(date -Is)" >> build.status
exit $status
