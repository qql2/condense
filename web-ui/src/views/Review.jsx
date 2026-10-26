import { useState } from 'react'
import { goto } from '../App.jsx'

/* D20 融合历史（qql2 2026-10-20）：列原句——从「融合自『节点』[^id]、…」
 * 解析指针，graph 现查来源原文；本节点融合前旧文查脚注 history 去重取尾 */
const parseMergeRefs = (src) => {
  const out = []
  const re = /『(.+?)』\[\^(.+?)\](?:[：:](.*?)(?=、『|$))?/g
  let m
  while ((m = re.exec(src || '')) !== null) out.push({ node: m[1], fid: m[2], text: (m[3] || '').trim() || null })
  return out
}
const stmtOf = (graph, node, fid) =>
  graph?.nodes.find((n) => n.title === node)?.statements.find((s) => s.footnote_id === fid)?.text
const oldOf = (graph, node, fid) => {
  const f = graph?.nodes.find((n) => n.title === node)?.footnotes.find((x) => x.id === fid)
  // 只看 depth 0：depth ≥ 1 是「被吸收陈述」的子树（v0.9.37 口述去重），
  // 它们不是这条陈述的上一版，拿来当「旧版」展示会张冠李戴。
  return f && [...new Set((f.history || []).filter((h) => !h.depth).map((h) => h.content))].at(-1)
}

const KIND_META = {
  conflict: { badge: '⚠ 矛盾', cls: 'k-conflict' },
  merge: { badge: '🔗 融合', cls: 'k-merge' },
  relation: { badge: '➕ 新关系', cls: 'k-relation' },
  type: { badge: '🏷 新边类型', cls: 'k-type' },
}

export default function Review({ graph, proposals, onDismiss, onApproveType, onApprove, onMerge }) {
  const inferred = graph.review.ai_inferred
  const fused = graph.review.fused || []
  const warnings = graph.review.warnings
  const plist = proposals?.proposals || []
  const [merging, setMerging] = useState(null) // 执行中的提案 id（防双击）

  const runMerge = async (p) => {
    if (merging) return
    setMerging(p.id)
    try {
      const r = await fetch('/api/proposals/merge', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id: p.id }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '执行融合失败')
      onMerge && onMerge(j)
    } catch (e) {
      alert('执行融合失败：' + e.message)
    } finally {
      setMerging(null)
    }
  }

  return (
    <>
      <div className="card banner">
        <b>这里只展示，不改数据。</b> 每条的「建议裁决」是参考——在对话里直接说你的裁决
        （如「第 2 条删除，其余认可」），AI 会批量改 md 文件并提交，重跑 export 后这里刷新。
      </div>

      {plist.length > 0 && (
        <div className="card">
          <h3 className="sec-title">比对发现 · {plist.length} 条</h3>
          <div className="muted small">
            融合提案已自动归并（见下方「融合待认可」，去节点页认可）；这里只剩
            矛盾/新关系/类型提名待你裁决，兜底的融合失败条目仍可手动执行。
          </div>
          {plist.map((p) => {
            const meta = KIND_META[p.kind] || { badge: p.kind, cls: '' }
            return (
              <div key={p.id} className="review-item">
                <div className="review-head">
                  <span className={`badge ${meta.cls}`}>{meta.badge}</span>
                  <span className="review-node" onClick={() => goto('node', p.new_title)}>
                    {p.new_title} ›
                  </span>
                  <span className="muted small">vs</span>
                  <span className="review-node" onClick={() => goto('node', p.old_title)}>
                    {p.old_title} ›
                  </span>
                </div>
                <div className="review-stmt">{p.rationale}</div>
                <div className="review-suggest">
                  建议：{p.suggestion}
                  {p.kind === 'merge' ? (
                    <button
                      className="chip active"
                      disabled={!!merging}
                      onClick={() => runMerge(p)}
                      title="AI 起草归并稿 → 融合成一句（记历史）→ 删旧条 → 节点回候选待你认可"
                    >
                      {merging === p.id ? '起草归并中…' : '执行融合'}
                    </button>
                  ) : null}
                  {p.kind === 'type' ? (
                    <button
                      className="chip"
                      onClick={() => onApproveType(p.new_title)}
                      title="批准后进入词表，之后的提取就可以用这个类型"
                    >
                      批准入表
                    </button>
                  ) : null}
                  <button className="chip" onClick={() => onDismiss(p.id)}>忽略</button>
                </div>
              </div>
            )
          })}
        </div>
      )}

      <div className="card">
        <h3 className="sec-title">🔗 融合待认可 · {fused.length} 条</h3>
        <div className="muted small">
          新材料归并进了这些陈述/边——节点已回候选，认可后转正；徽章常驻节点页，来源看构建链。
        </div>
        {fused.map((it, i) => (
          <div key={i} className="review-item">
            <div className="review-head">
              <span className="badge k-fused">融合</span>
              <span className="review-node" onClick={() => it.footnote_id
                ? goto('node', `${it.node}?f=${it.footnote_id}`)
                : goto('node', it.node)}>
                {it.node} ›
              </span>
              <span className="muted small">{it.footnote_id || `边 ${it.edge_id}`}</span>
            </div>
            <div className="review-stmt">{it.statement || it.note}</div>
            {(() => {
              // 列原句（qql2：两句话融成一句，原来的两句都要列出来）
              const refs = parseMergeRefs(it.from)
              if (!refs.length) return it.from ? <div className="muted small">{it.from}</div> : null
              const localOld = oldOf(graph, it.node, it.footnote_id || it.edge_id)
              return (
                <div>
                  {localOld && <div className="muted small merge-src">旧① {localOld}（{it.node}）</div>}
                  {refs.map((r, j) => (
                    <div key={j} className="muted small merge-src">
                      旧{['②', '③', '④', '⑤'][j] || j + 2} {stmtOf(graph, r.node, r.fid) || r.text || '（原句已不在图谱）'}（{r.node}）
                    </div>
                  ))}
                </div>
              )
            })()}
            <div className="review-suggest">
              <button className="chip active" onClick={() => onApprove && onApprove(it.node)}>认可转正</button>
              <span className="muted small">（点了直接生效，整个节点转正）</span>
            </div>
          </div>
        ))}
        {fused.length === 0 && <div className="ok-line">✅ 无融合待认可</div>}
      </div>

      <div className="card">
        <h3 className="sec-title">⚠ AI 推断（无原文依据）· {inferred.length} 条</h3>
        <div className="muted small">
          这些陈述来自模型训练知识、原材料里没有。认下来就转正；不确定就删或挂起。
        </div>
        {inferred.map((it, i) => (
          <div key={i} className="review-item">
            <div className="review-head">
              <span className="badge k-inferred">推断</span>
              <span className="review-node" onClick={() => goto('node', `${it.node}?f=${it.footnote_id}`)}>
                {it.node} ›
              </span>
              <span className="muted small">{it.footnote_id}</span>
            </div>
            <div className="review-stmt">{it.statement}</div>
            <div className="review-suggest">
              建议：<button className="chip">认可转正</button>
              <button className="chip">补引文</button>
              <button className="chip">删除</button>
              <span className="muted small">（点选后到对话里确认，此处不直接生效）</span>
            </div>
          </div>
        ))}
        {inferred.length === 0 && <div className="ok-line">✅ 全部处理完</div>}
      </div>

      <div className="card">
        <h3 className="sec-title">引文警告 · {warnings.length} 条</h3>
        <div className="muted small">逐字校验有空白级差异（LLM 复制时归一了空格），语义可溯源，无需处理。</div>
        {warnings.map((w, i) => (
          <div key={i} className="warn-line">{w}</div>
        ))}
        {warnings.length === 0 && <div className="ok-line">✅ 无警告</div>}
      </div>
    </>
  )
}
