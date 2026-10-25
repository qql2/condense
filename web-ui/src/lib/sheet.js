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

// —— 行程阈值（v0.9.26：「所有滑动的判断行程都调短一点」）——
// 上一版按「一档距离的一半」定 44/56，实测太费手：390 宽的屏上要挪将近 4mm 才认，
// 手感是「推了没反应、再推一下跳两档」。现在统一收到一档的 1/4 左右。
// 底线是**必须明显大于触摸抖动**（手指按住不动时的 jitter 约 3~5px），
// 所以 MIN_MOVE 保 8，不再往下压。
const MIN_MOVE = 8 // 小于这个位移、又不快 → 认定手抖/点了一下，原档
const MIN_STEP = 28 // 慢拖换档：一档的 1/4 左右（反悔区还在，只是变短）
const MIN_END = 34 // 端点档再推一把（收起）的距离
// px/ms，快甩判据。**不能定低**：550px/s（0.55）是人手最普通的滑动速度，
// 测试里每 20ms 挪 15px = 0.75，一个 30px 的轻推就被判成甩、直接换档，
// 反悔区形同虚设。1200px/s 才是「明显在甩」。
const FAST = 1.2

// 松手落档。dy / vy 都是「向上为正」，与手指移动方向一致。
//   mode='edge'：内容已经滚到边界，继续推抽屉（一档一档推进，靠位移+速度）
//   mode='free'：抓握条/单行头自由拖动（只按高度吸附，速度不参与）
// 返回 'peek' | 'browse' | 'focus' | null（null = 收起）。
export function resolveDrag({ snap, dy, vy, h, H, mode = 'edge' }) {
  const i = SNAPS.indexOf(snap)
  if (i < 0) return snap
  const mag = Math.abs(dy)

  // free 只认位置。速度**不能**参与：用户拖出去再拖回来，最后一帧必然是往回动的，
  // 那点速度会被判成「甩向反方向」，反悔就失效了（实测拖回原位松手掉到 peek）。
  // 位置本身就是意图——拖到多高就是想要多高。
  if (mode === 'free') {
    if (h == null || mag < MIN_MOVE) return snap
    if (h < H.peek * CLOSE_RATIO) return null
    return nearestSnap(h, H)
  }

  const fast = Math.abs(vy) >= FAST
  if (mag < MIN_MOVE && !fast) return snap // 手抖、或只是点了一下
  const dir = fast ? (vy > 0 ? 1 : -1) : dy > 0 ? 1 : -1
  const last = SNAPS.length - 1

  // 收起**只有一个方向：往下拉**（qql2 2026-10-25：「手指往上滑不该收起抽屉」）。
  // 往下过头（peek 还在往下）→ 收起，够 MIN_END 或快甩就认，不必走满一档。
  if (i === 0 && dir < 0) return fast || mag >= MIN_END ? null : snap

  // 往上过头（focus 还在往上）→ 什么都不做，停在 focus。
  // 上滑的语义是「还想看更大」，不是「想关掉」；把它读成收起，用户会莫名其妙丢内容。
  // 下面两处越界都只夹到 last，绝不返回 null。

  // 快甩：朝甩的方向走一档。手指可能只挪了二三十像素，位置判据会把它当没动。
  if (fast) {
    const j = i + dir
    return j < 0 ? null : SNAPS[Math.min(j, last)]
  }

  // 慢拖但没走过半档 → 回弹原档。这一行就是「反悔空间」：拖回来松手不算数。
  if (mag < MIN_STEP) return snap

  const j = i + dir
  return j < 0 ? null : SNAPS[Math.min(j, last)]
}

// 横滑 → 目标 tab 下标。dx / vx 都是「手指向右为正」。
// 手指右滑 = 看前一个 tab（内容跟着手指往右走，左边那个进来）。
export function resolveTab(index, count, dx, vx, width) {
  const w = Math.max(1, width || 1)
  const mag = Math.abs(dx)
  const fast = Math.abs(vx) >= FAST // 与竖向同一个口径：1200px/s 才算甩
  if (mag < MIN_MOVE && !fast) return index
  // 横滑阈值同样收短：原来 max(44, 0.18 屏宽)（390 上是 70px），现在 max(24, 0.10 屏宽)
  // （390 上 39px）。窄机上仍保 24 的下限，免得拇指轻微歪一下就翻页。
  if (!fast && mag < Math.max(24, w * 0.1)) return index // 不够 → 回弹原 tab
  const dir = fast ? (vx > 0 ? 1 : -1) : dx > 0 ? 1 : -1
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
