import { renderToString } from 'react-dom/server'
import Recall from './src/views/Recall.jsx'
import MiniMd from './src/components/MiniMd.jsx'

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

/* ── MiniMd（v0.9.38）：AI 输出按 markdown 渲染 ──────────────────────────
 * 这几条不是「锦上添花」的断言，每条都对应一个容易写错、且错了不会报错的地方：
 *   - 2 * 3 / max_tokens 被当强调（学生会话、变量名，全书里遍地都是）
 *   - <b> 被当标签（AI 输出不可信，必须原样显示）
 *   - javascript: 链接被放行（不可信文本里的链接）
 */
const md = (t) => renderToString(<MiniMd text={t} />)
const mdLiCount = (h) => (h.match(/<li>/g) || []).length
const mdChecks = [
  ['粗体', md('这里**很关键**。').includes('<strong>很关键</strong>')],
  ['斜体', md('一个*强调*词').includes('<em>强调</em>')],
  ['行内代码', md('跑 `npm run build` 看').includes('npm run build</code>')],
  ['无序列表', md('- 甲\n- 乙').includes('<ul class="md-ul">') && mdLiCount(md('- 甲\n- 乙')) === 2],
  ['有序列表', md('1. 甲\n2. 乙').includes('<ol class="md-ol">')],
  ['代码块', md('```js\nconst a = 1\n```').includes('<pre class="md-pre">')],
  ['代码块保留原文', md('```\n  a  b\n```').includes('  a  b')],
  ['标题', md('## 小结').includes('<h2 class="md-h md-h2">小结</h2>')],
  ['引用', md('> 一句话').includes('<blockquote')],
  ['分割线', md('---').includes('<hr')],
  ['表格', md('| a | b |\n|---|---|\n| 1 | 2 |').includes('<td>1</td>')],
  ['单换行是硬换行', md('第一行\n第二行').includes('<br/>')],
  ['算式星号不变斜体', !md('2 * 3 = 6').includes('<em>')],
  ['变量名下划线不变斜体', !md('max_tokens 是上限').includes('<em>')],
  ['HTML 不解析', !md('<b>x</b>').includes('<b>') && md('<b>x</b>').includes('&lt;b&gt;')],
  ['javascript: 链接降级', !md('[点我](javascript:alert(1))').includes('<a ')],
  ['空文本不炸', !md('').includes('<p>')],
]
for (const [name, ok] of mdChecks) {
  console.log((ok ? '✓' : '✗'), 'MiniMd/' + name)
  if (!ok) fail = 1
}

for (const [name, ok] of checks) {
  console.log((ok ? '✓' : '✗'), name)
  if (!ok) fail = 1
}
if (fail) process.exit(1)
console.log('RENDER OK —— Recall 组件不再崩溃')
