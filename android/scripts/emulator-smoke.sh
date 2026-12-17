#!/usr/bin/env bash
# 云端安卓冒烟：装包 → 启动 → 截图 → 抓日志 → 崩溃就非零退出。
#
# 为什么独立成文件而不是写在 workflow 的 script 里：
# android-emulator-runner 用 /usr/bin/sh（dash）执行那段脚本，多行 if 块会被
# 拆断，首跑就吃到 `Syntax error: end of file unexpected (expecting "fi")`。
# 落成 .sh 用 bash 跑，既能本地复跑，也不用为了迁就 dash 把脚本挤成一行。
#
# 用法：emulator-smoke.sh [apk 路径] [产物目录]
#   两个参数都可省。省了按仓库根自动找，因为 workflow 那边传参要跨行，
#   而 android-emulator-runner 会把续行符当字面量（第三跑实录：
#   `=== 安装 \ ===`，反斜杠被当成了 apk 路径）。
set -euo pipefail

PKG=com.qql2.condense
ACTIVITY="$PKG/.MainActivity"

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"

if [ "$#" -ge 1 ] && [ -n "$1" ]; then
  APK="$1"
else
  APK=""
  for candidate in "$ROOT/android/app/build/outputs/apk/debug/app-debug.apk" \
                   "app/build/outputs/apk/debug/app-debug.apk"; do
    if [ -f "$candidate" ]; then APK="$candidate"; break; fi
  done
  if [ -z "$APK" ]; then
    echo "::error::找不到 debug APK，先跑 ./gradlew :app:assembleDebug" >&2
    exit 1
  fi
fi

OUT="${2:-$ROOT/artifacts}"

mkdir -p "$OUT"

say() { printf '\n=== %s ===\n' "$*"; }

say "设备状态"
adb devices -l
adb wait-for-device
# emulator-runner 已经等过 boot，这里再确认一次，避免"起来了但还没到 launcher"
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
adb shell wm size || true

say "安装 $APK"
adb logcat -c || true
adb install -r "$APK"

say "启动 $ACTIVITY"
# -W 等启动返回；个别机型上 am start 会返回非零但其实起来了，退化用 monkey 兜一次
if ! adb shell am start -W -n "$ACTIVITY"; then
  echo "am start 失败，改用 monkey 走 LAUNCHER 入口"
  adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1
fi

# 软渲染（swiftshader）下面板很慢，SystemUI 会时不时 ANR 弹一个
# "System UI isn't responding"，正好糊在截图中央。关掉它比等它自己消失快。
dismiss_anr() {
  local focus
  focus="$(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus || true)"
  case "$focus" in
    *"not responding"*|*"Application Not Responding"*)
      echo "点掉系统 ANR 弹窗：$focus"
      adb shell input keyevent KEYCODE_BACK || true
      sleep 2
      ;;
  esac
}

say "等应用拿到焦点"
# 光 sleep 不可靠：截图常常拍在 SystemUI 还压着的时候。
for i in $(seq 1 12); do
  focus="$(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus || true)"
  case "$focus" in
    *"$PKG"*) echo "焦点已在应用：$focus"; break ;;
    *) dismiss_anr ;;
  esac
  sleep 3
done

# 等首帧、字体、初始数据加载稳定
sleep 10

say "截图 1：首屏"
dismiss_anr
adb exec-out screencap -p > "$OUT/screenshot-01-home.png"

# 换一屏再截：只截首屏会漏掉只在其它页面崩的路径。
# 坐标按 pixel_6（1080x2400）底部导航估的，点不中也不致命。
adb shell input tap 540 2200 || true
sleep 8
dismiss_anr
adb exec-out screencap -p > "$OUT/screenshot-02-tab.png"

say "抓 logcat"
adb logcat -d -v threadtime > "$OUT/logcat.txt" || true

say "判死刑"
CRASH=0
if grep -E "FATAL EXCEPTION" "$OUT/logcat.txt"; then
  echo "::error::应用崩溃，崩溃栈见 artifacts/logcat.txt"
  # 只把本进程的栈贴出来，别让系统进程的噪声淹掉重点
  grep -A 40 "FATAL EXCEPTION" "$OUT/logcat.txt" | tail -60 || true
  CRASH=1
fi

# 进程还活着才算真起来过：有些启动失败不抛 FATAL，只是悄悄退出
if ! adb shell pidof "$PKG"; then
  echo "::error::进程 $PKG 不存在，应用未能保持运行"
  CRASH=1
fi

# 降级路径的痕迹：没有 native 内核时 CoreBridge 会 runCatching 吞掉
# UnsatisfiedLinkError。不当失败，但要让人看见——冒烟图只能证明界面能画。
grep -c "UnsatisfiedLinkError" "$OUT/logcat.txt" 2>/dev/null \
  && echo "::warning::日志里有 UnsatisfiedLinkError（缺 native 内核，符合未编 .so 的预期）" || true

if [ "$CRASH" -ne 0 ]; then
  exit 1
fi

say "冒烟通过"
ls -l "$OUT"
