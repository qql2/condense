#!/bin/sh
# 把 Rust 内核编成 Android 的 .so（S12-3b）。
#
# 内核在另一个 worktree：~/code/condense-kernel（分支 kernel-unify）。
# 这里不复制内核源码，只调它的 cargo ndk —— 内核只有一份，这是迁移的前提。
set -e

KERNEL_DIR="${CONDENSE_KERNEL_DIR:-$HOME/code/condense-kernel}"
APP_JNI="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/30.0.16248370}"

[ -d "$KERNEL_DIR" ] || { echo "找不到内核目录：$KERNEL_DIR（设 CONDENSE_KERNEL_DIR）"; exit 1; }

cd "$KERNEL_DIR"
cargo ndk -t arm64-v8a -t x86_64 -o "$APP_JNI" build -p condense-android --release
echo "已生成："
ls -lh "$APP_JNI"/*/libcondense_android.so
