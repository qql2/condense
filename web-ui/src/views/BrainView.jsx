import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { goto } from '../App.jsx'
import { NodeHead } from '../components/NodeHead.jsx'
import { NextPendingBtn } from '../components/NextPendingBtn.jsx'
import { StmtList } from '../components/StmtList.jsx'
import { EdgeList } from '../components/EdgeList.jsx'
import { ChatPanel } from '../components/ChatPanel.jsx'
import { EDGE_LABEL, EDGE_LABEL_REV, EDGE_LABEL_IN } from '../components/nodeShared.js'
import { sheetHeights, dragHeight, resolveDrag, resolveTab, tabTranslate, pushSample, velocityOf, TABS } from '../lib/sheet.js'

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
 *   Base：我→Y = 我建立在 Y 上 → Y 是底层基础 → 父区(left)；X→我 = X 建立在我上 → 顶层 → 子区(right)
 *   Use / Mention → jump；Contradicts → jump 但警示红
 */

const BUCKET_PRIO = { parent: 0, child: 1, jump: 2 }
const MAX_SHOW = { parent: 6, child: 8, jump: 10 }
// 换中心的交换位移（v0.9.32）：比抽屉的 .55s 略短，因为它是「一次点击的回应」，
// 不是「一整页重排」。再长用户就会觉得点了没反应。
const FLIP_MS = 460
const FLIP_TRANS = `transform ${FLIP_MS}ms cubic-bezier(.22,.9,.34,1)`
// 来路是有寿命的（v0.9.35）。它回答的是「我刚才从哪过来」——这个问题在落地后
// 一两秒内就答完了；再挂着就只剩两件事：压住节点、持续把注意力往后拽。
// 停留时长要够读完一屏：交换位移 460ms + 线延迟 360ms 才出现，所以 3.6s 里
// 线实际可见约 2.7s；长条因为要读一整句标题，给到 5.2s 再收成小圆。
const TRAIL_MS = 3600
const BACK_FOLD_MS = 5200
// 词表统一从 nodeShared 引入（S81）：线标签说「对面那个节点是谁」，浮层说「这条边怎么读」，
// 两件事不能共用一张表。EDGE_LABEL 留给浮层，线标签用 REV / IN 两张方向表。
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
  // Base：from 建立在 to 之上 —— to 是底层基础（左），from 是顶层构建者（右）。
  // 「3.1.0 基于 3.0.0 迭代」：以 3.0.0 为中心时 3.1.0 是子级，不是父级。
  // 线标签写「底层 / 顶层」（S83 定稿；S81 曾用「下层 / 上层」这种相对位置词，
  // 更早的「基座 / 基于」会把上下说反）。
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

export default function BrainView({ graph, centerInit, onApprove, onSpeak, onReplace, onRename, onEdge, onDelStmt, onGraphOp, onReload, onGoal }) {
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
  // 上一站（v0.9.32）：飞过去之后，来路节点戴一圈环、拉一条虚线连到中心。
  // v0.9.35：改成**有寿命**的——3.6s 后淡出（trailOn=false）。用户的原话是
  // 「环和箭头也延时自动消失，防止弄脏页面、过多消耗注意力」。
  // 返回能力不跟着死：from 一直留着，角标淡出成一个 22px 小圆（backOpen=false）。
  const [from, setFrom] = useState(null)
  const [trailOn, setTrailOn] = useState(false) // 环 + 虚线是否还亮着
  const [backOpen, setBackOpen] = useState(false) // 角标展开成长条（false = 收成小圆）
  const trailTimer = useRef(null)
  const backTimer = useRef(null)
  const [edgeInfo, setEdgeInfo] = useState(null) // 点中的边（dir/edgeType/note）→ 描述浮层
  // D26 详情抽屉：脑图 Tab 获得节点详情页全部功能（复用同一批组件）
  // hash 带 ~focus 后缀（#/brain/x~focus）= 抽屉直接以聚焦档打开（自动化验证/分享锚点）
  const hashFocus = (centerInit || '').endsWith('~focus')
  const [drawer, setDrawer] = useState(hashFocus)
  const [closing, setClosing] = useState(false) // 退场动画期间仍要渲染 180ms
  const [dTab, setDTab] = useState('stmts') // stmts | chat | edges
  const dTabRef = useRef(dTab)
  dTabRef.current = dTab
  // chat 面板一挂载就 fetch 会话（ChatPanel 的 boot effect），不能跟着三 pane 常驻。
  // 切到过 / 正拖向它时才挂；挂上之后就留着（保留草稿与滚动位置）。
  const [chatSeen, setChatSeen] = useState(false)
  // 抽屉三档（v0.9.23 滑动）：peek 34% → browse 80% → focus 满屏减顶栏。
  // v0.9.24：拖动过程中只改高度（跟手），档位只在松手时确认——见 lib/sheet.js 的
  // resolveDrag，以及 task_plan「反悔空间」那一节。
  const [snap, setSnap] = useState(hashFocus ? 'focus' : 'browse')
  const snapRef = useRef(snap)
  snapRef.current = snap
  const [dragH, setDragH] = useState(null) // 拖动中的像素高度；null = 用档位高度
  const dragHRef = useRef(null)
  const [dragX, setDragX] = useState(null) // 横滑中的 px 平移；null = 停在当前 tab
  const [peekTab, setPeekTab] = useState(null) // 横滑中即将露出的 tab
  const [paneW, setPaneW] = useState(0) // 单页宽度（track 的 100%）
  const dragRef = useRef(null) // 鼠标拖动（桌面抓握条）
  const gestureRef = useRef(null) // 手指手势（touch）
  const closingRef = useRef(false)
  const suppressClick = useRef(false) // 刚拖完的这次 click 不该被当成「点头展开」
  const [dragging, setDragging] = useState(false)
  const [vh, setVh] = useState(0)
  const [topbarH, setTopbarH] = useState(85)
  // 未展开清单面板：图例「未展开 N 个」点开，列出没画出来的邻居，点一个飞过去
  const [moreOpen, setMoreOpen] = useState(false)
  const [target, setTarget] = useState(null) // 「用我的话说」目标 {footnote_id, text}
  const drawerEl = useRef(null)
  const drawerBody = useRef(null)
  const drawerHead = useRef(null)
  const paneRefs = useRef({}) // tab -> 滚动容器（每个 pane 自己滚，切回来保留阅读位置）
  // —— 换中心时的 FLIP（v0.9.32）——
  // 被点的节点飞向中心、原中心滑到它新位，两个元素**交换位置**。
  // 其余邻居不动画：30 个节点同时飞没人看得懂，两个节点互换位置才是一条可读的「来路」。
  const flipRef = useRef(null) // { x, y, prev }：被点节点起飞前的坐标 + 原中心标题
  const centerRef = useRef(null) // 中心 <g>
  const nodeRefs = useRef(new Map()) // 邻居标题 -> <g>（FLIP 要直接写它的 transform）

  // —— 三档抽屉：高度、手势（拖动跟手 / 松手确认）——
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

  // 切 tab：chat 第一次被切到才挂载（ChatPanel 一挂就拉会话，见 task_plan）。
  // 点 tab = 要读这个 tab，所以顺手升到 focus（与 v0.9.22 一致）。
  const switchTab = (k, focus = true) => {
    if (k === 'chat') setChatSeen(true)
    setDTab(k)
    if (focus) setSnap('focus')
  }

  // 单页宽度（track 的 100%）：横滑位移与松手判据都按它算
  useEffect(() => {
    const el = drawerBody.current
    if (!drawer || !el) return
    const m = () => setPaneW(el.clientWidth || 0)
    m()
    const ro = new ResizeObserver(m)
    ro.observe(el)
    return () => ro.disconnect()
  }, [drawer, vh])

  // 刚拖完的手势会在抬手后补一个 click（落在 mini 头 / tab / 陈述按钮上），
  // 不拦掉就会「拖一下反而触发点击」。
  // 两道保险：
  // ① window 捕获阶段吃一次（连非 React 的按钮、链接一起挡）；
  // ② 时间戳——tab / 单行头自己的 onClick 再判一次。实测 ① 挡不住
  //    `el.click()` 这种程序化派发路径，只有 ① 会出现「拖完还是切了 tab」。
  const suppressUntil = useRef(0)
  const killNextClick = () => {
    suppressUntil.current = performance.now() + 320
    const stop = (ev) => { ev.stopPropagation(); ev.preventDefault() }
    window.addEventListener('click', stop, true)
    setTimeout(() => window.removeEventListener('click', stop, true), 320)
    suppressClick.current = true
    setTimeout(() => { suppressClick.current = false }, 350)
  }
  const clickSuppressed = () => suppressClick.current || performance.now() < suppressUntil.current

  // 鼠标拖动（桌面抓握条）。手指走下面那条 touch 通道——两套不能混：
  // touch 设备也会发 pointer 事件，混在一起同一次拖动会被算两遍。
  const beginDrag = (e) => {
    if (e.pointerType && e.pointerType !== 'mouse') return
    if (e.button != null && e.button > 0) return
    if (!e.target.closest('.brain-drawer-grip, .brain-drawer-mini, .brain-drawer-head')) return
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
    const h = dragHeight(d.h0, dy, H)
    d.dy = dy
    d.h = h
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
    setDragH(null)
    if (d.moved) killNextClick()
    const next = resolveDrag({ snap, dy: d.dy || 0, vy: 0, h, H })
    if (!next) { closeDrawer(); return }
    setSnap(next)
  }

  // 手指手势（一条通道处理三件事）：
  //   竖向拖动 → 抽屉高度逐像素跟随（只改 dragH，**不动 snap**）
  //   横向滑动 → tab track 逐像素跟随（只改 dragX，**不动 dTab**）
  //   松手     → 才用 resolveDrag / resolveTab 定档；不够阈值就回弹原状。
  // 坐标从 touchstart 就记下来：等浏览器接管滚动后再 preventDefault 已经晚了。
  useEffect(() => {
    const root = drawerEl.current
    if (!drawer || !root) return
    const TABW = () => drawerBody.current?.clientWidth || 0
    // 采样时间用**事件发生时刻**，不是处理器被调用的时刻（v0.9.30）。
    // 主线程一卡，几个 touchmove 会挤在同一毫秒内被调用，用 performance.now() 算出的
    // 速度要么爆表要么归零——手机上「有时灵有时不灵」很像这个。
    // 老 Safari 的 event.timeStamp 是 Unix 毫秒（>1e12），与 performance.now() 不同源，
    // 那种情况回退到 performance.now()。
    const stamp = (e) => {
      const ts = e && typeof e.timeStamp === 'number' ? e.timeStamp : 0
      return !ts || ts > 1e12 ? performance.now() : ts
    }
    let g = null

    const onStart = (e) => {
      if (e.touches.length !== 1) { g = null; return }
      const t = e.touches[0]
      const el = e.target
      // 滚动容器：pane 或完整 head（browse 档 head 占 42vh，自己也会滚）
      const scroller = el.closest('.brain-drawer-pane, .brain-drawer-head')
      g = {
        x0: t.clientX,
        y0: t.clientY,
        // 速度采样点（v0.9.27）：松手时用 100ms 窗口首尾差分，别用单帧差分——
        // 抬手前那一帧 dt 只有 1ms 时，2px 的抖动就被算成 2px/ms 的甩。
        samples: [{ t: stamp(e), x: t.clientX, y: t.clientY }],
        mode: null, // null | 'y' | 'x' | 'skip'
        // 只有抓握条和单行头是无条件拖动热区；head / pane 必须滚到边界才算
        grip: !!el.closest('.brain-drawer-grip, .brain-drawer-mini'),
        // 输入框 / 代码块 / 表格里不抢横滑（要能选字、横向滚代码）
        noX: !!el.closest('input, textarea, pre, table'),
        pane: scroller,
        atTop: scroller ? scroller.scrollTop <= 0 : true,
        atBottom: scroller ? scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 1 : true,
        h0: H[snapRef.current],
        h: null,
      }
    }

    const onMove = (e) => {
      if (!g || e.touches.length !== 1) return
      const t = e.touches[0]
      const dx = t.clientX - g.x0
      const dy = t.clientY - g.y0 // 向下为正
      // 采样必须在 mode 锁定之前：方向还没定的那几帧同样是速度的一部分。
      g.samples = pushSample(g.samples, stamp(e), t.clientX, t.clientY)

      if (!g.mode) {
        if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return
        if (Math.abs(dx) > Math.abs(dy) * 1.25) {
          if (g.noX) { g.mode = 'skip'; return }
          g.mode = 'x'
        } else {
          // 竖向：只有「已经在边界、还要继续往外推」或者抓握区才接管；
          // 内容中间开始的上下滑必须留给原生滚动，否则阅读就坏了。
          const pullUp = dy < 0
          if (!(g.grip || (pullUp ? g.atBottom : g.atTop))) { g.mode = 'skip'; return }
          g.mode = 'y'
          setDragging(true)
        }
      }

      if (g.mode === 'x') {
        e.preventDefault()
        const i = TABS.indexOf(dTabRef.current)
        setDragX(tabTranslate(i, TABS.length, dx, TABW()))
        const want = dx > 0 ? i - 1 : i + 1
        setPeekTab(want >= 0 && want < TABS.length ? TABS[want] : null)
        return
      }
      if (g.mode === 'y') {
        e.preventDefault()
        const up = g.y0 - t.clientY // 上滑为正
        const h = dragHeight(g.h0, up, H)
        g.h = h
        dragHRef.current = h
        setDragH(h)
      }
    }

    const finish = (ev) => {
      const s = g
      g = null
      if (!s) return
      // 松手瞬间定速度：停住超过 100ms 再抬手会得到 0（停住不算甩）。
      const vel = velocityOf(s.samples, stamp(ev))
      const lastP = s.samples[s.samples.length - 1]
      if (s.mode === 'x') {
        const i = TABS.indexOf(dTabRef.current)
        const next = resolveTab(i, TABS.length, lastP.x - s.x0, vel.vx, TABW())
        setDragX(null)
        setPeekTab(null)
        if (next !== i) {
          const k = TABS[next]
          if (k === 'chat') setChatSeen(true)
          setDTab(k)
          setSnap('focus') // 点 tab 都会升到 focus，横滑切过去也一样
        }
        killNextClick()
        return
      }
      if (s.mode === 'y') {
        const up = s.y0 - lastP.y
        const target = resolveDrag({
          snap: snapRef.current,
          dy: up,
          vy: -vel.vy, // 手指向下为正 → 翻转成「向上为正」
          h: s.h == null ? H[snapRef.current] : s.h,
          H,
        })
        setDragging(false)
        setDragH(null)
        dragHRef.current = null
        killNextClick()
        if (!target) closeDrawer()
        else setSnap(target)
        return
      }
      // 'skip' / null：点了一下而已，什么也没接管
      setDragging(false)
      setDragH(null)
    }

    // touchstart 只收起点（要判 e.target 在不在抽屉里），move/end 必须挂 window：
    // 手指从抓握条往上滑，一旦滑出抽屉顶边，touchmove 的目标就变成外面的元素，
    // 事件不再经过抽屉——实测上滑 30px 就收不到任何 move，整个手势静默丢失。
    root.addEventListener('touchstart', onStart, { passive: true })
    window.addEventListener('touchmove', onMove, { passive: false })
    window.addEventListener('touchend', finish)
    window.addEventListener('touchcancel', finish)
    return () => {
      root.removeEventListener('touchstart', onStart)
      window.removeEventListener('touchmove', onMove)
      window.removeEventListener('touchend', finish)
      window.removeEventListener('touchcancel', finish)
    }
  }, [drawer, H, closeDrawer])

  // 换中心后每个 pane 都回到顶部。切 tab 不再重置——各 pane 自己记阅读位置，
  // 切走再切回还停在原处（v0.9.23 是每次切 tab 都归零）。
  useEffect(() => {
    for (const k of TABS) paneRefs.current[k]?.scrollTo({ top: 0 })
  }, [center])
  // D27 目标滤镜：活跃目标下，目标外节点淡出、目标内按档位描边——脑图即「这个目标的知识版图」
  const goal =
    graph?.goals?.active ? (graph.goals.goals || []).find((g) => g.id === graph.goals.active) : null
  const goalW = useMemo(() => new Map(Object.entries(goal?.nodes || {})), [goal])
  const dipTimer = useRef(null)

  // hash param 变化（其他视图跳入）→ 跟随；视图内点击只改 state，不写 hash（不污染历史）
  useEffect(() => {
    if (centerInit && centerInit.replace(/~focus$/, '') !== center) {
      setFrom(null) // 外部跳进来没有「来路」可言，硬画一条线是撒谎
      flipRef.current = null
      setCenter(centerInit.replace(/~focus$/, ''))
    }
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
    // v0.9.32「来路不许被裁」：把上一站提到它所在桶的第一位。
    //
    // 这里的裁剪全都是**从尾部淘汰**的（见下面那段注释），所以「排第一」就等于
    // 「免疫裁剪」——不用为它单写一套豁免逻辑，也不会破坏「谁排在后面谁先被牺牲」
    // 这条已经立住的规矩。来路必须永远在画面里：它是用户唯一的回溯锚点。
    if (from) {
      for (const b of ['parent', 'child', 'jump']) {
        const k = byB[b].findIndex((n) => n.title === from)
        if (k > 0) byB[b].unshift(...byB[b].splice(k, 1))
      }
    }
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
      // 来路按「目标内」算配额（v0.9.32）：目标模式的上限是给「要背的节点」留的，
      // 但上一站不是内容、是**路径**——它被目标挤掉，用户就丢了回溯锚点。
      // 实测就是这么丢的：点进 3.0 之后，上一站 Hand Tracking 不在目标里，
      // outG 的配额被 inG 吃成 0，环和线一起消失。
      for (const n of arr) (goalW.has(n.title) || n.title === from ? inG : outG).push(n)
      // 目标内先占配额 —— 上限先被要背的节点吃掉，剩下的才轮到目标外
      shown.push(...inG, ...outG.slice(0, Math.max(0, MAX_SHOW[b] - inG.length)))
    }
    return { shown, hidden: list.length - shown.length, all: list, offTotal }
  }, [adj, center, idx, goalW, from])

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
  // 来路节点在当前布局里的坐标；null = 它不在画面里（搜索跳、或挤掉了）→ 不画环不画线
  const fromP = from && pos[from] ? pos[from] : null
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

  // 重新点亮来路（环 + 线）：每次飞行、以及用户点小圆唤回时都走这里。
  // 计时器必须 clearTimeout 再设——快速连点节点时，否则上一轮的「该灭了」会提前打断新的。
  const armTrail = () => {
    setTrailOn(true)
    clearTimeout(trailTimer.current)
    trailTimer.current = setTimeout(() => setTrailOn(false), TRAIL_MS)
  }
  // 长条 → 小圆。折叠后仍可点（那才是「返回」这件事的常驻形态）。
  const armBack = () => {
    setBackOpen(true)
    clearTimeout(backTimer.current)
    backTimer.current = setTimeout(() => setBackOpen(false), BACK_FOLD_MS)
  }

  const fly = (title) => {
    if (title === center) return
    // 起飞前记下「被点节点此刻在屏幕上的哪」——FLIP 的起点。用 pos（当前布局）而不是
    // 之后的新布局：用户手指点的是**旧画面**里的位置，动效必须从那里出发。
    const p = pos[title]
    flipRef.current = p ? { x: p.x, y: p.y, prev: center } : null
    setFrom(center) // 来路：换中心的同时记下上一站
    armTrail()
    armBack()
    setCenter(title)
    setEdgeInfo(null) // 换中心后旧关系描述作废
    setTarget(null) // 换中心后旧替换目标作废
    setMoreOpen(false) // 换中心后未展开清单也作废
    setDip(true)
    clearTimeout(dipTimer.current)
    dipTimer.current = setTimeout(() => setDip(false), 460)
  }
  useEffect(
    () => () => {
      clearTimeout(dipTimer.current)
      clearTimeout(trailTimer.current)
      clearTimeout(backTimer.current)
    },
    [],
  )

  // FLIP：被点的节点从原位置飞向中心，原中心滑到它的新位（两个元素互换）。
  // 为什么必须在 useLayoutEffect 里：起点要在浏览器绘制前写好，否则会先闪一帧
  // 「新中心已经在正中间」。双 rAF 是为了让浏览器认下起点、再交给 CSS 过渡。
  // 其余邻居不做动画：30 个节点同时飞没人看得懂；而线层这时正被 dip 压到 0.12，
  // 看不出「线还连着旧位置」。
  useLayoutEffect(() => {
    const f = flipRef.current
    flipRef.current = null
    if (!f) return
    const cEl = centerRef.current
    const pEl = nodeRefs.current.get(f.prev)
    const put = (el, x, y, tr) => {
      if (!el) return
      el.style.transition = tr
      el.style.transform = `translate(${x}px, ${y}px)`
    }
    put(cEl, f.x, f.y, 'none')
    put(pEl, CX, CY, 'none')
    let raf2 = 0
    const raf1 = requestAnimationFrame(() => {
      raf2 = requestAnimationFrame(() => {
        put(cEl, CX, CY, FLIP_TRANS)
        const q = pos[f.prev]
        if (q) put(pEl, q.x, q.y, FLIP_TRANS)
      })
    })
    // 过渡结束后把 transition 还回去：邻居节点的 inline transition 原本只管 opacity
    const restore = () => {
      if (cEl) cEl.style.transition = ''
      if (pEl) pEl.style.transition = 'opacity .4s'
    }
    const t = setTimeout(restore, FLIP_MS + 60)
    return () => {
      cancelAnimationFrame(raf1)
      cancelAnimationFrame(raf2)
      clearTimeout(t)
      // 连续快速点击时这段会被打断：别把 transition 留在元素上
      restore()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [center])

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
        {/* 来路兜底（v0.9.32 / v0.9.35 改）：上一站不在新画面里（搜索跳过来、或它被挤掉了）
            就画不出环——但「从哪来」这件事不能因此丢掉，给一个能点回去的角标。
            它现在是**有寿命**的：5.2s 后从一整条标题收成一个 22px 小圆。
            原因很实在——长条横在搜索框下面，正好压住上半屏的节点，而且一直在读它
            的注意力里；但直接删掉又会让「回上一站」变成没有入口的功能。

            上一站在画面里时这里什么都不渲染：环亮着的时候点环就行，环灭了那个节点
            也还在原地——再加一个小圆属于「同一件事给两个入口」，只会多一个常驻物。 */}
        {from && !fromP && (
          <div className="brain-back-row">
            {backOpen ? (
              <button className="brain-back-chip" onClick={() => fly(from)} title={`回到「${from}」`}>
                ← {from}
              </button>
            ) : (
              <button className="brain-back-dot" onClick={() => fly(from)} title={`回到「${from}」`}>
                ←
              </button>
            )}
          </div>
        )}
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
        {/* 来路箭头的箭头本体（v0.9.32）：marker 只定义一次，线用 marker-end 引 */}
        <defs>
          <marker id="brain-arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
            <path d="M0,0 L10,5 L0,10 z" fill="var(--accent)" />
          </marker>
        </defs>
        {/* 二度淡出层。飞行期间整层一起压暗：它的连线是画到 (CX,CY) 的静态线，
            被点的节点正在往中心飞，线还连在原地会露馅。 */}
        <g style={{ opacity: dip ? 0.12 : 1, transition: 'opacity .25s' }}>
          {d2.map((n) => (
            <g key={'d2-' + n.title} className="bnode bnode-faded" style={{ transform: `translate(${n.x}px, ${n.y}px)` }}>
              <line className="bedge" x1={CX} y1={CY} x2={n.x} y2={n.y} />
              <rect x={-n.hw} y={-14} width={n.hw * 2} height={28} rx={14} className="bnode-rect bnode-rect-d2" />
              <text className="bnode-text bnode-text-d2" textAnchor="middle" dominantBaseline="central">
                {n.short}
              </text>
            </g>
          ))}
        </g>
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
        {/* 来路线（v0.9.32）：上一站 → 中心，箭头指向中心 = 「我是从这边过来的」。
            画的时机比节点晚（CSS 里 delay 到交换位移快落地），否则线先出现在终点、
            节点还在半路，看着像两回事。 */}
        {fromP && (() => {
          const vx = CX - fromP.x
          const vy = CY - fromP.y
          const len = Math.hypot(vx, vy) || 1
          const gap = fit(center, true).h / 2 + 16 // 停在中心胶囊外面，箭头才看得见
          return (
            <line
              className={'brain-trail' + (trailOn ? '' : ' out')}
              x1={fromP.x}
              y1={fromP.y}
              x2={CX - (vx / len) * gap}
              y2={CY - (vy / len) * gap}
              markerEnd="url(#brain-arrow)"
            />
          )
        })()}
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
              {/* 线标签与桶位置同视角：描述「对面节点」的身份。
                  dir=out 中心是源（对面=目标）→ EDGE_LABEL_REV；dir=in 中心是目标（对面=源）→ EDGE_LABEL_IN。
                  Base 出边「底层」、入边「顶层」（S83）：A 建立在 B 之上，A 在顶、B 在底。
                  2026-10-24 自查更正：初版 dir 条件写反了，导致左区叫子话题、右区叫父话题。 */}
              {n.dir === 'out' ? (EDGE_LABEL_REV[n.edgeType] || n.edgeType) : (EDGE_LABEL_IN[n.edgeType] || n.edgeType)}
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
          const isFrom = n.title === from
          return (
            <g
              key={n.title}
              ref={(el) => {
                if (el) nodeRefs.current.set(n.title, el)
                else nodeRefs.current.delete(n.title)
              }}
              className={'bnode' + (off ? ' bnode-off' : '') + (isFrom ? ' bnode-from' : '')}
              style={{ transform: `translate(${p.x}px, ${p.y}px)`, transition: 'opacity .4s' }}
              onClick={() => fly(n.title)}
            >
              <rect
                x={-f.w / 2}
                y={-f.h / 2}
                width={f.w}
                height={f.h}
                rx={f.h / 2 > 18 ? 13 : 17}
                className={'bnode-rect' + stCls}
              />
              {/* 目标档位角标（v0.9.39）。以前档位改的是**描边色**，和「状态」抢同一个
                  通道：候选的虚线 + 相关的绿 = 绿虚线、候选 + 核心 = 紫虚线，图例上
                  根本无解可查（用户报「紫虚线/绿虚线是什么意思」就是这个）。
                  现在描边只讲状态（线型 + 固定色），档位收成一个右上角小点——
                  两个维度分居两条视觉通道，各自都能单独读。
                  了解档不画点：图上少一个噪音，它在抽屉的 GoalChip 里仍然看得到。 */}
              {goalW.get(n.title) >= 2 && (
                <circle
                  cx={f.w / 2 - 1}
                  cy={-f.h / 2 + 1}
                  r={3.4}
                  className={'goal-dot goal-dot-' + goalW.get(n.title)}
                />
              )}
              {st === '你的' && (
                <rect x={-f.w / 2 - 3.5} y={-f.h / 2 - 3.5} width={f.w + 7} height={f.h + 7} rx={(f.h + 7) / 2 > 18 ? 15 : 20} className="bnode-rect bnode-yours-ring" />
              )}
              {/* 来路环：比「你的」外圈再外一环，两种环可以同时存在（一个说状态、一个说路径）。
                  v0.9.35：3.6s 后加 .out 淡出——节点本体留着，只是不再被强调。 */}
              {isFrom && (
                <rect
                  x={-f.w / 2 - 8}
                  y={-f.h / 2 - 8}
                  width={f.w + 16}
                  height={f.h + 16}
                  rx={(f.h + 16) / 2 > 20 ? 17 : 25}
                  className={'bnode-from-ring' + (trailOn ? '' : ' out')}
                />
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
              ref={centerRef}
              className="bnode bnode-c"
              style={{ transform: `translate(${CX}px, ${CY}px)`, cursor: 'pointer' }}
              onClick={() => openDrawer(window.matchMedia?.('(pointer: coarse)').matches ? 'peek' : 'browse')}
              title="点开节点详情"
            >
              <rect x={-f.w / 2} y={-f.h / 2} width={f.w} height={f.h} rx={f.h / 2 > 22 ? 15 : 22} className={'bnode-rect' + stCls} />
              {/* 中心节点也要有档位角标：它是全图最中心的一块，缺了这个点会让人以为
                  「中心不在目标里」——跟旁边带点的节点自相矛盾。 */}
              {goalW.get(center) >= 2 && (
                <circle
                  cx={f.w / 2 - 1}
                  cy={-f.h / 2 + 1}
                  r={4}
                  className={'goal-dot goal-dot-' + goalW.get(center)}
                />
              )}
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
                        {n.dir === 'out' ? (EDGE_LABEL_REV[n.edgeType] || n.edgeType) : (EDGE_LABEL_IN[n.edgeType] || n.edgeType)}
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
          {/* v0.9.39 重做：以前六项混成一行、且档位根本没有条目——「候选」画的是灰虚线，
              真到目标里的候选却是绿虚线/紫虚线，图例等于骗人。现在分两组：
              连线讲关系类型，节点讲状态，档位单列成「小圆点」。 */}
          <div className="brain-legend">
            {/* 分组各占一行，不然 flex-wrap 会把「关联」和「候选」排到同一行，
                读者还是分不清哪些是关系、哪些是节点状态。 */}
            <div className="lg-row">
              <span className="lg-group">连线</span>
              <span><i className="dot dot-parent" />父级/基础</span>
              <span><i className="dot dot-child" />子级</span>
              <span><i className="dot dot-jump" />关联</span>
            </div>
            <div className="lg-row">
              <span className="lg-group">节点</span>
              <span title="AI 写的陈述，还没有人确认过（虚线）">
                <i className="dot dot-status ring-cand" />候选
              </span>
              <span><i className="dot dot-status ring-formal" />正式</span>
              <span title="你自己说过的陈述（双圈）"><i className="dot dot-status ring-yours" />你的</span>
            </div>
            {/* 档位两档只在有激活目标时才有意义 */}
            {goalW.size > 0 && (
              <div className="lg-row">
                <span className="lg-group">目标</span>
                <span><i className="dot gdot gdot3" />右上角紫点 = 核心</span>
                <span><i className="dot gdot gdot2" />绿点 = 相关</span>
                {/* 必须说明「淡的为什么淡」——否则用户以为是候选/失效状态 */}
                <span><i className="dot dot-offgoal" />淡色 = 不在目标里或只是了解</span>
              </div>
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
          ref={drawerEl}
          className={'brain-drawer drawer-' + snap
            + (dragging ? ' dragging' : '')
            + (dragX != null ? ' swiping' : '')
            + (closing ? ' closing' : '')}
          style={{
            height: dragH != null ? Math.round(dragH) : H[snap],
          }}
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
                if (clickSuppressed()) return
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
                onGoal={onGoal}
              />
            </div>
          )}
          {/* Tab 指示器跟着一起走：dragX 是绝对平移量，除以页宽就是「第几个 tab」的
              小数坐标，横滑时胶囊跟着手指移（CSS 里 --tabf 驱动 left）。 */}
          <div
            className="brain-drawer-tabs"
            style={{
              '--tabf': dragX == null
                ? TABS.indexOf(dTab)
                : Math.max(0, Math.min(TABS.length - 1, -dragX / (paneW || 1))),
            }}
          >
            {[
              ['stmts', `陈述 ${centerNode.statements.length}`],
              ['chat', 'AI 对话'],
              ['edges', '关系'],
            ].map(([k, label]) => (
              <button
                key={k}
                className={'brain-drawer-tab' + (dTab === k ? ' active' : '')}
                onClick={() => {
                  if (clickSuppressed()) return
                  switchTab(k)
                }}
              >
                {label}
              </button>
            ))}
          </div>
          {/* 三个 pane 挂在一条横向 track 上：横滑时整条 track 跟手位移，松手才换 tab。
              每个 pane 自己滚（切走再切回保留阅读位置）；chat 懒挂载（它一挂就拉会话）。 */}
          <div className="brain-drawer-body" ref={drawerBody}>
            <div
              className={'brain-drawer-track' + (dragX == null ? ' animating' : '')}
              style={{ transform: `translate3d(${Math.round(dragX == null ? -TABS.indexOf(dTab) * paneW : dragX)}px,0,0)` }}
            >
              <div className="brain-drawer-pane" ref={(el) => { paneRefs.current.stmts = el }}>
                <div key={center}>
                  <StmtList
                    node={centerNode}
                    graph={graph}
                    onDelStmt={onDelStmt}
                    focusFid={null}
                    onReplaceStart={(s) => {
                      setTarget({ footnote_id: s.footnote_id, text: s.text })
                      switchTab('chat')
                      setTimeout(() => paneRefs.current.chat?.scrollTo({ top: 0, behavior: 'smooth' }), 0)
                    }}
                  />
                </div>
              </div>
              <div className="brain-drawer-pane" ref={(el) => { paneRefs.current.chat = el }}>
                {(chatSeen || dTab === 'chat' || peekTab === 'chat') && (
                  <div key={center}>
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
                  </div>
                )}
              </div>
              <div className="brain-drawer-pane" ref={(el) => { paneRefs.current.edges = el }}>
                <div key={center}>
                  <EdgeList node={centerNode} graph={graph} onEdge={onEdge} />
                </div>
              </div>
            </div>
          </div>
        </div>
      )}

      {!drawer && centerNode && (
        <button className="brain-fab" onClick={() => { switchTab('stmts', false); openDrawer('browse') }}>
          节点详情
        </button>
      )}
    </div>
  )
}
