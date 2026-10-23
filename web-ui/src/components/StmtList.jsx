import { useState } from 'react'
import { Footnote } from './Footnote.jsx'
import { KIND_META } from './nodeShared.js'

/* 陈述列表卡：正文 + 来源徽章 + 脚注构建链 + 「用我的话说」+ 删除（二次确认）。
 * D26 从 NodeDetail 原样抽出（JSX 逐行保留），详情页与脑图抽屉共用。
 * onReplaceStart(s)：点「用我的话说」——调用方决定对话面板怎么响应 */
export function StmtList({ node, graph, onDelStmt, onReplaceStart, focusFid }) {
  const [confirmDel, setConfirmDel] = useState(null) // 正在二次确认删除的陈述 footnote_id
  const [delErr, setDelErr] = useState(null)

  return (
      <div className="card">
        <h3 className="sec-title">陈述</h3>
        {node.statements.map((s) => {
          // 陈述级变化标记（qql2 2026-10-21：具体到每一条，收起态一眼可见）——
          // 融合 / 新加 / AI 推断 待认可；节点转正后 AI 陈述跟着算已认可；
          // 用户手写（user）恒为已认可
          const fnk = (node.footnotes.find((f) => f.id === s.footnote_id) || {}).kind
          const approved = node.status === '正式' || node.status === '你的'
          const km = KIND_META[fnk] || null
          const showApproved = approved && fnk !== 'user' && fnk !== null
          const badge = fnk === 'user'
            ? { label: '已认可', cls: 'k-user' }
            : showApproved
              ? { label: '已认可', cls: 'k-user' }
              : km
          return (
          <p key={s.footnote_id} id={`stmt-${s.footnote_id}`} className="statement">
            {s.text}
            {badge && (
              <span className={`badge ${badge.cls} stmt-kind`} title="这条陈述怎么来的（点 ▸ 看依据/构建链）">
                {badge.label}
              </span>
            )}
            <Footnote fid={s.footnote_id} node={node} graph={graph} forceOpen={focusFid === s.footnote_id} />
            <button
              className="replace-btn"
              title="跟 AI 聊这一条，用你自己的话替换它——旧版连依据一起进历史（core-design 决策 #6）"
              onClick={() => onReplaceStart(s)}
            >
              用我的话说
            </button>
            {confirmDel === s.footnote_id ? (
              <>
                <button
                  className="replace-btn"
                  style={{ color: '#c44' }}
                  title="删除后 git 里有底；节点至少保留一条陈述"
                  onClick={async () => {
                    setDelErr(null)
                    try {
                      await onDelStmt(node.title, s.footnote_id, false)
                      setConfirmDel(null)
                    } catch (e) {
                      setDelErr(e.message)
                    }
                  }}
                >
                  确认删除
                </button>
                <button className="replace-btn" onClick={() => setConfirmDel(null)}>
                  取消
                </button>
              </>
            ) : (
              <button
                className="replace-btn"
                title="删除这条陈述（它的依据脚注一起删；节点至少保留一条）"
                onClick={() => setConfirmDel(s.footnote_id)}
              >
                删
              </button>
            )}
          </p>
          )
        })}
        {delErr && <div className="err-line">{delErr}</div>}
        {node.statements.length === 0 && <div className="muted">暂无陈述</div>}
      </div>
  )
}
