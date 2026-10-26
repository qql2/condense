import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { laneTranslate, pushSample, resolveTab, velocityOf } from '../lib/sheet.js'

/* 主界面视图横滑（v0.9.32）：换页判据与抽屉横滑**同一条曲线**（resolveTab）。
 *
 * 为什么不在 App 里直接写：App 是路由壳，塞一套手势进去会让「哪个视图在响」变糊。
 *
 * 为什么不像抽屉那样把 5 个 pane 都挂上 track：
 *   抽屉的三个 pane 是同一个节点的三块小面板，代价低；主界面 5 个视图各自都重
 *   （脑图 SVG 局部布局、复习队列、质检台），5 个同挂 = 双倍渲染，而且 ChatPanel
 *   一挂载就拉会话。所以这里只有**当前页是真的**，隔壁位置放一块底板（.tabswipe-ghost），
 *   底板上只写目标页名——用户要的是「翻页的空间感」，不是「隔壁已经加载好」。
 *
 * 换页那一刻为什么不露空白（本组件唯一 tricky 的地方）：
 *   松手时当前页已经跟着手指走了 dx，隔壁底板在 dx±w 处。若直接把内容换成新页，
 *   当前页原来占的那块（宽 |dx|）会瞬间空掉，看起来像「页面闪没了再滑进来」。
 *   所以提交时先把当前页 **clone 一份**贴在原位（.tabswipe-park，不重挂 React、
 *   不重跑副作用），新页放到底板位置，再让整条 track 继续往同一方向走 ∓w。
 *   两块一起动、位置严丝合缝，读起来就是「隔壁页滑进来、当前页滑出去」。
 *
 * 静止时必须把 transform 清空（'' 而不是 translate3d(0,0,0)）：
 *   有 transform 的祖先会成为 position:fixed 后代的包含块，脑图抽屉/未展开面板
 *   都是 fixed，留着零位移 transform 会让它们按内容区定位而不是视口。
 */

const LOCK = 8 // 方向锁的最小位移（px）
const RATIO = 1.25 // |dx| > |dy| × 这个比例才算横滑
const MIN_MS = 120 // 收尾动画时长下限
const MAX_MS = 260 // 上限（与抽屉 track 的 .26s 同量级）
const MS_PER_PX = 0.45 // 行程越长走得越久：快甩剩下的路短，别硬拖 260ms

// 横滑在这些容器里有别的含义（或者会破坏正在进行的操作），一律不接管
const OWN = [
  '.brain-drawer', // 抽屉自己会横滑切 tab
  '.brain-more-panel', // 底部面板自己滚
  '.brain-edge-pop',
  '.brain-hits',
  '.diag-mask',
  '.ver-mask',
  'input',
  'textarea',
  'pre',
  'table',
  '[data-hswipe="own"]', // 以后哪个视图自带横滑，自己声明
].join(',')

const durOf = (px) => Math.round(Math.min(MAX_MS, Math.max(MIN_MS, 90 + Math.abs(px) * MS_PER_PX)))

export default function TabSwipe({ keys, labels, active, onSwitch, children }) {
  const boxRef = useRef(null)
  const trackRef = useRef(null)
  const liveRef = useRef(null)
  const parkRef = useRef(null)
  const [ghost, setGhost] = useState(null) // { dir: 'prev'|'next', label }
  const pendingRef = useRef(null) // 提交待办：新内容挂上后接着做的动画
  const genRef = useRef(0) // 动画代次：新手指一动，上一段 rAF 立即作废
  const timerRef = useRef(0)

  const idx = keys.indexOf(active)
  const idxRef = useRef(idx)
  idxRef.current = idx

  const W = () => Math.round(boxRef.current?.clientWidth || 0) || 390

  const setTrack = (px, ms) => {
    const el = trackRef.current
    if (!el) return
    el.style.transition = ms ? `transform ${ms}ms cubic-bezier(.22,.9,.34,1)` : 'none'
    el.style.transform = `translate3d(${px}px,0,0)`
  }

  // 静止态：清掉 transform（不能留 0 值，见文件头）、清掉快照
  const rest = () => {
    genRef.current++
    clearTimeout(timerRef.current)
    const t = trackRef.current
    const l = liveRef.current
    const p = parkRef.current
    if (t) {
      t.style.transition = 'none'
      t.style.transform = ''
    }
    if (l) l.style.transform = ''
    if (p) p.replaceChildren()
  }

  // 新内容挂上来了（hash 变了）：旧页变成快照，新页从底板位滑到 0。
  // useLayoutEffect：要在浏览器绘制之前摆好，否则会先闪一帧新页在 0 位。
  useLayoutEffect(() => {
    const p = pendingRef.current
    pendingRef.current = null
    if (!p) {
      rest() // 不是手势换过来的（点 tab / 前进后退 / 外部跳转）：归位
      return
    }
    const live = liveRef.current
    const track = trackRef.current
    if (!live || !track) return
    const gen = ++genRef.current
    live.style.transition = 'none'
    live.style.transform = `translate3d(${p.lane}px,0,0)`
    setGhost(null) // 底板位置已被真内容接管，React 会在绘制前刷掉它
    requestAnimationFrame(() => {
      if (gen !== genRef.current) return
      const ms = durOf(p.end - p.from)
      setTrack(p.end, ms)
      timerRef.current = setTimeout(rest, ms + 40)
    })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active])

  useEffect(() => rest, [])

  useEffect(() => {
    const box = boxRef.current
    if (!box || idx < 0) return
    let g = null

    // 采样时间用事件发生时刻（v0.9.30 的教训：主线程卡顿时处理器时刻会把速度算爆/算没）
    const stamp = (e) => {
      const ts = e && typeof e.timeStamp === 'number' ? e.timeStamp : 0
      return !ts || ts > 1e12 ? performance.now() : ts
    }

    const onStart = (e) => {
      g = null
      if (e.touches.length !== 1) return
      // 浮层开着时不接管：这些浮层是 fixed，track 一有 transform 它们就会挪位。
      // 抽屉也算浮层——它开着的时候翻页没有意义，而且它自己会横滑切 tab。
      if (document.querySelector('.brain-drawer, .brain-more-panel, .diag-mask, .ver-mask')) return
      const el = e.target
      if (el && el.closest && el.closest(OWN)) return
      const t = e.touches[0]
      g = {
        x0: t.clientX,
        y0: t.clientY,
        dx: 0,
        mode: null,
        // 底板只画「用户此刻看得见的那一屏」：页面可能有几万像素高（图谱 537 张卡），
        // 全高铺一块 background 等于把名字放在 4 万像素处。所以记下视口在 box 内的起点。
        top: Math.max(0, -box.getBoundingClientRect().top),
        h: window.innerHeight || 800,
        samples: [{ t: stamp(e), x: t.clientX, y: t.clientY }],
      }
      rest() // 上一段动画没跑完就再来一次：以手指为准
    }

    const onMove = (e) => {
      if (!g || e.touches.length !== 1) return
      const t = e.touches[0]
      const dx = t.clientX - g.x0
      const dy = t.clientY - g.y0
      g.samples = pushSample(g.samples, stamp(e), t.clientX, t.clientY)

      if (!g.mode) {
        if (Math.abs(dx) < LOCK && Math.abs(dy) < LOCK) return
        // 竖向为主就放手：阅读优先，横滑不能抢滚动
        if (Math.abs(dx) <= Math.abs(dy) * RATIO) {
          g.mode = 'skip'
          return
        }
        g.mode = 'x'
      }
      if (g.mode !== 'x') return

      e.preventDefault()
      g.dx = dx
      const i = idxRef.current
      const k = dx > 0 ? i - 1 : i + 1
      const ok = k >= 0 && k < keys.length
      setGhost(ok ? { dir: dx > 0 ? 'prev' : 'next', label: labels[k], top: g.top, h: g.h } : null)
      // 基准恒为 0（一条 track 上只有当前页，见 laneTranslate 的注释）。
      // 不能用 tabTranslate：它按 index 减页宽，在第 3 个 tab 上第一帧就把整页推出屏幕。
      setTrack(Math.round(laneTranslate(dx, i > 0, i < keys.length - 1)), 0)
    }

    const finish = (ev) => {
      const s = g
      g = null
      if (!s || s.mode !== 'x') return
      const vel = velocityOf(s.samples, stamp(ev))
      const i = idxRef.current
      const next = resolveTab(i, keys.length, s.dx, vel.vx, W())
      killClick() // 这一下是滑动，不是点击
      if (next === i) {
        // 不够 → 回弹（含已经到头/到尾的橡皮筋）
        setGhost(null)
        const from = s.dx
        setTrack(0, durOf(from))
        timerRef.current = setTimeout(rest, durOf(from) + 40)
        return
      }
      // 提交：新页去底板位，旧页留在原地当快照，两者一起滑 ∓w
      const dir = s.dx > 0 ? 'prev' : 'next'
      const lane = dir === 'next' ? W() : -W()
      const park = parkRef.current
      const live = liveRef.current
      if (park && live) {
        try {
          park.replaceChildren(live.cloneNode(true))
        } catch {
          park.replaceChildren()
        }
      }
      pendingRef.current = { dir, lane, from: s.dx, end: -lane }
      setTrack(s.dx, 0)
      onSwitch(keys[next])
    }

    box.addEventListener('touchstart', onStart, { passive: true })
    window.addEventListener('touchmove', onMove, { passive: false })
    window.addEventListener('touchend', finish)
    window.addEventListener('touchcancel', finish)
    return () => {
      box.removeEventListener('touchstart', onStart)
      window.removeEventListener('touchmove', onMove)
      window.removeEventListener('touchend', finish)
      window.removeEventListener('touchcancel', finish)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, keys.join(), labels.join()])

  return (
    <div className="tabswipe" ref={boxRef}>
      <div className="tabswipe-track" ref={trackRef}>
        <div className="tabswipe-live" ref={liveRef}>
          {children}
        </div>
        <div className="tabswipe-park" ref={parkRef} aria-hidden="true" />
        {ghost && (
          <div
            className={'tabswipe-ghost ' + ghost.dir}
            style={{ top: ghost.top + 'px', height: ghost.h + 'px' }}
          >
            <span className="tabswipe-ghost-arrow">{ghost.dir === 'next' ? '‹' : '›'}</span>
            <span className="tabswipe-ghost-label">{ghost.label}</span>
          </div>
        )}
      </div>
    </div>
  )
}

// 滑动过后紧接着的那次 click 不该被当成「点了卡片」。
// 与 BrainView 的 killNextClick 同一套：window 捕获阶段吃掉一次，再加时间戳兜底
// （有些浏览器 touch 结束后 click 会晚到，捕获阶段早关了）。
function killClick() {
  const until = performance.now() + 320
  const eat = (ev) => {
    if (performance.now() > until) return
    ev.stopPropagation()
    ev.preventDefault()
  }
  window.addEventListener('click', eat, true)
  setTimeout(() => window.removeEventListener('click', eat, true), 340)
}
