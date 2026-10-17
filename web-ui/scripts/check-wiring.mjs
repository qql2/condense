/**
 * Props 接线检查（D15 白屏 / D17「n is not a function」的回归防线）：
 * 每个视图组件解构了哪些 props，App.jsx 的对应 JSX 就必须传哪些——
 * 少传一个，运行时就是「xxx is not a function」或白屏，构建查不出来。
 */
import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const app = readFileSync(join(root, 'src/App.jsx'), 'utf8')
const views = ['GraphView', 'NodeDetail', 'Review', 'Recall', 'DataView']

let fail = 0
for (const v of views) {
  const src = readFileSync(join(root, `src/views/${v}.jsx`), 'utf8')
  const sig = `function ${v}(`
  const i = src.indexOf(sig)
  if (i === -1) { console.log(`✗ ${v}: 找不到组件签名`); fail = 1; continue }
  const open = src.indexOf('{', i)
  const close = src.indexOf('}', open)
  const props = src
    .slice(open + 1, close)
    .split(',')
    .map((s) => s.trim().split(/[=:]/)[0].trim())
    .filter(Boolean)
  const jstart = app.indexOf(`<${v}`)
  if (jstart === -1) { console.log(`✗ ${v}: App.jsx 没有渲染它`); fail = 1; continue }
  const jend = app.indexOf('/>', jstart)
  const jsx = app.slice(jstart, jend + 2)
  for (const prop of props) {
    const passed = jsx.includes(`${prop}=`)
    console.log(`${passed ? '✓' : '✗'} ${v} ← ${prop}`)
    if (!passed) fail = 1
  }
}
process.exit(fail)
