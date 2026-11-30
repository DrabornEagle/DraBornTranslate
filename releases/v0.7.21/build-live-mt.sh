#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
set -euo pipefail

if [ "$#" != 4 ]; then
    echo "Usage: $0 LLAMA_CPP_SOURCE ANDROID_NDK ABI OUTPUT_DIRECTORY" >&2
    exit 2
fi

source_dir="$(cd "$1" && pwd)"
ndk_dir="$(cd "$2" && pwd)"
abi="$3"
mkdir -p "$4"
destination="$(cd "$4" && pwd)"
project="$(cd "$(dirname "$0")/../../app/src/main/cpp/live-mt" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cmake -S "$project" -B "$work" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ndk_dir/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-29 \
    -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DLLAMA_SOURCE_DIR="$source_dir"
cmake --build "$work" --target draborn_live_mt --parallel "${DRA_BUILD_JOBS:-6}"
mkdir -p "$destination/$abi"
strip="$(find "$ndk_dir/toolchains/llvm/prebuilt" -path '*/bin/llvm-strip' -print -quit)"
"$strip" --strip-unneeded -o "$destination/$abi/libdraborn_live_mt.so" "$work/libdraborn_live_mt.so"
