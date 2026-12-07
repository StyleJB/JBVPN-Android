#!/usr/bin/env bash
# Сборка нативного guard-модуля (libjbguard.so) двумя ABI.
# Отдельный скрипт, а не externalNativeBuild: полный контроль над флагами,
# никакой зависимости от CMake-версии в SDK и быстрая пересборка (секунды).
set -eu
cd "$(dirname "$0")"

SDK=${ANDROID_HOME:-/opt/android-sdk}
NDK=$(ls -d "$SDK"/ndk/* | sort -V | tail -1)
HOST=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
SRC="app/src/main/cpp/jbg_guard.c app/src/main/cpp/jbg_sha256.c"
CFLAGS="-O2 -fPIC -fvisibility=hidden -fno-exceptions -ffunction-sections -fdata-sections -Wall -Wextra -Wno-unused-parameter -Wno-sign-compare"

build() { # $1=prefix $2=outdir
    out=app/src/main/jniLibs/$2/libjbguard.so
    mkdir -p "app/src/main/jniLibs/$2"
    "$HOST/$1-clang" $CFLAGS -shared -o "$out" $SRC \
        -Wl,--gc-sections -Wl,-s -Wl,--hash-style=both
    echo "$out $(stat -c%s "$out") bytes"
}

build aarch64-linux-android26 arm64-v8a
build armv7a-linux-androideabi26 armeabi-v7a
