#!/bin/sh
# 把 Rust 内核编成 Android 的 .so（S12-3b）。
#
# 内核**就在本仓库里**（`core/` + `platform/android/`），从根目录的 Cargo workspace 编。
#
# S16 之前这里 cd 到另一个 worktree（`~/code/condense-kernel`，分支 kernel-unify）去编——
# 那是「内核没合进来」时期的权宜：两条分支在 git 里互不相识，App 里的内核却是那边 HEAD 的产物，
# 换台机器、换个人就不可复现。android-dev 合过 kernel-unify 之后，这条外部依赖必须删掉，
# 否则「两份内核源码、编译只用其中一份」那类问题会以另一种方式回来。
#
# 产物落在 android/app/src/main/jniLibs/{arm64-v8a,x86_64}/libcondense_android.so（已 gitignore）。
set -e

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
APP_JNI="$REPO_ROOT/android/app/src/main/jniLibs"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/30.0.16248370}"

cd "$REPO_ROOT"

# 先确认 workspace 里真有这个包：缺了它时 cargo ndk 的报错难懂得多
if ! cargo metadata --no-deps --format-version 1 2>/dev/null | grep -q '"name":"condense-android"'; then
  echo "当前仓库的 workspace 里没有 condense-android 包（platform/android）——内核没合进来？"
  exit 1
fi

cargo ndk -t arm64-v8a -t x86_64 -o "$APP_JNI" build -p condense-android --release
echo "已生成："
ls -lh "$APP_JNI"/*/libcondense_android.so
