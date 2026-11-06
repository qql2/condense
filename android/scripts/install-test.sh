#!/usr/bin/env bash
# 收尾即装：把最新 debug APK 装到测试机（Realme RMX3357）。
#
# 为什么要单独一个脚本（S88）：
# 纪律早在 S82 就写在 task_plan.md 第 43 行，但 S86 / S87 两轮都只装了模拟器——
# 原因是那条纪律在文档里，而收尾时手上没有一条"一条命令就能执行它"的东西，
# 全靠记得。把纪律变成一个命令，比再写一遍纪律有用。
#
# 用法：
#   android/scripts/install-test.sh            # 自动找 RMX3357
#   android/scripts/install-test.sh <serial>   # 手动指定（仍会核对型号）
#
# 它**只做安装**：不 am start、不 input、不改系统设置（沿用「说了安装就只安装」）。
set -uo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ANDROID_DIR="$(dirname "$HERE")"
cd "$ANDROID_DIR" || exit 1

# shellcheck disable=SC1091
source ./env.sh

WANT_MODEL="RMX3357"

find_serial() {
  if [ -n "${1:-}" ]; then echo "$1"; return; fi
  for s in $(adb devices | awk 'NR>1 && $2=="device" {print $1}'); do
    m="$(adb -s "$s" shell getprop ro.product.model 2>/dev/null | tr -d '\r')"
    if [ "$m" = "$WANT_MODEL" ]; then echo "$s"; return; fi
  done
}

SERIAL="$(find_serial "${1:-}")"
if [ -z "$SERIAL" ]; then
  echo "✗ 没找到 ${WANT_MODEL}（无线调试断了？先 adb connect）"
  adb devices | sed 's/^/  /'
  exit 1
fi

MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model 2>/dev/null | tr -d '\r')"
if [ "$MODEL" != "$WANT_MODEL" ]; then
  echo "✗ ${SERIAL} 是 ${MODEL}，不是 ${WANT_MODEL} —— 不装，避免装错到主力机"
  exit 1
fi

APK="app/build/outputs/apk/debug/app-debug.apk"
[ -f "$APK" ] || { echo "✗ 没有 ${APK}，先 assembleDebug"; exit 1; }

echo "▶ 测试机：${SERIAL}（${MODEL}）"
echo "▶ 安装 $(ls -lh "${APK}" | awk '{print $5}') · $(date -r "${APK}" '+%H:%M') 的包…"
adb -s "$SERIAL" install -r "$APK" 2>&1 | tail -1
VER="$(adb -s "$SERIAL" shell dumpsys package com.qql2.condense 2>/dev/null | grep versionName | head -1 | tr -d '\r ' | cut -d= -f2)"
echo "✓ 已装：versionName=${VER}（只安装，未启动未点击）"
