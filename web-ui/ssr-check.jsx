import { renderToString } from 'react-dom/server'
import Recall from './src/views/Recall.jsx'

const base = {
  status: '正式',
  srs: { due: '2026-10-17', snooze: null, interval: 1, ease: 2.5, reps: 1 },
  edges: [{ type: 'Use', to: '别的节点', status: '候选', note_id: 'e-1', note_text: '说明' }],
  built: [],
  footnotes: [],
  statements: [],
}
const graph = {
  nodes: [
    { ...base, title: '测试节点甲', statements: [{ text: '一句话', footnote_id: '甲-s1' }] },
    { ...base, title: '埋卡中的节点', srs: { due: '2026-10-17', snooze: '2099-01-01T00:00', interval: 1, ease: 2.5, reps: 1 } },
    { ...base, title: '候选节点', status: '候选' },
    { ...base, title: '新卡节点', srs: { due: null, snooze: null, interval: 0, ease: 2.5, reps: 0 } },
  ],
}

const html = renderToString(<Recall graph={graph} onRate={async () => {}} onSnooze={async () => {}} />)

const checks = [
  ['今日到期', html.includes('今日到期')],
  ['非埋卡节点渲染', html.includes('测试节点甲')],
  ['新卡节点渲染', html.includes('新卡节点')],
  ['埋卡节点被过滤', !html.includes('埋卡中的节点')],
  ['候选被过滤', !html.includes('候选节点')],
  ['排序切换在', html.includes('连接数优先')],
  ['连接数显示', html.includes('连接')],
]
let fail = 0
for (const [name, ok] of checks) {
  console.log((ok ? '✓' : '✗'), name)
  if (!ok) fail = 1
}
if (fail) process.exit(1)
console.log('RENDER OK —— Recall 组件不再崩溃')
