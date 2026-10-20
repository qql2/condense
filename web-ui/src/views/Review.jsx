import { goto } from '../App.jsx'

const KIND_META = {
  conflict: { badge: '⚠ 矛盾', cls: 'k-conflict' },
  merge: { badge: '🔗 融合', cls: 'k-merge' },
  relation: { badge: '➕ 新关系', cls: 'k-relation' },
  type: { badge: '🏷 新边类型', cls: 'k-type' },
}

export default function Review({ graph, proposals, onDismiss, onApproveType, onApprove }) {
  const inferred = graph.review.ai_inferred
  const fused = graph.review.fused || []
  const warnings = graph.review.warnings
  const plist = proposals?.proposals || []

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
            新摄入的陈述与已有图谱的关系（AI 起草，你裁决）。裁决去对应节点页：
            换话用「用我的话说」，建边/改结构在「关系」区确认。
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
            {it.from && <div className="muted small">{it.from}</div>}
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
