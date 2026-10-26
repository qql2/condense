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

// 拖动 → 高度。手指位移直接映射成像素，夹在 [120, focus]：
// 下限留 120，让用户能把抽屉拖得很低再由松手判据决定关不关——拖动中不提前
// 「消失」，否则想反悔的时候抽屉已经没了。上限是 focus（v0.9.25 起再往上不收起、也不上移，
// 就是硬停在 focus）。
export function dragHeight(h0, dy, H) {
  const top = (H && H.focus) || 800
  return Math.min(top, Math.max(120, h0 + dy))
}

// —— 行程阈值：速度越快，需要的行程越短（v0.9.30 重标定量程）——
//
// 曲线本身没变（v0.9.27 引入）：
//
//     need(v) = clamp(BASE - max(0, |v| - V0) * PROJ, FLOOR, BASE)
//
// 变的是**量程**。用户第三轮反馈「还是感受不出快慢」，翻数据才看清：
// v0.9.29 是 BASE=56、PROJ=90，而人手真实手势的速度集中在 0.2~0.4px/ms，
// 这一段 need 只从 45 降到 27——**6mm 到 4mm 的差别，手指分辨不出来**。
// 不是没实现，是量程太窄；再加上两条兜底（见下）把慢速段截短，更加分不开。
//
// 现在 BASE=110、PROJ=260，同一个区间变成 79 → 27，甩起来只剩 8：
//
//     速度 0 → 110px（≈17mm，明显「划一下」）
//     0.2   → 79
//     0.3   → 53
//     0.4   → 27
//     0.5+  → 8px（≈1.2mm，几乎只是抖一下）
//
// **两条会截断量程的旧兜底一起删了**（v0.9.29 还有，这轮去掉）：
//   1. CLOSE_RATIO=0.7 的早退：peek 287×0.7=201，等于往下 86px 就收，慢速收起
//      永远走不到 110。改成「下探深度」判据，顺带覆盖「从 browse 一路拖到最底」。
//   2. halfCrossed（越过两档中点也算）：focus→browse 的中点只差 42px，于是
//      focus 慢拖 42px 就换档、peek 慢拖要 110px——同一个动作两个行程，新的割裂。
//      位置吸附只适合连续量（音量、亮度），离散档位只问「位移够不够一格」。
const FLOOR = 8 // 手抖线，也是「甩一下」的下限：8px≈1.2mm，几乎只是抖一下
const V0 = 0.08 // px/ms，投影起算速度（80px/s）。低于它完全不投影，免得手抖被当速度
const PROJ = 260 // ms，速度换算成等效行程的时长（竖向。横滑有自己的 150，见下）
const VMAX = 3.0 // px/ms，速度钳制（再快也不把阈值压成负数）
// 一次手势只走一档，所以「换档」和「收起」的 BASE 必须相等：
// 只要 CLOSE 比 STEP 长，就会出现「browse 下拉 48px 降档、peek 下拉 48px 不收」——
// 同方向同位移不同结果，本身就是割裂。
const STEP_BASE = 110 // 停住松手时换档要走的行程（≈17mm）
const CLOSE_BASE = STEP_BASE
// —— 横滑（v0.9.31 起与竖向同一条曲线，只是换了 BASE）——
//
// 用户 2026-10-26 给的量：「如果松手速度很慢，行程至少需要另一个 Tab 覆盖半边屏幕」。
// 「另一个 Tab 覆盖半边屏幕」在像素上就是 `dx = 0.5 * 屏宽`——track 平移多少，
// 隔壁 pane 就露出多少，所以这句要求翻译成一个数就是 195px（390 屏）。
// 之前是 `max(30, .12w)` = 47px，等于拇指轻轻一划就翻页。
//
// 斜率不另调，直接沿用竖向的**同一比例**：PROJ / BASE。
// 竖向是 260 / 110 = 2.36，横滑也取 2.36 —— 于是「同一个速度把行程压到几成」
// 在两个方向上完全一致，手感不会一边贼一边钝。BASE 变了，投影时长跟着按比例变。
const TAB_MIN = 120 // 行程下限（只在 width 异常时兜底；正常屏宽下 0.5w 远大于它）
const TAB_RATIO = 0.5 // 停住松手要拖半个屏宽（390 → 195），隔壁 Tab 正好露出半屏
const TAB_PROJ_RATIO = PROJ / STEP_BASE // 与竖向同一个「投影时长 / BASE」比例（≈2.36）

// 给定「没有速度时需要的行程」，按松手速度折算出实际需要的行程。
// v 是速度绝对值（px/ms），方向由调用方判。
export function needTravel(base, v, proj = PROJ) {
  return Math.max(FLOOR, base - inertia(v, proj))
}

// 松手后「还会滑多远」的等效行程：速度超过 V0 的部分乘以投影时长。
// 竖向的 needTravel 用它做减法（越快越省），tab 也用它（不同 proj）。
export function inertia(v, proj = PROJ) {
  return Math.min(Math.max(Math.abs(v || 0) - V0, 0), VMAX) * proj
}

// 速度与位移方向一致 → 全额；反向 → 只算 15%。
//
// **不能像 v0.9.29 那样直接归零**：真实手指抬手前常有 1~3px 回收，一次正常快甩
// 会被读成「零速度」，于是快慢又分不出来——这正是用户说「感受不出快慢」的一半原因。
// 打折足够挡住真正的反悔：甩出去再拖回原处时 dy 已经很小，need 仍是满额 110，
// 15% 的残余速度（≈38px 等效）压不到它下面去。
const REV_DAMP = 0.15
function along(v, d) {
  const mag = Math.abs(v || 0)
  return (v > 0) === (d > 0) ? mag : mag * REV_DAMP
}

// —— 速度采样（v0.9.27 引入，v0.9.30 加近段）——
// 原来是单帧差分 (y - yPrev) / dt：抬手前那一帧 dt 可能只有 1ms、位移 2px = 2px/ms，
// 一次慢拖也会被判成甩。改成 100ms 窗口的**首尾平均速度**，与 Android VelocityTracker
// 的窗口口径一致，对单帧抖动免疫。
export const V_WIN = 100
// 末段窗口：手指是「越划越快」时，100ms 的首尾平均会把后半段的加速摊薄，
// 一次干净的甩被读成中速。所以同时算一个 40ms 的末段，取较大的那个。
//
// 这就是「加速度」在实践里的用法：不算 a=(v2-v1)/t，而是取**末段速度**。
// 加速 → 末段更快 → 取它（更灵敏）；减速 → 末段更慢 → 取 100ms 段（更保守）。
// 「先快后慢、准备停下再抬手」也不会因为曾经快过就误触发。
export const V_REC = 40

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
//
// 速度取「100ms 窗口首尾」与「40ms 末段首尾」中**较大**的那个（见 V_REC）。
export function velocityOf(samples, now, win = V_WIN, rec = V_REC) {
  const arr = Array.isArray(samples) ? samples : []
  if (arr.length < 2) return { vx: 0, vy: 0 }
  const last = arr[arr.length - 1]
  if (now - last.t > win) return { vx: 0, vy: 0 }
  const seg = (a) => {
    const dt = last.t - a.t
    if (dt < 1) return null
    return { vx: (last.x - a.x) / dt, vy: (last.y - a.y) / dt }
  }
  const wide = seg(arr[0])
  if (!wide) return { vx: 0, vy: 0 }
  let k = arr.length - 1
  while (k > 0 && last.t - arr[k - 1].t <= rec) k--
  const near = k < arr.length - 1 ? seg(arr[k]) : null
  if (near && Math.hypot(near.vx, near.vy) > Math.hypot(wide.vx, wide.vy)) return near
  return wide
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
  // 手指起码走十几像素；只走 5px 的是 tap（tap 的 3~5px 抖动配上抖动的速度，
  // 会把点击读成翻页）。所以速度只影响「需要多长」，不影响「算不算动了」。
  if (mag < FLOOR) return snap

  const dir = dy > 0 ? 1 : -1
  const speed = along(vy, dy)
  const last = SNAPS.length - 1

  if (dir > 0) {
    // 往上：focus 再往上什么都不做（上滑的语义是「还想看更大」，不是「想关掉」）。
    if (i === last) return snap
    return mag >= needTravel(STEP_BASE, speed) ? SNAPS[i + 1] : snap
  }

  // 往下：先判「是不是已经越过 peek 很深了」——这一条既是 peek 的收起判据，
  // 也兜住「从 browse 一路拖到最底」的情况。
  //
  // 用**下探深度**（peek - h）而不是总位移：从 browse(675) 拖到 peek 高度(287)
  // 总位移 388px，但下探是 0，按总位移算会「一拖到 peek 就关掉」。
  // peek 档自己用 mag（面板跟手，两者相等；h 被 dragHeight 夹在 120，用 mag 更准）。
  const droop = i === 0 ? mag : h != null && H ? H.peek - h : 0
  if (droop >= needTravel(CLOSE_BASE, speed)) return null
  if (i === 0) return snap // peek 再往下但不够 → 回弹

  // 还有档可降 → 走一档（与往上完全同一条判据）。
  return mag >= needTravel(STEP_BASE, speed) ? SNAPS[i - 1] : snap
}

// 横滑 → 目标 tab 下标。dx / vx 都是「手指向右为正」。
// 手指右滑 = 看前一个 tab（内容跟着手指往右走，左边那个进来）。
//
// 判据与竖向完全同构：`mag >= needTravel(BASE_tab, 速度, PROJ_tab)`。
// 差别只有 BASE —— 竖向是「一档」，横滑是「半个屏宽」。
// 慢速要拖到隔壁 Tab 露出半屏（390 → 195px），快甩仍只要 FLOOR(8px)。
export function resolveTab(index, count, dx, vx, width) {
  const w = Math.max(1, width || 1)
  const mag = Math.abs(dx)
  if (mag < FLOOR) return index // 手抖，不算滑动
  const dir = dx > 0 ? 1 : -1
  const speed = along(vx, dx)
  const base = Math.max(TAB_MIN, w * TAB_RATIO)
  if (mag < needTravel(base, speed, base * TAB_PROJ_RATIO)) return index // 不够 → 回弹原 tab
  const j = index - dir
  return Math.max(0, Math.min(count - 1, j))
}

// 横向平移量（抽屉：三个 pane 都挂在同一条 track 上）：base 是当前 tab 的位置，
// dx 是手指位移；首尾越界做橡皮筋（×0.35），让「已经没有下一个了」这件事在手上
// 能感觉到，而不是硬顶住。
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

// 横向平移量（主界面：track 上只有**当前页**一页，隔壁是底板）。
//
// 基准永远是 0 —— 这是 tabTranslate 与它的唯一区别，也正是一条必须分开的理由：
// 主界面 5 个视图各自都重，不能像抽屉那样把 5 个 pane 都挂上 track，
// 所以「第 i 个 tab 要左移 i 个页宽」这个设定在这里没有对象。
// 2026-10-26 的 bug 就是混用了：在 /recall（第 3 个 tab）上轻轻一滑，
// tabTranslate 先减掉 2 个页宽 → 整页瞬间飞出屏幕，看着像「一碰就没了」。
// 判据（resolveTab）仍然共用，因为它算的是「够不够换页」，与基准无关。
//
// 到头/到尾时从**第一个像素**就橡皮筋：没有下一页这件事应当立刻在手上感觉到，
// 而不是先白走半屏再弹回来。
export function laneTranslate(dx, hasPrev, hasNext) {
  const d = dx || 0
  if (d > 0 && !hasPrev) return d * 0.35
  if (d < 0 && !hasNext) return d * 0.35
  return d
}
