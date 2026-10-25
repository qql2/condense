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

// 拖到 peek 的这个比例以下松手 = 收起。原来是 0.62（390 宽上要往下拖 109px 才关），
// 行程太长，改成 0.7（往下 86px 就关）。
export const CLOSE_RATIO = 0.7

// 松手吸附：低于 peek 的 CLOSE_RATIO 就当关掉（拖到一半以下松手，意图明显是收起来）。
// 否则吸附到最近的一档——同一段距离松手、结果只由位置决定，才不会有
// 「差一点但方向不同」的不可预测感。
export function nearestSnap(h, H) {
  if (!H || !Number.isFinite(h)) return null
  if (h < H.peek * CLOSE_RATIO) return null
  let best = 'peek'
  let bestD = Infinity
  for (const s of SNAPS) {
    const d = Math.abs(h - H[s])
    if (d < bestD) {
      bestD = d
      best = s
    }
  }
  return best
}

// 拖动 → 高度。手指位移直接映射成像素，夹在 [120, focus]：
// 下限留 120，让用户能把抽屉拖得很低再由松手判据决定关不关——拖动中不提前
// 「消失」，否则想反悔的时候抽屉已经没了。上限是 focus（v0.9.25 起再往上不收起、也不上移，
// 就是硬停在 focus）。
export function dragHeight(h0, dy, H) {
  const top = (H && H.focus) || 800
  return Math.min(top, Math.max(120, h0 + dy))
}

// —— 行程阈值：速度越快，需要的行程越短（v0.9.27）——
//
// qql2 2026-10-25 的观察：安卓通知栏下滑很舒服，滑得快行程短也能触发，
// 滑得慢行程就要长一点。上一版（v0.9.26）是二值 OR——`|vy| >= FAST` 就直接换档，
// 否则一律走满 28px。两个毛病：
//   1. 中间没有过渡，1000px/s 和 400px/s 同一档待遇，过了 1200 突然变零行程；
//   2. FAST=1.2 定得过高，人手「有点快的滑动」只有 400~800px/s，全被当成慢拖。
//      （当初问题是测试脚本用「每 20ms 挪 15px」造出 750px/s 的匀速拖拽，
//       把匀速拖拽误当成了「轻推」。）
//
// 现在是一条连续的线性曲线，一个公式管竖向、端点收起、横滑三处：
//
//     need(v) = clamp(BASE - max(0, |v| - V0) * PROJ, FLOOR, BASE)
//
// 停住松手（v≈0）要 BASE 那么长；过 V0 开始打折；甩起来只剩 FLOOR。
// 没有悬崖，也就没有「多 1px 就翻脸」的那个点。
const FLOOR = 8 // 手抖线：按住不动时触摸 jitter 约 3~5px，不能再低
const V0 = 0.2 // px/ms，投影起算速度（200px/s，人手最慢的有效拖动就在这附近）
const PROJ = 70 // ms，速度换算成等效行程的时长
const VMAX = 2.6 // px/ms，速度钳制（再快也不把阈值压成负数）
const STEP_BASE = 38 // 停住松手时换档要走的行程（v0.9.26 是 28，那是给速度的让步）
const END_BASE = 44 // 停住松手时端点收起要走的行程（略大于换档，收起要更明确）
const TAB_MIN = 24 // 横滑行程下限（窄机上别让拇指轻微歪一下就翻页）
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
//   mode='edge'：内容已经滚到边界，继续推抽屉（一档一档推进，靠位移+速度）
//   mode='free'：抓握条/单行头自由拖动（只按高度吸附，速度不参与）
// 返回 'peek' | 'browse' | 'focus' | null（null = 收起）。
export function resolveDrag({ snap, dy, vy, h, H, mode = 'edge' }) {
  const i = SNAPS.indexOf(snap)
  if (i < 0) return snap
  const mag = Math.abs(dy)

  // free（抓握条 / 单行头）：换档仍然只认位置——这条路径是「直接拖面板」，
  // 拖到对半就是想要那一档，高度就是意图，掺速度会让「拖到一半松手」变得不可预测。
  //
  // **但收起不一样**（qql2 2026-10-26：「用很快的速度还是没法在微小位移里收起来」）。
  // 收起不是档位，是「离开」这个二值动作，用户快速下甩时意图明确；而且抓握条和单行头
  // 恰恰是最顺手的收起起点。所以这里单独接速度曲线，判据与 edge 模式同一条：
  //     有效下探 = (peek 之下已经走了多少) + 速度惯性
  // 够 END_BASE(44) 就关。快甩 18px（惯性 42）就能关，慢拖仍要真的拖 44px。
  // 用「下探深度」而不是总位移：从 browse 拖到 peek 时总位移 388px，
  // 但下探只有 0，不该判成收起。
  if (mode === 'free') {
    if (h == null || mag < FLOOR) return snap
    const speed = (vy > 0) === (dy > 0) ? Math.abs(vy || 0) : 0
    const below = H.peek - h
    const proj = below + (dy < 0 ? inertia(speed) : 0)
    if (proj >= END_BASE) return null
    return nearestSnap(h, H)
  }

  // 位移不到手抖线 → 什么也不算。速度在这里不救场：一次真正的「甩」,
  // 手指起码走 20~40px；只走 5px 的是 tap（tap 的 3~5px 抖动配上抖动的速度，
  // 会把点击读成翻页）。所以速度只影响「需要多长」，不影响「算不算动了」。
  if (mag < FLOOR) return snap

  // 方向永远由总位移定。末帧速度会被手指停下时的抖动带偏（拖出去再拖回来，
  // 最后一帧必然反向），拿它判方向会翻脸。
  const dir = dy > 0 ? 1 : -1
  // 速度只在**与位移同向**时用来缩短行程。反向速度意味着手指正往回走
  // （推上去又拉回来，或拉下来又推回去），那是最典型的反悔动作——
  // 拿它把阈值压到 8px，就会出现「拖回来松手反而跳档」。此时按最保守的 BASE 算。
  const speed = (vy > 0) === (dy > 0) ? Math.abs(vy || 0) : 0
  const last = SNAPS.length - 1

  // 收起**只有一个方向：往下拉**（qql2 2026-10-25：「手指往上滑不该收起抽屉」）。
  if (i === 0 && dir < 0) {
    return mag >= needTravel(END_BASE, speed) ? null : snap
  }

  // 往上过头（focus 还在往上）→ 什么都不做，停在 focus。
  // 上滑的语义是「还想看更大」，不是「想关掉」；把它读成收起，用户会莫名其妙丢内容。
  // 下面的越界夹紧到 last，绝不返回 null。

  // 慢拖没走过该走的行程 → 回弹原档。这一行就是「反悔空间」：
  // 该走多长由松手速度决定（快甩短、慢拖长），见文件头的 need() 曲线。
  if (mag < needTravel(STEP_BASE, speed)) return snap

  const j = i + dir
  return j < 0 ? null : SNAPS[Math.min(j, last)]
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
