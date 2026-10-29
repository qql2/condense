#!/bin/sh
# 把 PC 上的节点目录推进模拟器/真机里已安装的 App（仅 debug 包，靠 run-as 进私有目录）。
#
# 用法：
#   ./push-data.sh [节点目录] [包名]
#   ./push-data.sh                       # 默认用主仓库的 xreal-dev
#
# 两个坑写在这里了，别再踩：
# 1. **COPYFILE_DISABLE=1**：macOS 的 tar 会把 xattr 打成 `._X.md`（AppleDouble）。
#    这些文件同样以 .md 结尾，推过去就变成「537 个节点 + 537 个解析失败」。
#    代码里已经会忽略 `._*` 并显示「忽略 N 个」，但别指望每台机器都是最新的包。
# 2. 目标目录是 **App 私有目录**，普通 adb push 进不去，必须 `run-as <包名>`。
#    所以 App 必须是 debuggable 的（debug 包即可）。

set -e

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$SDK/platform-tools/adb"
DIR="${1:-$HOME/code/condense/data/repos/xreal-dev/nodes}"
PKG="${2:-com.qql2.condense}"

[ -d "$DIR" ] || { echo "节点目录不存在：$DIR"; exit 1; }
"$ADB" get-state > /dev/null 2>&1 || { echo "没有连接的设备/模拟器"; exit 1; }

echo "→ 打包 $DIR"
COPYFILE_DISABLE=1 tar cf /tmp/condense-nodes.tar -C "$DIR" .
echo "→ 推送到设备"
"$ADB" push /tmp/condense-nodes.tar /data/local/tmp/condense-nodes.tar > /dev/null

echo "→ 解压到 App 私有目录"
"$ADB" shell run-as "$PKG" mkdir -p files/knowledge/nodes
# 先清空：否则删掉的节点会留在手机里（单向同步的语义是「以 PC 为准」）。
# **删目录本身再重建**，不用 `nodes/*` 通配：通配漏掉的（中文名、无扩展名、隐藏文件）
# 会变成「手机上有、PC 没有」的幽灵节点，基线对比时误报成「删除」。
"$ADB" shell "run-as $PKG sh -c 'rm -rf files/knowledge/nodes && mkdir -p files/knowledge/nodes'"
"$ADB" shell "run-as $PKG sh -c 'cd files/knowledge/nodes && tar xf /data/local/tmp/condense-nodes.tar'"

# goals.json（学习目标）：与 nodes 同级。手机端只读它，用来做「只看目标」的复习收敛。
# 没有这个文件不是错误（App 侧按「没有目标」处理），所以推失败只提示不中断。
GOALS="$(dirname "$DIR")/goals.json"
if [ -f "$GOALS" ]; then
  echo "→ 推送 goals.json"
  "$ADB" push "$GOALS" /data/local/tmp/condense-goals.json > /dev/null
  "$ADB" shell "run-as $PKG sh -c 'cp /data/local/tmp/condense-goals.json files/knowledge/goals.json'" \
    && echo "   已更新 goals.json" || echo "   goals.json 推送失败（App 会按没有目标处理）"
else
  echo "→ 没有 goals.json（跳过）"
fi

COUNT=$("$ADB" shell "run-as $PKG sh -c 'ls -a files/knowledge/nodes | wc -l'" | tr -d '\r')
echo "→ 完成，目录内条目 $COUNT 个（含 . 与 ..）"
echo "   现在打开 App 点「重新读取」，或重新启动 App。"
