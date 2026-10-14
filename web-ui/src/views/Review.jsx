import { goto } from '../App.jsx'

export default function Review({ graph }) {
  const inferred = graph.review.ai_inferred
  const warnings = graph.review.warnings

  return (
    <>
      <div className="card banner">
        <b>这里只展示，不改数据。</b> 每条的「建议裁决」是参考——在对话里直接说你的裁决
        （如「第 2 条删除，其余认可」），AI 会批量改 md 文件并提交，重跑 export 后这里刷新。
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
              <span className="review-node" onClick={() => goto('node', it.node)}>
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
