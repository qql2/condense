import { useState } from 'react'
import { goto } from '../App.jsx'

const KIND_META = {
  ai_written: { label: 'AI 有据', cls: 'k-written' },
  ai_inferred: { label: 'AI 推断 ⚠', cls: 'k-inferred' },
  user: { label: '你的话', cls: 'k-user' },
}

const fmtTime = (t) => (t || '').replace('T', ' ')

const EDGE_LABEL = {
  Base: '基于', Child: '子话题', Use: '用到', Mention: '提及', Contradicts: '矛盾',
}

function Footnote({ fid, node }) {
  const [open, setOpen] = useState(false)
  const fn = node.footnotes.find((f) => f.id === fid)
  if (!fn) return null
  const km = KIND_META[fn.kind] || { label: fn.kind || '边说明', cls: 'k-edge' }
  return (
    <span className="fn-wrap">
      <sup className="fn-mark" onClick={(e) => { e.stopPropagation(); setOpen(!open) }}>
        {open ? '▾' : '▸'}
      </sup>
      {open && (
        <span className="fn-body">
          <span className={`badge ${km.cls}`}>{km.label}</span>
          {fn.by && <span className="muted"> {fn.by} · {fmtTime(fn.at)}</span>}
          {fn.text && <div className="fn-text">{fn.text}</div>}
          {fn.citations.map((c, i) => (
            <div key={i} className="citation">
              <div className="cit-src">依据《{c.file}:{c.line}》</div>
              <blockquote className="cit-quote">{c.quote}</blockquote>
            </div>
          ))}
          {fn.history.length > 0 && (
            <div className="fn-history">
              {fn.history.map((h, i) => (
                <div key={i} className="hist-item">
                  <span className="muted">历史[{h.kind} · {h.at}]：</span>
                  {h.content}
                  {h.citation && (
                    <div className="citation">
                      <div className="cit-src">依据《{h.citation.file}:{h.citation.line}》</div>
                      <blockquote className="cit-quote">{h.citation.quote}</blockquote>
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </span>
      )}
    </span>
  )
}

export default function NodeDetail({ node, onApprove }) {
  const canApprove = node.status === '候选'
  return (
    <>
      <button className="back" onClick={() => goto('graph')}>← 返回图谱</button>

      <div className="card detail-head">
        <div className="node-head">
          <h2 className="detail-title">{node.title}</h2>
          <span className={`badge s-${node.status === '正式' ? 'ok' : node.status === '你的' ? 'mine' : 'cand'}`}>
            {node.status}
          </span>
          {canApprove ? (
            <button
              className="approve-btn"
              title="认可 = 节点 + 它连出去的边一起转正（core-design §3.3）"
              onClick={() => onApprove(node.title)}
            >
              认可
            </button>
          ) : (
            <span className="muted approve-note">
              {node.status === '你的' ? '你的 · 终态' : '已认可 · 进复习队列'}
            </span>
          )}
        </div>
        <div className="built-line">
          {node.built.map((b, i) => (
            <div key={i} className="muted">
              {b.by === 'ai' ? `AI 提取 · ${b.model || ''}` : '口述录入'} · {fmtTime(b.at)}
              {b.src && ` · 来自 ${b.src}`}
            </div>
          ))}
        </div>
      </div>

      <div className="card">
        <h3 className="sec-title">陈述</h3>
        {node.statements.map((s) => (
          <p key={s.footnote_id} className="statement">
            {s.text}
            <Footnote fid={s.footnote_id} node={node} />
          </p>
        ))}
        {node.statements.length === 0 && <div className="muted">暂无陈述</div>}
      </div>

      <div className="card">
        <h3 className="sec-title">关系（{node.edges.length}）</h3>
        {node.edges.map((e, i) => (
          <div key={i} className="edge-item" onClick={() => goto('node', e.to)}>
            <span className={`edge-type t-${e.type}`}>{EDGE_LABEL[e.type] || e.type}</span>
            <span className="edge-to">{e.to}</span>
            <div className="edge-note">{e.note_text}</div>
          </div>
        ))}
        {node.edges.length === 0 && <div className="muted">暂无边</div>}
      </div>
    </>
  )
}
