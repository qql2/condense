#!/bin/bash
# 校验 APK 的签名证书是不是仓库里固定的那一份（S221）。
#
# 为什么要有这一步：
# `signingConfigs.devFixed` 只是「本该如此」，不是「一定如此」。签名会从三条缝里溜走：
#   1. 有人把 buildTypes 里的 signingConfig 删了 → Gradle 静默退回默认 debug 证书
#      （`~/.android/debug.keystore`，**每台机器各自生成**，跨机器必然不一致）；
#   2. 有人用 `git checkout` / 别的分支覆盖了 `keystore/condense-debug.jks`；
#   3. 有人手工 `apksigner sign` 过一遍包。
# 这三种情况构建都不会报错，要等到装机时才炸成
# `INSTALL_FAILED_UPDATE_INCOMPATIBLE`——而那时现场已经是一台装着旧证书包的手机。
#
# 所以：装机链路上先比对指纹，指纹不对就**在安装之前**停下，并指出是哪条缝。
#
# 期望值从 keystore 推导，不写死在两个地方：keystore 换了，这里跟着换一次即可。

set -u

APK="${1:?用法: check-signature.sh <apk 路径>}"
ANDROID_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PROJ="$(cd "$ANDROID_DIR/.." && pwd)"
KS="$ANDROID_DIR/keystore/condense-debug.jks"

[ -f "$APK" ] || { echo "✗ 没有这个 APK：$APK"; exit 1; }
[ -f "$KS" ] || {
    echo "✗ 缺 keystore：$KS"
    echo "  这份证书是进版本管理的，本地没有通常是 clone/pull 被 .gitignore 或 sparse-checkout 挡了："
    echo "    git -C \"$PROJ\" checkout -- android/keystore/condense-debug.jks"
    exit 1
}

# shellcheck disable=SC1091
source "$ANDROID_DIR/env.sh" >/dev/null 2>&1

BT="$(ls -d "$ANDROID_HOME/build-tools/"* 2>/dev/null | tail -1)"

# apksigner 的形态跟着平台走：macOS/Linux 给的是无扩展名的可执行脚本，Windows 只给
# apksigner.bat，而 NTFS 上没有执行位——`[ -x ]` 对两者都可能为假。所以挑「文件在不在」，
# 不挑执行位，否则同一份 SDK 换个系统就变成「找不到 apksigner」。
APKSIGNER=""
if [ -n "$BT" ]; then
    if [ -x "$BT/apksigner" ]; then
        APKSIGNER="$BT/apksigner"
    elif [ -f "$BT/apksigner.bat" ]; then
        APKSIGNER="$BT/apksigner.bat"
    fi
fi
[ -n "$APKSIGNER" ] || {
    echo "✗ 找不到 apksigner（$ANDROID_HOME/build-tools/*/apksigner 或 apksigner.bat）"
    exit 1
}

# 期望指纹：直接问 keystore，避免两处维护
EXPECT="$("$JAVA_HOME/bin/keytool" -list -v -keystore "$KS" -storepass condense-debug 2>/dev/null \
    | awk '/SHA256:/ {print tolower($2); exit}' | tr -d ':')"
[ -n "$EXPECT" ] || { echo "✗ 读不出 keystore 里的证书指纹（${KS}）"; exit 1; }

GOT="$("$APKSIGNER" verify --print-certs "$APK" 2>/dev/null \
    | awk '/SHA-256 digest/ {print tolower($NF); exit}')"
[ -n "$GOT" ] || { echo "✗ 这个 APK 没有 v2/v3 签名：$APK"; exit 1; }

if [ "$GOT" != "$EXPECT" ]; then
    echo "✗ 签名不对：这个包不是仓库里那份证书签的"
    echo "    期望 ${EXPECT}（keystore/condense-debug.jks）"
    echo "    实际 $GOT"
    echo ""
    echo "  常见原因，按可能性排："
    echo "    1. buildTypes 里 debug/release 的 signingConfig 被删了 → Gradle 退回默认 debug 证书"
    echo "    2. keystore/condense-debug.jks 被别的分支或 git checkout 覆盖了"
    echo "    3. 包被手工 apksigner sign 过"
    echo "  这种包装到已有安装上一定失败，所以现在停下，不浪费一次装机。"
    exit 1
fi

echo "  签名：${GOT:0:16}… ✓（仓库固定证书）"
