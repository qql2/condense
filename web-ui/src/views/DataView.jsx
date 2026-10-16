import { useCallback, useEffect, useRef, useState } from 'react'

// P2-3（D11）数据自助管理：导入 source → 提取建图 → 归档式清空，全在界面上自助完成。
// 与后端同一套纪律：清空=归档不删除；同名原材料跳过不覆盖；提取是后台单任务，这里 3s 轮询。

const fmtBytes = (n) =>
  n >= 1024 * 1024 ? `${(n / 1024 / 1024).toFixed(1)}MB` : `${Math.max(1, Math.round(n / 1024))}KB`

export default function DataView({ onReload }) {
  const [data, setData] = useState(null)
  const [err, setErr] = useState(null)
  const [importing, setImporting] = useState(false)
  const [importResult, setImportResult] = useState(null)
  const [clearOpen, setClearOpen] = useState(false)
  const [clearMsg, setClearMsg] = useState(null)
  const [includeRaw, setIncludeRaw] = useState(false)
  const [busy, setBusy] = useState(false)
  const fileRef = useRef(null)
  const wasRunning = useRef(false)

  const load = useCallback(
    () =>
      fetch('/api/data/list')
        .then((r) => r.json())
        .then((j) => {
          if (!j.ok) throw new Error(j.error || '读取数据概况失败')
          setData(j)
          setErr(null)
        })
        .catch((e) => setErr(e.message)),
    []
  )

  useEffect(() => {
    load()
    const t = setInterval(() => {
      fetch('/api/extract/status')
        .then((r) => r.json())
        .then((j) => {
          if (j.ok && j.extract) setData((d) => (d ? { ...d, extract: j.extract } : d))
        })
        .catch(() => {})
    }, 3000)
    return () => clearInterval(t)
  }, [load])

  // 提取从「进行中」转「完成」→ 图谱已在后端重导出，这里刷新 App 的 graph 状态
  useEffect(() => {
    const running = !!data?.extract?.running
    if (wasRunning.current && !running) onReload?.()
    wasRunning.current = running
  }, [data?.extract?.running, onReload])

  const doImport = async (fileList) => {
    const files = [...fileList]
    if (!files.length) return
    setImporting(true)
    setImportResult(null)
    try {
      const payload = await Promise.all(
        files.map(
          (f) =>
            new Promise((resolve, reject) => {
              const rd = new FileReader()
              rd.onload = () => resolve({ name: f.name, content: String(rd.result) })
              rd.onerror = () => reject(new Error(`读 ${f.name} 失败`))
              rd.readAsText(f)
            })
        )
      )
      const r = await fetch('/api/data/import', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ files: payload }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '导入失败')
      setImportResult(j)
      await load()
    } catch (e) {
      setImportResult({ error: e.message })
    } finally {
      setImporting(false)
      if (fileRef.current) fileRef.current.value = ''
    }
  }

  const startExtract = async () => {
    setBusy(true)
    try {
      const r = await fetch('/api/extract/run', { method: 'POST' })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '启动提取失败')
      await load()
    } catch (e) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  const doClear = async () => {
    setBusy(true)
    try {
      const r = await fetch('/api/data/clear', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ include_raw: includeRaw }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '清空失败')
      setClearOpen(false)
      setErr(null)
      setClearMsg(`已归档到 ${j.archive_path}——回滚就是把这个目录里的 nodes/cache 搬回原位`)
      onReload?.()
      await load()
    } catch (e) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  const ex = data?.extract
  const running = !!ex?.running

  return (
    <>
      <div className="stats-row">
        <div className="stat">
          <b>{data ? data.raw.length : '–'}</b>
          <span>原材料</span>
        </div>
        <div className="stat">
          <b>{data ? data.nodes_count : '–'}</b>
          <span>节点</span>
        </div>
        <div className="stat">
          <b>{data ? data.cache_count : '–'}</b>
          <span>提取缓存</span>
        </div>
      </div>

      {err && <div className="card error-card">{err}</div>}

      <div className="sec-title">原材料（data/raw）</div>
      <div className="card" style={{ padding: 12 }}>
        <button className="chip" onClick={() => fileRef.current?.click()} disabled={importing}>
          {importing ? '导入中…' : '导入文档（.md，可多选）'}
        </button>
        <input
          ref={fileRef}
          type="file"
          accept=".md,.markdown,.txt"
          multiple
          style={{ display: 'none' }}
          onChange={(e) => doImport(e.target.files)}
        />
        <span className="dm-hint">同名跳过不覆盖 · 单文件 ≤ 2MB · 文件名是材料的身份，导入后别改名</span>
        {importResult?.error && <div className="dm-err">{importResult.error}</div>}
        {importResult && !importResult.error && (
          <div className="dm-hint">
            {importResult.imported.length > 0 && `已导入：${importResult.imported.join('、')}`}
            {importResult.skipped.length > 0 &&
              `（跳过 ${importResult.skipped.length} 个：${importResult.skipped
                .map((s) => `${s.name}——${s.reason}`)
                .join('；')}）`}
          </div>
        )}
        <div className="dm-list">
          {(data?.raw || []).map((f) => (
            <div key={f.name} className="dm-row">
              <span className="dm-name">{f.name}</span>
              <span className="dm-hint">{fmtBytes(f.bytes)}</span>
              <span className={'badge ' + (f.extracted ? 's-ok' : 's-cand')}>
                {f.extracted ? '已提取' : '未提取'}
              </span>
            </div>
          ))}
          {data && data.raw.length === 0 && (
            <div className="muted center" style={{ padding: 12 }}>
              还没有原材料——导入 .md 文档开始
            </div>
          )}
        </div>
      </div>

      <div className="sec-title">提取（原材料 → 知识图谱）</div>
      <div className="card" style={{ padding: 12 }}>
        <button
          className="chip"
          onClick={startExtract}
          disabled={busy || running || !data || data.raw.length === 0}
        >
          {running ? '提取进行中…' : '开始提取'}
        </button>
        <span className="dm-hint">
          逐篇调模型（25 篇约 35-40 分钟）· 断点缓存：中断后重新点开始，已提取的不花钱
        </span>
        {running && <div className="dm-hint">开始于 {ex.started_at}——可以离开页面，后台继续</div>}
        {ex?.progress && (
          <>
            <div className="dm-bar">
              <div
                className="dm-bar-fill"
                style={{ width: `${Math.round((ex.progress.done / Math.max(1, ex.progress.total)) * 100)}%` }}
              />
            </div>
            <div className="dm-hint">
              已完成 {ex.progress.done}/{ex.progress.total} 篇 · 累计{' '}
              {ex.progress.events[ex.progress.events.length - 1]?.nodes ?? 0} 节点{' '}
              {ex.progress.events[ex.progress.events.length - 1]?.statements ?? 0} 句
            </div>
            <div className="dm-segs">
              {ex.progress.events.map((e, i) => (
                <span
                  key={i}
                  className={'dm-seg' + (e.cached ? ' seg-cached' : '')}
                  title={`${e.file} · 本篇 ${Math.round(e.secs)}s · ${e.cached ? '缓存' : '新调用'} · 累计 ${e.nodes} 节点 ${e.statements} 句`}
                />
              ))}
            </div>
          </>
        )}
        {ex?.last && (
          <div className={'dm-report' + (ex.last.ok ? '' : ' dm-err')}>
            上次提取（{ex.last.finished_at}，用时 {Math.round(ex.last.seconds)}s）：材料 {ex.last.files}{' '}
            份（缓存复用 {ex.last.skipped}）· 节点 {ex.last.nodes_written} · 陈述 {ex.last.statements} ·
            待审 {ex.last.ai_inferred}
            {ex.last.citation_errors.length > 0 && ` · 引文不过 ${ex.last.citation_errors.length} 条`}
            {ex.last.error && ` · 失败：${ex.last.error}`}
          </div>
        )}
      </div>

      <div className="sec-title">清空工作数据</div>
      <div className="card" style={{ padding: 12 }}>
        {!clearOpen ? (
          <>
            <button className="chip dm-danger" onClick={() => setClearOpen(true)}>
              清空工作数据…
            </button>
            <span className="dm-hint">图谱 + 提取缓存整体归档，原材料默认保留——不是删除，可整体搬回</span>
          </>
        ) : (
          <div className="dm-confirm">
            <div>
              将把<b>节点图谱 + 提取缓存</b>移入 <code>data/archive/时间戳/</code>
              ，然后从零开始{includeRaw ? '，连原材料一起归档' : '，原材料保留'}。
            </div>
            <label className="dm-hint">
              <input
                type="checkbox"
                checked={includeRaw}
                onChange={(e) => setIncludeRaw(e.target.checked)}
              />{' '}
              连原材料（data/raw）一起归档
            </label>
            <div className="dm-btns">
              <button className="chip dm-danger" onClick={doClear} disabled={busy}>
                {busy ? '归档中…' : '确认归档清空'}
              </button>
              <button className="chip" onClick={() => setClearOpen(false)}>
                取消
              </button>
            </div>
          </div>
        )}
        {clearMsg && <div className="dm-hint">{clearMsg}</div>}
        {data && data.archives.length > 0 && (
          <div className="dm-hint">归档记录（最新在前）：{data.archives.join(' · ')}</div>
        )}
      </div>
    </>
  )
}
