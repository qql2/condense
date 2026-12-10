#!/bin/zsh
# 后台存活探针（S210）
#
# 用途：验证「切后台之后提取到底还在不在跑」，不靠猜，靠三路可观测信号：
#   1. 通知栏那条进行中通知的文案——每 5 秒最多刷一次，字数在涨 = 还在跑；
#   2. am_app_frozen / am_app_unfrozen 事件——被冻了几次、被什么叫醒；
#   3. 进程 oom_adj——是否还留在前台/可感知档位。
#
# 为什么必须看第 1 路：这正是用户在手机上唯一能看到的东西。
# 如果通知停住了但进程还活着，那是「界面骗了人」；反过来进程被冻但通知文案还在涨，
# 那是「采样本身错了」。三路一起看才能分清。
#
# 用法：
#   ./bg-freeze-probe.sh <serial> [分钟数，默认 12]
#
# 前置：手机上先点开始提取，**然后再跑这个脚本**（脚本不替你选库、选材料）。
# 脚本会自己按 HOME 把 App 切到后台，不碰前台状态以外的任何东西。

set -u
SERIAL="${1:-}"
MINUTES="${2:-12}"
export PATH="$PATH:$HOME/Library/Android/sdk/platform-tools"

if [[ -z "$SERIAL" ]]; then
  echo "用法：$0 <serial> [分钟数]" >&2
  echo "现有设备：" >&2
  adb devices -l | sed '1d' >&2
  exit 2
fi

OUT="$HOME/code/condense/logs/bg-probe-$(date +%Y%m%d-%H%M%S).tsv"
mkdir -p "$(dirname "$OUT")"

adb -s "$SERIAL" shell true 2>/dev/null || { echo "连不上 $SERIAL" >&2; exit 3; }

echo "== 设备 =="
MODEL=$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')
SDK=$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')
ROM=$(adb -s "$SERIAL" shell getprop ro.build.version.release | tr -d '\r')
echo "  $MODEL · Android $ROM (API $SDK)"

# 冻结器是否存在，决定了这台机器能不能测出「冻结」这个问题本身。
# 没有 freezer 的机器测出来「一直没被冻」是假阳性——不能当成「我们的代码很稳」。
echo "== 冻结器 =="
FREEZER_CFG=$(adb -s "$SERIAL" shell "device_config get activity_manager_native_boot use_freezer" 2>/dev/null | tr -d '\r')
FREEZER_SET=$(adb -s "$SERIAL" shell "settings get global cached_apps_freezer" 2>/dev/null | tr -d '\r')
echo "  use_freezer=$FREEZER_CFG · cached_apps_freezer=$FREEZER_SET"

echo "== 白名单里的本应用 =="
adb -s "$SERIAL" shell "dumpsys deviceidle whitelist" 2>/dev/null \
  | grep -c 'com.qql2.condense' | sed 's/^/  命中条数: /'

# 起点：此刻通知文案与事件游标
adb -s "$SERIAL" logcat -b events -c 2>/dev/null

notif_text() {
  adb -s "$SERIAL" shell "dumpsys notification --noredact 2>/dev/null" \
    | awk '/com\.qql2\.condense/ {found=1} found && /android\.text=/ {print; exit}' \
    | sed 's/.*android\.text=//;s/^"//;s/"$//' | tr -d '\r'
}

oom_adj() {
  local pid
  pid=$(adb -s "$SERIAL" shell "pidof com.qql2.condense" 2>/dev/null | tr -d '\r' | awk '{print $1}')
  if [[ -z "$pid" ]]; then echo "NO_PID"; return; fi
  adb -s "$SERIAL" shell "cat /proc/$pid/oom_score_adj 2>/dev/null" | tr -d '\r'
}

echo ""
echo "== 开始采样（每 3 秒一次，共 ${MINUTES} 分钟） =="
echo "   现在按 HOME 切后台；采样表：时间 / oom / 通知文案"
echo ""

printf 'ts\toom\tnotif\n' > "$OUT"
LAST_NOTIF=""
SAME_SINCE=0
START=$(date +%s)
END=$((START + MINUTES * 60))

while [[ $(date +%s) -lt $END ]]; do
  TS=$(date +%H:%M:%S)
  OOM=$(oom_adj)
  NT=$(notif_text)
  printf '%s\t%s\t%s\n' "$TS" "$OOM" "$NT" >> "$OUT"
  printf '  %s  oom=%-4s  %s\n' "$TS" "$OOM" "$NT"

  if [[ "$NT" == "$LAST_NOTIF" && -n "$NT" ]]; then
    SAME_SINCE=$((SAME_SINCE + 3))
  else
    SAME_SINCE=0
  fi
  LAST_NOTIF="$NT"
  # 文案 90 秒不动就值得怀疑：正常长提取 5 秒刷一次字数，不会停这么久。
  if [[ $SAME_SINCE -ge 90 ]]; then
    echo "  ⚠️  通知文案已 $SAME_SINCE 秒没有变化"
  fi

  sleep 3
done

echo ""
echo "== 冻结事件时间线 =="
adb -s "$SERIAL" logcat -b events -d 2>/dev/null \
  | grep -E 'am_app_(frozen|unfrozen)' | grep -E 'condense' | tail -30
FROZEN=$(adb -s "$SERIAL" logcat -b events -d 2>/dev/null | grep am_app_frozen | grep -c condense)
UNFROZEN=$(adb -s "$SERIAL" logcat -b events -d 2>/dev/null | grep am_app_unfrozen | grep -c condense)
echo "  本应用：冻结 $FROZEN 次 / 解冻 $UNFROZEN 次"

echo ""
echo "== 结论线索 =="
python3 - "$OUT" <<'PY'
import sys, re
rows = [l.rstrip('\n').split('\t') for l in open(sys.argv[1]) if l.strip()]
data = rows[1:]
if not data:
    print('  采样为空'); raise SystemExit

def chars(s):
    m = re.search(r'正文 (\d+) 字', s or '')
    return int(m.group(1)) if m else None

vals = [(r[0], chars(r[2]), r[1]) for r in data]
nums = [(t, c) for t, c, _ in vals if c is not None]
if not nums:
    print('  整段没读到字数——通知可能没挂起来（前台服务没起，或通知权限没给）')
else:
    first, last = nums[0], nums[-1]
    print(f'  字数：{first[1]} → {last[1]}（{len(nums)} 个采样点）')
    stalled = 0
    prev = None
    worst = 0
    for t, c in nums:
        if prev is not None and c == prev:
            stalled += 1
            worst = max(worst, stalled)
        else:
            stalled = 0
        prev = c
    print(f'  最长连续不涨：{worst*3} 秒' + ('  ← 超过 90 秒说明后台真的停了' if worst*3 >= 90 else ''))
pids = [r[1] for r in data]
print(f'  oom 变化：{pids[0]} → {pids[-1]}' + ('  ← 出现 NO_PID = 进程没了' if 'NO_PID' in pids else ''))
PY

echo ""
echo "原始采样：$OUT"
