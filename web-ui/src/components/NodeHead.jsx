import { useState } from 'react'
import { VIA_LABEL, fmtTime } from './nodeShared.js'
import { NextPendingBtn } from './NextPendingBtn.jsx'
import { GoalChip } from './GoalChip.jsx'

/* 节点头卡：AI 修改摘要 + 标题/状态/认可/下一个待处理/改名 + 构建历史折叠。
 * D26 从 NodeDetail 原样抽出（JSX 逐行保留），详情页与脑图抽屉共用。
 * onNext(title)：跳下一个待处理——调用方决定怎么跳（详情页走 hash，脑图走飞行）
 * onGoal(title, weight)：收进/移出当前学习目标（v0.9.36，抽屉与详情页同一份） */
export function NodeHead({ node, graph, onApprove, onRename, onNext, onGoal }) {
  const canApprove = node.status === '候选'
  const [renaming, setRenaming] = useState(false)
  const [newTitle, setNewTitle] = useState('')
  const [renameErr, setRenameErr] = useState(null)
  const [renameNote, setRenameNote] = useState(null)
  // 修改历史折叠（qql2 2026-10-21）：null=自动（≤4 条默认展开），true/false=用户点过
  const [builtOpen, setBuiltOpen] = useState(null)

  // 改名影响面：有多少条**别的节点**的边指向它——title 即身份（D1），这些边要一起改
  const incoming = (graph?.nodes || []).reduce(
    (n, x) => n + (x.edges || []).filter((e) => e.to === node.title).length,
    0,
  )

  const submitRename = async () => {
    setRenameErr(null)
    try {
      const j = await onRename(node.title, newTitle.trim())
      setRenaming(false)
      setRenameNote(`已改名，连带更新了 ${j.edges_updated} 条指向它的边`)
    } catch (e) {
      setRenameErr(e.message)
    }
  }

  return (
    <>
      {(() => {
        // AI 修改摘要（qql2 2026-10-21）：AI 对这个节点做了什么，一眼可见。
        // 数 built 里 AI 的事件：extract=新加陈述、merge=融合归并（含删旧）。
        const ai = node.built || []
        const nExtract = ai.filter((b) => b.by === 'ai' && b.via === 'extract').length
        const nMerge = ai.filter((b) => b.via === 'merge').length
        return (nExtract + nMerge > 0) && (
          <div className="card detail-head">
            <div className="muted small ai-ops">
              AI 修改：{[
                nExtract > 0 && `新加 ${nExtract} 条陈述`,
                nMerge > 0 && `融合 ${nMerge} 次`,
              ].filter(Boolean).join(' · ')}
              （各陈述的徽章与构建链见下方详情）
            </div>
          </div>
        )
      })()}
      <div className="card detail-head">
        <div className="node-head">
          <h2 className="detail-title">{node.title}</h2>
          <span className={`badge s-${node.status === '正式' ? 'ok' : node.status === '你的' ? 'mine' : 'cand'}`}>
            {node.status}
          </span>
          {/* 目标档位开关（v0.9.36）：紧挨状态徽章——它说的是「这个节点对我现在重要吗」，
              跟状态（正式/候选）是同一个层面的判断，不该被推到「改名」那一组操作里。 */}
          {onGoal && <GoalChip graph={graph} title={node.title} onAdjust={onGoal} />}
          {canApprove ? (
            <button
              className="approve-btn"
              title="认可 = 节点 + 它连出去的边一起转正（core-design §3.3）"
              onClick={() => onApprove(node.title)}
            >
              认可
            </button>
          ) : (
            <>
              <span className="muted approve-note">
                {node.status === '你的' ? '你的 · 终态' : '已认可 · 进复习队列'}
              </span>
              {/* qql2 2026-10-21：认可完直接跳下一个待处理节点，别退回图谱再找。
                  2026-10-25 修：判据里补上目标优先级（目标内清完才轮目标外），
                  逻辑与文案都在 NextPendingBtn 里，与脑图抽屉共用一份。 */}
              <NextPendingBtn graph={graph} current={node.title} onNext={onNext} />
            </>
          )}
          <button
            className="rename-btn"
            title="改节点名——title 即身份（D1），指向它的边会一起改过去"
            onClick={() => {
              setRenaming(!renaming)
              setNewTitle(node.title)
              setRenameErr(null)
              setRenameNote(null)
            }}
          >
            改名
          </button>
        </div>

        {renaming && (
          <div className="rename-box">
            <input
              className="chat-input"
              value={newTitle}
              onChange={(e) => setNewTitle(e.target.value)}
              placeholder="新的节点名"
            />
            <div className="muted small">
              有 {incoming} 条别的节点的边指向它——改名会把它们一起改过去，不会留悬空引用。
            </div>
            <div className="org-actions">
              <button className="approve-btn" onClick={submitRename} disabled={!newTitle.trim()}>
                确认改名
              </button>
              <button className="org-cancel" onClick={() => setRenaming(false)}>
                取消
              </button>
            </div>
          </div>
        )}
        {renameNote && <div className="ok-line">{renameNote}</div>}
        {renameErr && <div className="err-line">{renameErr}</div>}
        {(() => {
          // qql2 2026-10-21：修改次数多时构建链很长很长——默认折叠，点击展开
          const long = (node.built || []).length > 4
          const open = long ? (builtOpen === null ? false : builtOpen) : true
          return (
            <>
              {long && (
                <div
                  className="muted small built-toggle"
                  style={{ cursor: 'pointer', userSelect: 'none' }}
                  onClick={() => setBuiltOpen(!open)}
                >
                  {open ? '▾' : '▸'} 修改历史 {(node.built || []).length} 条{open ? '' : '（点击展开）'}
                </div>
              )}
              {open && (
                <div className="built-line">
                  {node.built.map((b, i) => (
                    <div key={i} className="muted">
                      {b.by === 'ai' ? `AI 提取 · ${b.model || ''}` : VIA_LABEL[b.via] || '口述录入'} ·
                      {fmtTime(b.at)}
                      {b.src && ` · ${b.via === 'merge' ? b.src : `来自 ${b.src}`}`}
                    </div>
                  ))}
                </div>
              )}
            </>
          )
        })()}
      </div>
    </>
  )
}
