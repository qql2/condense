import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { goto } from '../App.jsx'
import { NodeHead } from '../components/NodeHead.jsx'
import { NextPendingBtn } from '../components/NextPendingBtn.jsx'
import { StmtList } from '../components/StmtList.jsx'
import { EdgeList } from '../components/EdgeList.jsx'
import { ChatPanel } from '../components/ChatPanel.jsx'
import { EDGE_LABEL_REV } from '../components/nodeShared.js'
import { sheetHeights, nearestSnap, stepSnap } from '../lib/sheet.js'

/* The Brain 式层级视图（D25）：中心一个节点，邻居按语义分三区环绕——
 *   左列 = 父级/基础，右列 = 子级，上下 = 关联（Use/Mention/Contradicts）。
 * 点击任意节点它飞到中心；二度邻居淡出在外围，营造 The Brain 的层级纵深。
 *
 * 视口适配：viewBox 跟随容器像素宽（ResizeObserver），坐标 1:1 屏显——
 * 节点文字不缩放，390 手机上字号即所见。每次只渲染局部（中心 + 一圈 +
 * 淡出一圈），537 节点也毫无压力。
 *
 * 边语义映射（与 NodeDetail 的 EDGE_LABEL 对齐；方向语义按 edge_types.rs 词表实证）:
 *   Child 按词表「A 是 B 的子项」→ 数据方向 A(子)→B(父)。以我为中心:
 *     我→Y (Child) = 我是 Y 的子项 → Y 在父区(left)；X→我 (Child) = X 是我的子项 → X 在子区(right)
 *   Base（基于）：我→Y = 我建立在 Y 上 → Y 是基座 → 父区(left)；X→我 = X 建立在我上 → 子区(right)
 *   Use / Mention → jump；Contradicts → jump 但警示红
 */

const BUCKET_PRIO = { parent: 0, child: 1, jump: 2 }
const MAX_SHOW = { parent: 6, child: 8, jump: 10 }
const EDGE_LABEL = { Base: '基于', Child: '子话题', Use: '用到', Mention: '提及', Contradicts: '矛盾' }
// 陈述来源徽章（与 NodeDetail 对齐）
const KIND_META = {
  ai_written: { label: 'AI 新加', cls: 'k-written' },
  ai_inferred: { label: 'AI 推断 ⚠', cls: 'k-inferred' },
  user: { label: '已认可', cls: 'k-user' },
  fused: { label: '融合', cls: 'k-fused' },
}

function classify(type, dir) {
  // Child（词表：A 是 B 的子项/特例）数据方向 = 子→父（实证：v-html 指令 -Child-> 指令）。
  // 我→Y = 我是 Y 的子项，Y 是父 → parent；X→我 = X 是我的子项 → child。
  // （D25b 修过 Base，Child 当时漏修——本行即修复，勿再倒回）
  if (type === 'Child') return dir === 'out' ? 'parent' : 'child'
  // Base（基于）：from 基于 to —— to 是基座（左），from 是其上的构建者（右）。
  // 「3.1.0 基于 3.0.0 迭代」：以 3.0.0 为中心时 3.1.0 是子级，不是父级。
  if (type === 'Base') return dir === 'out' ? 'parent' : 'child'
  return 'jump'
}

function edgeColor(kind) {
  if (kind === 'contradicts') return 'var(--warn)'
  if (kind === 'parent') return 'var(--accent)'
  if (kind === 'child') return 'var(--ok)'
  return 'var(--text)'
}

// 节点标题排版：canvas 实测像素宽（中英混排都准）；装不下折行——最多 2 行
// 显示完整名，2 行仍装不下才在第二行内截断。d2 淡影用单行截断版。
const FONT_N = "13px system-ui, 'PingFang SC', sans-serif"
const FONT_C = "600 15px system-ui, 'PingFang SC', sans-serif"
const MAXW = { c: 210 }
// 普通胶囊宽度上限随视口自适应（qql2 2026-10-24：390 手机下 165px 胶囊 jump 行只能放一个，
// 高度被 jump 行吃光导致列重叠）：窄屏收窄胶囊换 2 列/行，宽度换高度。
const capNFor = (vw) => Math.min(165, Math.max(118, Math.floor((vw - 132) / 2 - 12)))
// CJK 单字成 token，连续西文/数字成一个 token（单词不被拦腰切）
const tokenize = (t) => t.match(/[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]|[^\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]+/g) || [t]
function makeFitter(capN) {
  const ctx = document.createElement('canvas').getContext('2d')
  return (title, center) => {
    const font = center ? FONT_C : FONT_N
    const maxW = center ? MAXW.c : capN
    const padX = center ? 34 : 26
    ctx.font = font
    const tw = ctx.measureText(title).width
    if (tw + padX <= maxW) {
      return { lines: [title], single: title, w: Math.ceil(tw + padX), h: center ? 44 : 34 }
    }
    // 逐 token 装行，最多 2 行
    const lines = []
    let cur = ''
    const toks = tokenize(title)
    for (let i = 0; i < toks.length; i++) {
      const test = cur + toks[i]
      if (cur && ctx.measureText(test).width > maxW - padX) {
        lines.push(cur)
        if (lines.length === 3) {
          let tail = lines.pop()
          const rest = toks.slice(i).join('')
          while (tail.length > 1 && ctx.measureText(tail + rest + '…').width > maxW - padX) tail = tail.slice(0, -1)
          lines.push(tail + '…')
          cur = ''
          break
        }
        cur = toks[i]
      } else cur = test
    }
    if (cur) lines.push(cur)
    const lw = Math.max(...lines.map((l) => ctx.measureText(l).width))
    // 单行截断版（d2 淡影用）
    let s = title
    while (s.length > 1 && ctx.measureText(s + '…').width + padX > maxW) s = s.slice(0, -1)
    return {
      lines,
      single: s + '…',
      w: Math.min(maxW, Math.ceil(lw + padX)),
      h: center ? 44 + (lines.length - 1) * 19 : 34 + (lines.length - 1) * 16,
    }
  }
}

export default function BrainView({ graph, centerInit, onApprove, onSpeak, onReplace, onRename, onEdge, onDelStmt, onGraphOp, onReload }) {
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

  const [center, setCenter] = useState((centerInit || '').replace(/~focus$/, '') || defaultCenter)
  const [dip, setDip] = useState(false) // 线层透明度低谷：节点飞行期间线瞬移不明显
  const [edgeInfo, setEdgeInfo] = useState(null) // 点中的边（dir/edgeType/note）→ 描述浮层
  // D26 详情抽屉：脑图 Tab 获得节点详情页全部功能（复用同一批组件）
  // hash 带 ~focus 后缀（#/brain/x~focus）= 抽屉直接以聚焦档打开（自动化验证/分享锚点）
  const hashFocus = (centerInit || '').endsWith('~focus')
  const [drawer, setDrawer] = useState(hashFocus)
  const [closing, setClosing] = useState(false) // 退场动画期间仍要渲染 180ms
  const [dTab, setDTab] = useState('stmts') // stmts | chat | edges
  // 抽屉三档（v0.9.23 滑动）：peek 30% → browse 80% → focus 满屏减顶栏。
  // 原来是「浏览 / 聚焦」两档点击切换；安卓上主要交互是滑动，所以改成连续高度：
  // 抓握条拖动跟手，内容滚到边界后继续滑再推进一档，见 task_plan。
  const [snap, setSnap] = useState(hashFocus ? 'focus' : 'browse')
  const snapRef = useRef(snap)
  snapRef.current = snap
  const [dragH, setDragH] = useState(null) // 拖动中的像素高度；null = 用档位高度
  const dragHRef = useRef(null)
  const dragRef = useRef(null)
  const closingRef = useRef(false)
  const suppressClick = useRef(false) // 刚拖完的这次 click 不该被当成「点头展开」
  const [dragging, setDragging] = useState(false)
  const [vh, setVh] = useState(0)
  const [topbarH, setTopbarH] = useState(85)
  // 未展开清单面板：图例「未展开 N 个」点开，列出没画出来的邻居，点一个飞过去
  const [moreOpen, setMoreOpen] = useState(false)
  const [target, setTarget] = useState(null) // 「用我的话说」目标 {footnote_id, text}
  const drawerBody = useRef(null)
  const drawerHead = useRef(null)

  // —— 三档抽屉：高度、拖动、内容过滚 ——
  // 高度在 JS 里算成 px 而不是各写一个 vh 的 CSS class：拖动要连续值，
  // 吸附要跟同一个数比较，两套来源必然对不上（v0.9.22 那种 max-height/height 混用
  // 已经被 inline height 顶掉过一次）。
  useEffect(() => {
    const onResize = () => setVh(document.documentElement.clientHeight || window.innerHeight || 800)
    onResize()
    window.addEventListener('resize', onResize)
    window.visualViewport?.addEventListener('resize', onResize)
    return () => {
      window.removeEventListener('resize', onResize)
      window.visualViewport?.removeEventListener('resize', onResize)
    }
  }, [])
  // 顶栏高度由 App 量了写进 --topbar-h（两行/一行随宽度变），focus 档按它让开
  useEffect(() => {
    if (!drawer) return
    const v = parseFloat(getComputedStyle(document.documentElement).getPropertyValue('--topbar-h'))
    if (v > 0 && Math.abs(v - topbarH) > 0.5) setTopbarH(v)
  }, [drawer, vh, topbarH])
  const H = useMemo(() => sheetHeights(vh || 800, topbarH), [vh, topbarH])

  const closeDrawer = useCallback(() => {
    if (closingRef.current) return
    closingRef.current = true
    setClosing(true)
    setTimeout(() => {
      // 退场这 180ms 里点中心节点又打开了 → 不要把它关掉
      if (!closingRef.current) return
      closingRef.current = false
      setDrawer(false)
      setClosing(false)
      setDragH(null)
      dragHRef.current = null
    }, 180)
  }, [])

  const openDrawer = (level) => {
    closingRef.current = false // 撤销还在排队的收起
    setClosing(false)
    setDragH(null)
    dragHRef.current = null
    setSnap(level)
    setDrawer(true)
  }

  // 抓握条 / mini 单行头拖动。只在这两处接管：head 是完整 NodeHead（内部有按钮
  // 并且自己会滚），body 是内容滚动区——在那里接管手势等于把阅读弄坏。
  const beginDrag = (e) => {
    if (e.button != null && e.button > 0) return
    if (!e.target.closest('.brain-drawer-grip, .brain-drawer-mini')) return
    if (e.target.closest('button, a, input, textarea, select')) return
    dragRef.current = { y0: e.clientY, h0: H[snap], moved: false }
    try { e.currentTarget.setPointerCapture(e.pointerId) } catch { /* Safari 旧版 */ }
  }
  const moveDrag = (e) => {
    const d = dragRef.current
    if (!d) return
    const dy = d.y0 - e.clientY
    // 超过 6px 才算拖动：单纯点一下抓握条/单行头不该让高度和样式闪一下
    if (!d.moved) {
      if (Math.abs(dy) < 6) return
      d.moved = true
      dragHRef.current = d.h0
      setDragH(d.h0)
      setDragging(true)
    }
    const h = Math.min(H.focus, Math.max(120, d.h0 + dy))
    dragHRef.current = h
    setDragH(h)
  }
  const endDrag = () => {
    const d = dragRef.current
    if (!d) return
    dragRef.current = null
    setDragging(false)
    const h = dragHRef.current ?? d.h0
    dragHRef.current = null
    if (d.moved) {
      // 拖完手指抬起时浏览器还会补一个 click 给 mini 头 —— 不挡住就会「拖完反而跳到 browse」
      suppressClick.current = true
      setTimeout(() => { suppressClick.current = false }, 350)
    }
    const next = nearestSnap(h, H)
    if (!next) { setDragH(null); closeDrawer(); return }
    setSnap(next)
    setDragH(null)
  }

  // 内容过滚推进：滚动到底还继续上滑 → 升档（读完了，给更多空间）；
  // 在顶部还继续下拉 → 降档（想往前翻，但前面没有了）。
  // 必须在 touchstart 时就记下起点：等浏览器接管滚动后再 preventDefault 已经晚了。
  // body 和 head 都挂：browse 档 head 占掉 42vh，手指常落在标题/来源那一块上，
  // 只认 body 的话「往下拉收起」在那里就是死的。
  useEffect(() => {
    const els = [drawerBody.current, drawerHead.current].filter(Boolean)
    if (!drawer || !els.length) return
    const cleanups = []
    for (const el of els) {
      let t = null
      const onStart = (e) => {
        t = e.touches.length === 1 ? { y: e.touches[0].clientY, fired: false } : null
      }
      const onMove = (e) => {
        if (!t || t.fired) return
        const dy = t.y - e.touches[0].clientY // 上滑为正
        if (Math.abs(dy) < 28) return
        const atTop = el.scrollTop <= 0
        const atBottom = el.scrollTop + el.clientHeight >= el.scrollHeight - 1
        if (dy > 0 && atBottom) {
          t.fired = true
          e.preventDefault()
          const next = stepSnap(snapRef.current, 1)
          if (next) setSnap(next)
          else closeDrawer() // 最高档到底再上滑 = 收起（用户要的「滑上去就折叠」）
        } else if (dy < 0 && atTop) {
          t.fired = true
          e.preventDefault()
          const next = stepSnap(snapRef.current, -1)
          if (next) setSnap(next)
          else closeDrawer()
        }
      }
      const onEnd = () => { t = null }
      el.addEventListener('touchstart', onStart, { passive: true })
      el.addEventListener('touchmove', onMove, { passive: false })
      el.addEventListener('touchend', onEnd)
      el.addEventListener('touchcancel', onEnd)
      cleanups.push(() => {
        el.removeEventListener('touchstart', onStart)
        el.removeEventListener('touchmove', onMove)
        el.removeEventListener('touchend', onEnd)
        el.removeEventListener('touchcancel', onEnd)
      })
    }
    return () => cleanups.forEach((f) => f())
  }, [drawer, snap, closeDrawer])

  // 换中心 / 切 tab 后抽屉滚动位置归零——否则飞到新节点还停在上一个节点的阅读位置
  useEffect(() => { drawerBody.current?.scrollTo({ top: 0 }) }, [center, dTab])
  // D27 目标滤镜：活跃目标下，目标外节点淡出、目标内按档位描边——脑图即「这个目标的知识版图」
  const goal =
    graph?.goals?.active ? (graph.goals.goals || []).find((g) => g.id === graph.goals.active) : null
  const goalW = useMemo(() => new Map(Object.entries(goal?.nodes || {})), [goal])
  const dipTimer = useRef(null)

  // hash param 变化（其他视图跳入）→ 跟随；视图内点击只改 state，不写 hash（不污染历史）
  useEffect(() => {
    if (centerInit && centerInit.replace(/~focus$/, '') !== center) setCenter(centerInit.replace(/~focus$/, ''))
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [centerInit])

  const idx = useMemo(() => new Map(graph.nodes.map((n) => [n.title, n])), [graph])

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
      setVp({ w, h: Math.max(560, Math.min(1020, Math.round(w * 1.85))) })
    }
    measure()
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])
  const CX = vp.w / 2
  const CY = vp.h / 2
  // 胶囊宽上限随视口自适应（必须在 vp 之后——TDZ 教训：插到 vp 声明前会整页白屏）
  const capN = capNFor(vp.w)
  const fit = useMemo(() => makeFitter(capN), [capN])

  // 一圈邻居：合并出边/入边，按 parent > child > jump 定桶（带方向与描述，供点边查看）
  const neighbors = useMemo(() => {
    const map = new Map()
    const add = (t, bucket, kind, dir, edgeType, note) => {
      if (t === center || !idx.has(t)) return
      const cur = map.get(t)
      if (!cur) map.set(t, { title: t, bucket, kind, dir, edgeType, note })
      else if (BUCKET_PRIO[bucket] < BUCKET_PRIO[cur.bucket]) {
        cur.bucket = bucket
        cur.kind = kind
        cur.dir = dir
        cur.edgeType = edgeType
        cur.note = note
      }
    }
    for (const e of adj.out.get(center) || []) {
      const b = classify(e.type, 'out')
      add(e.to, b, e.type === 'Contradicts' ? 'contradicts' : b, 'out', e.type, e.note_text)
    }
    for (const e of adj.inc.get(center) || []) {
      const b = classify(e.type, 'in')
      add(e.from, b, e.type === 'Contradicts' ? 'contradicts' : b, 'in', e.type, e.note_text)
    }
    const list = [...map.values()]
    const byB = { parent: [], child: [], jump: [] }
    for (const it of list) byB[it.bucket].push(it)
    // D27 目标模式（v0.9.21 重定）：**目标只定优先级，空间才定隐藏**。
    //
    // 旧写法是 `goalW.size ? byB[b].filter(在目标里) : byB[b]`——目标模式在进布局
    // 之前就把目标外节点整批滤掉，根本不问当前画面装不装得下。后果是那些节点
    // 彻底消失，用户会误判「这个节点是孤立的」。而且渲染层那句 opacity:0.14
    // 成了死代码——目标外的从没进过 shown。
    //
    // 现在改成：目标内的排前面，目标外的跟着排（淡化画出来）。后面所有的裁剪
    // ——slice(MAX_SHOW)、fitCount、cutRows——都是**从尾部淘汰**的，所以
    // 「空间够就都留着，不够先牺牲目标外」是自然结果，不需要再写一套判断。
    // 一行代码的位置决定论：排后面的那种，就是可以被牺牲的那种。
    const shown = []
    let offTotal = 0 // 目标外邻居总数（含没画出来的），图例要如实说「另有 N 个」
    for (const b of ['parent', 'child', 'jump']) {
      const arr = byB[b]
      if (!goalW.size) {
        shown.push(...arr.slice(0, MAX_SHOW[b]))
        continue
      }
      offTotal += arr.filter((n) => !goalW.has(n.title)).length
      const inG = []
      const outG = []
      for (const n of arr) (goalW.has(n.title) ? inG : outG).push(n)
      // 目标内先占配额 —— 上限先被要背的节点吃掉，剩下的才轮到目标外
      shown.push(...inG, ...outG.slice(0, Math.max(0, MAX_SHOW[b] - inG.length)))
    }
    return { shown, hidden: list.length - shown.length, all: list, offTotal }
  }, [adj, center, idx, goalW])

  // 布局：左父右子上下关联；列内按节点实际高度累计排布（多行节点不互相
  // 压），上下两组绕开中心胶囊带；fit 的行数决定高度
  // T3 重叠修复：分阶段空间分配——先量 jump 上下各占几行多高，父/子列的
  // 半带起止再避开它；jump 行按实际胶囊宽度排（总宽超行折行），不再均分。
  //
  // T4 竖直预算（2026-10-25，移动端重叠的主因）：T3 只给**列**设了容量上限
  // （宁裁不压），**jump 行没有**。窄屏（370 视口）一行只放得下一个 118 宽
  // 胶囊，9 个关联节点就排成 9 行 × 74px = 666px，从 y=36 一路顶到 y=649，
  // 把中心带 CY±BAND 整段吃光——父/子列被 fitCount 裁成 0，而中心胶囊与
  // 最后几行 jump 硬压在一起（实测 390 宽：左列压中心 42px、右列 13px）。
  // 现在三段预算齐了：顶部让搜索框、底部让「节点详情」FAB、中间让中心带，
  // jump 行与父/子列共用剩下的竖直空间，谁排不下谁进 hidden 计数。
  // 分配原则：jump 行至少留半带的一半（关联是本视图的表达重点），列少时
  // jump 可多吃——但两边都必须落在自己预算内，不再"先到先得"。
  const pos = useMemo(() => {
    const p = {}
    const EDGE_T = 48 // 顶部净空：搜索框是 absolute 覆盖层，节点不能钻它底下
    const EDGE_B = 92 // 底部净空：「节点详情」FAB + 图例
    const BAND = 62 // 中心带半高：节点不落在 CY±BAND 内
    const PAD = 10 // jump 行内节点间距
    const ROW_GAP = 8 // jump 行间距
    const COL_GAP = 14 // jump 行与列区之间的沟
    const availW = vp.w - 2 * 66
    // 把 titles 按实际宽度折成若干行，返回 [{titles, h}]，不落坐标
    const measureRows = (titles) => {
      const rows = []
      let cur = []
      let curW = 0
      for (const t of titles) {
        const w = fit(t, false).w + PAD
        if (cur.length && curW + w > availW) {
          rows.push(cur)
          cur = []
          curW = 0
        }
        cur.push(t)
        curW += w
      }
      if (cur.length) rows.push(cur)
      return rows.map((row) => ({ row, h: Math.max(...row.map((t) => fit(t, false).h)) }))
    }
    const placeRow = (rows, yTop, fromEnd) => {
      let y = yTop
      for (const { row, h } of rows) {
        const totalW = row.reduce((a, t) => a + fit(t, false).w + PAD, 0) - PAD
        let x = fromEnd ? vp.w - 66 - totalW : 66
        const cy = y + h / 2
        row.forEach((t) => {
          const w = fit(t, false).w
          p[t] = { x: x + w / 2, y: cy }
          x += w + PAD
        })
        y += h + ROW_GAP
      }
    }
    // 行组总高（含行间沟）——折行后的真实占位
    const rowsH = (rows) => (rows.length ? rows.reduce((a, r) => a + r.h + ROW_GAP, -ROW_GAP) : 0)
    // 按行裁剪到预算高度内：整行保留/整行丢弃（半行会把字压扁）
    const cutRows = (rows, budget) => {
      const out = []
      let s = 0
      for (const r of rows) {
        const need = s + r.h + (out.length ? ROW_GAP : 0)
        if (need > budget) break
        s = need
        out.push(r)
      }
      return out
    }
    // 容量检查：半带高度不够排 titles 时裁到能放下的个数（可回滚纪律：宁裁不压）
    const fitCount = (titles, a, b) => {
      const H = titles.map((t) => fit(t, false).h)
      const avail = Math.max(0, b - a)
      let s = 0
      let n = 0
      for (const h of H) {
        const need = s + h + (n ? 6 : 0)
        if (need > avail) break
        s = need
        n++
      }
      return Math.max(0, n)
    }
    // 列在半带里的竖直需求（用于给 jump 行算预算）：与 fitCount 同一套 6px 沟
    const colNeed = (titles, which) => {
      const upN = Math.ceil(titles.length / 2)
      const its = which === 'up' ? titles.slice(0, upN) : titles.slice(upN)
      if (!its.length) return 0
      return its.reduce((s, t) => s + fit(t, false).h, 0) + (its.length - 1) * 6
    }
    const col = (titles, x, y0, y1) => {
      // 半带各自装不下时裁尾（被裁的进 hidden 计数，图例诚实显示）
      const upN = Math.ceil(titles.length / 2)
      let upL = titles.slice(0, upN)
      let downL = titles.slice(upN)
      upL = upL.slice(0, fitCount(upL, y0, CY - BAND))
      downL = downL.slice(0, fitCount(downL, CY + BAND, y1))
      const place = (its, a, b, anchorBottom) => {
        if (!its.length) return
        const H = its.map((t) => fit(t, false).h)
        const sum = H.reduce((s2, h) => s2 + h, 0)
        const gap = its.length > 1 ? Math.max(6, (b - a - sum) / (its.length - 1)) : 0
        // 上半带贴着中心带上沿往上排（anchorBottom）：节点少时不至于飘到
        // 搜索框底下，与中心的关系也更近
        if (anchorBottom) {
          let y = b
          for (let i = its.length - 1; i >= 0; i--) {
            y -= H[i]
            p[its[i]] = { x, y: y + H[i] / 2 }
            y -= gap
          }
          return
        }
        let y = a
        its.forEach((t, i) => {
          p[t] = { x, y: y + H[i] / 2 }
          y += H[i] + gap
        })
      }
      place(upL, y0, CY - BAND, true)
      place(downL, CY + BAND, y1, false)
      return titles.length - upL.length - downL.length // 本列裁掉几个
    }
    const up = []
    const down = []
    neighbors.shown.filter((n) => n.bucket === 'jump').forEach((n, i) => (i % 2 === 0 ? up : down).push(n.title))
    const upRowsAll = measureRows(up)
    const downRowsAll = measureRows(down)
    const pTitles = neighbors.shown.filter((n) => n.bucket === 'parent').map((n) => n.title)
    const cTitles = neighbors.shown.filter((n) => n.bucket === 'child').map((n) => n.title)
    // 半带预算：中心带之外到净空线之间的高度
    const upBudget = Math.max(0, CY - BAND - EDGE_T)
    const dnBudget = Math.max(0, vp.h - EDGE_B - (CY + BAND))
    // jump 行配额：至少半带一半（关联要看得到），列需求小的时候可以多吃；
    // 没有列时全给它。任何情况下都不越过自己的半带预算。
    const jumpBudget = (budget, need) =>
      need ? Math.max(Math.floor(budget / 2), Math.min(budget, budget - need - COL_GAP)) : budget
    const upRows = cutRows(upRowsAll, jumpBudget(upBudget, Math.max(colNeed(pTitles, 'up'), colNeed(cTitles, 'up'))))
    const downRows = cutRows(downRowsAll, jumpBudget(dnBudget, Math.max(colNeed(pTitles, 'down'), colNeed(cTitles, 'down'))))
    const upH = rowsH(upRows)
    const downH = rowsH(downRows)
    // 上下 jump 行先占住顶部/底部，父/子列的半带在剩余空间里排
    placeRow(upRows, EDGE_T, false)
    placeRow(downRows, vp.h - EDGE_B - downH, true)
    const colTop = upH ? EDGE_T + upH + COL_GAP : EDGE_T
    const colBottom = downH ? vp.h - EDGE_B - downH - COL_GAP : vp.h - EDGE_B
    col(pTitles, 84, colTop, colBottom)
    col(cTitles, vp.w - 84, colTop, colBottom)
    // 裁剪数不再在这里记账（原先 setCutExtra 是渲染期 setState）：真正的
    // 「没画出来的是哪些」由下面 hiddenList 从 all - shownOk 直接算，一处口径
    return p
  }, [neighbors, vp, CX, CY, fit])

  // 容量裁剪后真正有坐标的显示集——所有 pos 消费端必须用它（裁掉的没有坐标）
  const shownOk = useMemo(() => neighbors.shown.filter((n) => pos[n.title]), [neighbors, pos])
  // 没画出来的邻居全量清单（图例「未展开 N 个」点开看的就是它）：
  // 两个来源合并——MAX_SHOW 上限没进 shown 的 + 进了 shown 但布局排不下的
  const hiddenList = useMemo(() => {
    const placed = new Set(shownOk.map((n) => n.title))
    return (neighbors.all || []).filter((n) => !placed.has(n.title))
  }, [neighbors, shownOk])
  // 「没画出来」有两种原因，必须分开说（v0.9.21）：被目标压掉的和单纯装不下的。
  // 混成一个「未展开 N 个」，用户没法判断该不该去点开看——也解释不了
  // 「为什么我关掉目标模式就多出这么多节点」。
  const offHidden = useMemo(
    () => (goalW.size ? hiddenList.filter((n) => !goalW.has(n.title)).length : 0),
    [hiddenList, goalW]
  )
  const spaceHidden = hiddenList.length - offHidden

  // 边标签定位：默认在线 58% 处，与任何节点胶囊**或已放置的标签**相交就沿线
  // 向中心滑动找空位；实在没有空位就不显示（点边的浮层兜底），绝不压在文字上
  const labelPos = useMemo(() => {
    const boxes = shownOk.map((m) => {
      const q = pos[m.title]
      const f = fit(m.title, false)
      return { x0: q.x - f.w / 2, x1: q.x + f.w / 2, y0: q.y - f.h / 2, y1: q.y + f.h / 2 }
    })
    const cf = fit(center, true)
    boxes.push({ x0: CX - cf.w / 2, x1: CX + cf.w / 2, y0: CY - cf.h / 2, y1: CY + cf.h / 2 })
    const LW = 34 // 标签约 2-3 字 + 描边余量
    const LH = 16
    const hit = (bx) => boxes.some((b) => !(bx.x1 < b.x0 || bx.x0 > b.x1 || bx.y1 < b.y0 || bx.y0 > b.y1))
    const out = {}
    for (const n of shownOk) {
      const p = pos[n.title]
      let placed = null
      for (let t = 0.58; t >= 0.18; t -= 0.05) {
        const lx = CX + (p.x - CX) * t
        const ly = CY + (p.y - CY) * t - 9
        if (!hit({ x0: lx - LW / 2, x1: lx + LW / 2, y0: ly - LH / 2, y1: ly + LH / 2 })) {
          placed = { x: lx, y: ly }
          boxes.push({ x0: lx - LW / 2, x1: lx + LW / 2, y0: ly - LH / 2, y1: ly + LH / 2 })
          break
        }
      }
      out[n.title] = placed
    }
    return out
  }, [shownOk, pos, center, vp, CX, CY, fit])

  // 二度邻居：每个显示的一圈节点向外带至多 3 个，淡出在外围；
  // 与一圈节点相撞的淡影换向再试，仍撞就丢弃（淡影是背景，不值得为它挤）
  const d2 = useMemo(() => {
    const d1set = new Set(shownOk.map((n) => n.title))
    const d1Boxes = shownOk.map((m) => {
      const q = pos[m.title]
      const f = fit(m.title, false)
      return { x0: q.x - f.w / 2 - 4, x1: q.x + f.w / 2 + 4, y0: q.y - f.h / 2 - 4, y1: q.y + f.h / 2 + 4 }
    })
    const taken = []
    const seen = new Set([center])
    const out = []
    const clash = (x, y) =>
      d1Boxes.some((b) => !(x + 64 < b.x0 || x - 64 > b.x1 || y + 14 < b.y0 || y - 14 > b.y1)) ||
      taken.some((b) => !(x + 64 < b.x0 || x - 64 > b.x1 || y + 14 < b.y0 || y - 14 > b.y1))
    for (const p1 of shownOk) {
      const titles = new Set()
      for (const e of adj.out.get(p1.title) || []) titles.add(e.to)
      for (const e of adj.inc.get(p1.title) || []) titles.add(e.from)
      let c = 0
      for (const t of titles) {
        if (seen.has(t) || d1set.has(t) || !idx.has(t)) continue
        seen.add(t)
        const q = pos[p1.title]
        // 半宽随视口收缩：窄屏 d2 淡影 64px 半宽会越界（ARM 390 下 x1=463>390），改 56~64 自适应
        const hw = Math.min(64, Math.max(46, (vp.w - 150) / 4))
        const x = Math.max(hw + 2, Math.min(vp.w - hw - 2, CX + (q.x - CX) * 1.34))
        for (const dy of [((t.charCodeAt(0) % 2) * 2 - 1) * 24, 0, -((t.charCodeAt(0) % 2) * 2 - 1) * 24 - 30, ((t.charCodeAt(0) % 2) * 2 - 1) * 24 + 30]) {
          const y = Math.max(30, Math.min(vp.h - 30, CY + (q.y - CY) * 1.3 + dy))
          if (!clash(x, y)) {
            out.push({ title: t, short: fit(t, false).single, x, y, hw })
            taken.push({ x0: x - hw, x1: x + hw, y0: y - 14, y1: y + 14 })
            break
          }
        }
        if (++c >= 3) break
      }
    }
    return out
  }, [shownOk, adj, pos, idx, center, vp, CX, CY])

  const centerNode = idx.get(center)

  const fly = (title) => {
    if (title === center) return
    setCenter(title)
    setEdgeInfo(null) // 换中心后旧关系描述作废
    setTarget(null) // 换中心后旧替换目标作废
    setMoreOpen(false) // 换中心后未展开清单也作废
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
        {/* 入口必须首屏可见（v0.9.21）：之前放在底部图例里，手机上要往下滚
            20~158px 才看得到——而它正是「这个节点不孤立」的唯一证据。
            塞进搜索框右侧，一进来就在眼前。 */}
        <div className="brain-search-row">
          <input
            className="search brain-search"
            placeholder="搜索节点，飞到它…"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
          {hiddenList.length > 0 && (
            <button
              className={'brain-more-chip' + (offHidden > 0 ? ' off' : '')}
              title={
                offHidden > 0
                  ? `另有 ${offHidden} 个邻居不在当前学习目标里（点开看是哪些）`
                  : `画面放不下这 ${spaceHidden} 个邻居（点开看是哪些）`
              }
              onClick={() => setMoreOpen(true)}
            >
              {offHidden > 0 ? `目标外 ${offHidden}` : `未画 ${spaceHidden}`}
            </button>
          )}
        </div>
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
            <rect x={-n.hw} y={-14} width={n.hw * 2} height={28} rx={14} className="bnode-rect bnode-rect-d2" />
            <text className="bnode-text bnode-text-d2" textAnchor="middle" dominantBaseline="central">
              {n.short}
            </text>
          </g>
        ))}
        <g className="brain-edges" style={{ opacity: dip ? 0.12 : 0.5 }}>
          {shownOk.map((n) => {
            const p = pos[n.title]
            // 目标外的连线也压暗：节点淡了而线还亮，视觉焦点会被引到「不是主角」的那条上
            const off = goalW.size > 0 && !goalW.has(n.title)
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
                opacity={off ? 0.45 : 1}
              />
            )
          })}
        </g>
        {/* 关系标签：线中点标出边类型（反向按视角选词），避让节点 */}
        {shownOk.map((n) => {
          const lp = labelPos[n.title]
          if (!lp) return null
          return (
            <text
              key={'lb-' + n.title}
              className={'bedge-label' + (n.kind === 'contradicts' ? ' bedge-label-warn' : '')}
              x={lp.x}
              y={lp.y}
              textAnchor="middle"
              dominantBaseline="central"
            >
              {/* 线标签与桶位置同视角：描述「对面节点」的身份（左父区→父话题，右子区→子话题）。
                  dir=out 中心是源（对面=目标：Child 目标是父）→ 反向词；dir=in 中心是目标
                  （对面=源：源是子）→ 原词。2026-10-24 自查更正：初版 dir 条件写反了。 */}
              {n.dir === 'out' ? (EDGE_LABEL_REV[n.edgeType] || n.edgeType) : (EDGE_LABEL[n.edgeType] || n.edgeType)}
            </text>
          )
        })}
        {/* 边点击热区：点线看关系的人类可读描述 */}
        {shownOk.map((n) => {
          const p = pos[n.title]
          return (
            <line
              key={'eh-' + n.title}
              x1={CX}
              y1={CY}
              x2={p.x}
              y2={p.y}
              stroke="transparent"
              strokeWidth={16}
              style={{ cursor: 'pointer' }}
              onClick={() => setEdgeInfo(n)}
            />
          )
        })}
        {/* 一圈节点 */}
        {shownOk.map((n) => {
          const p = pos[n.title]
          const f = fit(n.title, false)
          const st = idx.get(n.title)?.status // 候选/正式/你的 → 视觉分层（T1）
          const stCls = st === '正式' ? ' bnode-formal' : st === '你的' ? ' bnode-yours' : ' bnode-cand'
          // 目标外节点：淡化但**不隐身**（v0.9.21）。0.14 等于幽灵，扫一眼看不见，
          // 那就还是「孤立感」；0.5 能读清字，但一眼看出不是主角。
          const off = goalW.size > 0 && !goalW.has(n.title)
          return (
            <g
              key={n.title}
              className={'bnode' + (off ? ' bnode-off' : '')}
              style={{ transform: `translate(${p.x}px, ${p.y}px)`, transition: 'opacity .4s' }}
              onClick={() => fly(n.title)}
            >
              <rect
                x={-f.w / 2}
                y={-f.h / 2}
                width={f.w}
                height={f.h}
                rx={f.h / 2 > 18 ? 13 : 17}
                className={'bnode-rect' + stCls + (goalW.has(n.title) ? ' goal-w' + goalW.get(n.title) : '')}
              />
              {st === '你的' && (
                <rect x={-f.w / 2 - 3.5} y={-f.h / 2 - 3.5} width={f.w + 7} height={f.h + 7} rx={(f.h + 7) / 2 > 18 ? 15 : 20} className="bnode-rect bnode-yours-ring" />
              )}
              <text className="bnode-text" textAnchor="middle" dominantBaseline="central">
                {f.lines.map((l, i) => (
                  <tspan key={i} x={0} y={(i - (f.lines.length - 1) / 2) * 16} dominantBaseline="central">
                    {l}
                  </tspan>
                ))}
              </text>
            </g>
          )
        })}
        {/* 中心：点它看这个节点的详情（v0.9.23）。触屏给 peek——一条缝，接着靠滑动
            拉起来；鼠标没有「滑动」这回事，直接 browse，免得桌面用户还得再点一次。 */}
        {centerNode && (() => {
          const f = fit(center, true)
          const stCls = centerNode.status === '正式' ? ' bnode-formal' : centerNode.status === '你的' ? ' bnode-yours' : ' bnode-cand'
          return (
            <g
              className="bnode bnode-c"
              style={{ transform: `translate(${CX}px, ${CY}px)`, cursor: 'pointer' }}
              onClick={() => openDrawer(window.matchMedia?.('(pointer: coarse)').matches ? 'peek' : 'browse')}
              title="点开节点详情"
            >
              <rect x={-f.w / 2} y={-f.h / 2} width={f.w} height={f.h} rx={f.h / 2 > 22 ? 15 : 22} className={'bnode-rect' + stCls} />
              {centerNode.status === '你的' && (
                <rect x={-f.w / 2 - 4} y={-f.h / 2 - 4} width={f.w + 8} height={f.h + 8} rx={(f.h + 8) / 2 > 22 ? 17 : 25} className="bnode-rect bnode-yours-ring" />
              )}
              <text className="bnode-text" textAnchor="middle" dominantBaseline="central">
                {f.lines.map((l, i) => (
                  <tspan key={i} x={0} y={(i - (f.lines.length - 1) / 2) * 19} dominantBaseline="central">
                    {l}
                  </tspan>
                ))}
              </text>
            </g>
          )
        })()}
      </svg>

      {/* 关系描述浮层：点连线弹出 */}
      {edgeInfo && (
        <div className="brain-edge-pop" onClick={() => setEdgeInfo(null)}>
          <div className="brain-edge-route">
            <span className="brain-edge-end">{edgeInfo.dir === 'out' ? center : edgeInfo.title}</span>
            <span className="brain-edge-arrow">—{EDGE_LABEL[edgeInfo.edgeType] || edgeInfo.edgeType}→</span>
            <span className="brain-edge-end">{edgeInfo.dir === 'out' ? edgeInfo.title : center}</span>
          </div>
          <div className="brain-edge-note">{edgeInfo.note || '（这条关系没有填写说明）'}</div>
          <div className="muted small">点任意处关闭</div>
        </div>
      )}

      {/* 未展开清单（2026-10-25）：窄屏装不下的邻居不再只是「未展开 N 个」这句
       * 死文字——点图例就列出没画出来的全部节点（父/子/关联分组），点一个当场
       * 飞过去。三种入口的分工：脑图飞（探索）· 抽屉关系 tab（读全量边与说明）·
       * 详情页（改）。 */}
      {moreOpen && hiddenList.length > 0 && (
        <div className="brain-more-panel">
          <div className="brain-more-head">
            <span className="brain-more-title">
              {/* 全是目标外时直接把原因写进标题，别让用户自己去对说明条 */}
              {offHidden > 0 && offHidden === hiddenList.length
                ? `${offHidden} 个不在目标里的邻居`
                : `没画出来的 ${hiddenList.length} 个邻居`}
            </span>
            <span className="muted small">点一个飞过去</span>
            <button className="brain-more-close" title="收起" onClick={() => setMoreOpen(false)}>×</button>
          </div>
          <div className="brain-more-body">
            {/* 先交代总数：用户最怕的是「这个节点是不是孤立」。
                一句「一共 19 个邻居」直接否掉这个判断，比把节点硬塞进画面更彻底——
                画面容量是物理约束（实测 390 宽最多 8 个），塞是塞不下的。 */}
            <div className="brain-more-tip">
              这个节点一共 <b>{neighbors.all.length}</b> 个邻居，画出来 <b>{shownOk.length}</b> 个
              {offHidden > 0 && <>；另外 <b>{offHidden}</b> 个不在「{goal.title}」里</>}
              {spaceHidden > 0 && <>；<b>{spaceHidden}</b> 个画面放不下</>}
              。
            </div>
            {[
              ['parent', '父级/基础'],
              ['child', '子级'],
              ['jump', '关联'],
            ].map(([b, label]) => {
              const its = hiddenList.filter((n) => n.bucket === b)
              if (!its.length) return null
              return (
                <div key={b}>
                  <div className="brain-more-group">
                    <i className={'dot dot-' + b} />
                    {label} · {its.length}
                  </div>
                  {its.map((n) => (
                    <button key={n.title} className="brain-more-row" onClick={() => fly(n.title)}>
                      <span className="brain-more-name">{n.title}</span>
                      {goalW.size > 0 && !goalW.has(n.title) && offHidden < hiddenList.length && (
                        <span className="brain-more-off">不在目标里</span>
                      )}
                      <span className="brain-more-kind">
                        {n.dir === 'out' ? (EDGE_LABEL_REV[n.edgeType] || n.edgeType) : (EDGE_LABEL[n.edgeType] || n.edgeType)}
                      </span>
                    </button>
                  ))}
                </div>
              )
            })}
            <div className="muted small" style={{ padding: '10px 10px 2px' }}>
              想看边的说明或改关系 → 「节点详情」里的「关系」页
            </div>
          </div>
        </div>
      )}

      {centerNode && (
        <div className="brain-foot">
          {goal && (
            <div className="goal-banner" style={{ marginBottom: 8 }}>
              <span className="badge s-ok">目标模式</span>
              <b style={{ fontSize: 13 }}>{goal.title}</b>
              <span className="muted small">{goalW.size} 节点</span>
              <button
                className="back"
                style={{ marginLeft: 'auto' }}
                onClick={async () => {
                  await fetch('/api/goal/activate', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ goal_id: null }),
                  })
                  onReload?.()
                }}
              >
                关闭
              </button>
            </div>
          )}
          <div className="brain-legend">
            <span><i className="dot dot-parent" />父级/基础</span>
            <span><i className="dot dot-child" />子级</span>
            <span><i className="dot dot-jump" />关联（虚线）</span>
            <span><i className="dot dot-status ring-cand" />候选</span>
            <span><i className="dot dot-status ring-formal" />正式</span>
            <span><i className="dot dot-status ring-yours" />你的</span>
            {/* 目标模式下必须说明「淡的为什么淡」——否则用户以为是候选/失效状态。
                入口不在这儿（这里要滚动才看得到），在顶部搜索框右侧的角标。 */}
            {goalW.size > 0 && (
              <span><i className="dot dot-offgoal" />不在目标里</span>
            )}
          </div>
          <div className="brain-foot-main">
            <div className="brain-center-meta muted small">
              {center} · {centerNode.statements.length} 句 · {centerNode.edges.length} 条边
            </div>
            <button className="back brain-detail-btn" onClick={() => goto('node', center)}>
              详情页 →
            </button>
          </div>
        </div>
      )}

      {/* D26 详情抽屉：复用详情页组件（NodeHead/StmtList/ChatPanel/EdgeList），
       * 脑图 Tab 因此具备节点详情页的全部能力：AI 对话、认可、下一个待处理、
       * 陈述/构建历史、关系编辑。中心飞到哪，抽屉跟到哪。 */}
      {drawer && centerNode && (
        <div
          className={'brain-drawer drawer-' + snap
            + (dragging ? ' dragging' : '')
            + (closing ? ' closing' : '')}
          style={{ height: dragH != null ? Math.round(dragH) : H[snap] }}
          onPointerDown={beginDrag}
          onPointerMove={moveDrag}
          onPointerUp={endDrag}
          onPointerCancel={endDrag}
        >
          {/* 抓握条：滑动交互唯一的「这里有东西可以拖」的暗示，同时是主要拖拽热区 */}
          <div className="brain-drawer-grip" aria-hidden="true"><i /></div>
          <button className="brain-drawer-close" title="收起" onClick={closeDrawer}>×</button>
          {snap !== 'browse' ? (
            /* peek / focus：head 折单行——标题+状态+认可/下一个待处理，点它回浏览档 */
            <div
              className="brain-drawer-mini"
              onClick={() => {
                if (suppressClick.current) return
                setSnap('browse')
              }}
              title="点开完整节点头（浏览档）"
            >
              <span className="brain-drawer-mini-title">{center}</span>
              <span className={`badge s-${centerNode.status === '正式' ? 'ok' : centerNode.status === '你的' ? 'mine' : 'cand'}`}>{centerNode.status}</span>
              {centerNode.status === '候选' && (
                <button
                  className="approve-btn"
                  title="认可 = 节点 + 它连出去的边一起转正（core-design §3.3）"
                  onClick={(e) => { e.stopPropagation(); onApprove(centerNode.title) }}
                >认可</button>
              )}
              {centerNode.status !== '候选' && (
                /* 2026-10-25 修：这里原来也是裸 find，不看目标——目标模式下
                   「下一个」直接把用户踢进淡化区。判据与文案统一走 NextPendingBtn。 */
                <NextPendingBtn
                  graph={graph}
                  current={centerNode.title}
                  onNext={fly}
                  short
                  stopPropagation
                />
              )}
              {/* peek 档这句是唯一的手势提示——放在单行头右端，不用另起一行说明文案 */}
              <span className="brain-drawer-mini-more muted">{snap === 'peek' ? '↑ 上滑展开' : '⋯ 完整头'}</span>
            </div>
          ) : (
            <div className="brain-drawer-head" ref={drawerHead}>
              <NodeHead
                node={centerNode}
                graph={graph}
                onApprove={onApprove}
                onRename={onRename}
                onNext={fly}
              />
            </div>
          )}
          <div className="brain-drawer-tabs">
            {[
              ['stmts', `陈述 ${centerNode.statements.length}`],
              ['chat', 'AI 对话'],
              ['edges', '关系'],
            ].map(([k, label]) => (
              <button
                key={k}
                className={'brain-drawer-tab' + (dTab === k ? ' active' : '')}
                onClick={() => { setDTab(k); setSnap('focus') }}
              >
                {label}
              </button>
            ))}
          </div>
          <div className="brain-drawer-body" ref={drawerBody}>
            <div key={center}>
              {dTab === 'stmts' && (
                <StmtList
                  node={centerNode}
                  graph={graph}
                  onDelStmt={onDelStmt}
                  focusFid={null}
                  onReplaceStart={(s) => {
                    setTarget({ footnote_id: s.footnote_id, text: s.text })
                    setDTab('chat')
                    setTimeout(() => drawerBody.current?.scrollTo({ top: 0, behavior: 'smooth' }), 0)
                  }}
                />
              )}
              {dTab === 'chat' && (
                <ChatPanel
                  node={centerNode}
                  target={target}
                  onCancelTarget={() => setTarget(null)}
                  onSpeak={onSpeak}
                  onReplace={onReplace}
                  onRename={onRename}
                  onEdge={onEdge}
                  onGraphOp={onGraphOp}
                  graph={graph}
                  onReload={onReload}
                />
              )}
              {dTab === 'edges' && <EdgeList node={centerNode} graph={graph} onEdge={onEdge} />}
            </div>
          </div>
        </div>
      )}

      {!drawer && centerNode && (
        <button className="brain-fab" onClick={() => { setDTab('stmts'); openDrawer('browse') }}>
          节点详情
        </button>
      )}
    </div>
  )
}
