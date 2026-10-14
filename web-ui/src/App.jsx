import { useEffect, useState } from 'react'
import GraphView from './views/GraphView.jsx'
import NodeDetail from './views/NodeDetail.jsx'
import Review from './views/Review.jsx'

const TABS = [
  ['graph', '图谱'],
  ['review', '质检台'],
]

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

  useEffect(() => {
    const onHash = () => setRoute(parseHash())
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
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

  const node = graph?.nodes.find((n) => n.title === route.param)

  return (
    <div className="app">
      <header className="topbar">
        <div className="brand" onClick={() => goto('graph')}>
          Condense <span className="brand-sub">凝结</span>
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
            </button>
          ))}
        </nav>
      </header>

      <main className="content">
        {error && <div className="card error-card">加载失败：{error}</div>}
        {!graph && !error && <div className="muted center">加载中…</div>}
        {graph && route.view === 'graph' && <GraphView graph={graph} />}
        {graph && route.view === 'node' && node && <NodeDetail node={node} graph={graph} />}
        {graph && route.view === 'node' && !node && (
          <div className="card muted">找不到节点 {route.param}</div>
        )}
        {graph && route.view === 'review' && <Review graph={graph} />}
      </main>
    </div>
  )
}
