// 底部抽屉的档位与吸附计算（v0.9.23 滑动交互）。
//
// 为什么单独一个文件：档位高度、吸附判据、推进规则是三个纯函数，
// 在 node 里直接断言比在浏览器里点半天快得多，也免得 BrainView 里
// 又混进一堆和布局无关的算术。
export const SNAPS = ['peek', 'browse', 'focus']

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

// 松手吸附：低于 peek 的 62% 就当关掉（拖到一半以下再松手，用户的意图明显是收起来）。
// 否则吸附到最近的一档——不用速度判据：同一段距离松手、结果只由位置决定，
// 才不会有「差一点但方向不同」的不可预测感。
export function nearestSnap(h, H) {
  if (!H || !Number.isFinite(h)) return null
  if (h < H.peek * 0.62) return null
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

// 内容过滚推进：dir=+1 升档，-1 降档。越界返回 null = 关闭。
// peek 再往下拉 → 关；focus 再往上推 → 关。档位是一条环，不是一条线段。
export function stepSnap(snap, dir) {
  const i = SNAPS.indexOf(snap)
  if (i < 0) return null
  const j = i + (dir > 0 ? 1 : -1)
  if (j < 0 || j >= SNAPS.length) return null
  return SNAPS[j]
}
