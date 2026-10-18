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
/** D19 细颗粒：节点内陈述/边说明的到期日集合（无记录 = 未排期）。
 *  快照结构：每条 statement/edge 自带 srs 字段（无调度则该字段为 null）。 */
export function itemDueList(n) {
  const out = []
  for (const s of n.statements || []) if (s.srs?.due) out.push(s.srs.due)
  for (const e of n.edges || []) if (e.srs?.due) out.push(e.srs.due)
  return out
}

/** D19：该节点有多少条陈述/边说明今天已到期 */
export function itemDueCount(n, today) {
  return itemDueList(n).filter((d) => d <= today).length
}

/** D19：节点级与细颗粒合并的最早到期日（排序用；null = 全部未排期 = 新卡） */
export function earliestDue(n) {
  const all = [...(n.srs?.due ? [n.srs.due] : []), ...itemDueList(n)]
  return all.length ? [...all].sort()[0] : null
}

/**
 * 复习队列构建（D17 排序 + D19 细颗粒准入）。
 *  mode='due'（默认）：新卡（最早到期为空）排最前，其余按最早到期升序（逾期的自然排最前面）。
 *  mode='degree'（D17）：连接数（出边+入边）降序——枢纽节点先复习；同度数再按最早到期升序 → 新卡前 → title。
 * 准入：节点 srs 到期，或节点内有到期的陈述/边说明（D19）——细颗粒到期也能把节点拉进队列。
 */
export function buildQueue(nodes, today, mode = 'due') {
  const inMap = new Map()
  for (const n of nodes) {
    for (const e of n.edges || []) inMap.set(e.to, (inMap.get(e.to) || 0) + 1)
  }
  const degree = (n) => (n.edges?.length || 0) + (inMap.get(n.title) || 0)
  const list = nodes
    .filter(
      (n) =>
        (n.status === '正式' || n.status === '你的') &&
        (!n.srs.due || n.srs.due <= today || itemDueCount(n, today) > 0),
    )
  const key = (n) => {
    const ed = earliestDue(n)
    return { isNew: !ed, due: ed }
  }
  if (mode === 'degree') {
    return list.sort((a, b) => {
      const d = degree(b) - degree(a)
      if (d !== 0) return d
      const ka = key(a)
      const kb = key(b)
      if (ka.isNew !== kb.isNew) return ka.isNew ? -1 : 1
      if (!ka.isNew && ka.due !== kb.due) return ka.due < kb.due ? -1 : 1
      return a.title.localeCompare(b.title)
    })
  }
  return list.sort((a, b) => {
    const ka = key(a)
    const kb = key(b)
    if (ka.isNew !== kb.isNew) return ka.isNew ? -1 : 1
    if (!ka.isNew && ka.due !== kb.due) return ka.due < kb.due ? -1 : 1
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

const RATINGS = [
  ['forgot', '忘了', '1'],
  ['hard', '有点难', '2'],
  ['good', '记得', '3'],
  ['easy', '太简单', '4'],
]

export default function Recall({ graph, onRate, onSnooze, onQuizAsk, onQuizGrade }) {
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
  const [justRatedItems, setJustRatedItems] = useState([]) // D19：本轮就地评分过的陈述/边说明 id
  // D22：细颗粒度复习——陈述和边**逐条折叠**，点一条展开核对一条（默认全收起，才是逐条自测）
  const [openItems, setOpenItems] = useState([])

  const toggleItem = (id) =>
    setOpenItems((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]))
  const [skippedCount, setSkippedCount] = useState(0) // 本次会话跳过几张（完成页报数用）
  const [cardErr, setCardErr] = useState(null) // 卡片页操作失败的红字（埋卡/评分失败不再静默）
  const [quiz, setQuiz] = useState(null) // AI 考试（D18）：null | {stage:'asking'} | {stage:'answer',question,answer} | {stage:'graded',question,feedback,suggested}

  const formal = useMemo(
    () => graph.nodes.filter((n) => n.status === '正式' || n.status === '你的'),
    [graph],
  )
  const dueToday = useMemo(
    () =>
      buildQueue(graph.nodes, today, sortMode).filter(
        // 埋卡中的卡不进队列（后端 srs.snooze 记到期时间），时间一过自然回来
        (n) => !n.srs?.snooze || new Date(n.srs.snooze) <= new Date(),
      ),
    [graph, today, sortMode],
  )
  // 换卡即清考试状态（D18）。必须在所有条件返回之前调用——Hook 不能有条件
  useEffect(() => {
    setQuiz(null)
  }, [idx, queue[idx]])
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
    setRevealed(false); setOpenItems([])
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
    setBusy(true); setCardErr(null)
    try {
      await onRate(queue[idx], rating)
      setRevealed(false); setOpenItems([])
      if (idx + 1 >= queue.length) setStage('done')
      else setIdx(idx + 1)
    } catch (e) {
      setCardErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  // 就地复习邻居（问题 1）：写盘仍走 onRate（POST /api/review，同一条纪律），
  // 但不推进主卡进度——顺手复习邻居不该打乱主队列节奏。
  // 若它排在主卡之后，评完从队列摘掉：复习过就不用再排一次（摘前面的会挪动 idx，故只摘后面的）。
  // 跳过：后端埋卡（srs.snooze = now+4h，不动调度），当前卡移出本次队列；idx 不动，下一张滑上来
  const skip = async () => {
    const title = queue[idx]
    if (!title || busy) return
    setBusy(true); setCardErr(null)
    try {
      await onSnooze(title)
      setSkippedCount((c) => c + 1)
      setRevealed(false); setOpenItems([])
      const rest = queue.filter((_, i) => i !== idx)
      if (rest.length === 0) setStage('done')
      else setQueue(rest)
    } catch (e) {
      setCardErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  // AI 考试（D18）：出题/判卷都走后端（key 在服务端）；AI 只建议评分，学生自己点（确认门）。
  const askAI = async () => {
    if (busy) return
    setBusy(true); setCardErr(null)
    setQuiz({ stage: 'asking' })
    try {
      const question = await onQuizAsk(node.title)
      setQuiz({ stage: 'answer', question, answer: '' })
    } catch (e) {
      setQuiz(null); setCardErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  const gradeAI = async () => {
    if (busy || !quiz || quiz.stage !== 'answer') return
    const answer = (quiz.answer || '').trim()
    if (!answer) return
    setBusy(true); setCardErr(null)
    try {
      const j = await onQuizGrade(node.title, quiz.question, answer)
      setQuiz({ stage: 'graded', question: quiz.question, feedback: j.feedback, suggested: j.suggested })
      setRevealed(true) // 判完自动翻面：对照陈述与依据看反馈
    } catch (e) {
      setCardErr(e.message)
    } finally {
      setBusy(false)
    }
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

  // D19 细颗粒：陈述/边说明就地评分——调度记在该条自己的 srs 上（target=id），
  // 不动节点卡的四档进度（与邻居就地评分同一纪律：主卡进度不丢）。
  const rateItem = async (target, id, rating) => {
    if (busy) return
    setBusy(true); setCardErr(null)
    try {
      await onRate(node.title, rating, { target, id })
      setJustRatedItems((prev) => (prev.includes(id) ? prev : [...prev, id]))
    } catch (e) {
      setCardErr(e.message)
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
            {itemDueCount(node, today) > 0 && (
              <div className="item-due" style={{ marginTop: 6, display: 'inline-block' }}>
                内含 {itemDueCount(node, today)} 条陈述/关系到期——翻面可逐条评分
              </div>
            )}
            <div style={{ display: 'flex', gap: 8, marginTop: 8 }}>
              <button className="recall-start" onClick={() => setRevealed(true)}>
                显示答案（空格）
              </button>
              <button className="chip" disabled={busy || !!quiz} onClick={askAI}>
                {quiz?.stage === 'asking' ? '出题中…' : 'AI 考我'}
              </button>
            </div>
            {cardErr && <div className="err-line">操作失败：{cardErr}</div>}
            {quiz && quiz.stage !== 'graded' && (
              <div
                style={{
                  border: '1px solid var(--border)', borderRadius: 12,
                  padding: 12, marginTop: 12,
                }}
              >
                {quiz.stage === 'asking' && <div className="muted small">AI 出题中…</div>}
                {quiz.stage === 'answer' && (
                  <>
                    <div className="statement" style={{ whiteSpace: 'pre-wrap' }}>{quiz.question}</div>
                    <textarea
                      className="chat-input"
                      rows={3}
                      style={{ width: '100%', marginTop: 8 }}
                      value={quiz.answer || ''}
                      onChange={(e) => setQuiz({ ...quiz, answer: e.target.value })}
                      placeholder="用你自己的话回答，写完交卷判卷…"
                    />
                    <div style={{ marginTop: 8, display: 'flex', gap: 8 }}>
                      <button
                        className="approve-btn"
                        disabled={busy || !(quiz.answer || '').trim()}
                        onClick={gradeAI}
                      >
                        交卷判卷
                      </button>
                      <button className="replace-btn" onClick={() => setQuiz(null)}>取消</button>
                    </div>
                  </>
                )}
              </div>
            )}
          </div>
        ) : (
          <>
            {quiz?.stage === 'graded' && (
              <div className="card" style={{ marginBottom: 12 }}>
                <div className="sec-title">
                  AI 判卷 ·{' '}
                  {quiz.suggested === 'good'
                    ? '✓ 回答得不错'
                    : quiz.suggested === 'hard'
                      ? '△ 部分对，有遗漏'
                      : quiz.suggested === 'forgot'
                        ? '✗ 没答上'
                        : '已判卷'}
                </div>
                <div style={{ whiteSpace: 'pre-wrap' }}>{quiz.feedback}</div>
                <div className="muted small" style={{ marginTop: 6 }}>
                  四档按钮里 AI 建议的档位已高亮——评分你自己点，建议不算数。
                </div>
              </div>
            )}
            <div style={{ marginTop: 8 }}>
              <div className="items-head">
                <span className="muted small">逐条展开核对（点一条看一条，别一次全摊开）：</span>
                <button
                  className="org-cancel"
                  onClick={() =>
                    setOpenItems(
                      openItems.length > 0
                        ? []
                        : [
                            ...node.statements.map((s) => s.footnote_id),
                            ...node.edges.map((e) => e.note_id),
                          ],
                    )
                  }
                >
                  {openItems.length > 0 ? '全部收起' : '全部展开'}
                </button>
              </div>
              {node.statements.map((st, i) => {
                const sr = st.srs
                const due = sr?.due && sr.due <= today
                const ratedNow = justRatedItems.includes(st.footnote_id)
                const open = openItems.includes(st.footnote_id)
                return (
                  <div key={st.footnote_id} className="statement stmt-item">
                    <div className="stmt-head" onClick={() => toggleItem(st.footnote_id)}>
                      <span className="stmt-toggle">
                        {open ? '▾' : '▸'} {st.question || `陈述 ${i + 1}`}
                      </span>
                      <span className="stmt-srs-state">
                        {ratedNow ? (
                          <span className="rn-rated">✓ 刚评分</span>
                        ) : due ? (
                          <span className="item-due">该条到期</span>
                        ) : sr?.due ? (
                          <span className="muted small">下复习 {sr.due}</span>
                        ) : (
                          <span className="muted small">未排期</span>
                        )}
                      </span>
                    </div>
                    {open && (
                      <>
                        <div className="stmt-body">{st.text}</div>
                        <div className="stmt-srs">
                          <div className="recall-rating rn-rate stmt-rate">
                            {RATINGS.map(([key, label2]) => (
                              <button
                                key={key}
                                className={`rate-btn rate-${key}`}
                                disabled={busy}
                                title={`这条陈述：${label2}`}
                                onClick={() => rateItem('stmt', st.footnote_id, key)}
                              >
                                {label2}
                              </button>
                            ))}
                          </div>
                        </div>
                      </>
                    )}
                  </div>
                )
              })}
            </div>

            {node.edges.length > 0 && (
              <div style={{ marginTop: 14 }}>
                <div className="sec-title">关系 · {node.edges.length}（逐条展开评）</div>
                {node.edges.map((e) => {
                  const sr = e.srs
                  const due = sr?.due && sr.due <= today
                  const ratedNow = justRatedItems.includes(e.note_id)
                  const open = openItems.includes(e.note_id)
                  return (
                    <div key={e.note_id} className="statement stmt-item">
                      <div className="stmt-head" onClick={() => toggleItem(e.note_id)}>
                        <span className="stmt-toggle">
                          {open ? '▾' : '▸'} 关系 → {e.to}
                        </span>
                        <span className="stmt-srs-state">
                          {ratedNow ? (
                            <span className="rn-rated">✓ 刚评分</span>
                          ) : due ? (
                            <span className="item-due">该条到期</span>
                          ) : sr?.due ? (
                            <span className="muted small">下复习 {sr.due}</span>
                          ) : (
                            <span className="muted small">未排期</span>
                          )}
                        </span>
                      </div>
                      {open && (
                        <>
                          <div className="stmt-body">
                            <span className="muted small">（{e.type}）</span>
                            {e.note_text && <div>{e.note_text}</div>}
                          </div>
                          <div className="stmt-srs">
                            <div className="recall-rating rn-rate stmt-rate">
                              {RATINGS.map(([key, label2]) => (
                                <button
                                  key={key}
                                  className={`rate-btn rate-${key}`}
                                  disabled={busy}
                                  title={`这条关系说明：${label2}`}
                                  onClick={() => rateItem('edge', e.note_id, key)}
                                >
                                  {label2}
                                </button>
                              ))}
                            </div>
                          </div>
                        </>
                      )}
                    </div>
                  )
                })}
              </div>
            )}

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
                  className={`rate-btn rate-${key}` + (quiz?.suggested === key ? ' rate-suggested' : '')}
                  title={quiz?.suggested === key ? 'AI 建议这一档' : undefined}
                  disabled={busy}
                  onClick={() => rate(key)}
                >
                  {label}
                  <span className="rate-key">{hotkey}</span>
                </button>
              ))}
            </div>
            {cardErr && <div className="err-line">操作失败：{cardErr}</div>}
            <div style={{ textAlign: 'center', marginTop: 8 }}>
              <button
                className="replace-btn"
                title="暂时不想复习这条：后端埋卡 4 小时，期间不进队列，之后自动回来。不打分、不影响调度。"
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
