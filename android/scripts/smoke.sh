#!/usr/bin/env bash
# 一次跑完「改完必须自测」这件事（S69）。
#
# 起因：连着几次都是「编译通过 → 直接报完成」，然后用户在真机上碰到
#   · ⋯ 菜单弹到屏幕左上角
#   · 键盘弹起时抽屉底下多一条黑缝、导航栏被顶上来
#   · 点「查看历史」直接崩溃（嵌套滚动）
# 这些都不是编译能发现的，全是「装上、点一下」就能看见的。
#
# 用法：
#   android/scripts/smoke.sh              # 自动挑一台在线的设备
#   android/scripts/smoke.sh emulator-5554
#
# 它做四件事：
#   1. 单测（JVM）
#   2. 编译 debug 包
#   3. 装到设备并冷启动
#   4. 抓 FATAL、截图，把结论打出来
#
# 它**不**替代手点：交互类的改动还要照着下面的清单走一遍。
set -uo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ANDROID_DIR="$(dirname "$HERE")"
cd "$ANDROID_DIR" || exit 1

# shellcheck disable=SC1091
source ./env.sh

SERIAL="${1:-}"
if [ -z "$SERIAL" ]; then
  SERIAL="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
fi
if [ -z "$SERIAL" ]; then
  echo "✗ 没有在线的设备"
  exit 1
fi
echo "▶ 设备：$SERIAL"
adb -s "$SERIAL" shell getprop ro.product.model 2>/dev/null | sed 's/^/  /'

echo "▶ 1/4 单测…"
if ! "$GRADLE_BIN" :app:testDebugUnitTest --offline -q 2>&1 | tail -3; then
  echo "✗ 单测失败"
  exit 1
fi
echo "  ✓ 单测通过"

echo "▶ 2/4 编译…"
if ! "$GRADLE_BIN" assembleDebug --offline 2>&1 | grep -E "^e: |BUILD" | head -5; then
  echo "✗ 编译失败"
  exit 1
fi

APK="app/build/outputs/apk/debug/app-debug.apk"
[ -f "$APK" ] || { echo "✗ 没找到 $APK"; exit 1; }

echo "▶ 3/4 安装并启动…"
adb -s "$SERIAL" install -r "$APK" 2>&1 | tail -1
adb -s "$SERIAL" logcat -c
adb -s "$SERIAL" shell am force-stop com.qql2.condense
adb -s "$SERIAL" shell am start -n com.qql2.condense/.MainActivity >/dev/null 2>&1
sleep 10

echo "▶ 4/4 检查崩溃…"
FATAL="$(adb -s "$SERIAL" logcat -d 2>/dev/null | grep -c "FATAL EXCEPTION")"
SHOT="/tmp/condense-smoke.png"
adb -s "$SERIAL" exec-out screencap -p > "$SHOT" 2>/dev/null

echo
if [ "$FATAL" -gt 0 ]; then
  echo "✗ 启动后有 $FATAL 次 FATAL EXCEPTION："
  adb -s "$SERIAL" logcat -d 2>/dev/null | grep -A 12 "FATAL EXCEPTION" | head -16
  exit 1
fi
echo "✓ 无崩溃。截图：$SHOT"
echo
echo "还要手点的地方（编译和单测都发现不了）："
cat <<'EOF'
  · 键盘弹起：抽屉底是否紧贴键盘、底部导航是否收起、顶部是否被挖孔挡
  · 长文案 / 多行：要不要滚动、会不会把下面的按钮顶出屏幕
  · 每个弹菜单/抽屉的入口：点开位置对不对、能不能关、关了状态有没有回来
  · 写操作（入正文、删、改）：先用临时数据试，别拿用户真实库
EOF
