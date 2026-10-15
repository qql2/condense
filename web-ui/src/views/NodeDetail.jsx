import { useState } from 'react'
import { goto } from '../App.jsx'

const KIND_META = {
  ai_written: { label: 'AI 有据', cls: 'k-written' },
  ai_inferred: { label: 'AI 推断 ⚠', cls: 'k-inferred' },
  user: { label: '你的话', cls: 'k-user' },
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

/* ── 对话 · 费曼（P1-2，core-design §四·②）──
 * 分工：你说，AI 追问/整理。**AI 起草不算数**——organize 只产草稿进可编辑框，
 * 「确认入正文」才调 /api/speak 写盘。对话本身不落盘，刷新即失（会话由前端带着走）。
 *
 * P1-2b：带 target（某条陈述的脚注 id）进来时是**目标模式**——聊完按的是
 * 「确认替换」：这条陈述换成你的话，旧版连依据进历史（决策 #6）。
 * 确认门还是同一个：AI 起草不算数，你点确认才写盘。
 */
function ChatPanel({ node, target, onCancelTarget, onSpeak, onReplace }) {
  const [msgs, setMsgs] = useState([])      // [{role:'user'|'ai', content}]
  const [draft, setDraft] = useState('')
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState(null)
  const [note, setNote] = useState(null)    // 成功提示（入正文/替换后的那行绿字）
  const [orgText, setOrgText] = useState(null) // 整理稿（非 null = 整理中）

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
      setMsgs([...withMe, { role: 'ai', content: j.reply }])
    } catch (e) {
      setErr(e.message)
      setMsgs(msgs) // 我这句还在，AI 没回上来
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

  return (
    <div className="card">
      <h3 className="sec-title">对话 · 费曼</h3>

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
            <div key={i} className={`bubble bubble-${m.role === 'ai' ? 'ai' : 'me'}`}>{m.content}</div>
          ))}
          {busy && orgText === null && <div className="bubble bubble-ai muted">想…</div>}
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

export default function NodeDetail({ node, onApprove, onSpeak, onReplace }) {
  const canApprove = node.status === '候选'
  // 「用我的话说」的焦点：{footnote_id, text} | null（P1-2b，决策 #6）
  const [target, setTarget] = useState(null)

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
            <button
              className="replace-btn"
              title="跟 AI 聊这一条，用你自己的话替换它——旧版连依据一起进历史（core-design 决策 #6）"
              onClick={() => startReplace(s)}
            >
              用我的话说
            </button>
          </p>
        ))}
        {node.statements.length === 0 && <div className="muted">暂无陈述</div>}
      </div>

      <div id="chat-panel">
        <ChatPanel
          node={node}
          target={target}
          onCancelTarget={() => setTarget(null)}
          onSpeak={onSpeak}
          onReplace={onReplace}
        />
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
