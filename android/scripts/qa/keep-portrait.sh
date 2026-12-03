#!/bin/sh
# 测试机保持竖屏（S166f）。
#
# 用户两次要求：调试他的手机时不许关掉竖屏锁定、不许开自动旋转。
# 这不是「顺手恢复一下」，而是调试的前提——脑图的布局、截图坐标、
# 手势判据全按竖屏 1080×2400 设计，转一次屏整套验证就失效了。
#
# 为什么不用 `settings put system accelerometer_rotation 0`：
# 这台 RMX3357 的 shell 没有 WRITE_SETTINGS，会直接抛 SecurityException。
# 官方口子是 `wm user-rotation lock 0`（它会把 accelerometer_rotation 一并置 0）。
#
# **不要用 `monkey -p <pkg> -c LAUNCHER 1` 启动 App**（2026-12-03 实测）：
# 这台机上的 monkey 会把 `accelerometer_rotation` 置成 1（自动旋转打开），
# 而 `am start -n <pkg>/.MainActivity` 不会。用户两次发现「自动旋转被打开了」，
# 元凶就是 monkey。
#
# 用法：android/scripts/qa/keep-portrait.sh [serial]
set -e

ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
SERIAL="${1:-}"

if [ -n "$SERIAL" ]; then
  A="$ADB -s $SERIAL"
else
  A="$ADB"
fi

echo "改之前："
$A shell "settings get system accelerometer_rotation; settings get system user_rotation"

$A shell "wm user-rotation lock 0" >/dev/null 2>&1 || true

echo "改之后："
$A shell "settings get system accelerometer_rotation; settings get system user_rotation"
ORI=$($A shell dumpsys display | grep -m1 mCurrentOrientation | tr -dc '0-9')
echo "orientation=$ORI (0 = portrait)"

# 0/0 才算锁定竖屏：accelerometer_rotation=0 关自动旋转，user_rotation=0 竖屏
ACC=$($A shell settings get system accelerometer_rotation | tr -d '\r')
ROT=$($A shell settings get system user_rotation | tr -d '\r')
if [ "$ACC" != "0" ] || [ "$ROT" != "0" ]; then
  echo "失败：竖屏没锁住（accelerometer_rotation=$ACC user_rotation=$ROT）" >&2
  exit 1
fi
echo "OK：竖屏锁定"
