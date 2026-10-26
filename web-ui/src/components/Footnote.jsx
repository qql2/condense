import { useState } from 'react'
import { KIND_META, fmtTime, VIA_LABEL, parseMergeRefs, shortSrc } from './nodeShared.js'

/* 脚注展开：依据引用 + 构建链 + 融合历史（T1）。陈述级溯源的唯一入口，
 * NodeDetail 与脑图详情抽屉共用（D26 抽包，逻辑与原实现逐行一致） */
export function Footnote({ fid, node, graph, forceOpen }) {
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
            // 旧①取本条脚注最近一次降级的历史文本（多引文会重复降级同文，去重取尾）。
            // 只看 depth 0：depth ≥ 1 是「被吸收陈述」的子树（v0.9.37），
            // 它们不是这条陈述自己的旧版，混进来会把「旧①」显示成别人的句子。
            const lastHist = [...new Set((fn.history || []).filter((h) => !h.depth).map((h) => h.content))].at(-1)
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
                      {b.src ? ` · ${shortSrc(b.src)}` : ''}
                    </div>
                  ))}
                </div>
              )
            )
          })()}
          {fn.history.length > 0 && (
            <div className="fn-history">
              {/* 历史是**树**（v0.9.37）：depth ≥ 1 = 被吸收陈述带来的子树。
                  类名用 fn-hist 而不是 hist-item——后者被会话历史列表占着，
                  那条规则带 display:flex，会把历史项和它的引文排成一行。 */}
              {fn.history.map((h, i) => {
                const d = h.depth || 0
                return (
                  <div key={i} className={'fn-hist' + (d > 0 ? ' fn-hist-child' : '')} data-depth={d}>
                    {d > 0 && <span className="fn-hist-arrow" aria-hidden="true">{'↳'}</span>}
                    <span className="muted">历史[{h.kind} · {fmtTime(h.at)}]：</span>
                    {h.content}
                    {h.citation && (
                      <div className="citation">
                        <div className="cit-src">依据《{h.citation.file}:{h.citation.line}》</div>
                        <blockquote className="cit-quote">{h.citation.quote}</blockquote>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          )}
        </span>
      )}
    </span>
  )
}
