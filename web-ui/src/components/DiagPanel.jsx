import { useEffect, useMemo, useRef, useState } from 'react'

// 诊断面板（2026-10-25）：手机上出问题不用连电脑翻服务器了。
// 读的是服务端 logs/serve-YYYY-MM-DD.log 的尾部（GET /api/logs?tail=N），
// 里面包含 [http ] 请求行、[llm  ] 模型调用、[client] 前端上报的异常。
const TAGS = [
  ['', '全部'],
  ['client', '前端异常'],
  ['llm', '模型调用'],
  ['http', '慢/失败请求'],
]

export default function DiagPanel({ open, onClose }) {
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState(null)
  const [tag, setTag] = useState('')
  const [lines, setLines] = useState(200) // 和下拉框默认项一致，否则「100/100 行」对不上
  const [copied, setCopied] = useState(false)
  const boxRef = useRef(null)

  const load = (n) => {
    setBusy(true)
    setErr(null)
    fetch('/api/logs?tail=' + (n || lines))
      .then((r) => r.json())
      .then((j) => {
        if (j.ok) setText(j.log || '')
        else setErr(j.error || '读取失败')
      })
      .catch((e) => setErr(e.message))
      .finally(() => setBusy(false))
  }

  useEffect(() => {
    if (!open) return
    load()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open])

  // 手机上没有方便的多行选中，一键复制是必要的（不然用户没法把日志发出来）
  const copy = (t) => {
    const done = () => {
      setCopied(true)
      setTimeout(() => setCopied(false), 1500)
    }
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(t).then(done).catch(() => {})
    } else {
      const ta = document.createElement('textarea')
      ta.value = t
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      try {
        document.execCommand('copy')
        done()
      } catch {}
      document.body.removeChild(ta)
    }
  }

  const shown = useMemo(() => {
    if (!text) return []
    const all = text.split('\n').filter(Boolean)
    if (!tag) return all
    // 不能用行首匹配：日志行长这样「2026-10-25 15:11:12.073 [client] …」，
    // 标签前面还有时间戳（2026-10-25 修：原来写成 indexOf(...) === 0，永远筛不出东西，
    // 还把「没有匹配」误显示成「当天还没有日志」）
    const needle = '[' + tag
    return all.filter((l) => l.indexOf(needle) >= 0)
  }, [text, tag])

  useEffect(() => {
    const el = boxRef.current
    if (el) el.scrollTop = el.scrollHeight
  }, [shown.length])

  if (!open) return null

  return (
    <div className="diag-mask" onClick={onClose}>
      {/* 手机上这一屏很紧，点内容区不关，方便滑动看日志 */}
      <div className="diag-card" onClick={(e) => e.stopPropagation()}>
        <div className="diag-head">
          <div className="diag-title">运行日志（当天）</div>
          <button className="diag-x" onClick={onClose} aria-label="关闭">
            ×
          </button>
        </div>

        <div className="diag-tools">
          {TAGS.map(([k, label]) => (
            <button
              key={k || 'all'}
              className={'diag-tag' + (tag === k ? ' on' : '')}
              onClick={() => setTag(k)}
            >
              {label}
            </button>
          ))}
          <select
            className="diag-sel"
            value={lines}
            onChange={(e) => {
              const n = Number(e.target.value)
              setLines(n)
              load(n)
            }}
          >
            <option value={200}>200 行</option>
            <option value={500}>500 行</option>
            <option value={1000}>1000 行</option>
          </select>
          <button className="diag-tag" onClick={() => load()} disabled={busy}>
            {busy ? '读…' : '刷新'}
          </button>
          <button
            className="diag-tag"
            onClick={() => copy(shown.join('\n'))}
            disabled={!shown.length}
          >
            {copied ? '已复制' : '复制'}
          </button>
        </div>

        <div className="diag-meta">
          {err ? (
            <span className="diag-err">{err}</span>
          ) : (
            <span className="muted">
              {shown.length} / {text ? text.split('\n').filter(Boolean).length : 0} 行
            </span>
          )}
        </div>

        <pre className="diag-pre" ref={boxRef}>
          {shown.length
            ? shown.join('\n')
            : err
              ? ''
              : busy
                ? '读取中…'
                : text
                  ? `（有 ${text.split('\n').filter(Boolean).length} 行日志，但没有「${TAGS.find((t) => t[0] === tag)?.[1] || tag}」这一类，换个标签试试）`
                  : '（当天还没有日志）'}
        </pre>

        <div className="diag-help">
          看到「模型调用失败 / NetworkError」时，把这里对应的几行发给我，就能按时间、接口、前端上报的页面还原现场。
        </div>
      </div>
    </div>
  )
}
