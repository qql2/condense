import { useCallback, useEffect, useState } from 'react'
import { goto } from '../App.jsx'

/* D27 学习目标：目标 × 节点 → 记忆权重（3 核心 / 2 相关 / 1 了解）。
 * 数据 goals.json（git 版本化）；AI 起草 → 一度邻居铺「相关」、二度铺「了解」→ 人认可。
 * 纪律与对话一致：AI 起草不算数，点「保存并激活」才落盘。 */

export const LEVEL_LABEL = { 3: '核心', 2: '相关', 1: '了解' }

/* 手动挑核心：搜索 + 点击加入/移除（key 缺失/不想用 AI 时的兜底路径） */
function ManualPicker({ graph, cores, onChange }) {
  const [q, setQ] = useState('')
  const hits = q.trim()
    ? graph.nodes.filter((n) => n.title.toLowerCase().includes(q.trim().toLowerCase()) && !cores.includes(n.title)).slice(0, 6)
    : []
  return (
    <div style={{ margin: '8px 0' }}>
      <input
        className="chat-input"
        placeholder="搜节点加为核心（可加多个）"
        value={q}
        onChange={(e) => setQ(e.target.value)}
      />
      {hits.length > 0 && (
        <div style={{ display: 'grid', gap: 4, marginBottom: 6 }}>
          {hits.map((n) => (
            <button
              key={n.title}
              className="brain-hit"
              onClick={() => {
                onChange([...cores, n.title])
                setQ('')
              }}
            >
              {n.title}
            </button>
          ))}
        </div>
      )}
      {cores.length > 0 && (
        <div style={{ display: 'grid', gap: 4 }}>
          {cores.map((t) => (
            <div key={t} className="goal-list-row">
              <span className="badge s-ok">核心</span>
              <span style={{ minWidth: 0, overflowWrap: 'anywhere', flex: 1 }}>{t}</span>
              <button className="replace-btn" onClick={() => onChange(cores.filter((x) => x !== t))}>
                删
              </button>
            </div>
          ))}
        </div>
      )}
      {cores.length === 0 && <div className="muted small">还没挑核心节点——核心 = 不掌握就做不成这件事</div>}
    </div>
  )
}

/* 传播：核心=3；一度邻居=2；二度邻居=1。只填空，不降已定档。 */
export function spreadWeights(graph, cores) {
  const nb = (t) => {
    const n = graph.nodes.find((x) => x.title === t)
    const out = []
    if (n) for (const e of n.edges || []) out.push(e.to)
    for (const x of graph.nodes) for (const e of x.edges || []) if (e.to === t) out.push(x.title)
    return out
  }
  const w = new Map(cores.filter((t) => graph.nodes.some((x) => x.title === t)).map((t) => [t, 3]))
  const ring1 = new Map()
  for (const c of w.keys()) {
    const ns = nb(c).filter((t) => !w.has(t))
    ring1.set(c, ns)
    for (const t of ns) w.set(t, 2)
  }
  for (const ns of ring1.values())
    for (const t1 of ns)
      for (const t2 of nb(t1)) if (!w.has(t2)) w.set(t2, 1)
  return w
}

/* 活跃目标的权重表（graph.goals → Map）——Recall 过滤与脑图滤镜共用 */
export function activeWeights(graph) {
  const g = graph?.goals
  if (!g?.active) return null
  const goal = (g.goals || []).find((x) => x.id === g.active)
  if (!goal) return null
  return { goal, weights: new Map(Object.entries(goal.nodes || {})) }
}

export function GoalsPanel({ graph, onReload }) {
  const [goals, setGoals] = useState(null)
  const [err, setErr] = useState(null)
  const [busy, setBusy] = useState(false)
  // 新建向导：null → 'drafting'（输入口述）→ 'preview'（AI 草稿预览）
  const [wizard, setWizard] = useState(null)
  const [desc, setDesc] = useState('')
  const [draft, setDraft] = useState(null) // {title, cores, weights}
  const [draftTitle, setDraftTitle] = useState('')

  const load = useCallback(() => {
    fetch('/api/goals')
      .then((r) => r.json())
      .then((j) => {
        if (!j.ok) throw new Error(j.error || '读取目标失败')
        setGoals(j.goals)
      })
      .catch((e) => setErr(e.message))
  }, [])

  useEffect(load, [load])

  const draftGoal = () => {
    if (!desc.trim()) return
    setBusy(true)
    setErr(null)
    fetch('/api/goal/draft', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ description: desc.trim() }),
    })
      .then((r) => r.json())
      .then((j) => {
        if (!j.ok) throw new Error(j.error || 'AI 起草失败')
        const weights = spreadWeights(graph, j.cores)
        setDraft({ cores: j.cores.filter((c) => weights.get(c) === 3), weights })
        setDraftTitle(j.title)
        setWizard('preview')
      })
      .catch((e) => setErr(e.message))
      .finally(() => setBusy(false))
  }

  const saveDraft = () => {
    if (!draft) return
    setBusy(true)
    setErr(null)
    const nodes = {}
    for (const [t, w] of draft.weights) nodes[t] = w
    fetch('/api/goal/save', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: draftTitle.trim() || '未命名目标', note: desc.trim(), nodes, via: 'draft' }),
    })
      .then((r) => r.json())
      .then((j) => {
        if (!j.ok) throw new Error(j.error || '保存失败')
        setGoals(j.goals)
        setWizard(null)
        setDraft(null)
        setDesc('')
        onReload?.()
      })
      .catch((e) => setErr(e.message))
      .finally(() => setBusy(false))
  }

  const activate = (goal_id) => {
    setBusy(true)
    fetch('/api/goal/activate', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ goal_id }),
    })
      .then((r) => r.json())
      .then((j) => {
        if (!j.ok) throw new Error(j.error || '切换失败')
        setGoals(j.goals)
        onReload?.()
      })
      .catch((e) => setErr(e.message))
      .finally(() => setBusy(false))
  }

  const removeGoal = (goal_id) => {
    setBusy(true)
    fetch('/api/goal/delete', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ goal_id }),
    })
      .then((r) => r.json())
      .then((j) => {
        if (!j.ok) throw new Error(j.error || '删除失败')
        setGoals(j.goals)
        onReload?.()
      })
      .catch((e) => setErr(e.message))
      .finally(() => setBusy(false))
  }

  const active = goals?.active ? (goals.goals || []).find((g) => g.id === goals.active) : null
  const cnt = (g) => {
    const c = { 3: 0, 2: 0, 1: 0 }
    for (const [, w] of Object.entries(g.nodes || {})) c[w] = (c[w] || 0) + 1
    return c
  }

  return (
    <div className="card">
      <h3 className="sec-title">学习目标</h3>
      <div className="muted small" style={{ marginBottom: 10 }}>
        不同目的要背的知识不一样。目标 = 一份「哪些节点要背、背到什么程度」的清单；激活后复习只排目标内的节点，脑图只亮目标内的知识。
      </div>

      {err && <div className="err-line">{err}</div>}

      {wizard === null && (
        <>
          {goals && (goals.goals || []).length > 0 && (
            <div style={{ display: 'grid', gap: 8, marginBottom: 10 }}>
              {goals.goals.map((g) => {
                const c = cnt(g)
                const isActive = goals.active === g.id
                return (
                  <div key={g.id} className={'goal-item' + (isActive ? ' goal-active' : '')}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <span style={{ fontWeight: 600, minWidth: 0, overflowWrap: 'anywhere' }}>{g.title}</span>
                      <span className={'badge s-' + (isActive ? 'ok' : 'cand')}>{isActive ? '使用中' : '未激活'}</span>
                      <span className="muted small">
                        核心 {c[3] || 0} · 相关 {c[2] || 0} · 了解 {c[1] || 0}
                      </span>
                    </div>
                    <div style={{ display: 'flex', gap: 8, marginTop: 6, flexWrap: 'wrap' }}>
                      {!isActive && (
                        <button className="replace-btn" disabled={busy} onClick={() => activate(g.id)}>
                          激活
                        </button>
                      )}
                      <button className="replace-btn" disabled={busy} onClick={() => goto('brain')}>
                        脑图看版图
                      </button>
                      <button
                        className="replace-btn"
                        style={{ color: '#c44' }}
                        disabled={busy}
                        onClick={() => removeGoal(g.id)}
                      >
                        删除
                      </button>
                    </div>
                  </div>
                )
              })}
            </div>
          )}
          <button className="approve-btn" disabled={busy} onClick={() => setWizard('drafting')}>
            + 新目标（口述一句，AI 起草）
          </button>
          <button
            className="replace-btn"
            style={{ marginLeft: 10 }}
            disabled={busy}
            onClick={() =>
              setDraft({
                title: '',
                cores: [],
                weights: new Map(),
                manual: true, // 不走 AI：自己挑核心，传播兜底照旧
              })
            }
          >
            + 新目标（自己挑节点）
          </button>
        </>
      )}

      {draft?.manual && wizard === null && (
        <>
          <input
            className="chat-input"
            placeholder="目标名，比如：做手部交互 demo"
            value={draft.title}
            onChange={(e) => setDraft({ ...draft, title: e.target.value })}
          />
          <ManualPicker graph={graph} cores={draft.cores} onChange={(cores) => setDraft({ ...draft, cores, weights: spreadWeights(graph, cores) })} />
          <div className="muted small" style={{ margin: '8px 0' }}>
            传播后合计：核心 {draft.cores.length} · 相关{' '}
            {[...draft.weights.values()].filter((w) => w === 2).length} · 了解{' '}
            {[...draft.weights.values()].filter((w) => w === 1).length}
          </div>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button className="approve-btn" disabled={busy || !draft.title.trim() || draft.cores.length === 0} onClick={saveDraft}>
              保存并激活
            </button>
            <button className="org-cancel" disabled={busy} onClick={() => setDraft(null)}>
              取消
            </button>
          </div>
        </>
      )}

      {wizard === 'drafting' && (
        <>
          <textarea
            className="chat-input"
            rows={2}
            value={desc}
            placeholder="这个目标要做成什么？比如：我要做一个 XREAL 手部交互的 demo，能抓取和放置物体"
            onChange={(e) => setDesc(e.target.value)}
          />
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button className="approve-btn" disabled={busy || !desc.trim()} onClick={draftGoal}>
              {busy ? 'AI 挑选中…' : 'AI 起草核心'}
            </button>
            <button className="org-cancel" disabled={busy} onClick={() => { setWizard(null); setErr(null) }}>
              取消
            </button>
          </div>
        </>
      )}

      {wizard === 'preview' && draft && (
        <>
          <div style={{ margin: '4px 0 8px' }}>
            <div className="muted small" style={{ marginBottom: 4 }}>目标名（可改）</div>
            <input className="chat-input" value={draftTitle} onChange={(e) => setDraftTitle(e.target.value)} />
          </div>
          <div className="muted small" style={{ marginBottom: 4 }}>
            AI 定的核心（{draft.cores.length} 个）——不认可的直接删行；邻居已自动铺成相关/了解：
          </div>
          <div style={{ display: 'grid', gap: 4, marginBottom: 10 }}>
            {draft.cores.map((t) => (
              <div key={t} style={{ display: 'flex', gap: 8, alignItems: 'flex-start' }}>
                <span className="badge k-written">核心</span>
                <span style={{ minWidth: 0, overflowWrap: 'anywhere' }}>{t}</span>
                <button
                  className="replace-btn"
                  style={{ marginLeft: 'auto', flexShrink: 0 }}
                  onClick={() => {
                    const weights = new Map(draft.weights)
                    weights.delete(t)
                    setDraft({ ...draft, cores: draft.cores.filter((x) => x !== t), weights })
                  }}
                >
                  删
                </button>
              </div>
            ))}
          </div>
          <div className="muted small" style={{ marginBottom: 8 }}>
            传播后合计：核心 {draft.cores.length} · 相关{' '}
            {[...draft.weights.values()].filter((w) => w === 2).length} · 了解{' '}
            {[...draft.weights.values()].filter((w) => w === 1).length}（其余 {graph.nodes.length - draft.weights.size} 个节点不进这个目标）
          </div>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button className="approve-btn" disabled={busy} onClick={saveDraft}>
              保存并激活
            </button>
            <button className="org-cancel" disabled={busy} onClick={() => setWizard('drafting')}>
              重新口述
            </button>
          </div>
        </>
      )}

      {goals?.goals?.length > 0 && goals.goals.some((g) => g.log?.length > 0) && (
        <details className="muted small" style={{ marginTop: 10 }}>
          <summary style={{ cursor: 'pointer' }}>目标变更记录</summary>
          {goals.goals.map((g) => (
            <div key={g.id} style={{ marginTop: 6 }}>
              <b>{g.title}</b>
              {(g.log || []).map((l, i) => (
                <div key={i}>
                  {l.at} · {l.what}
                </div>
              ))}
            </div>
          ))}
        </details>
      )}
    </div>
  )
}
