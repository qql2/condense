import { useState, useEffect, useRef } from 'react'
import { goto } from '../App.jsx'
import { EDGE_LABEL, OLD_KIND_LABEL } from './nodeShared.js'

export function ChatPanel({ node, target, onCancelTarget, onSpeak, onReplace, onRename, onEdge, onGraphOp, graph, onReload, initialSession }) {
  const [msgs, setMsgs] = useState([])      // [{role:'user'|'ai', content}]
  const [draft, setDraft] = useState('')
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState(null)
  const [note, setNote] = useState(null)    // 成功提示（入正文/替换后的那行绿字）
  const [orgText, setOrgText] = useState(null) // 整理稿（非 null = 整理中）
  // P1-5 AI 代理路径：教练顺带给的结构变更提案。**提案不算数**，你点确认才执行
  const [proposals, setProposals] = useState([])
  // D27b 目标提案：AI 调 goal_add_node/goal_remove_node 工具产生的待确认项（不落盘）
  const [goalProps, setGoalProps] = useState([])
  // D27e 会话存档：当前会话 id（续聊带上，服务端幂等覆盖写）
  const [sessionId, setSessionId] = useState(initialSession || null)
  // 历史/搜索弹层：null=关，{}=开
  const [hist, setHist] = useState(null)
  const [histQuery, setHistQuery] = useState('')
  const histTimer = useRef(null)

  const loadSession = (id, msgs) => {
    setSessionId(id)
    setMsgs((msgs || []).map((m) => ({ role: m.role === 'assistant' ? 'ai' : 'user', content: m.content })))
    setHist(null)
  }

  // 进面板自动续接本节点最近一次会话（URL 带了 initialSession 就以它为准）
  useEffect(() => {
    let dead = false
    const boot = async () => {
      if (initialSession) {
        const r = await fetch(`/api/chat/session?id=${encodeURIComponent(initialSession)}`)
        const j = await r.json()
        if (!dead && j.ok) loadSession(j.session.id, j.session.msgs)
        return
      }
      const r = await fetch(`/api/chats?node=${encodeURIComponent(node.title)}`)
      const j = await r.json()
      if (!dead && j.ok && j.chats[0]) {
        const sj = await fetch(`/api/chat/session?id=${encodeURIComponent(j.chats[0].id)}`).then((x) => x.json())
        if (!dead && sj.ok) loadSession(sj.session.id, sj.session.msgs)
      }
    }
    boot().catch(() => {})
    return () => { dead = true }
  }, [node.title, initialSession])

  // 历史搜索：输入防抖后查全库
  const searchHist = (q) => {
    setHistQuery(q)
    clearTimeout(histTimer.current)
    histTimer.current = setTimeout(async () => {
      const r = await fetch(`/api/chats?q=${encodeURIComponent(q)}`)
      const j = await r.json()
      if (j.ok) setHist({ chats: j.chats })
    }, 250)
  }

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
          session_id: sessionId,
          history: withMe.slice(0, -1).map((m) => ({ role: m.role === 'ai' ? 'assistant' : 'user', content: m.content })),
          message: text,
          ...targetField,
        }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '对话失败')
      if (j.session_id) setSessionId(j.session_id)
      setMsgs([...withMe, { role: 'ai', content: j.reply, trace: j.tool_trace || [] }])
      setProposals(j.actions || (j.action ? [j.action] : [])) // 教练这轮顺带提议的结构改动（可多个）
      setGoalProps(j.goal_proposals || []) // 教练这轮想调整学习目标（待确认）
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

  // D27b 确认目标提案：逐条走 /api/goal/adjust（via=ai_proposal，log 留痕「AI 提议、你确认」）
  const acceptGoalProps = async () => {
    if (!goalProps.length || busy) return
    setBusy(true); setErr(null); setNote(null)
    let done = 0
    try {
      for (const p of goalProps) {
        done += 1
        const r = await fetch('/api/goal/adjust', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          // goal_id 用当前活跃目标——AI 提案本来就是针对它的；服务端也会兜底
          body: JSON.stringify({
            goal_id: graph?.goals?.active,
            title: p.title,
            weight: p.op === 'add' ? p.weight : 0,
            via: 'ai_proposal',
          }),
        })
        const j = await r.json()
        if (!j.ok) throw new Error(j.error || '调整失败')
      }
      setNote(`已按 AI 提议调整目标（${done} 项）`)
      setGoalProps([])
      onReload?.()
    } catch (e) {
      setErr(goalProps.length > 1 && done > 1 ? `第 ${done} 项失败：${e.message}` : e.message)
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
        对话自动存档，可随时{' '}
        <button className="link-btn" onClick={() => searchHist('')}>
          查历史
        </button>
        。
      </div>

      {hist && (
        <div className="hist-panel">
          <div className="hist-head">
            <input
              className="hist-search"
              value={histQuery}
              onChange={(e) => searchHist(e.target.value)}
              placeholder="搜对话内容或节点名…"
              autoFocus
            />
            <button className="org-cancel" onClick={() => setHist(null)}>
              关
            </button>
          </div>
          {hist.chats?.length === 0 && <div className="muted small" style={{ padding: 8 }}>没有匹配的对话</div>}
          {(hist.chats || []).map((c) => (
            <div key={c.id} className="hist-item">
              <div className="hist-main" style={{ flex: 1 }}>
                <div className="hist-preview">{c.hit ? `…${c.hit}…` : c.preview || '（空对话）'}</div>
                <div className="muted small">
                  {c.node} · {c.count} 条 · {c.updated.replace('T', ' ')}
                </div>
              </div>
              {c.node === node.title ? (
                <button
                  className="approve-btn"
                  disabled={busy}
                  onClick={async () => {
                    const sj = await fetch(`/api/chat/session?id=${encodeURIComponent(c.id)}`).then((r) => r.json())
                    if (sj.ok) loadSession(sj.session.id, sj.session.msgs)
                  }}
                >
                  恢复
                </button>
              ) : (
                /* 跨节点跳转：带上会话 id，落到该节点后直接把这段对话恢复出来
                 * （2026-10-25 修：原先写成 `${节点}/${会话id}`，整串被当成节点标题，
                 * 点了报「找不到节点 Unity 的 AR Foundation/c179…」） */
                <button className="approve-btn" onClick={() => goto('node', `${c.node}?s=${c.id}`)}>
                  去该节点
                </button>
              )}
            </div>
          ))}
        </div>
      )}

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

      {orgText === null && goalProps.length > 0 && (
        <div className="proposal-box">
          <div className="proposal-label">
            AI 想调整你的学习目标（确认后才生效）：
          </div>
          {goalProps.map((a, i) => (
            <div key={i} className="proposal-text">
              {a.op === 'add'
                ? `把「${a.title}」设为${{ 3: '核心', 2: '相关', 1: '了解' }[a.weight] || '相关'}`
                : `把「${a.title}」移出目标`}
            </div>
          ))}
          <div className="org-actions">
            <button className="approve-btn" onClick={acceptGoalProps} disabled={busy}>
              确认调整
            </button>
            <button className="org-cancel" onClick={() => setGoalProps([])} disabled={busy}>
              不要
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
