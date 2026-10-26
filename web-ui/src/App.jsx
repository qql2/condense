import { useEffect, useRef, useState } from 'react'
import GraphView from './views/GraphView.jsx'
import NodeDetail from './views/NodeDetail.jsx'
import Review from './views/Review.jsx'
import Recall, { buildQueue, todayStr } from './views/Recall.jsx'
import DataView from './views/DataView.jsx'
import BrainView from './views/BrainView.jsx'
import TabSwipe from './components/TabSwipe.jsx'
import DiagPanel from './components/DiagPanel.jsx'
import { reportClient } from './lib/obs.js'
import { MSG_OK_MS } from './components/nodeShared.js'

const TABS = [
  ['graph', '图谱'],
  ['brain', '脑图'],
  ['recall', '复习'],
  ['review', '质检台'],
  ['data', '数据'],
]

// 构建时由 version-plugin.mjs 注入；NODE_ENV/define 缺失时回退，避免 dev 外环境炸
const BUILD =
  typeof __BUILD_INFO__ !== 'undefined'
    ? __BUILD_INFO__
    : { version: 'v0.0.0-dev', commit: '', builtAt: '' }

// hash 路由：#/graph、#/node/<title>、#/review
function parseHash() {
  const raw = location.hash.replace(/^#\/?/, '')
  const [view, ...rest] = raw.split('/')
  return { view: view || 'graph', param: decodeURIComponent(rest.join('/')) }
}

export function goto(view, param) {
  location.hash = param ? `#/${view}/${encodeURIComponent(param)}` : `#/${view}`
}

export default function App() {
  const [route, setRoute] = useState(parseHash())
  const [graph, setGraph] = useState(null)
  const [error, setError] = useState(null)
  const [toast, setToast] = useState(null) // {kind:'ok'|'err', text}
  const [verOpen, setVerOpen] = useState(false)
  const [diagOpen, setDiagOpen] = useState(false) // 诊断面板：读服务端当天日志

  // 成功提示自己消失（v0.9.39）：成功是「知道了」，占着屏幕就是逼用户多点一次 ×；
  // 错误常驻——那是「要处理」的信息，得让人看清、甚至抄下来。
  // 依赖 toast 对象而不是 toast.text：连续两次同样的成功也要重设计时（每次都是新对象）。
  useEffect(() => {
    if (toast?.kind !== 'ok') return
    const t = setTimeout(() => setToast(null), MSG_OK_MS)
    return () => clearTimeout(t)
  }, [toast])

  useEffect(() => {
    const onHash = () => setRoute(parseHash())
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
  }, [])

  /* 顶栏实际高度 → CSS 变量 --topbar-h（2026-10-25）
   * 为什么需要：顶栏是 position:sticky z-index:100，脑图详情抽屉是 position:fixed
   * z-index:50 —— 抽屉拉满 96vh 时，顶部那 4vh 正好落在顶栏背后。实测 390×844 下
   * 抽屉 head 占 35~92px、顶栏压到 85px，head 只剩 7px 露头，里面「认可」「下一个」
   * 全点不到（elementFromPoint 命中的是顶栏的 tab）。
   * 高度不能写死：手机上顶栏是两行（品牌行 + 视图切换），桌面是一行，换行还随字号变。
   * 所以量出来交给 CSS，抽屉用 calc 让开——比调 z-index 盖住顶栏更诚实：
   * 遮住顶栏等于把导航一起藏了，用户想切视图还得先关抽屉。 */
  const topbarRef = useRef(null)
  useEffect(() => {
    const el = topbarRef.current
    if (!el) return
    const write = () =>
      document.documentElement.style.setProperty('--topbar-h', el.offsetHeight + 'px')
    write()
    const ro = new ResizeObserver(write)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  // 当前仓库名（D14）：顶栏常显，切换在「数据」页做
  const [repoName, setRepoName] = useState(null)
  useEffect(() => {
    fetch('/api/repos')
      .then((r) => r.json())
      .then((j) => {
        if (j.ok) setRepoName(j.current)
      })
      .catch(() => {})
  }, [])

  useEffect(() => {
    fetch('/graph.json')
      .then((r) => {
        if (!r.ok) throw new Error(`graph.json 加载失败 (${r.status})`)
        return r.json()
      })
      .then(setGraph)
      .catch((e) => setError(e.message))
  }, [])

  const reload = () =>
    fetch('/graph.json')
      .then((r) => r.json())
      .then(setGraph)
      .catch((e) => setError(e.message))

  // 认可：候选 → 正式，节点 + 它连出去的边一起（core-design §3.3）。
  // 写盘由后端 /api/approve 做，前端只负责发请求和刷新快照——不自己改 md。
  //
  // 2026-10-26：认可弹「报错」却查不到现场——服务端只有一行 200，前端也只有 toast，
  // 两边都不落盘（obs 只包了网络层和未捕获异常，`!j.ok` 这种**业务失败**没人管）。
  // 现在失败一律回报一条 approve_fail（带 title / HTTP 状态 / 后端文案），
  // 并且响应不是 JSON 时（代理挡了、SPA fallback 回了 index.html）也能说人话。
  const approve = async (title) => {
    setToast(null)
    let reported = false
    try {
      const r = await fetch('/api/approve', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ title }),
      })
      const raw = await r.text()
      let j = null
      try {
        j = JSON.parse(raw)
      } catch {
        /* 不是 JSON：下面按「响应异常」处理，把前 120 字带上，别只说 Unexpected token */
      }
      if (!j || !j.ok) {
        const why = (j && j.error) || `响应不是 JSON（HTTP ${r.status}）：${raw.slice(0, 120)}`
        // 一条就够：带上节点名、状态码、后端原话。fetch 包装层的 http_5xx 不知道是哪次认可，
        // 这条才是「人看得懂」的那条（一次失败报三条只会把日志刷成噪音）
        reportClient('approve_fail', `${title} :: HTTP ${r.status} :: ${why}`)
        reported = true
        throw new Error(why)
      }
      await reload()
      const text =
        j.outcome === 'approved'
          ? `已认可「${title}」→ 正式${j.edges ? `（连带 ${j.edges} 条边）` : ''}`
          : j.outcome === 'already_formal'
            ? '已经是正式，无操作'
            : '已经是「你的」，不需要认可'
      setToast({ kind: 'ok', text })
    } catch (e) {
      // 网络层失败（断网/被拦）已经被 obs 的 fetch 包装报过一次（fetch_fail）；
      // 这里补的是「哪次认可」——它不知道 title。
      if (!reported) reportClient('approve_exc', `${title} :: ${e.message}`)
      setToast({ kind: 'err', text: e.message })
    }
  }

  // 学习目标档位（v0.9.36）：weight 0=移出、1/2/3=了解/相关/核心。
  // 后端 /api/goal/adjust 已经会写 goals.json（带 log）+ refresh_snapshot，
  // 前端只负责发请求、reload、把后端返回的 what（「移出「X」」这种原话）当 toast。
  // **失败必须 throw**：GoalChip 靠它决定「不关面板」——吞掉错误等于骗用户改成功了。
  const adjustGoal = async (title, weight) => {
    const goalId = graph?.goals?.active
    setToast(null)
    let reported = false
    try {
      if (!goalId) throw new Error('当前没有激活的学习目标')
      const r = await fetch('/api/goal/adjust', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ goal_id: goalId, title, weight }),
      })
      const raw = await r.text()
      let j = null
      try {
        j = JSON.parse(raw)
      } catch {
        /* 非 JSON：按响应异常处理，下面带上前 120 字 */
      }
      if (!j || !j.ok) {
        const why = (j && j.error) || `响应不是 JSON（HTTP ${r.status}）：${raw.slice(0, 120)}`
        reportClient('goal_adjust_fail', `${title} :: w=${weight} :: HTTP ${r.status} :: ${why}`)
        reported = true
        throw new Error(why)
      }
      await reload()
      setToast({ kind: 'ok', text: j.what || '已更新目标' })
    } catch (e) {
      if (!reported) reportClient('goal_adjust_exc', `${title} :: w=${weight} :: ${e.message}`)
      setToast({ kind: 'err', text: e.message })
      throw e
    }
  }

  // 口述入正文：候选/正式 → 你的（core-design §3.3）。与 approve 同一条纪律——
  // 写盘由后端 /api/speak 做，前端只发请求和刷新快照，绝不自己改 md。
  // absorbs（v0.9.37 口述去重）：这段理解覆盖了哪几条旧陈述——带了就由后端
  // absorb（新陈述进正文、旧陈述离场、它们的历史挂成子树）；不带还是纯追加。
  const speak = async (title, text, absorbs) => {
    const r = await fetch('/api/speak', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(absorbs && absorbs.length ? { title, text, absorbs } : { title, text }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '入正文失败')
    await reload()
    return j
  }

  // 结构写回（P1-5）：改名 / 边增删改。与 approve/speak 同一条纪律——
  // 写盘由后端做（级联改边、删孤儿脚注都在后端），前端只发请求和刷新快照。
  const rename = async (title, newTitle) => {
    const r = await fetch('/api/rename', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title, new_title: newTitle }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '改名失败')
    await reload()
    // 改名后节点身份变了，路由要跟着走（否则详情页显示「找不到节点」）；
    // 「连带改了几条边」用全局 toast 说——跳走之后节点页自己的 state 就没了
    setToast({
      kind: 'ok',
      text: `已改名「${title}」→「${newTitle}」，连带更新 ${j.edges_updated} 条指向它的边`,
    })
    goto('node', newTitle)
    return j
  }

  const editEdge = async (action, title, payload) => {
    const r = await fetch('/api/edge', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ action, title, ...payload }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '改关系失败')
    await reload()
    return j
  }

  // 替换入正文：某条陈述换成你的话，旧段连旧引文进历史（P1-2b，决策 #6）。
  // 与 speak 同一条纪律——写盘由后端 /api/replace 做，前端只发请求和刷新快照。
  const replace = async (title, footnoteId, text) => {
    const r = await fetch('/api/replace', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title, footnote_id: footnoteId, text }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '替换失败')
    await reload()
    return j
  }

  // 删除陈述（D15）：写盘由后端 /api/statement/delete 做（陈述行+依据脚注一起删），前端发请求+刷新。
  // via_ai=true 是 AI 提案路径——学生自己的话后端也会拦。
  const delStmt = async (title, footnoteId, viaAi) => {
    const r = await fetch('/api/statement/delete', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title, footnote_id: footnoteId, via_ai: viaAi }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '删除失败')
    await reload()
    return j
  }

  // AI 考试（D18）：出题/判卷走后端（key 在服务端），判卷对照全部陈述与依据。
  // D24：出题带缓存（后端 quiz/<title>.json 复用），force=true 强制重新生成。
  const quizAsk = async (title, force) => {
    const r = await fetch('/api/quiz/ask', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title, force: !!force }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '出题失败')
    return { question: j.question, cached: !!j.cached }
  }
  const quizGrade = async (title, question, answer) => {
    const r = await fetch('/api/quiz/grade', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title, question, answer }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '判卷失败')
    return { feedback: j.feedback, suggested: j.suggested }
  }

  // 埋卡（D17 补充）：后端 /api/snooze——srs.snooze = now+4h，不动调度，评分时自动清。
  // D23：带 item {target:'stmt'|'edge', id} 就是跳过**一条**；不带 = 整卡埋卡（行为不变）。
  const snooze = async (title, item) => {
    const r = await fetch('/api/snooze', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(item ? { title, target: item.target, id: item.id } : { title }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '埋卡失败')
    await reload()
    return j
  }

  // 结构操作四件套（D16）：AI 提案确认后走 /api/graph/apply，op 与提案块一一对应。
  const graphOp = async (proposal) => {
    const r = await fetch('/api/graph/apply', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        op: proposal.op,
        title: proposal.title,
        footnote_id: proposal.footnote_id,
        to: proposal.to,
        new_title: proposal.new_title,
        text: proposal.text, // add_stmt（外部讨论回流）要带陈述文本
      }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '执行失败')
    await reload()
    return j
  }

  // 复习评分（P1-4，D9）：写盘由后端 /api/review 做（只动 srs 行），前端发请求+刷新。
  // D19：opts = { target: 'stmt'|'edge', id } 时打在陈述/边说明的独立 srs 上；缺省 = 节点级。
  const reviewSrs = async (title, rating, opts) => {
    const r = await fetch('/api/review', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(opts ? { title, rating, ...opts } : { title, rating }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '评分失败')
    await reload()
  }

  // D20 比对报告：提案列表（graph 变化时跟着刷）+ 忽略单条
  const [proposals, setProposals] = useState({ generated_at: null, proposals: [] })
  const reloadProposals = async () => {
    try {
      const r = await fetch('/api/proposals')
      const j = await r.json()
      if (j.ok) setProposals({ generated_at: j.generated_at, proposals: j.proposals || [] })
    } catch {
      /* 提案接口失败不打断主界面 */
    }
  }
  useEffect(() => {
    reloadProposals()
  }, [graph])
  const approveEdgeType = async (type) => {
    const r = await fetch('/api/edge_types/approve', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '批准失败')
    setProposals((p) => ({ ...p, proposals: p.proposals.filter((x) => !(x.kind === 'type' && x.new_title === type)) }))
  }
  const dismissProposal = async (id) => {
    const r = await fetch('/api/proposals/dismiss', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id }),
    })
    const j = await r.json()
    if (!j.ok) throw new Error(j.error || '忽略失败')
    setProposals((p) => ({ ...p, proposals: p.proposals.filter((x) => x.id !== id) }))
  }
  // D20 执行融合完成（后端已归并+删旧+消提案+刷快照）：前端跟着刷全量数据
  const mergeDone = async (j) => {
    await Promise.all([reload(), reloadProposals()])
    setToast({ kind: 'ok', text: `已融合到「${j.node}」：${j.merged_text}` })
  }

  // 节点参数支持 query：?f=脚注 id（质检台定位）、?s=会话 id（历史对话跳转时带着恢复）。
  // 2026-10-25 修：原先 ChatPanel 的历史跳转写成 `${标题}/${会话id}`，整串被当成节点标题，
  // 于是报「找不到节点 Unity 的 AR Foundation/c179…」。统一走 query，跟 ?f= 同一套约定。
  const rawParam = route.param || ''
  const qIdx = rawParam.indexOf('?')
  const paramTitle = qIdx < 0 ? rawParam : rawParam.slice(0, qIdx)
  const nodeQuery = new URLSearchParams(qIdx < 0 ? '' : rawParam.slice(qIdx + 1))
  const focusFid = nodeQuery.get('f')
  const sessionParam = nodeQuery.get('s')
  const node = graph?.nodes.find((n) => n.title === paramTitle)

  return (
    <div className="app">
      <header className="topbar" ref={topbarRef}>
        <div className="brand" onClick={() => goto('graph')}>
          Condense <span className="brand-sub">凝结</span>
          {repoName && (
            <span className="repo-badge" title="当前仓库（在「数据」页切换）">
              {repoName}
            </span>
          )}
          {/* 版本徽标：qql2 要能核对手机端是否同步到最新 */}
          <span
            className="ver-badge"
            title="构建版本（点看详情）"
            onClick={(e) => {
              e.stopPropagation()
              setVerOpen(true)
            }}
          >
            {BUILD.version}
          </span>
        </div>
        <nav className="tabs">
          {TABS.map(([key, label]) => (
            <button
              key={key}
              className={'tab' + (route.view === key ? ' active' : '')}
              onClick={() => goto(key)}
            >
              {label}
              {key === 'review' && graph?.counts?.ai_inferred > 0 && (
                <span className="badge warn-badge">{graph.counts.ai_inferred}</span>
              )}
              {key === 'recall' && graph && buildQueue(graph.nodes, todayStr()).length > 0 && (
                <span className="badge warn-badge">{buildQueue(graph.nodes, todayStr()).length}</span>
              )}
            </button>
          ))}
        </nav>
      </header>

      <main className="content">
        {toast && (
          <div className={toast.kind === 'ok' ? 'toast toast-ok' : 'toast toast-err'}>
            {toast.text}
            <button className="toast-x" onClick={() => setToast(null)}>
              ×
            </button>
          </div>
        )}
        {verOpen && (
          <div className="ver-mask" onClick={() => setVerOpen(false)}>
            <div className="ver-card" onClick={(e) => e.stopPropagation()}>
              <div className="ver-title">Condense 凝结</div>
              <div className="ver-num">{BUILD.version}</div>
              {BUILD.builtAt && <div className="ver-meta">构建于 {BUILD.builtAt}</div>}
              {BUILD.commit && <div className="ver-meta">commit {BUILD.commit}</div>}
              <div className="ver-help">
                手机端看到这里的版本号和助手说的一致，就是已同步最新。
                若不一致：强刷一次（或清缓存）还不行，说明助手侧还没推新版本，等下一版即可。
              </div>
              <button className="back ver-close" onClick={() => setVerOpen(false)}>
                关闭
              </button>
              <button
                className="back ver-diag"
                onClick={() => {
                  setVerOpen(false)
                  setDiagOpen(true)
                }}
              >
                运行日志 / 诊断
              </button>
            </div>
          </div>
        )}
        <DiagPanel open={diagOpen} onClose={() => setDiagOpen(false)} />
        {error && <div className="card error-card">加载失败：{error}</div>}
        {/* 视图区横滑换页（v0.9.32）：判据与脑图抽屉横滑同一条曲线。
            keys 里没有的视图（node 详情）自动不接管——详情页左右滑没有语义。 */}
        <TabSwipe
          keys={TABS.map((t) => t[0])}
          labels={TABS.map((t) => t[1])}
          active={route.view}
          onSwitch={goto}
        >
          {!graph && !error && <div className="muted center">加载中…</div>}
          {graph && route.view === 'graph' && <GraphView graph={graph} />}
          {graph && route.view === 'brain' && (
            <BrainView
              graph={graph}
              centerInit={route.param || null}
              onApprove={approve}
              onSpeak={speak}
              onReplace={replace}
              onRename={rename}
              onEdge={editEdge}
              onDelStmt={delStmt}
              onGraphOp={graphOp}
              onReload={reload}
              onGoal={adjustGoal}
            />
          )}
          {graph && route.view === 'node' && node && (
            <NodeDetail
              node={node}
              initialSession={sessionParam || null}
              focusFid={focusFid}
              graph={graph}
              onApprove={approve}
              onSpeak={speak}
              onReplace={replace}
              onRename={rename}
              onEdge={editEdge}
              onDelStmt={delStmt}
              onGraphOp={graphOp}
              onReload={reload}
              onGoal={adjustGoal}
            />
          )}
          {graph && route.view === 'node' && !node && (
            <div className="card muted">找不到节点 {route.param}</div>
          )}
          {graph && route.view === 'review' && (
            <Review graph={graph} proposals={proposals} onDismiss={dismissProposal} onApproveType={approveEdgeType} onApprove={approve} onMerge={mergeDone} />
          )}
          {graph && route.view === 'recall' && (
            <Recall graph={graph} onRate={reviewSrs} onSnooze={snooze} onQuizAsk={quizAsk} onQuizGrade={quizGrade} />
          )}
          {route.view === 'data' && <DataView graph={graph} onReload={reload} />}
        </TabSwipe>
      </main>
    </div>
  )
}
