import { nextPendingNode } from './nodeShared.js'

/* 「下一个待处理」按钮（2026-10-25 抽出：详情页 NodeHead 与脑图抽屉聚焦档共用）。
 *
 * 抽组件而不是各写一段，是因为「什么时候算跨出目标边界」这条规则必须只有一份：
 * 两处各写一遍，改文案时就会有一处忘了改，然后用户在一个页面看到的说法
 * 和另一个页面不一样。
 *
 * 三种形态（判据见 nodeShared.js 的 nextPendingNode）：
 *   1. 目标内还有候选     → 「下一个待处理 →」
 *   2. 目标内清完、全库还有 → 「目标内已清 · 全库还有 N 个 →」（弱化 + 虚框 = 提醒跨越）
 *   3. 没开目标模式        → 「下一个待处理 →」
 * 都没有候选时渲染 null。
 */
export function NextPendingBtn({ graph, current, onNext, short = false, stopPropagation = false }) {
  const { next, inGoal, goalLeft, allLeft, goalTitle } = nextPendingNode(graph, current)
  if (!next) return null

  const click = (e) => {
    if (stopPropagation) e.stopPropagation()
    onNext(next.title)
  }
  const label = short ? '下一个 →' : '下一个待处理 →'

  // 目标模式开着 + 目标内已清完 → 必须把「这次跨出目标了」写在按钮上。
  // 不声不响跳进淡化区，和「下一个跳到目标外」那个 bug 是同一个性质。
  if (goalTitle && !inGoal) {
    return (
      <button
        className="approve-btn next-pending next-outside"
        title={`「${goalTitle}」里的候选已清完，下一个在目标外：「${next.title}」（全库还有 ${allLeft} 个）`}
        onClick={click}
      >
        {short ? `目标外还有 ${allLeft} →` : `目标内已清 · 全库还有 ${allLeft} 个 →`}
      </button>
    )
  }

  return (
    <button
      className="approve-btn next-pending"
      title={
        goalTitle
          ? `跳到下一个待认可节点「${next.title}」（${goalTitle} 里还有 ${goalLeft} 个）`
          : `跳到下一个待认可节点「${next.title}」（全库还有 ${allLeft} 个）`
      }
      onClick={click}
    >
      {label}
    </button>
  )
}
