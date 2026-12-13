#!/bin/bash
# 凝结 · 一键装到主力机
#
# 双击运行。做的事：编译**当前工作目录里的代码** → 装到手机。不会自动打开 App。
#
# S186：**不看分支、不切分支、不 pull**。脚本自己定位到它所在的仓库
# （`<repo>/android/scripts/` 往上两级），编出来的就是这一份工作区现在的代码——
# 含未提交改动。换分支、换 worktree、换电脑都不用改脚本。
# 以前这里写死 `cd $HOME/code/condense-android/android`，你在这个目录里改的代码
# 根本进不去包（编的是另一份 checkout），且看不出来。
#
# 版本号怎么推进（S61）：
#   versionCode = 分钟级时间戳 —— 每次构建都必然比上次大，覆盖安装不会被判成降级；
#   versionName = 0.1.<git 提交数>，工作区有未提交改动时带 `+`。
# 所以「每次修改之后版本都会往前」这件事是自动的，这个脚本不需要改任何文件。

ANDROID_DIR="$(cd "$(dirname "$0")/.." && pwd)" || exit 1
PROJ="$(cd "$ANDROID_DIR/.." && pwd)" || exit 1
cd "$ANDROID_DIR" || exit 1
source ./env.sh

COUNT="$(git -C "$PROJ" rev-list --count HEAD 2>/dev/null || echo '?')"
DIRTY="$(git -C "$PROJ" status --porcelain 2>/dev/null | head -1)"
BRANCH="$(git -C "$PROJ" rev-parse --abbrev-ref HEAD 2>/dev/null || echo '?')"
SHA="$(git -C "$PROJ" rev-parse --short HEAD 2>/dev/null || echo '?')"

echo "────────────────────────────────"
echo " 凝结 · 装到主力机"
echo " 源码：$PROJ"
echo " 分支：$BRANCH @ $SHA$([ -n "$DIRTY" ] && echo '  (+未提交改动)')"
echo " 代码版本：0.1.$COUNT$([ -n "$DIRTY" ] && echo '  (有未提交改动)')"
echo "────────────────────────────────"

# 1) 编内核（.so）
#
# **gradle 不认识 Rust**：Cargo workspace 和 Android 工程是两套构建，
# libcondense_android.so 只是躺在 jniLibs 里的一个文件。跳过这一步，装上去的就是
# 上次留下的旧内核——「代码明明改了，手机上还是老行为」最隐蔽的一种。
# 2026-12-03 实际踩到：这个 .so 停在 11-11，中间二十多天的内核改动全没进包。
echo ""
echo "▶ 编内核（Rust → .so）…"
if ! ./scripts/build-core-so.sh 2>&1 | grep -E "已生成|error\[|error:" ; then
    echo "✗ 内核编译失败（上面有报错）"
    read -n 1 -p "按任意键关闭…"; exit 1
fi
SO="app/src/main/jniLibs/arm64-v8a/libcondense_android.so"
[ -f "$SO" ] || { echo "✗ 没找到 $SO"; read -n 1 -p "按任意键关闭…"; exit 1; }
echo "  内核：$(date -r "$SO" '+%m-%d %H:%M')"

# 2) 编译
echo ""
echo "▶ 编译中…"
if ! "$GRADLE_BIN" :app:assembleDebug --offline 2>&1 | grep -E "^e: |BUILD (FAILED|SUCCESSFUL)" ; then
    echo "✗ 编译失败（上面有报错）"
    read -n 1 -p "按任意键关闭…"; exit 1
fi

APK="app/build/outputs/apk/debug/app-debug.apk"
[ -f "$APK" ] || { echo "✗ 没找到 $APK"; read -n 1 -p "按任意键关闭…"; exit 1; }

# 2.5) 先验签名（S221）
#
# 这一步存在的唯一理由：签名错了，构建**不会**报错，要等 adb 装到手机上才炸
# `INSTALL_FAILED_UPDATE_INCOMPATIBLE`——那时人已经在手机旁边等着了。
# 在这里停下来，能直接说出是哪条缝（signingConfig 被删 / keystore 被覆盖 / 手工重签）。
if ! ./scripts/check-signature.sh "$APK"; then
    echo "✗ 签名校验没过（上面写了原因）"
    read -n 1 -p "按任意键关闭…"; exit 1
fi

# 2) 找主力机：按型号认，不硬编码序列号（无线调试的端口每次都可能变）
# S210：默认装主力机；要给测试机装就带 CONDENSE_DEV=<serial>。
# 为什么要能指定：保活/冻结这类问题**只有特定机型才复现**，主力机（vivo 双冻结器）
# 和测试机（realme，实测不冻结）跑出来的结论完全不同，两个都得能装。
DEV="${CONDENSE_DEV:-}"
[[ -z "$DEV" ]] && DEV="$(adb devices -l | awk '/model:V2408A|model:PD2408/ {print $1; exit}')"
if [ -z "$DEV" ]; then
    # 主力机不在线时退回「唯一一台在线设备」：测试机也能用同一个脚本，
    # 省得为了换个机器去改脚本（多台在线就不猜，列出来让人自己决定）。
    ONLINE="$(adb devices | awk 'NR>1 && $2=="device" {print $1}')"
    if [ "$(printf '%s\n' "$ONLINE" | grep -c .)" = "1" ]; then
        DEV="$ONLINE"
        echo "  主力机不在，退回唯一在线设备：$DEV"
    fi
fi
if [ -z "$DEV" ]; then
    echo ""
    echo "✗ 没找到主力机（vivo PD2408 / V2408A）。当前连接的设备："
    adb devices -l | tail -n +2
    echo ""
    echo "  检查：手机和电脑在同一 Wi-Fi，无线调试开着。"
    read -n 1 -p "按任意键关闭…"; exit 1
fi
echo ""
echo "▶ 装机设备：$DEV"

# 3) 安装
# 直接取 adb 的退出码；此前用 `adb ... | tail -2`，管道退出码来自 tail，
# 导致安装失败仍继续往下走并误报成功。
INSTALL_LOG="$(adb -s "$DEV" install -r "$APK" 2>&1)"
INSTALL_RC=$?
printf '%s\n' "$INSTALL_LOG" | tail -2
if [ "$INSTALL_RC" -ne 0 ]; then
    if printf '%s' "$INSTALL_LOG" | grep -q "INSTALL_FAILED_UPDATE_INCOMPATIBLE"; then
        # 这是唯一一种「本地一切正确、手机上仍然装不上」的情况，必须说清楚，
        # 否则人只会看到一句英文，然后以为是代码或脚本坏了。
        echo ""
        echo "✗ 装不上：手机里那个包的签名，和这次编出来的不是同一个证书。"
        echo ""
        echo "  本地这一侧是对的（上面已验过：仓库固定证书）。不一致的是**手机上已装的那一版**——"
        echo "  它要么是换签名（S180，2026-12-06）之前装的，要么是在别的电脑/别的 AI 那边用"
        echo "  各机器自动生成的默认 debug 证书编的。Android 只允许「同包名 + 同证书」覆盖，"
        echo "  没有绕过办法。"
        echo ""
        echo "  两条路："
        echo "    A. 卸载一次，之后永远不再冲突（会删掉 App 私有数据！先确认手机上有没有要留的库）："
        echo "         adb -s $DEV uninstall com.qql2.condense"
        echo "         ./scripts/install-main.command"
        echo "    B. 先不卸，把手机上那版 APK 拉下来看看到底是哪份证书（诊断用，不改任何东西）："
        echo "         adb -s $DEV shell pm path com.qql2.condense"
        echo ""
        read -n 1 -p "按任意键关闭…"; exit 1
    fi
    echo "✗ 安装失败（可能是手机上没点「继续安装」，或签名不一致）"
    read -n 1 -p "按任意键关闭…"; exit 1
fi

VER="$(adb -s "$DEV" shell dumpsys package com.qql2.condense 2>/dev/null | grep versionName | head -1 | tr -d ' ')"
echo ""
echo "✓ 装好了（未自动打开 App）。"
echo "  实际装的版本：${VER:-（读不到，但安装成功）}"
echo ""
read -n 1 -p "按任意键关闭…"
