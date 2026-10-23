import { useEffect, useMemo, useRef, useState } from 'react'
import { goto } from '../App.jsx'

/* The Brain 式层级视图（D25）：中心一个节点，邻居按语义分三区环绕——
 *   左列 = 父级/基础，右列 = 子级，上下 = 关联（Use/Mention/Contradicts）。
 * 点击任意节点它飞到中心；二度邻居淡出在外围，营造 The Brain 的层级纵深。
 *
 * 视口适配：viewBox 跟随容器像素宽（ResizeObserver），坐标 1:1 屏显——
 * 节点文字不缩放，390 手机上字号即所见。每次只渲染局部（中心 + 一圈 +
 * 淡出一圈），537 节点也毫无压力。
 *
 * 边语义映射（与 NodeDetail 的 EDGE_LABEL 对齐）：
 *   Child 我→Y = Y 是子话题 → child；Child X→我 = 我是 X 的子话题 → parent
 *   Base（基于）无论方向，对方都是「基座」→ parent
 *   Use / Mention → jump；Contradicts → jump 但警示红
 */

const BUCKET_PRIO = { parent: 0, child: 1, jump: 2 }
const MAX_SHOW = { parent: 6, child: 8, jump: 10 }

function classify(type, dir) {
  if (type === 'Child') return dir === 'out' ? 'child' : 'parent'
  if (type === 'Base') return 'parent'
  return 'jump'
}

function edgeColor(kind) {
  if (kind === 'contradicts') return 'var(--warn)'
  if (kind === 'parent') return 'var(--accent)'
  if (kind === 'child') return 'var(--ok)'
  return 'var(--text)'
}

// 胶囊宽度：canvas 实测文字像素宽（中英混排都准），超宽按像素截断
const FONT_N = "13px system-ui, 'PingFang SC', sans-serif"
const FONT_C = "600 15px system-ui, 'PingFang SC', sans-serif"
const MAXW = { n: 150, c: 200 }
function makeFitter() {
  const ctx = document.createElement('canvas').getContext('2d')
  return (title, center) => {
    const font = center ? FONT_C : FONT_N
    const maxW = center ? MAXW.c : MAXW.n
    ctx.font = font
    const tw = ctx.measureText(title).width
    if (tw + 28 <= maxW) return { text: title, w: Math.ceil(tw + 28) }
    let t = title
    while (t.length > 1 && ctx.measureText(t + '…').width + 28 > maxW) t = t.slice(0, -1)
    return { text: t + '…', w: maxW }
  }
}

export default function BrainView({ graph, centerInit }) {
  // 中心优先级：hash param（从详情页跳入）> 度数最高的枢纽 > 第一个节点
  const defaultCenter = useMemo(() => {
    let best = null
    let bestDeg = -1
    for (const n of graph.nodes) {
      const deg = n.edges.length
      if (deg > bestDeg) {
        bestDeg = deg
        best = n.title
      }
    }
    return best
  }, [graph])

  const [center, setCenter] = useState(centerInit || defaultCenter)
  const [dip, setDip] = useState(false) // 线层透明度低谷：节点飞行期间线瞬移不明显
  const dipTimer = useRef(null)

  // hash param 变化（其他视图跳入）→ 跟随；视图内点击只改 state，不写 hash（不污染历史）
  useEffect(() => {
    if (centerInit && centerInit !== center) setCenter(centerInit)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [centerInit])

  const idx = useMemo(() => new Map(graph.nodes.map((n) => [n.title, n])), [graph])
  const fit = useMemo(makeFitter, [])

  // 全图邻接表：出边在节点自身上，入边要扫全图——一次建好
  const adj = useMemo(() => {
    const out = new Map()
    const inc = new Map()
    for (const n of graph.nodes) {
      for (const e of n.edges || []) {
        if (!idx.has(e.to)) continue
        if (!out.has(n.title)) out.set(n.title, [])
        out.get(n.title).push(e)
        if (!inc.has(e.to)) inc.set(e.to, [])
        inc.get(e.to).push({ ...e, from: n.title })
      }
    }
    return { out, inc }
  }, [graph, idx])

  // 容器像素宽 → viewBox（1:1 屏显，文字不缩放）
  const wrapRef = useRef(null)
  const [vp, setVp] = useState({ w: 390, h: 560 })
  useEffect(() => {
    const el = wrapRef.current
    if (!el) return
    const measure = () => {
      const w = Math.max(320, Math.round(el.clientWidth))
      setVp({ w, h: Math.max(560, Math.min(900, Math.round(w * 1.6))) })
    }
    measure()
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])
  const CX = vp.w / 2
  const CY = vp.h / 2

  // 一圈邻居：合并出边/入边，按 parent > child > jump 定桶
  const neighbors = useMemo(() => {
    const map = new Map()
    const add = (t, bucket, kind) => {
      if (t === center || !idx.has(t)) return
      const cur = map.get(t)
      if (!cur) map.set(t, { title: t, bucket, kind })
      else if (BUCKET_PRIO[bucket] < BUCKET_PRIO[cur.bucket]) {
        cur.bucket = bucket
        cur.kind = kind
      }
    }
    for (const e of adj.out.get(center) || []) {
      const b = classify(e.type, 'out')
      add(e.to, b, e.type === 'Contradicts' ? 'contradicts' : b)
    }
    for (const e of adj.inc.get(center) || []) {
      const b = classify(e.type, 'in')
      add(e.from, b, e.type === 'Contradicts' ? 'contradicts' : b)
    }
    const list = [...map.values()]
    const byB = { parent: [], child: [], jump: [] }
    for (const it of list) byB[it.bucket].push(it)
    const shown = []
    for (const b of ['parent', 'child', 'jump']) shown.push(...byB[b].slice(0, MAX_SHOW[b]))
    return { shown, hidden: list.length - shown.length }
  }, [adj, center, idx])

  // 布局：左父右子上下关联；列内分上下两组绕开中心胶囊带（390 窄屏放不下
  // 「中心 + 两侧全宽」三列并排），视觉上即 The Brain 的弧形环绕
  const pos = useMemo(() => {
    const p = {}
    const BAND = 66 // 中心带半高：节点不落在 CY±BAND 内
    const col = (titles, x) => {
      const n = titles.length
      const upN = Math.ceil(n / 2)
      const place = (m, y0, y1, offset) => {
        for (let i = 0; i < m; i++)
          p[titles[offset + i]] = { x, y: m === 1 ? (y0 + y1) / 2 : y0 + (i * (y1 - y0)) / (m - 1) }
      }
      place(upN, 108, CY - BAND, 0)
      place(n - upN, CY + BAND, vp.h - 96, upN)
    }
    const up = []
    const down = []
    neighbors.shown.filter((n) => n.bucket === 'jump').forEach((n, i) => (i % 2 === 0 ? up : down).push(n.title))
    col(neighbors.shown.filter((n) => n.bucket === 'parent').map((n) => n.title), 78)
    col(neighbors.shown.filter((n) => n.bucket === 'child').map((n) => n.title), vp.w - 78)
    const spread = (titles, y) => {
      const n = Math.max(titles.length, 1)
      const w = Math.min(120, (vp.w - 150) / n)
      titles.forEach((t, i) => {
        p[t] = { x: CX + (i - (titles.length - 1) / 2) * w, y }
      })
    }
    spread(up, 64)
    spread(down, vp.h - 40)
    return p
  }, [neighbors, vp, CX, CY])

  // 二度邻居：每个显示的一圈节点向外带至多 3 个，淡出在外围
  const d2 = useMemo(() => {
    const d1set = new Set(neighbors.shown.map((n) => n.title))
    const seen = new Set([center])
    const out = []
    for (const p1 of neighbors.shown) {
      const titles = new Set()
      for (const e of adj.out.get(p1.title) || []) titles.add(e.to)
      for (const e of adj.inc.get(p1.title) || []) titles.add(e.from)
      let c = 0
      for (const t of titles) {
        if (seen.has(t) || d1set.has(t) || !idx.has(t)) continue
        seen.add(t)
        const q = pos[p1.title]
        const x = CX + (q.x - CX) * 1.34
        const y = CY + (q.y - CY) * 1.3 + ((t.charCodeAt(0) % 2) * 2 - 1) * 24
        out.push({
          title: t,
          short: fit(t, false).text,
          x: Math.max(66, Math.min(vp.w - 66, x)),
          y: Math.max(14, Math.min(vp.h - 14, y)),
        })
        if (++c >= 3) break
      }
    }
    return out
  }, [neighbors, adj, pos, idx, center, vp, CX, CY])

  const centerNode = idx.get(center)

  const fly = (title) => {
    if (title === center) return
    setCenter(title)
    setDip(true)
    clearTimeout(dipTimer.current)
    dipTimer.current = setTimeout(() => setDip(false), 420)
  }
  useEffect(() => () => clearTimeout(dipTimer.current), [])

  // 搜索定位（537 节点必须给入口）
  const [q, setQ] = useState('')
  const hits = useMemo(() => {
    const s = q.trim().toLowerCase()
    if (!s) return []
    return graph.nodes
      .filter((n) => n.title.toLowerCase().includes(s))
      .slice(0, 8)
  }, [q, graph])

  return (
    <div className="brain-wrap" ref={wrapRef}>
      <div className="brain-search-wrap">
        <input
          className="search brain-search"
          placeholder="搜索节点，飞到它…"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        {hits.length > 0 && (
          <div className="brain-hits">
            {hits.map((n) => (
              <button
                key={n.title}
                className="brain-hit"
                onClick={() => {
                  fly(n.title)
                  setQ('')
                }}
              >
                {n.title}
                <span className="muted small"> {n.statements.length} 句</span>
              </button>
            ))}
          </div>
        )}
      </div>

      <svg className="brain-svg" viewBox={`0 0 ${vp.w} ${vp.h}`} preserveAspectRatio="xMidYMid meet">
        {/* 二度淡出层 */}
        {d2.map((n) => (
          <g key={'d2-' + n.title} className="bnode bnode-faded" style={{ transform: `translate(${n.x}px, ${n.y}px)` }}>
            <line className="bedge" x1={CX} y1={CY} x2={n.x} y2={n.y} />
            <rect x={-64} y={-14} width={128} height={28} rx={14} className="bnode-rect bnode-rect-d2" />
            <text className="bnode-text bnode-text-d2" textAnchor="middle" dominantBaseline="central">
              {n.short}
            </text>
          </g>
        ))}
        <g className="brain-edges" style={{ opacity: dip ? 0.12 : 0.4 }}>
          {neighbors.shown.map((n) => {
            const p = pos[n.title]
            return (
              <line
                key={'e-' + n.title}
                x1={CX}
                y1={CY}
                x2={p.x}
                y2={p.y}
                stroke={edgeColor(n.kind)}
                strokeWidth={n.kind === 'contradicts' ? 2.5 : 1.8}
                strokeDasharray={n.bucket === 'jump' ? '5 6' : undefined}
              />
            )
          })}
        </g>
        {/* 一圈节点 */}
        {neighbors.shown.map((n) => {
          const p = pos[n.title]
          const f = fit(n.title, false)
          return (
            <g
              key={n.title}
              className="bnode"
              style={{ transform: `translate(${p.x}px, ${p.y}px)` }}
              onClick={() => fly(n.title)}
            >
              <rect x={-f.w / 2} y={-17} width={f.w} height={34} rx={17} className="bnode-rect" />
              <text className="bnode-text" textAnchor="middle" dominantBaseline="central">
                {f.text}
              </text>
            </g>
          )
        })}
        {/* 中心 */}
        {centerNode && (
          <g className="bnode bnode-c" style={{ transform: `translate(${CX}px, ${CY}px)` }}>
            <rect x={-fit(center, true).w / 2} y={-22} width={fit(center, true).w} height={44} rx={22} className="bnode-rect" />
            <text className="bnode-text" textAnchor="middle" dominantBaseline="central">
              {fit(center, true).text}
            </text>
          </g>
        )}
      </svg>

      {centerNode && (
        <div className="brain-foot">
          <div className="brain-legend">
            <span><i className="dot dot-parent" />父级/基础</span>
            <span><i className="dot dot-child" />子级</span>
            <span><i className="dot dot-jump" />关联（虚线）</span>
            {neighbors.hidden > 0 && <span className="muted">未展开 {neighbors.hidden} 个</span>}
          </div>
          <div className="brain-foot-main">
            <div className="brain-center-meta muted small">
              {center} · {centerNode.statements.length} 句 · {centerNode.edges.length} 条边
            </div>
            <button className="back brain-detail-btn" onClick={() => goto('node', center)}>
              打开详情 →
            </button>
          </div>
        </div>
      )}
    </div>
  )
}
