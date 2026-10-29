#!/bin/sh
# 把 PC 上的节点目录推进模拟器/真机里已安装的 App。
#
# 用法：
#   ./push-data.sh [节点目录] [包名]
#   ./push-data.sh                       # 默认用主仓库的 xreal-dev
#
# **推到哪**（自动判断，也可强制）：
#   - App 已经拿到「所有文件访问」权限并搬过家 → 推 `/sdcard/Documents/Condense/nodes`
#     （公共目录，微力同步读得到，`adb push` 直接写，不需要 run-as）；
#   - 否则 → 推 App 私有目录 `files/knowledge/nodes`（需要 `run-as`，debug 包才行）。
#
# 两个坑写在这里了，别再踩：
# 1. **COPYFILE_DISABLE=1**：macOS 的 tar 会把 xattr 打成 `._X.md`（AppleDouble）。
#    这些文件同样以 .md 结尾，推过去就变成「537 个节点 + 537 个解析失败」。
#    代码里已经会忽略 `._*` 并显示「忽略 N 个」，但别指望每台机器都是最新的包。
# 2. 私有目录普通 adb push 进不去，必须 `run-as <包名>`；所以那条路 App 必须是 debug 包。

set -e

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$SDK/platform-tools/adb"
DIR="${1:-$HOME/code/condense/data/repos/xreal-dev/nodes}"
PKG="${2:-com.qql2.condense}"

PUBLIC_ROOT="/sdcard/Documents/Condense"
PRIVATE_NODES="files/knowledge/nodes"

[ -d "$DIR" ] || { echo "节点目录不存在：$DIR"; exit 1; }
"$ADB" get-state > /dev/null 2>&1 || { echo "没有连接的设备/模拟器"; exit 1; }

echo "→ 打包 $DIR"
COPYFILE_DISABLE=1 tar cf /tmp/condense-nodes.tar -C "$DIR" .
echo "→ 推送到设备"
"$ADB" push /tmp/condense-nodes.tar /data/local/tmp/condense-nodes.tar > /dev/null

# 自动判断目标：公共目录已经在用（App 拿到权限后会建出来）就推那边。
# 这个判断依赖「Auth 之后 App 跑过一次迁移」，所以在 App 里授权完再跑这个脚本。
if "$ADB" shell "[ -d $PUBLIC_ROOT/nodes ] && echo yes" 2>/dev/null | grep -q yes; then
  TARGET="public"
else
  TARGET="private"
fi

if [ "$TARGET" = "public" ]; then
  echo "→ 解压到公共目录 $PUBLIC_ROOT/nodes（微力同步读得到这块）"
  # 先清空：单向同步的语义是「以 PC 为准」。
  # **删目录本身再重建**，不用 `nodes/*` 通配：通配漏掉的（中文名、无扩展名、隐藏文件）
  # 会变成「手机上有、PC 没有」的幽灵节点，基线对比时误报成「删除」。
  "$ADB" shell "rm -rf $PUBLIC_ROOT/nodes && mkdir -p $PUBLIC_ROOT/nodes"
  "$ADB" shell "cd $PUBLIC_ROOT/nodes && tar xf /data/local/tmp/condense-nodes.tar"
  COUNT=$("$ADB" shell "ls -a $PUBLIC_ROOT/nodes | wc -l" | tr -d '\r')

  GOALS="$(dirname "$DIR")/goals.json"
  if [ -f "$GOALS" ]; then
    "$ADB" push "$GOALS" "$PUBLIC_ROOT/goals.json" > /dev/null && echo "   已更新 goals.json"
  else
    echo "→ 没有 goals.json（跳过）"
  fi
else
  echo "→ 解压到 App 私有目录（这台设备还没授权公共目录，所以同步用不了）"
  "$ADB" shell run-as "$PKG" mkdir -p "$PRIVATE_NODES"
  "$ADB" shell "run-as $PKG sh -c 'rm -rf $PRIVATE_NODES && mkdir -p $PRIVATE_NODES'"
  "$ADB" shell "run-as $PKG sh -c 'cd $PRIVATE_NODES && tar xf /data/local/tmp/condense-nodes.tar'"
  COUNT=$("$ADB" shell "run-as $PKG sh -c 'ls -a $PRIVATE_NODES | wc -l'" | tr -d '\r')

  GOALS="$(dirname "$DIR")/goals.json"
  if [ -f "$GOALS" ]; then
    echo "→ 推送 goals.json"
    "$ADB" push "$GOALS" /data/local/tmp/condense-goals.json > /dev/null
    "$ADB" shell "run-as $PKG sh -c 'cp /data/local/tmp/condense-goals.json files/knowledge/goals.json'" \
      && echo "   已更新 goals.json" || echo "   goals.json 推送失败（App 会按没有目标处理）"
  else
    echo "→ 没有 goals.json（跳过）"
  fi
fi

"$ADB" shell rm -f /data/local/tmp/condense-nodes.tar

echo "→ 完成（$TARGET），目录内条目 $COUNT 个（含 . 与 ..）"
echo "   现在打开 App 点「重新读取」，或重新启动 App。"
