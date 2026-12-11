#!/bin/bash
# check_arm.sh MODEL.bin [TOKEN...]: builds tools/lm/lm_check.c with the app's runtime for this
# machine and for 64-bit ARM (the NDK's clang, static), runs the ARM build under qemu-aarch64
# with an older core (Cortex-A53: no dot product, so the plain kernel) and a newer one (Neoverse
# N1: dot product), and compares the checksums: the ARM kernels must give the same bits.
# Needs qemu-user and the NDK (ANDROID_NDK, or the newest under the SDK in local.properties).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
src=$here/../../app/src/main/cpp
model=$1; shift
tokens=${*:-1 504 3015 30608 563}
if [ -z "${ANDROID_NDK:-}" ]; then
  sdk=$(sed -n 's/^sdk.dir=//p' "$here/../../local.properties")
  ANDROID_NDK=$(ls -d "$sdk"/ndk/* | sort -V | tail -1)
fi
clang=$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang
out=$(mktemp -d)
cc -O3 -march=native -ffp-contract=off -I"$src" -o "$out/host" "$here/lm_check.c" "$src/lm.c" "$src/lm_dot.c" -lm
"$clang" -O2 -ffp-contract=off -static -I"$src" -c -o "$out/dot.o" -march=armv8.2-a+dotprod "$src/lm_dot.c"
"$clang" -O2 -ffp-contract=off -static -I"$src" -o "$out/arm" "$here/lm_check.c" "$src/lm.c" "$out/dot.o" -lm
echo "== x86 (plain)"; "$out/host" "$model" 1 $tokens
echo "== ARM, Cortex-A53 (no dot product)"; qemu-aarch64 -cpu cortex-a53 "$out/arm" "$model" 0 $tokens
echo "== ARM, Neoverse N1, plain"; qemu-aarch64 -cpu neoverse-n1 "$out/arm" "$model" 1 $tokens
echo "== ARM, Neoverse N1, dot product"; qemu-aarch64 -cpu neoverse-n1 "$out/arm" "$model" 0 $tokens
rm -r "$out"
