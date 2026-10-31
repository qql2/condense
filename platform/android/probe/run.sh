#!/bin/sh
# 宿主 JNI 探针（不需要 NDK、不需要模拟器）
#   1. 编 .dylib/.so  2. javac 探针  3. 加载并跑共享 fixture
set -e
cd "$(dirname "$0")/../../.."          # 仓库根

# 这台机器上 brew 装不进 JDK，JDK 是手动解压的；先找 PATH，再找 ~/.jdks
# 注意：macOS 自带 /usr/bin/javac 存根，`command -v` 会命中它，所以要看它能不能真跑
if ! javac -version >/dev/null 2>&1; then
  for j in "$HOME"/.jdks/*/Contents/Home; do
    [ -x "$j/bin/javac" ] && export JAVA_HOME="$j" && PATH="$j/bin:$PATH" && break
  done
fi
cargo build -p condense-android --release
LIB_DIR="$PWD/target/release"
OUT="$(mktemp -d)"
javac -d "$OUT" platform/android/probe/com/qql2/condense/core/*.java
exec java -Djava.library.path="$LIB_DIR" -cp "$OUT" com.qql2.condense.core.Probe core/tests/fixtures
