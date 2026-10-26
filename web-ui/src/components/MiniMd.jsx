/* 零依赖 mini markdown → React 元素。
 *
 * 为什么手写而不是上 marked / react-markdown：
 *   1. 前端只有 react/react-dom/vite 三个依赖，后端也一直是「手写 mini 解析器」的路线
 *      （json_mini、md 脚注解析都是自己写的）——为一段对话渲染引两个包，是体积 + 供应链
 *      + 一条新的升级维护线。
 *   2. 安全面：AI 输出是**不可信文本**。这里只产 React 元素、从不拼 HTML 字符串、
 *      也不认任何 HTML 标签（模型真的吐出 <b>xxx</b> 就原样显示成文字），
 *      天然没有 XSS 面，也就不需要 dompurify。
 *
 * 支持范围（够对话用，不做完整 CommonMark）：
 *   块级：围栏代码块 / #~###### 标题 / > 引用 / - * + 无序 / 1. 有序 / --- 分割线 /
 *        | 表格（仅左对齐，无合并）/ 空行分段
 *   行内：`code` / **粗** / __粗__ / *斜* / _斜_ / ~~删~~ / [文本](链接)
 *
 * 两个有意的取舍：
 *   - **单换行 = 硬换行**（渲染成 <br>），不是 CommonMark 的「软换行合成一行」。
 *     教练回复大量「一行一句」的短句，合成一段会挤成一坨；聊天场景该按 GitHub 评论
 *     的规则走。要分段就空一行（那才是 <p>）。
 *   - **嵌套列表只做一层**（缩进忽略）。手机窄屏里两级缩进剩不下多少字，收益极低；
 *     子项会跟父项同级显示，不会丢内容。
 */

// ── 行内 ────────────────────────────────────────────────────────────────────
// 用「能不能当定界符」来判断，而不是简单 indexOf：
//   2 * 3        星号两边都是空格 → 不是强调（这是学生口算，不能变斜体）
//   max_tokens   下划线两边是字母数字 → 不是强调（变量名遍地都是）
const isWord = (ch) => !!ch && /[0-9A-Za-z\u4e00-\u9fa5]/.test(ch)

function inline(text, keyBase = 'i') {
  const out = []
  let buf = ''
  let i = 0
  let n = 0
  const flush = () => {
    if (buf) {
      out.push(buf)
      buf = ''
    }
  }
  const push = (el) => {
    flush()
    out.push(el)
  }

  while (i < text.length) {
    const c = text[i]

    // 行内代码：内容原样，不再解析里面的 * 和 _
    if (c === '`') {
      const end = text.indexOf('`', i + 1)
      if (end > i + 1) {
        push(
          <code key={`${keyBase}c${n++}`} className="md-code-inline">
            {text.slice(i + 1, end)}
          </code>,
        )
        i = end + 1
        continue
      }
    }

    // 粗体 **x** / __x__（必须先于单字符判断）
    if ((c === '*' || c === '_') && text[i + 1] === c) {
      const close = text.indexOf(c + c, i + 2)
      if (close > i + 2) {
        push(
          <strong key={`${keyBase}b${n++}`}>
            {inline(text.slice(i + 2, close), `${keyBase}b${n}`)}
          </strong>,
        )
        i = close + 2
        continue
      }
    }

    // 删除线 ~~x~~
    if (c === '~' && text[i + 1] === '~') {
      const close = text.indexOf('~~', i + 2)
      if (close > i + 2) {
        push(
          <del key={`${keyBase}d${n++}`}>
            {inline(text.slice(i + 2, close), `${keyBase}d${n}`)}
          </del>,
        )
        i = close + 2
        continue
      }
    }

    // 斜体 *x* / _x_：起始定界符后面不能是空白，闭合前面不能是空白；
    // 下划线再加一条「前面不能是字母数字」（护住 snake_case）
    if (c === '*' || c === '_') {
      const prevCh = text[i - 1]
      const nextCh = text[i + 1]
      const okOpen = nextCh && !/\s/.test(nextCh) && (c !== '_' || !isWord(prevCh))
      if (okOpen) {
        let close = -1
        for (let j = i + 1; j < text.length; j++) {
          if (text[j] !== c) continue
          const before = text[j - 1]
          const after = text[j + 1]
          if (!before || /\s/.test(before)) continue
          if (c === '_' && isWord(after)) continue
          close = j
          break
        }
        if (close > i + 1) {
          push(
            <em key={`${keyBase}e${n++}`}>
              {inline(text.slice(i + 1, close), `${keyBase}e${n}`)}
            </em>,
          )
          i = close + 1
          continue
        }
      }
    }

    // 链接 [文本](url)：只放行 http/https/mailto，别的（javascript:、data:）降级成纯文本
    if (c === '[') {
      const mid = text.indexOf('](', i + 1)
      if (mid > i) {
        const end = text.indexOf(')', mid + 2)
        if (end > mid + 2) {
          const label = text.slice(i + 1, mid)
          const href = text.slice(mid + 2, end).trim()
          if (/^(https?:|mailto:)/i.test(href)) {
            push(
              <a
                key={`${keyBase}a${n++}`}
                className="md-link"
                href={href}
                target="_blank"
                rel="noopener noreferrer"
              >
                {inline(label, `${keyBase}a${n}`)}
              </a>,
            )
            i = end + 1
            continue
          }
        }
      }
    }

    buf += c
    i++
  }
  flush()
  return out
}

// ── 块级 ────────────────────────────────────────────────────────────────────
const RE_FENCE = /^\s*(```|~~~)\s*([\w+#-]*)\s*$/
const RE_HEAD = /^\s{0,3}(#{1,6})\s+(.*)$/
const RE_UL = /^\s*[-*+]\s+(.*)$/
const RE_OL = /^\s*(\d{1,2})[.)]\s+(.*)$/
const RE_HR = /^\s{0,3}([-*_])\s*(?:\1\s*){2,}$/
const RE_QUOTE = /^\s*>\s?(.*)$/
// 表格分隔行：| --- | :--: | 这类（只用来给上一行定性，不做对齐）
const RE_TDIV = /^\s*\|?[\s:|-]*-[\s:|-]*\|[\s:|-]*$/

const splitRow = (line) =>
  line
    .replace(/^\s*\|/, '')
    .replace(/\|\s*$/, '')
    .split('|')
    .map((c) => c.trim())

export default function MiniMd({ text }) {
  const src = String(text ?? '').replace(/\r\n?/g, '\n')
  const lines = src.split('\n')
  const blocks = []
  let i = 0
  let k = 0

  while (i < lines.length) {
    const line = lines[i]

    // 空行 → 段落分隔（块之间靠它，所以本身不产节点）
    if (!line.trim()) {
      i++
      continue
    }

    // 围栏代码块（没闭合就吃到结尾——模型被截断时也得有东西显示）
    const fence = line.match(RE_FENCE)
    if (fence) {
      const mark = fence[1]
      const lang = fence[2] || ''
      const body = []
      i++
      while (i < lines.length && !new RegExp(`^\\s*${mark}\\s*$`).test(lines[i])) {
        body.push(lines[i])
        i++
      }
      i++ // 跳过闭合围栏（若有）
      blocks.push(
        <pre key={`p${k++}`} className="md-pre">
          {lang && <span className="md-lang">{lang}</span>}
          <code>{body.join('\n')}</code>
        </pre>,
      )
      continue
    }

    // 标题
    const head = line.match(RE_HEAD)
    if (head) {
      const level = head[1].length
      const Tag = `h${level}`
      blocks.push(
        <Tag key={`p${k++}`} className={`md-h md-h${level}`}>
          {inline(head[2], `h${k}`)}
        </Tag>,
      )
      i++
      continue
    }

    // 分割线（要排在无序列表前面判断：--- 会先被 RE_UL 抢走一个 '-'）
    if (RE_HR.test(line)) {
      blocks.push(<hr key={`p${k++}`} className="md-hr" />)
      i++
      continue
    }

    // 表格：本行有 | 且下一行是分隔行
    if (line.includes('|') && i + 1 < lines.length && RE_TDIV.test(lines[i + 1]) && lines[i + 1].includes('-')) {
      const head = splitRow(line)
      i += 2
      const rows = []
      while (i < lines.length && lines[i].includes('|') && lines[i].trim()) {
        rows.push(splitRow(lines[i]))
        i++
      }
      blocks.push(
        <div key={`p${k++}`} className="md-table-wrap">
          <table className="md-table">
            <thead>
              <tr>
                {head.map((c, x) => (
                  <th key={x}>{inline(c, `th${k}x${x}`)}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((r, y) => (
                <tr key={y}>
                  {head.map((_, x) => (
                    <td key={x}>{inline(r[x] ?? '', `td${k}x${x}y${y}`)}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>,
      )
      continue
    }

    // 引用（连续多行合并成一个 blockquote）
    if (RE_QUOTE.test(line)) {
      const buf = []
      while (i < lines.length && RE_QUOTE.test(lines[i])) {
        buf.push(lines[i].match(RE_QUOTE)[1])
        i++
      }
      const qkids = []
      buf.forEach((ln, x) => {
        if (x) qkids.push(<br key={`qbr${k}x${x}`} />)
        inline(ln, `q${k}x${x}`).forEach((node) => qkids.push(node))
      })
      blocks.push(
        <blockquote key={`p${k++}`} className="md-quote">
          {qkids}
        </blockquote>,
      )
      continue
    }

    // 无序列表
    if (RE_UL.test(line)) {
      const items = []
      while (i < lines.length && RE_UL.test(lines[i])) {
        let t = lines[i].match(RE_UL)[1]
        i++
        // 缩进续行并回当前项（否则「一句话折行」会被当成新的一项）
        while (
          i < lines.length &&
          lines[i].trim() &&
          !RE_UL.test(lines[i]) &&
          !RE_OL.test(lines[i]) &&
          /^\s{2,}/.test(lines[i])
        ) {
          t += ' ' + lines[i].trim()
          i++
        }
        items.push(t)
      }
      blocks.push(
        <ul key={`p${k++}`} className="md-ul">
          {items.map((t, x) => (
            <li key={x}>{inline(t, `u${k}x${x}`)}</li>
          ))}
        </ul>,
      )
      continue
    }

    // 有序列表
    if (RE_OL.test(line)) {
      const items = []
      let start = parseInt(line.match(RE_OL)[1], 10)
      while (i < lines.length && RE_OL.test(lines[i])) {
        items.push(lines[i].match(RE_OL)[2])
        i++
      }
      blocks.push(
        <ol key={`p${k++}`} className="md-ol" start={start === 1 ? undefined : start}>
          {items.map((t, x) => (
            <li key={x}>{inline(t, `o${k}x${x}`)}</li>
          ))}
        </ol>,
      )
      continue
    }

    // 普通段落：连续非空行合成一个 <p>，行间用 <br> 硬换行
    const para = []
    while (
      i < lines.length &&
      lines[i].trim() &&
      !RE_FENCE.test(lines[i]) &&
      !RE_HEAD.test(lines[i]) &&
      !RE_HR.test(lines[i]) &&
      !RE_QUOTE.test(lines[i]) &&
      !RE_UL.test(lines[i]) &&
      !RE_OL.test(lines[i])
    ) {
      para.push(lines[i])
      i++
    }
    if (!para.length) {
      // 兜底防死循环（理论上到不了）
      i++
      continue
    }
    const kids = []
    para.forEach((ln, x) => {
      if (x) kids.push(<br key={`br${k}x${x}`} />)
      inline(ln, `p${k}x${x}`).forEach((node) => kids.push(node))
    })
    blocks.push(
      <p key={`p${k++}`} className="md-p">
        {kids}
      </p>,
    )
  }

  return <div className="md">{blocks}</div>
}
