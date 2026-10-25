// 底部抽屉的档位与手势判据（v0.9.24「跟手 + 松手确认」）。
//
// 为什么单独一个文件：档位高度、松手落档、横滑切 tab 都是纯函数，
// 在 node 里直接断言比在浏览器里点半天快得多，也免得 BrainView 里
// 又混进一堆和布局无关的算术。
//
// v0.9.23 的教训：判据写在 touchmove 里（超 28px 立刻 setSnap）会导致
// 「抽屉瞬间跳档、手指没有反馈、也没法反悔」。现在所有判据只在**松手**时调用，
// 拖动期间只做一件事：把高度/位移算成像素，跟着手指走。
export const SNAPS = ['peek', 'browse', 'focus']
export const TABS = ['stmts', 'chat', 'edges']

// vh：可视高度（documentElement.clientHeight，安卓地址栏收起时会变）；
// topbarH：sticky 顶栏实际高度（focus 档必须让开它，见 v0.9.22 那个修复）。
export function sheetHeights(vh, topbarH) {
  const v = Math.max(320, Math.round(vh || 800))
  const top = Math.max(0, Math.round(topbarH || 0))
  return {
    // peek：只够看见标题 + 状态 + 一两句陈述。30vh 实测内容区只剩 100px（mini 头
    // 换行 + tabs 就吃掉 150px），读起来像坏掉的窗口；34vh 给到 ~135px，正好三行。
    // 320 小屏上 mini 也会折两行，用 240 兜底（实测 218 时内容区只剩 65px）。
    peek: Math.max(240, Math.round(v * 0.34)),
    browse: Math.round(v * 0.8),
    focus: Math.max(240, v - top),
  }
}

// 拖到 peek 的这个比例以下松手 = 收起。这条是「已经拖得很低」的硬兜底：
// 不管从哪一档开始、速度多少，高度掉到这里就认，免得用户把面板拖到屏幕底下
// 松手还弹回来。
export const CLOSE_RATIO = 0.7

// 慢拖兜底：手已经越过两档中点，但速度为零、位移没够 need。
// 位置就是意图——拖到一半以上还弹回来，用户会觉得「白拖了」。
// 只在同向相邻档之间判（j === i 时恒 false）。
function halfCrossed(from, to, h, H, dir) {
  if (h == null || !H) return false
  const mid = (H[from] + H[to]) / 2
  return dir > 0 ? h >= mid : h <= mid
}

// 拖动 → 高度。手指位移直接映射成像素，夹在 [120, focus]：
// 下限留 120，让用户能把抽屉拖得很低再由松手判据决定关不关——拖动中不提前
// 「消失」，否则想反悔的时候抽屉已经没了。上限是 focus（v0.9.25 起再往上不收起、也不上移，
// 就是硬停在 focus）。
export function dragHeight(h0, dy, H) {
  const top = (H && H.focus) || 800
  return Math.min(top, Math.max(120, h0 + dy))
}

// —— 行程阈值：速度越快，需要的行程越短（v0.9.29 重新标定）——
//
// 曲线本身没变（v0.9.27 引入）：
//
//     need(v) = clamp(BASE - max(0, |v| - V0) * PROJ, FLOOR, BASE)
//
// 变的是两件事，都是被「手感割裂」逼出来的：
//
// **一、竖向只剩一条判据。** v0.9.28 之前 free（抓握条/单行头）和 edge（内容滚到
// 边界）走两套：free 按高度就近吸附，也就是必须拖过半档。peek→browse 半档 194px，
// 而 edge 换档只要 38px、收起只要 44px。同一个抓握条上「往上 194px、往下 44px」，
// 差 4.4 倍——用户手上就是「往下轻轻一碰就没了，往上推半天不动」。
// 现在 free 的换档不再看位置、改看位移，与 edge 同一条判据。位置只做兜底
// （真拖过两档中点松手，总得认，见 halfCrossed）。
//
// **二、V0 / PROJ 重调。** V0=0.2（200px/s）太高：人手慢拖正好在 100~200px/s，
// 这一段完全不投影，等于曲线没生效；0.3px/ms 的中速在旧参数下 need 还有 31px。
// 现在 V0=0.08、PROJ=90，0.3px/ms 的 need 降到 20px。
const FLOOR = 10 // 手抖线：按住不动时触摸 jitter 约 3~5px；10 是「一定会被看见」的最小位移
const V0 = 0.08 // px/ms，投影起算速度（80px/s）。再往上就明显低于人手最慢的拖动
const PROJ = 90 // ms，速度换算成等效行程的时长
const VMAX = 3.0 // px/ms，速度钳制（再快也不把阈值压成负数）
// 换档和收起**故意用同一个 BASE**（v0.9.29）。v0.9.28 是 38 / 44，
// 加上 free 换档要拖半档 194px，三个数字方向各异，手感才有「割裂」。
// 而且「往下」本身是两步（browse 下拉 = 降档，peek 下拉 = 收起），
// 只要 CLOSE 比 STEP 长，同方向同位移就会得到不同结果——所以必须相等。
// 56px（390 屏约 8.6mm）是「有意识划一下」的量，快甩仍只要 10px。
// 代价：比 v0.9.28 的收起（44）多走 12px，这是对「稍微一碰就收」的正面回应。
const STEP_BASE = 56 // 停住松手时换档 / 收起要走的行程
const CLOSE_BASE = STEP_BASE
const TAB_MIN = 26 // 横滑行程下限（窄机上别让拇指轻微歪一下就翻页）
const TAB_RATIO = 0.1 // 横滑行程按屏宽比例取，390 → 39

// 给定「没有速度时需要的行程」，按松手速度折算出实际需要的行程。
// v 是速度绝对值（px/ms），方向由调用方判。
export function needTravel(base, v) {
  return Math.max(FLOOR, base - inertia(v))
}

// 松手后「还会滑多远」的等效行程：速度超过 V0 的部分乘以投影时长。
// 竖向的 needTravel 用它做减法（越快越省），free 模式的高度判定用它做加法（往下甩 = 更高的等效下探）。
export function inertia(v) {
  return Math.min(Math.max(Math.abs(v || 0) - V0, 0), VMAX) * PROJ
}

// —— 速度采样（v0.9.27）——
// 原来是单帧差分 (y - yPrev) / dt：抬手前那一帧 dt 可能只有 1ms、位移 2px = 2px/ms，
// 一次慢拖也会被判成甩。改成 100ms 窗口的**首尾平均速度**，与 Android VelocityTracker
// 的窗口口径一致，对单帧抖动免疫。
export const V_WIN = 100

// 追加一个采样点，并把窗口外的旧点裁掉（至少留 2 个）。
export function pushSample(samples, t, x, y, win = V_WIN) {
  const arr = (Array.isArray(samples) ? samples : []).concat([{ t, x, y }])
  let k = 0
  const lastT = arr[arr.length - 1].t
  while (k < arr.length - 2 && lastT - arr[k].t > win) k++
  return k ? arr.slice(k) : arr
}

// 返回 { vx, vy }（px/ms，向右/向下为正）。
// now 与最后一个采样点隔了超过一个窗口 → 手指已经停住，速度算 0。
// 这一条就是「停住再松手不算甩」，也是安卓的行为；没有它，抬手前的犹豫会被读成速度。
export function velocityOf(samples, now, win = V_WIN) {
  const arr = Array.isArray(samples) ? samples : []
  if (arr.length < 2) return { vx: 0, vy: 0 }
  const last = arr[arr.length - 1]
  if (now - last.t > win) return { vx: 0, vy: 0 }
  const first = arr[0]
  const dt = last.t - first.t
  if (dt < 1) return { vx: 0, vy: 0 }
  return { vx: (last.x - first.x) / dt, vy: (last.y - first.y) / dt }
}

// 松手落档。dy / vy 都是「向上为正」，与手指移动方向一致。
// 返回 'peek' | 'browse' | 'focus' | null（null = 收起）。
//
// **竖向只有这一条判据**（v0.9.29）。内容区推、抓握条拖、单行头拖，全部走这里。
// v0.9.24~v0.9.28 区分 edge / free 两套（free 按高度就近吸附），结果是同一个
// 抓握条上「往上要拖半档 194px、往下 44px 就收」，用户形容为「很割裂」。
// 现在只有一个问题要回答：**这次位移够不够一格**。够就动一格，不够就回弹。
//   - 往上一格 = 升一档；已经 focus 就停在 focus（上滑的语义不是关掉）
//   - 往下一格 = 降一档；已经 peek 就收起（往下才是关）
export function resolveDrag({ snap, dy, vy, h, H }) {
  const i = SNAPS.indexOf(snap)
  if (i < 0) return snap
  const mag = Math.abs(dy)

  // 位移不到手抖线 → 什么也不算。速度在这里不救场：一次真正的「甩」，
  // 手指起码走 20~40px；只走 5px 的是 tap（tap 的 3~5px 抖动配上抖动的速度，
  // 会把点击读成翻页）。所以速度只影响「需要多长」，不影响「算不算动了」。
  if (mag < FLOOR) return snap

  const dir = dy > 0 ? 1 : -1
  // 速度只在**与位移同向**时用来缩短行程。反向速度意味着手指正往回走
  // （推上去又拉回来），那是最典型的反悔动作——拿它把阈值压到 10px，
  // 就会出现「拖回来松手反而跳档」。此时按最保守的 BASE 算。
  const speed = (vy > 0) === (dy > 0) ? Math.abs(vy || 0) : 0

  // 已经拖到 peek 七成以下：不管哪一档、多慢，都当收起。
  if (h != null && H && h < H.peek * CLOSE_RATIO) return null

  // peek 再往下 = 离开。收起只有这一个方向（qql2：「手指往上滑不该收起抽屉」）。
  if (i === 0 && dir < 0) {
    return mag >= needTravel(CLOSE_BASE, speed) ? null : snap
  }

  // 升/降一档。focus 再往上时 j 夹回自己，等于什么都不做。
  const last = SNAPS.length - 1
  const j = Math.min(i + dir, last)
  if (j === i) return snap

  // ① 位移够（含速度折算）→ 走一档。快甩时 need 只剩 10px，慢拖要 40px。
  if (mag >= needTravel(STEP_BASE, speed)) return SNAPS[j]
  // ② 慢拖但已经越过两档中点 → 也走一档（位置就是意图）。
  if (halfCrossed(snap, SNAPS[j], h, H, dir)) return SNAPS[j]
  return snap
}

// 横滑 → 目标 tab 下标。dx / vx 都是「手指向右为正」。
// 手指右滑 = 看前一个 tab（内容跟着手指往右走，左边那个进来）。
// 行程判据与竖向共用 needTravel：慢拖要走 max(24, .10w)，甩一下 8px 就够。
export function resolveTab(index, count, dx, vx, width) {
  const w = Math.max(1, width || 1)
  const mag = Math.abs(dx)
  if (mag < FLOOR) return index // 手抖，不算滑动
  const dir = dx > 0 ? 1 : -1
  // 同向才算甩（理由同竖向：横滑拖回来松手不该翻页）
  const speed = (vx > 0) === (dx > 0) ? Math.abs(vx || 0) : 0
  if (mag < needTravel(Math.max(TAB_MIN, w * TAB_RATIO), speed)) return index // 不够 → 回弹原 tab
  const j = index - dir
  return Math.max(0, Math.min(count - 1, j))
}

// 横向平移量：base 是当前 tab 的位置，dx 是手指位移；首尾越界做橡皮筋（×0.35），
// 让「已经没有下一个了」这件事在手上能感觉到，而不是硬顶住。
export function tabTranslate(index, count, dx, width) {
  const w = Math.max(1, width || 1)
  const base = -index * w
  const raw = base + (dx || 0)
  const max = 0
  const min = -(count - 1) * w
  if (raw > max) return max + (raw - max) * 0.35
  if (raw < min) return min + (raw - min) * 0.35
  return raw
}
