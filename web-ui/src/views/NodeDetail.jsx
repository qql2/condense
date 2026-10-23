import { useEffect, useState } from 'react'
import { goto } from '../App.jsx'

const KIND_META = {
  ai_written: { label: 'AI 新加', cls: 'k-written' },
  ai_inferred: { label: 'AI 推断 ⚠', cls: 'k-inferred' },
  user: { label: '已认可', cls: 'k-user' },
  fused: { label: '融合', cls: 'k-fused' },
}

/* P1-2b：替换成功后告诉用户旧版是什么（旧段进历史，kind 留痕） */
const OLD_KIND_LABEL = {
  ai_written: 'AI 有据的旧版',
  ai_inferred: 'AI 推断的旧版',
  user: '你的旧版',
}

const fmtTime = (t) => (t || '').replace('T', ' ')

const EDGE_LABEL = {
  Base: '基于', Child: '子话题', Use: '用到', Mention: '提及', Contradicts: '矛盾',
}
// P1-5 结构编辑：边类型下拉（与后端 writeback::EDGE_TYPES 对齐）
const EDGE_TYPES = ['Base', 'Child', 'Use', 'Mention', 'Contradicts']

// 构建记录的 via → 人话。用户的动作不止「口述」一种，改名/改边都得说清楚是谁干的
const VIA_LABEL = {
  speak: '口述录入',
  replace: '替换陈述',
  merge: '融合陈述',
  rename: '改名',
  add_edge: '加关系',
  remove_edge: '删关系',
  edit_edge: '改关系',
  extract: 'AI 提取',
  delete_stmt: '删陈述',
  move_stmt: '挪陈述',
  split_stmt: '拆陈述',
  create_node: '建节点',
  delete_node: '删节点',
  delete_node_cascade: '删节点连带清边',
}

/* D20 融合历史：从 built.src「融合自『节点』[^id]：原句、…」解析来源指针
 * （第 3 组 = 原句快照——执行融合删掉旧条后 graph 查不到，快照兜底） */
const parseMergeRefs = (src) => {
  const out = []
  const re = /『(.+?)』\[\^(.+?)\](?:[：:](.*?)(?=、『|$))?/g
  let m
  while ((m = re.exec(src || '')) !== null) out.push({ node: m[1], fid: m[2], text: (m[3] || '').trim() || null })
  return out
}

function Footnote({ fid, node, graph, forceOpen }) {
  const [openState, setOpen] = useState(false)
  const open = forceOpen || openState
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
          {(() => {
            // 构建链（T1）：与这条陈述相关的构建事件——创建/替换/挪动/删除，全程可溯源
            const ev = (node.built || []).filter((b) => (b.targets || []).includes(fid))
            // 融合历史（qql2 2026-10-20）：两句话融成一句——旧①取本条脚注最近
            // 一次降级的历史文本（多引文会重复降级同文，去重取尾），旧②+从
            // built.src 指针现查来源节点原文（被删则指针仍在，注明原句不在）
            const lastHist = [...new Set((fn.history || []).map((h) => h.content))].at(-1)
            return (
              ev.length > 0 && (
                <div className="fn-built">
                  <div className="muted small">构建链：</div>
                  {ev.map((b, i) => b.via === 'merge' ? (
                    <div key={i}>
                      <div className="muted small">· 融合陈述 · {fmtTime(b.at)}</div>
                      {lastHist && <div className="muted small merge-src">旧① {lastHist}（{node.title}）</div>}
                      {parseMergeRefs(b.src).map((r, j) => {
                        const st = graph?.nodes.find((n) => n.title === r.node)?.statements.find((s) => s.footnote_id === r.fid)?.text
                        const text = st || r.text || '（原句已不在图谱）'
                        return (
                          <div key={j} className="muted small merge-src">
                            旧{['②', '③', '④', '⑤'][j] || j + 2} {text}（{r.node}）
                          </div>
                        )
                      })}
                    </div>
                  ) : (
                    <div key={i} className="muted small">
                      · {VIA_LABEL[b.via] || b.via} · {fmtTime(b.at)}
                      {b.src ? ` · ${b.src}` : ''}
                    </div>
                  ))}
                </div>
              )
            )
          })()}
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

/* ── 对话 · 费曼（P1-2，core-design §四·②）──
 * 分工：你说，AI 追问/整理。**AI 起草不算数**——organize 只产草稿进可编辑框，
 * 「确认入正文」才调 /api/speak 写盘。对话本身不落盘，刷新即失（会话由前端带着走）。
 *
 * P1-2b：带 target（某条陈述的脚注 id）进来时是**目标模式**——聊完按的是
 * 「确认替换」：这条陈述换成你的话，旧版连依据进历史（决策 #6）。
 * 确认门还是同一个：AI 起草不算数，你点确认才写盘。
 */
function ChatPanel({ node, target, onCancelTarget, onSpeak, onReplace, onRename, onEdge, onGraphOp, graph }) {
  const [msgs, setMsgs] = useState([])      // [{role:'user'|'ai', content}]
  const [draft, setDraft] = useState('')
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState(null)
  const [note, setNote] = useState(null)    // 成功提示（入正文/替换后的那行绿字）
  const [orgText, setOrgText] = useState(null) // 整理稿（非 null = 整理中）
  // P1-5 AI 代理路径：教练顺带给的结构变更提案。**提案不算数**，你点确认才执行
  const [proposals, setProposals] = useState([])

  const saidSomething = msgs.some((m) => m.role === 'user')
  const targetField = target ? { target: target.footnote_id } : {}

  const send = async () => {
    const text = draft.trim()
    if (!text || busy) return
    setBusy(true); setErr(null); setNote(null); setDraft('')
    const withMe = [...msgs, { role: 'user', content: text }]
    setMsgs(withMe)
    try {
      // 历史就是到目前为止的对话（前端带着走，服务端不存会话）
      const r = await fetch('/api/chat', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          title: node.title,
          history: withMe.slice(0, -1).map((m) => ({ role: m.role === 'ai' ? 'assistant' : 'user', content: m.content })),
          message: text,
          ...targetField,
        }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '对话失败')
      setMsgs([...withMe, { role: 'ai', content: j.reply, trace: j.tool_trace || [] }])
      setProposals(j.actions || (j.action ? [j.action] : [])) // 教练这轮顺带提议的结构改动（可多个）
    } catch (e) {
      setErr(e.message)
      setMsgs(msgs) // 我这句还在，AI 没回上来
    } finally {
      setBusy(false)
    }
  }

  // 把提案翻译成人话（op + 字段 → 一句话），确认前你看得懂自己在认什么
  const describeProposal = (a) => {
    if (!a) return null
    switch (a.op) {
      case 'rename':
        return <>把节点名改成「<b>{a.new_title}</b>」（指向它的边会一起改过去）</>
      case 'add_edge':
        return (
          <>
            加一条关系：→ <b>{a.to}</b>（{EDGE_LABEL[a.type] || a.type}）—「{a.note}」
          </>
        )
      case 'remove_edge':
        return (
          <>
            删掉指向 <b>{a.to}</b> 的那条关系（它的说明脚注会一起删）
          </>
        )
      case 'edit_edge':
        return (
          <>
            改指向 <b>{a.to}</b> 的那条关系：
            {a.type ? <>类型 → {EDGE_LABEL[a.type] || a.type}；</> : null}
            {a.note ? <>说明 →「{a.note}」</> : null}
          </>
        )
      case 'add_stmt':
        return (
          <>
            往 <b>{a.title || node.title}</b> 加一条新陈述：「{a.text}」（外部讨论回流，AI 起草你确认）
          </>
        )
      case 'delete_stmt':
        return (
          <>
            删掉陈述 [<b>{a.footnote_id}</b>]（它的依据脚注一起删）。你自己的话 AI 提不了这个案。
          </>
        )
      case 'create_node':
        return (
          <>
            新建空节点「<b>{a.title}</b>」（候选状态；之后可以往里口述、或让 AI 挪陈述进来）
          </>
        )
      case 'move_stmt':
        return (
          <>
            把陈述 [<b>{a.footnote_id}</b>] 挪到「<b>{a.to}</b>」（依据与来历原样带走，源节点至少留一条）
          </>
        )
      case 'split_stmt':
        return (
          <>
            把陈述 [<b>{a.footnote_id}</b>] 拆成独立节点「<b>{a.new_title}</b>」（依据原样带走）
          </>
        )
      case 'delete_node':
        return (
          <>
            删除整个节点「<b>{a.title}</b>」（指向它的边一起清；有你的话的节点删不了）
          </>
        )
      default:
        return null
    }
  }

  const acceptProposal = async () => {
    if (!proposals.length || busy) return
    setBusy(true); setErr(null); setNote(null)
    let done = 0
    try {
      // 多提案按 AI 给出的顺序逐个执行（如：先挪陈述、再改边注）——
      // 中途失败就停住并说明执行到第几项，已生效的不回滚（边改可手动撤）
      for (const proposal of proposals) {
        done += 1
        if (proposal.op === 'rename') {
          await onRename(proposal.title || node.title, proposal.new_title)
        } else if (proposal.op === 'add_edge') {
          await onEdge('add', proposal.title || node.title, {
            to: proposal.to,
            type: proposal.type,
            note: proposal.note,
          })
        } else if (proposal.op === 'remove_edge') {
          await onEdge('remove', proposal.title || node.title, { to: proposal.to })
        } else if (proposal.op === 'edit_edge') {
          await onEdge('edit', proposal.title || node.title, {
            to: proposal.to,
            type: proposal.type,
            note: proposal.note,
          })
        } else if (proposal.op === 'delete_stmt') {
          await onDelStmt(proposal.title || node.title, proposal.footnote_id, true)
        } else if (
          ['create_node', 'move_stmt', 'split_stmt', 'delete_node', 'add_stmt'].includes(proposal.op)
        ) {
          await onGraphOp(proposal)
        }
      }
      setNote(`已按 AI 提议改好 ${done} 项（每项都可再手动调整）`)
      setProposals([])
    } catch (e) {
      setErr(
        proposals.length > 1 && done > 1
          ? `第 ${done} 项失败：${e.message}（前面 ${done - 1} 项已生效）`
          : e.message
      )
    } finally {
      setBusy(false)
    }
  }

  const organize = async () => {
    if (busy) return
    setBusy(true); setErr(null); setNote(null)
    try {
      const words = msgs.filter((m) => m.role === 'user').map((m) => m.content).join('\n')
      const r = await fetch('/api/organize', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ title: node.title, words, ...targetField }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '整理失败')
      if (!j.draft || !j.draft.trim()) throw new Error('整理结果是空的（模型没给出有效内容），可重试一次')
      setOrgText(j.draft)
    } catch (e) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  const confirm = async () => {
    const text = (orgText || '').trim()
    if (!text || busy) return
    setBusy(true); setErr(null); setNote(null)
    try {
      if (target) {
        // 确认替换：旧段进历史，这条换成你的话（writeback::replace）
        const j = await onReplace(node.title, target.footnote_id, text)
        setOrgText(null)
        setMsgs([])
        setNote(
          j.outcome === 'already_yours'
            ? '这条已经是你的原话了，无操作'
            : `已替换：${OLD_KIND_LABEL[j.old_kind] || '旧版'}进历史，这条现在是你的话`
        )
        onCancelTarget()
      } else {
        const j = await onSpeak(node.title, text)
        setOrgText(null)
        setMsgs([])
        setNote(`已入正文：陈述第 ${j.statements} 条是你的话，节点 → 你的`)
      }
    } catch (e) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  // ── 外部讨论上下文导出（qql2 2026-10-21）──
  // 把当前节点 + 一跳邻域（邻居节点、之间的边、各节点陈述）拼成可直接粘贴给
  // 外部大模型的提示词——省 token：重的讨论挪到外部，回流走对话框
  const buildStudyContext = () => {
    // 入边明细在主组件算的，这里自查一遍（ChatPanel 只拿得到全图 graph）
    const incomingEdges = (graph?.nodes || [])
      .filter((x) => x.title !== node.title)
      .flatMap((x) =>
        (x.edges || [])
          .filter((e) => e.to === node.title)
          .map((e) => ({ from: x.title, type: e.type, note_text: e.note_text, status: e.status, note_id: e.note_id })),
      )
    const out = []
    out.push(`# 我已构建的知识图谱局部（围绕「${node.title}」）`)
    out.push('')
    out.push('以下是我在自己的知识工具里沉淀的内容，请你基于这些已知概念与我讨论，用词与我的图谱保持一致；我后续会把讨论结论带回去入库。')
    out.push('')
    const block = (n, edgesOf) => {
      out.push(`## 节点：${n.title}（状态：${n.status}）`)
      if (n.statements.length === 0) out.push('（暂无陈述）')
      n.statements.forEach((st, i) => out.push(`${i + 1}. ${st.text}`))
      if (edgesOf.length > 0) {
        out.push('该节点的关系：')
        edgesOf.forEach((e) =>
          out.push(`- ${e.src} --[${e.type}]--> ${e.to}${e.note_text ? `：${e.note_text}` : ''}`),
        )
      }
      out.push('')
    }
    const edgesOf = (title) => {
      const es = (graph?.nodes || []).filter((x) => x.title === title).flatMap((x) => x.edges || [])
      const res = es.map((e) => ({ src: title, type: e.type, to: e.to, note_text: e.note_text }))
      incomingEdges.filter((e) => e.from === title).forEach((e) =>
        res.push({ src: e.from, type: e.type, to: node.title, note_text: e.note_text }),
      )
      return res
    }
    block(node, edgesOf(node.title))
    // 一跳邻居：出边指向的 + 指进来的
    const neighborTitles = [
      ...new Set([
        ...(node.edges || []).map((e) => e.to),
        ...incomingEdges.map((e) => e.from),
      ]),
    ]
    if (neighborTitles.length > 0) out.push(`## 相关节点（共 ${neighborTitles.length} 个）`)
    neighborTitles.forEach((t) => {
      const n = (graph?.nodes || []).find((x) => x.title === t)
      if (n) block(n, edgesOf(t))
    })
    return out.join('\n')
  }

  const copyStudyContext = async () => {
    const text = buildStudyContext()
    try {
      await navigator.clipboard.writeText(text)
      setNote('已复制学习上下文（当前节点 + 邻域）。去外部 APP 粘贴即可开始讨论；结论带回来粘进对话框，我来入库。')
    } catch {
      // http 非 secure context 下 clipboard API 不可用——降级选中让用户 Ctrl+C
      const ta = document.createElement('textarea')
      ta.value = text
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      document.body.removeChild(ta)
      setNote('已复制学习上下文（当前节点 + 邻域）。去外部 APP 粘贴即可开始讨论；结论带回来粘进对话框，我来入库。')
    }
  }

  return (
    <div className="card" id="chat-panel">
      <h3 className="sec-title">
        对话 · 费曼
        <button
          className="replace-btn"
          style={{ marginLeft: 'auto', float: 'right' }}
          title="把当前节点和它周边的知识图谱（节点/边/陈述）复制成提示词，拿去外部大模型讨论；结论粘回来我帮你入库"
          onClick={copyStudyContext}
        >
          复制学习上下文
        </button>
      </h3>

      {target && (
        <div className="target-banner">
          <div className="target-label">要替换的陈述（你的话将覆盖它，旧版连依据进历史）：</div>
          <div className="target-text">{target.text}</div>
          <button className="org-cancel" onClick={onCancelTarget} disabled={busy}>
            取消替换，回到随便聊
          </button>
        </div>
      )}

      <div className="muted chat-hint">
        看不懂就跟它聊：先用你自己的话说，AI 会追问。整理稿要你确认才写进节点——AI 起草不算数。
        对话只在当前页面有效，刷新即失。
      </div>

      {msgs.length > 0 && (
        <div className="chat-msgs">
          {msgs.map((m, i) => (
            <div key={i}>
              {m.trace?.length > 0 && (
                <div className="muted small" style={{ margin: '2px 0 2px 4px' }}>
                  {m.trace.map((t, k) => (
                    <div key={k}>🔍 {t}</div>
                  ))}
                </div>
              )}
              <div className={`bubble bubble-${m.role === 'ai' ? 'ai' : 'me'}`}>{m.content}</div>
            </div>
          ))}
          {busy && orgText === null && <div className="bubble bubble-ai muted">想…</div>}
        </div>
      )}

      {orgText === null && proposals.length > 0 && (
        <div className="proposal-box">
          <div className="proposal-label">
            AI 提议改这个结构（它说了不算，你确认才改）{proposals.length > 1 ? `，共 ${proposals.length} 项，按顺序执行` : ''}：
          </div>
          {proposals.map((a, i) => (
            <div key={i} className="proposal-text">
              {proposals.length > 1 && <span className="muted small">{i + 1}. </span>}
              {describeProposal(a) || JSON.stringify(a)}
            </div>
          ))}
          <div className="org-actions">
            <button className="approve-btn" onClick={acceptProposal} disabled={busy}>
              {proposals.length > 1 ? `确认这 ${proposals.length} 项改动` : '确认这么改'}
            </button>
            <button className="org-cancel" onClick={() => setProposals([])} disabled={busy}>
              不改，聊别的
            </button>
          </div>
        </div>
      )}

      {orgText === null ? (
        <>
          <div className="chat-row">
            <textarea
              className="chat-input"
              rows={2}
              value={draft}
              placeholder="用你自己的话说，多碎都行…"
              onChange={(e) => setDraft(e.target.value)}
              onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send() } }}
            />
            <button className="chat-send" onClick={send} disabled={busy || !draft.trim()}>
              {busy ? '想…' : '说'}
            </button>
          </div>
          <button
            className="org-btn"
            onClick={organize}
            disabled={busy || !saidSomething}
            title="把我上面说过的话整理成一段陈述（只用我说过的，不添加新信息）"
          >
            把我的话整理成陈述
          </button>
        </>
      ) : (
        <div className="org-box">
          <div className="org-title">
            整理稿 · 你改完再确认（AI 只整理你说过的，不替你写）
            {target && ' · 确认后将替换上面那条陈述，旧版进历史'}
          </div>
          <textarea
            className="chat-input"
            rows={4}
            value={orgText}
            onChange={(e) => setOrgText(e.target.value)}
          />
          <div className="org-actions">
            <button className="approve-btn" onClick={confirm} disabled={busy || !orgText.trim()}>
              {target ? '确认替换' : '确认入正文'}
            </button>
            <button className="org-cancel" onClick={() => setOrgText(null)} disabled={busy}>
              再聊聊
            </button>
          </div>
        </div>
      )}

      {err && <div className="chat-err">{err}</div>}
      {note && <div className="chat-ok">{note}</div>}
    </div>
  )
}

export default function NodeDetail({
  node,
  graph,
  onApprove,
  onSpeak,
  onReplace,
  onRename,
  onEdge,
  onDelStmt,
  onGraphOp,
  focusFid,
}) {
  const canApprove = node.status === '候选'
  // 「用我的话说」的焦点：{footnote_id, text} | null（P1-2b，决策 #6）
  const [target, setTarget] = useState(null)
  // 修改历史折叠（qql2 2026-10-21）：null=自动（≤4 条默认展开），true/false=用户点过
  const [builtOpen, setBuiltOpen] = useState(null)

  // P1-5 结构编辑（降级路径：不经过 LLM，用户直接改）
  const [renaming, setRenaming] = useState(false)
  const [newTitle, setNewTitle] = useState('')
  const [renameErr, setRenameErr] = useState(null)
  const [renameNote, setRenameNote] = useState(null)
  const [edgeForm, setEdgeForm] = useState(null) // {note_id, type, note} 正在编辑的那条边
  const [adding, setAdding] = useState(false)
  const [addForm, setAddForm] = useState({ to: '', type: 'Use', note: '' })
  const [edgeErr, setEdgeErr] = useState(null)
  const [confirmDel, setConfirmDel] = useState(null) // 正在二次确认删除的陈述 footnote_id
  const [delErr, setDelErr] = useState(null)

  // 质检台「定位」跳转（T3）：滚动到对应陈述并强制展开其脚注（构建历史可见）
  useEffect(() => {
    if (!focusFid) return
    const el = document.getElementById(`stmt-${focusFid}`)
    if (el) el.scrollIntoView({ block: 'center' })
  }, [focusFid, node?.title])

  // 改名影响面：有多少条**别的节点**的边指向它——title 即身份（D1），这些边要一起改
  const incoming = (graph?.nodes || []).reduce(
    (n, x) => n + (x.edges || []).filter((e) => e.to === node.title).length,
    0,
  )

  // 入边明细（qql2 2026-10-17：看 B 时要能看到 A→B）。边是源节点文件的字段，
  // graph.json 里每个节点只带自己的出边——入边只能扫全图算（与 Recall 邻居区同一条路）。
  // 只读展示，编辑去源节点——边归源节点所有，不在两处开两个写入口。
  const incomingEdges = (graph?.nodes || [])
    .filter((x) => x.title !== node.title)
    .flatMap((x) =>
      (x.edges || [])
        .filter((e) => e.to === node.title)
        .map((e) => ({ from: x.title, type: e.type, note_text: e.note_text, status: e.status, note_id: e.note_id })),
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

  const saveEdge = async (note_id) => {
    setEdgeErr(null)
    try {
      await onEdge('edit', node.title, { note_id, type: edgeForm.type, note: edgeForm.note })
      setEdgeForm(null)
    } catch (e) {
      setEdgeErr(e.message)
    }
  }

  const delEdge = async (note_id) => {
    setEdgeErr(null)
    try {
      await onEdge('remove', node.title, { note_id })
    } catch (e) {
      setEdgeErr(e.message)
    }
  }

  const submitAdd = async () => {
    setEdgeErr(null)
    try {
      await onEdge('add', node.title, addForm)
      setAddForm({ to: '', type: 'Use', note: '' })
      setAdding(false)
    } catch (e) {
      setEdgeErr(e.message)
    }
  }

  const startReplace = (s) => {
    setTarget({ footnote_id: s.footnote_id, text: s.text })
    // 对话面板在陈述列表下方，滚过去让用户直接开始说
    setTimeout(
      () => document.getElementById('chat-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' }),
      0
    )
  }

  return (
    <>
      <button className="back" onClick={() => goto('graph')}>← 返回图谱</button>
      <button className="back brain-from-detail" onClick={() => goto('brain', node.title)}>🧠 脑图视图</button>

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
              {(() => {
                // qql2 2026-10-21：认可完直接跳下一个待处理节点，别退回图谱再找
                const next = (graph?.nodes || []).find(
                  (n) => n.status === '候选' && n.title !== node.title
                )
                return next ? (
                  <button
                    className="approve-btn next-pending"
                    title={`跳到下一个待认可节点「${next.title}」`}
                    onClick={() => { location.hash = `#/node/${encodeURIComponent(next.title)}` }}
                  >
                    下一个待处理 →
                  </button>
                ) : null
              })()}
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
              onClick={() => startReplace(s)}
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

      <div id="chat-panel">
        <ChatPanel
          node={node}
          target={target}
          onCancelTarget={() => setTarget(null)}
          onSpeak={onSpeak}
          onReplace={onReplace}
          onRename={onRename}
          onEdge={onEdge}
          onGraphOp={onGraphOp}
          graph={graph}
        />
      </div>

      <div className="card">
        <h3 className="sec-title">指出的关系（出边 {node.edges.length}）· 可直接改</h3>
        {node.edges.map((e, i) => {
          const editing = edgeForm && edgeForm.note_id === e.note_id
          // 边状态标注（qql2 TODO3）：候选边高亮 + 「AI 加的 · 待认可」/「已认可」
          const isCand = e.status === '候选'
          const aiMade = (node.built || []).some(
            (b) => b.by === 'ai' && (b.targets || []).includes(e.note_id)
          )
          return (
            <div key={i} className={`edge-item${isCand ? ' edge-cand' : ''}`}>
              <select
                className="edge-sel"
                value={editing ? edgeForm.type : e.type}
                disabled={!editing}
                onChange={(ev) => setEdgeForm({ ...edgeForm, type: ev.target.value })}
              >
                {EDGE_TYPES.map((t) => (
                  <option key={t} value={t}>
                    {EDGE_LABEL[t] || t}
                  </option>
                ))}
              </select>
              <span className="edge-to" onClick={() => goto('node', e.to)} title="点开看那个节点">
                → {e.to}
              </span>
              {editing ? (
                <>
                  <input
                    className="chat-input edge-note-input"
                    value={edgeForm.note}
                    onChange={(ev) => setEdgeForm({ ...edgeForm, note: ev.target.value })}
                    placeholder="一句话说清这两个概念到底是什么关系"
                  />
                  <button className="rn-now" onClick={() => saveEdge(e.note_id)}>
                    保存
                  </button>
                  <button className="org-cancel" onClick={() => setEdgeForm(null)}>
                    取消
                  </button>
                </>
              ) : (
                <>
                  <div className="edge-note">{e.note_text}</div>
                  {isCand && (
                    <span className={`badge ${aiMade ? 'k-inferred' : 's-cand'}`} style={{ marginRight: 6 }}>
                      {aiMade ? 'AI 加的 · 待认可' : '待认可'}
                    </span>
                  )}
                  {(() => {
                    // 边的构建链（T2）：这条边何时建立/被谁改过
                    const ev = (node.built || []).filter((b) => (b.targets || []).includes(e.note_id))
                    return (
                      ev.length > 0 && (
                        <div className="muted small" style={{ marginTop: 4 }}>
                          来源：{ev.map((b, i) => `${VIA_LABEL[b.via] || b.via} · ${fmtTime(b.at)}`).join('；')}
                        </div>
                      )
                    )
                  })()}
                  <button
                    className="replace-btn"
                    title="改这条边的类型或关系说明（不经过 AI）"
                    onClick={() => setEdgeForm({ note_id: e.note_id, type: e.type, note: e.note_text })}
                  >
                    改
                  </button>
                  <button
                    className="replace-btn"
                    title="删这条边（它的说明脚注会一起删，不留孤儿）"
                    onClick={() => delEdge(e.note_id)}
                  >
                    删
                  </button>
                </>
              )}
            </div>
          )
        })}
        {node.edges.length === 0 && <div className="muted">暂无边</div>}

        <div className="edge-add">
          {adding ? (
            <>
              <input
                className="chat-input"
                list="condense-node-titles"
                value={addForm.to}
                onChange={(e) => setAddForm({ ...addForm, to: e.target.value })}
                placeholder="目标节点名（必须已存在）"
              />
              <datalist id="condense-node-titles">
                {(graph?.nodes || []).map((n) => (
                  <option key={n.title} value={n.title} />
                ))}
              </datalist>
              <select
                className="edge-sel"
                value={addForm.type}
                onChange={(e) => setAddForm({ ...addForm, type: e.target.value })}
              >
                {EDGE_TYPES.map((t) => (
                  <option key={t} value={t}>
                    {EDGE_LABEL[t] || t}
                  </option>
                ))}
              </select>
              <input
                className="chat-input edge-note-input"
                value={addForm.note}
                onChange={(e) => setAddForm({ ...addForm, note: e.target.value })}
                placeholder="一句话说清什么关系（写不出具体关系就别建这条边）"
              />
              <button className="approve-btn" onClick={submitAdd} disabled={!addForm.to.trim()}>
                加这条边
              </button>
              <button className="org-cancel" onClick={() => setAdding(false)}>
                取消
              </button>
            </>
          ) : (
            <button className="replace-btn" onClick={() => setAdding(true)}>
              + 加一条关系
            </button>
          )}
        </div>
        {edgeErr && <div className="err-line">{edgeErr}</div>}

        <h3 className="sec-title">被指向的关系（入边 {incomingEdges.length}）· 只读，去源头节点改</h3>
        {incomingEdges.length === 0 && (
          <div className="muted">暂时没有别的节点指向「{node.title}」</div>
        )}
        {incomingEdges.map((e, i) => {
          // 入边同款状态标注（qql2 TODO3 一致性）：AI 加的候选边高亮区分
          const isCand = e.status === '候选'
          const aiMade = (graph?.nodes.find((n) => n.title === e.from)?.built || []).some(
            (b) => b.by === 'ai' && (b.targets || []).includes(e.note_id)
          )
          return (
            <div key={i} className={`edge-item edge-in${isCand ? ' edge-cand' : ''}`}>
              <span className="edge-sel edge-type-ro">{EDGE_LABEL[e.type] || e.type}</span>
              <span className="edge-to" onClick={() => goto('node', e.from)} title="点开看那个节点（关系在它那边编辑）">
                ← {e.from}
              </span>
              <div className="edge-note">{e.note_text}</div>
              {isCand && aiMade ? (
                <span className="badge k-inferred" style={{ marginRight: 6 }}>AI 加的 · 待认可</span>
              ) : null}
              <span className={'badge s-' + (e.status === '正式' ? 'ok' : e.status === '你的' ? 'mine' : 'cand')}>
                {e.status}
              </span>
            </div>
          )
        })}
      </div>
    </>
  )
}
