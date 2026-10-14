import { useMemo, useState } from 'react'
import { goto } from '../App.jsx'

const STATUS_LABEL = { 候选: 'cand', 正式: 'ok', 你的: 'mine' }

export default function GraphView({ graph }) {
  const [q, setQ] = useState('')
  const [tab, setTab] = useState('all')

  const list = useMemo(() => {
    let ns = graph.nodes
    if (tab === '候选') ns = ns.filter((n) => n.status === '候选')
    if (tab === '正式') ns = ns.filter((n) => n.status === '正式')
    if (tab === '你的') ns = ns.filter((n) => n.status === '你的')
    if (q.trim()) {
      const k = q.trim().toLowerCase()
      ns = ns.filter(
        (n) =>
          n.title.toLowerCase().includes(k) ||
          n.statements.some((s) => s.text.toLowerCase().includes(k))
      )
    }
    return ns
  }, [graph, q, tab])

  return (
    <>
      <div className="stats-row">
        <div className="stat">
          <b>{graph.counts.nodes}</b>
          <span>节点</span>
        </div>
        <div className="stat">
          <b>{graph.counts.statements}</b>
          <span>陈述</span>
        </div>
        <div className="stat clickable" onClick={() => goto('review')}>
          <b className={graph.counts.ai_inferred > 0 ? 'warn-text' : ''}>
            {graph.counts.ai_inferred}
          </b>
          <span>待审</span>
        </div>
      </div>

      <input
        className="search"
        placeholder="搜节点名或陈述内容…"
        value={q}
        onChange={(e) => setQ(e.target.value)}
      />

      <div className="filter-row">
        {['all', '候选', '正式', '你的'].map((t) => (
          <button key={t} className={'chip' + (tab === t ? ' active' : '')} onClick={() => setTab(t)}>
            {t === 'all' ? '全部' : t}
          </button>
        ))}
      </div>

      <div className="node-list">
        {list.map((n) => (
          <div key={n.title} className="card node-card" onClick={() => goto('node', n.title)}>
            <div className="node-head">
              <span className="node-title">{n.title}</span>
              <span className={`badge s-${STATUS_LABEL[n.status] || 'cand'}`}>{n.status}</span>
            </div>
            <div className="node-meta">
              {n.statements.length} 句 · {n.edges.length} 条边
              {n.built.length > 1 && ` · ${n.built.length} 次构建`}
            </div>
            <div className="node-snippet">
              {n.statements[0]?.text?.slice(0, 60)}
              {(n.statements[0]?.text?.length || 0) > 60 ? '…' : ''}
            </div>
          </div>
        ))}
        {list.length === 0 && <div className="muted center pad">没有匹配的节点</div>}
      </div>
    </>
  )
}
