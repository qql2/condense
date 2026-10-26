import { useEffect, useRef, useState } from 'react'
import { LEVEL_LABEL, activeGoal } from './nodeShared.js'

/* 节点在「当前目标」里的档位开关（D27 + v0.9.36）
 *
 * 为什么是一个按钮而不是三个：用户在抽屉里读一个节点时，真正要判断的只有
 * 「这个节点跟我现在的目标有关吗」。有关 → 收进目标，无关 → 挪出去。
 * 一次点击就该完成，不该先点开面板再选档——那是「调整」时的事，不是「判断」时的事。
 *
 * 所以分成两个热区：
 *   主体   = 主操作：不在目标里 → 加入（默认「相关」2）；已在 → 移出
 *   右侧 ▾ = 展开三档（核心/相关/了解）+ 移出目标
 * 档位本身仍然重要（脑图描边、复习优先级都看它），所以没有取消，只是挪到第二层。
 *
 * 没有激活目标时整个不渲染：没有「当前目标」就没有操作对象。显示一个禁用按钮
 * 只会让人点一下才发现点不动。
 */
export function GoalChip({ graph, title, onAdjust }) {
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  // 面板贴哪一边、贴在哪：它宽约 150px，chip 在图谱头部靠左、在复习卡靠右，
  // 固定 right:0 会让左侧场景把面板挤出屏幕（实测截图上整个面板跑到视口外）。
  // **必须 position:fixed**：节点头是 `overflow-y:auto` 的滚动容器，absolute 子元素
  // 会被它裁掉——实测「移出目标」那一项直接看不见（面板第四行被 head 的边界切了）。
  const [pos, setPos] = useState(null)
  const boxRef = useRef(null)

  // 点外面收起：这层挂在抽屉的滚动内容里，不收会一直浮在段落上。
  // 手机上没有 hover，用 touchstart 比 click 早一帧，手感更「跟手」。
  useEffect(() => {
    if (!open) return
    const onDoc = (e) => {
      if (!boxRef.current?.contains(e.target)) setOpen(false)
    }
    document.addEventListener('touchstart', onDoc, true)
    document.addEventListener('mousedown', onDoc, true)
    return () => {
      document.removeEventListener('touchstart', onDoc, true)
      document.removeEventListener('mousedown', onDoc, true)
    }
  }, [open])

  // 打开时量一次位置（fixed 坐标），并把面板夹在视口里；滚动就收起——
  // fixed 不跟随滚动，留着会「浮在半空」，看着像 bug。
  useEffect(() => {
    if (!open || !boxRef.current) return
    const POP_W = 176
    const r = boxRef.current.getBoundingClientRect()
    setPos({
      top: r.bottom + 6,
      left: Math.min(Math.max(8, r.left), window.innerWidth - POP_W - 8),
    })
    const onScroll = () => setOpen(false)
    document.addEventListener('scroll', onScroll, true)
    return () => document.removeEventListener('scroll', onScroll, true)
  }, [open])

  const ag = activeGoal(graph)
  if (!ag) return null
  const { goal, weights } = ag
  const w = weights.get(title)
  const inGoal = w != null

  // 注意：失败不在这里吞掉——App 的 adjustGoal 已经 reportClient + toast，
  // 这里只要不把错误当成成功（不关面板）就行，否则用户会以为改成功了。
  const apply = async (weight) => {
    setBusy(true)
    try {
      await onAdjust(title, weight)
      setOpen(false)
    } catch {
      /* App 已上报并提示 */
    } finally {
      setBusy(false)
    }
  }

  return (
    <span className="goal-chip-wrap" ref={boxRef}>
      <button
        className={'goal-chip' + (inGoal ? ' in' : '')}
        onClick={() => apply(inGoal ? 0 : 2)}
        disabled={busy}
        title={
          inGoal
            ? `把「${title}」移出目标「${goal.title}」`
            : `把「${title}」加入目标「${goal.title}」（默认「相关」，点 ▾ 可改档）`
        }
      >
        {inGoal ? LEVEL_LABEL[w] : '+ 目标'}
      </button>
      <button
        className="goal-chip-caret"
        onClick={() => setOpen(!open)}
        disabled={busy}
        title="选择档位：核心 / 相关 / 了解"
        aria-label="选择目标档位"
      >
        ▾
      </button>
      {open && (
        <span
          className="goal-adj-pop"
          style={
            pos
              ? { position: 'fixed', top: pos.top, left: pos.left, right: 'auto', maxHeight: `calc(100vh - ${pos.top + 12}px)`, overflowY: 'auto' }
              : { visibility: 'hidden' }
          }
        >
          <span className="goal-adj-title" title={goal.title}>
            「{goal.title}」
            {inGoal ? ` · 当前${LEVEL_LABEL[w]}` : ' · 不在目标里'}
          </span>
          {[3, 2, 1].map((k) => (
            <button
              key={k}
              className={'chip' + (w === k ? ' active' : '')}
              onClick={() => apply(k)}
              disabled={busy}
            >
              {LEVEL_LABEL[k]}
            </button>
          ))}
          {inGoal && (
            <button className="chip" onClick={() => apply(0)} disabled={busy}>
              移出目标
            </button>
          )}
        </span>
      )}
    </span>
  )
}
