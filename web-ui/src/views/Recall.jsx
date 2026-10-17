import { useEffect, useMemo, useState } from 'react'
import { goto } from '../App.jsx'

// ── 复习（P1-4，D9）：Anki 同款间隔重复 ──
// 队列前端自己算（graph.json 带 status+srs，不加 GET 接口）；评分走 POST /api/review，
// 写盘由后端做（只动 srs 行），与 approve/speak/replace 同一条纪律。

/** 今天（浏览器本地日期；单人自用，时区即上海）。offsetDays=1 → 明天 */
export function todayStr(offsetDays = 0) {
  const d = new Date(Date.now() + offsetDays * 86400000)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

/** 复习队列：只排「正式/你的」（候选没过你的眼，不算数，core-design ③）。
 *  mode='due'（默认）：新卡（due 空）排最前，其余按 due 升序（逾期的自然排最前面）。
 *  mode='degree'（D17）：连接数（出边+入边）降序——枢纽节点先复习；同度数再按到期升序 → 新卡前 → title。 */
export function buildQueue(nodes, today, mode = 'due') {
  const inMap = new Map()
  for (const n of nodes) {
    for (const e of n.edges || []) inMap.set(e.to, (inMap.get(e.to) || 0) + 1)
  }
  const degree = (n) => (n.edges?.length || 0) + (inMap.get(n.title) || 0)
  const list = nodes
    .filter((n) => (n.status === '正式' || n.status === '你的') && (!n.srs.due || n.srs.due <= today))
  if (mode === 'degree') {
    return list.sort((a, b) => {
      const d = degree(b) - degree(a)
      if (d !== 0) return d
      const an = !a.srs.due
      const bn = !b.srs.due
      if (an !== bn) return an ? -1 : 1
      if (!an && a.srs.due !== b.srs.due) return a.srs.due < b.srs.due ? -1 : 1
      return a.title.localeCompare(b.title)
    })
  }
  return list.sort((a, b) => {
      const an = !a.srs.due
      const bn = !b.srs.due
      if (an !== bn) return an ? -1 : 1
      if (!an && a.srs.due !== b.srs.due) return a.srs.due < b.srs.due ? -1 : 1
      return a.title.localeCompare(b.title)
    })
}

/** 邻居：出边 + 入边（学习辅助取全集——「旁边是什么往往比它本身更容易想起来」） */
function neighborsOf(graph, node) {
  const out = node.edges.map((e) => ({ dir: '→', title: e.to }))
  const inc = graph.nodes
    .filter((n) => n.edges.some((e) => e.to === node.title))
    .map((n) => ({ dir: '←', title: n.title }))
  const seen = new Set()
  return [...out, ...inc].filter((x) => !seen.has(x.title) && seen.add(x.title))
}

/** 邻居到期状态（core-design ④：没复习过 / 今天到期 / N 天后） */
function dueLabel(n, today) {
  if (n.status === '候选') return '候选'
  if (!n.srs.due) return '没复习过'
  const diff = daysBetweenLocal(n.srs.due, today)
  if (diff <= 0) return diff === 0 ? '今天到期' : `逾期 ${-diff} 天`
  return `${diff} 天后`
}

function daysBetweenLocal(a, b) {
  return Math.round((new Date(a + 'T00:00:00') - new Date(b + 'T00:00:00')) / 86400000)
}

function StatusBadge({ status }) {
  const cls = status === '正式' ? 'badge s-ok' : status === '你的' ? 'badge s-mine' : 'badge s-cand'
  return <span className={cls}>{status}</span>
}

// 跳过（D17 补充，RemNote 同款）：临时埋卡 4 小时——localStorage 记 {title: 到期时间戳}，
// 不写数据文件、不动 SM-2 状态；时间一过自动回队列。
const SKIP_KEY = 'condense-skip-until'
const SKIP_MS = 4 * 3600 * 1000
const loadSkipMap = () => {
  try {
    const v = JSON.parse(localStorage.getItem(SKIP_KEY) || '{}')
    return v && typeof v === 'object' ? v : {}
  } catch {
    return {}
  }
}

const RATINGS = [
  ['forgot', '忘了', '1'],
  ['hard', '有点难', '2'],
  ['good', '记得', '3'],
  ['easy', '太简单', '4'],
]

export default function Recall({ graph, onRate }) {
  const today = todayStr()
  const [sortMode, setSortMode] = useState(() => {
    try {
      return localStorage.getItem('condense-recall-sort') === 'degree' ? 'degree' : 'due'
    } catch {
      return 'due'
    }
  })
  const setSort = (m) => {
    setSortMode(m)
    try {
      localStorage.setItem('condense-recall-sort', m)
    } catch {
      /* 无痕模式等存不了就算了 */
    }
  }
  const [stage, setStage] = useState('queue') // queue | card | done
  const [queue, setQueue] = useState([])
  const [idx, setIdx] = useState(0)
  const [revealed, setRevealed] = useState(false)
  const [busy, setBusy] = useState(false)
  const [openNb, setOpenNb] = useState(null) // 就地展开的邻居 title（展开看陈述+就地评分，不跳页）
  const [justRated, setJustRated] = useState([]) // 本轮就地复习过的邻居 title
  const [skipMap, setSkipMap] = useState(loadSkipMap) // 跳过的卡 {title: 到期时间戳}
  const [skippedCount, setSkippedCount] = useState(0) // 本次会话跳过几张（完成页报数用）

  const formal = useMemo(
    () => graph.nodes.filter((n) => n.status === '正式' || n.status === '你的'),
    [graph],
  )
  const dueToday = useMemo(
    () =>
      buildQueue(graph.nodes, today, sortMode).filter(
        (n) => (skipMap[n.title] || 0) <= Date.now(), // 跳过中的卡不进队列，时间一过自然回来
      ),
    [graph, today, sortMode, skipMap],
  )
  // 连接数展示（度数 = 出边 + 入边）
  const degreeOf = useMemo(() => {
    const m = new Map()
    for (const n of graph.nodes) {
      for (const e of n.edges || []) m.set(e.to, (m.get(e.to) || 0) + 1)
    }
    return (n) => (n.edges?.length || 0) + (m.get(n.title) || 0)
  }, [graph])
  const dueTomorrow = useMemo(() => {
    const tmr = todayStr(1)
    return formal.filter((n) => n.srs.due && n.srs.due === tmr).length
  }, [formal, today])

  const start = () => {
    setQueue(dueToday.map((n) => n.title))
    setIdx(0)
    setRevealed(false)
    setStage('card')
  }

  // 键盘：翻面前空格/回车=显示答案；翻面后 1-4 评分
  useEffect(() => {
    if (stage !== 'card') return
    const onKey = (e) => {
      if (!revealed && (e.key === ' ' || e.key === 'Enter')) {
        e.preventDefault()
        setRevealed(true)
      } else if (revealed && !openNb && ['1', '2', '3', '4'].includes(e.key)) {
        e.preventDefault()
        rate(RATINGS[Number(e.key) - 1][0])
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [stage, revealed, openNb, idx, queue, busy])

  const rate = async (rating) => {
    if (busy || idx >= queue.length) return
    setBusy(true)
    try {
      await onRate(queue[idx], rating)
      setRevealed(false)
      if (idx + 1 >= queue.length) setStage('done')
      else setIdx(idx + 1)
    } finally {
      setBusy(false)
    }
  }

  // 就地复习邻居（问题 1）：写盘仍走 onRate（POST /api/review，同一条纪律），
  // 但不推进主卡进度——顺手复习邻居不该打乱主队列节奏。
  // 若它排在主卡之后，评完从队列摘掉：复习过就不用再排一次（摘前面的会挪动 idx，故只摘后面的）。
  // 跳过：当前卡移出本次队列，记 4 小时免见期；idx 不动，下一张滑上来
  const skip = () => {
    const title = queue[idx]
    if (!title) return
    const until = Date.now() + SKIP_MS
    setSkipMap((m) => {
      const next = { ...m, [title]: until }
      try {
        localStorage.setItem(SKIP_KEY, JSON.stringify(next))
      } catch {
        /* 存不了就只影响本次会话 */
      }
      return next
    })
    setSkippedCount((c) => c + 1)
    setRevealed(false)
    const rest = queue.filter((_, i) => i !== idx)
    if (rest.length === 0) setStage('done')
    else setQueue(rest)
  }

  const rateNeighbor = async (title, rating) => {
    if (busy) return
    setBusy(true)
    try {
      await onRate(title, rating)
      setJustRated((prev) => (prev.includes(title) ? prev : [...prev, title]))
      setQueue((q) => (q.indexOf(title) > idx ? q.filter((t) => t !== title) : q))
      setOpenNb(null)
    } finally {
      setBusy(false)
    }
  }

  // ── 队列页 ──
  if (stage === 'queue') {
    const newCount = dueToday.filter((n) => !n.srs.due).length
    return (
      <>
        <div className="card pad">
          <h3 className="sec-title">今日到期 · {dueToday.length} 张</h3>
          <div className="muted small" style={{ marginTop: 4 }}>
            只排「正式」和「你的」节点——候选还没过你的眼，不算数。新卡 {newCount} 张。
          </div>
          <div className="filter-row" style={{ marginTop: 8 }}>
            {[
              ['due', '到期优先'],
              ['degree', '连接数优先'],
            ].map(([m, label]) => (
              <button key={m} className={'chip' + (sortMode === m ? ' active' : '')} onClick={() => setSort(m)}>
                {label}
              </button>
            ))}
          </div>
          {dueToday.length === 0 ? (
            <div className="ok-line">✅ 今天没有到期的。{dueTomorrow > 0 ? `明天有 ${dueTomorrow} 张。` : ''}</div>
          ) : (
            <button className="recall-start" onClick={start}>
              开始复习（{dueToday.length}）
            </button>
          )}
        </div>
        {dueToday.length > 0 && (
          <div className="card">
            <h3 className="sec-title">队列预览</h3>
            {dueToday.map((n) => (
              <div key={n.title} className="recall-neighbor" onClick={() => goto('node', n.title)}>
                <span className="rn-title">{n.title}</span>
                <StatusBadge status={n.status} />
                <span className="rn-due">{degreeOf(n)} 连接</span>
                <span className="rn-due">{n.srs.due ? (n.srs.due <= today ? (n.srs.due === today ? '今天到期' : '逾期') : '') : '新卡'}</span>
              </div>
            ))}
          </div>
        )}
      </>
    )
  }

  // ── 完成页 ──
  if (stage === 'done') {
    return (
      <div className="card pad">
        <div className="ok-line">
          ✅ 今天 {queue.length} 张完成。{skippedCount > 0 && `跳过 ${skippedCount} 张（4 小时内陆续回来）。`}
          {dueTomorrow > 0 ? `明天还有 ${dueTomorrow} 张。` : '没有排到明天的卡。'}
        </div>
        <button className="recall-start" onClick={() => goto('graph')}>
          返回图谱
        </button>
      </div>
    )
  }

  // ── 卡片页 ──
  const node = graph.nodes.find((n) => n.title === queue[idx])
  if (!node) {
    return (
      <div className="card pad">
        <div className="muted">节点不见了</div>
        <button className="recall-start" onClick={() => setStage('queue')}>返回队列</button>
      </div>
    )
  }
  const neighbors = neighborsOf(graph, node)

  const handleNeighbor = (title) => {
    // 当场处理：到期邻居插队到当前卡后面（core-design ④「到期的可以当场处理」）
    setQueue((q) => {
      if (q.includes(title)) return q
      const copy = [...q]
      copy.splice(idx + 1, 0, title)
      return copy
    })
  }

  return (
    <>
      <div className="recall-progress">
        <button className="recall-back" onClick={() => setStage('queue')}>‹ 退出</button>
        <span className="muted small">
          {idx + 1} / {queue.length}
        </span>
      </div>
      <div className="card pad">
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <h3 className="detail-title" style={{ margin: 0 }} onClick={() => goto('node', node.title)}>
            {node.title}
          </h3>
          <StatusBadge status={node.status} />
        </div>

        {!revealed ? (
          <div style={{ marginTop: 18 }}>
            <div className="muted small">回忆这个概念的内容，想不起来再翻面。</div>
            <button className="recall-start" onClick={() => setRevealed(true)}>
              显示答案（空格）
            </button>
          </div>
        ) : (
          <>
            <div style={{ marginTop: 8 }}>
              {node.statements.map((st) => (
                <div key={st.footnote_id} className="statement">
                  {st.text}
                </div>
              ))}
            </div>

            {neighbors.length > 0 && (
              <div style={{ marginTop: 14 }}>
                <div className="sec-title">邻居 · {neighbors.length}（点标题就地展开，不跳页）</div>
                {neighbors.map((nb) => {
                  const n = graph.nodes.find((x) => x.title === nb.title)
                  if (!n) return null
                  const label = dueLabel(n, today)
                  const due = label === '今天到期' || label.startsWith('逾期')
                  const ratedNow = justRated.includes(nb.title)
                  const pending = queue.slice(idx + 1).includes(nb.title)
                  const open = openNb === nb.title
                  const canRate = n.status === '正式' || n.status === '你的'
                  return (
                    <div key={nb.title}>
                      <div className="recall-neighbor">
                        <span className="rn-dir">{nb.dir}</span>
                        <span className="rn-title" onClick={() => setOpenNb(open ? null : nb.title)}>
                          {open ? '▾' : '▸'} {nb.title}
                        </span>
                        {ratedNow && <span className="rn-rated">✓ 刚复习</span>}
                        <span className={'rn-due' + (due ? ' rn-due-now' : '')}>{label}</span>
                        {due &&
                          !ratedNow &&
                          (pending ? (
                            <span className="rn-due">已排队</span>
                          ) : (
                            <button className="rn-now" onClick={() => handleNeighbor(nb.title)}>
                              加入队列
                            </button>
                          ))}
                      </div>
                      {open && (
                        <div className="rn-open">
                          {n.statements.length > 0 ? (
                            n.statements.map((st) => (
                              <div key={st.footnote_id} className="rn-st">
                                {st.text}
                              </div>
                            ))
                          ) : (
                            <div className="muted small">（这个节点还没有陈述）</div>
                          )}
                          {canRate ? (
                            <>
                              <div className="rn-rate-hint muted small">
                                就这一张打分，不动上面那张的进度：
                              </div>
                              <div className="recall-rating rn-rate">
                                {RATINGS.map(([key, label2]) => (
                                  <button
                                    key={key}
                                    className={`rate-btn rate-${key}`}
                                    disabled={busy}
                                    onClick={() => rateNeighbor(nb.title, key)}
                                  >
                                    {label2}
                                  </button>
                                ))}
                              </div>
                            </>
                          ) : (
                            <div className="rn-rate-hint muted small">
                              候选还不能复习——先认可它（core-design ③：只有正式/你的才进队列）
                            </div>
                          )}
                        </div>
                      )}
                    </div>
                  )
                })}
              </div>
            )}

            <div className="recall-rating">
              {RATINGS.map(([key, label, hotkey]) => (
                <button
                  key={key}
                  className={`rate-btn rate-${key}`}
                  disabled={busy}
                  onClick={() => rate(key)}
                >
                  {label}
                  <span className="rate-key">{hotkey}</span>
                </button>
              ))}
            </div>
            <div style={{ textAlign: 'center', marginTop: 8 }}>
              <button
                className="replace-btn"
                title="暂时不想复习这条：4 小时内不会再出现，之后自动回队列。不打分、不影响调度。"
                onClick={skip}
              >
                跳过（4 小时内不再出现）
              </button>
            </div>
          </>
        )}
      </div>
    </>
  )
}
