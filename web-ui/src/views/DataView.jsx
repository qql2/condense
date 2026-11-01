import { useCallback, useEffect, useRef, useState } from 'react'
import { GoalsPanel } from '../components/GoalsPanel.jsx'
import { SyncConflicts } from '../components/SyncConflicts.jsx'

// P2-3（D11）数据自助管理：导入 source → 提取建图 → 归档式清空，全在界面上自助完成。
// 与后端同一套纪律：清空=归档不删除；同名原材料跳过不覆盖；提取是后台单任务，这里 3s 轮询。

const fmtBytes = (n) =>
  n >= 1024 * 1024 ? `${(n / 1024 / 1024).toFixed(1)}MB` : `${Math.max(1, Math.round(n / 1024))}KB`

export default function DataView({ graph, onReload }) {
  const [data, setData] = useState(null)
  const [err, setErr] = useState(null)
  const [importing, setImporting] = useState(false)
  const [importResult, setImportResult] = useState(null)
  const [clearOpen, setClearOpen] = useState(false)
  const [clearMsg, setClearMsg] = useState(null)
  const [includeRaw, setIncludeRaw] = useState(false)
  const [busy, setBusy] = useState(false)
  const [repos, setRepos] = useState(null)
  // 重建索引（v0.9.40）：只读操作。平时不需要点——打开页面时服务会自己比对文件指纹，
  // 外部改过 md / git pull 过都会自动重扫。留着它是因为「从备份恢复文件」这类情况
  // mtime 可能没变（指纹一样），需要能强制来一次。
  const [reindexing, setReindexing] = useState(false)
  const [reindexNote, setReindexNote] = useState(null)
  const [newRepo, setNewRepo] = useState('')
  const [copyRaw, setCopyRaw] = useState(true)
  const [confirmRemove, setConfirmRemove] = useState(null) // 正在二次确认移除的原材料名
  // 同步指引（S26）：文案来自后端 /api/sync-guide（源头是 core::sync_guide），
  // 这里只负责拉取与排版——各端自己写一段的代价是「一边让选 data、一边让选 nodes」。
  const [syncGuide, setSyncGuide] = useState(null)
  const [syncOpen, setSyncOpen] = useState(false)
  const fileRef = useRef(null)
  const wasRunning = useRef(false)

  const reindex = async () => {
    setReindexing(true)
    setReindexNote(null)
    try {
      const r = await fetch('/api/reindex', { method: 'POST' })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '重建失败')
      setReindexNote(`已重建（${j.repo}）：${j.stats} · ${j.ms}ms`)
      onReload?.()
    } catch (e) {
      setReindexNote('重建失败：' + e.message)
    } finally {
      setReindexing(false)
    }
  }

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

  const loadRepos = useCallback(
    () =>
      fetch('/api/repos')
        .then((r) => r.json())
        .then((j) => {
          if (j.ok) setRepos(j)
        })
        .catch(() => {}),
    []
  )

  useEffect(() => {
    load()
    loadRepos()
    const t = setInterval(() => {
      fetch('/api/extract/status')
        .then((r) => r.json())
        .then((j) => {
          if (j.ok && j.extract) setData((d) => (d ? { ...d, extract: j.extract } : d))
        })
        .catch(() => {})
    }, 3000)
    return () => clearInterval(t)
  }, [load, loadRepos])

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

  // 仓库切换/新建（D14）：成功后整页刷新——graph.json 与数据概况都属于新仓库
  const switchRepo = async (name) => {
    setBusy(true)
    try {
      const r = await fetch('/api/repos/switch', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '切换失败')
      window.location.reload()
    } catch (e) {
      setErr(e.message)
      setBusy(false)
    }
  }

  const createRepo = async () => {
    setBusy(true)
    try {
      const r = await fetch('/api/repos/create', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name: newRepo.trim(), copy_raw: copyRaw }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '创建失败')
      window.location.reload()
    } catch (e) {
      setErr(e.message)
      setBusy(false)
    }
  }

  // 移除未提取的原材料（P2-3 补充）：后端挪进归档目录可找回；已提取的会被后端拒绝
  const removeRaw = async (name) => {
    setBusy(true)
    try {
      const r = await fetch('/api/data/raw/remove', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ name }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '移除失败')
      setConfirmRemove(null)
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
      <GoalsPanel graph={graph} onReload={onReload} />
      <div className="sec-title">仓库（数据互相独立，可随时切换对照）</div>
      <div className="card" style={{ padding: 12 }}>
        {(repos?.repos || []).map((r) => (
          <div key={r.name} className="dm-row">
            <span className="dm-name">
              {r.name} {r.is_current && <span className="badge s-ok">当前</span>}
              {r.extracting && <span className="badge warn-badge">提取中</span>}
            </span>
            <span className="dm-hint">
              {r.nodes_count} 节点 · {r.raw_count} 材料
            </span>
            {!r.is_current && (
              <button className="chip" onClick={() => switchRepo(r.name)}>
                切到这个
              </button>
            )}
          </div>
        ))}
        {!repos?.legacy && (
          <div className="dm-confirm" style={{ marginTop: 8 }}>
            <div className="dm-hint" style={{ marginLeft: 0 }}>
              新建空仓库试新材料的提取效果；勾选则把当前仓库（{repos?.current ?? '…'}）的原材料复制过去，
              图从零开始、缓存独立——同批材料直接对照新旧提取逻辑
            </div>
            <div className="dm-btns">
              <input
                className="chat-input"
                style={{ maxWidth: 240 }}
                value={newRepo}
                onChange={(e) => setNewRepo(e.target.value)}
                placeholder="新仓库名字，如 react-test"
              />
              <label className="dm-hint" style={{ marginLeft: 0 }}>
                <input
                  type="checkbox"
                  checked={copyRaw}
                  onChange={(e) => setCopyRaw(e.target.checked)}
                />{' '}
                复制原材料
              </label>
              <button className="chip" onClick={createRepo} disabled={!newRepo.trim() || busy}>
                新建并切换
              </button>
            </div>
          </div>
        )}
        {repos?.legacy && (
          <div className="dm-hint" style={{ marginLeft: 0 }}>
            当前以旧式 --nodes 旗标启动，多仓库不可用；去掉旗标重启即启用
          </div>
        )}
      </div>

      <SyncConflicts onMerged={onReload} />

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

      {/* 同步（S26）：入口 + 展开的指引。文案全部来自后端，前端不改写任何一句 */}
      <div className="sec-title">同步（微力同步）</div>
      <div className="card" style={{ padding: 12 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <span className="muted small" style={{ flex: 1 }}>
            手机和电脑用同一个同步工具连起来，改的是同一批文件，不用导出导入。
          </span>
          <button
            className="chip"
            onClick={async () => {
              setSyncOpen((v) => !v)
              if (!syncGuide) {
                try {
                  const r = await fetch('/api/sync-guide')
                  const j = await r.json()
                  if (j.ok) setSyncGuide(j)
                  else setErr(j.error || '读不到同步指引')
                } catch (e) {
                  setErr(e.message)
                }
              }
            }}
          >
            {syncOpen ? '收起指引' : '看配置指引'}
          </button>
        </div>
        {syncOpen && syncGuide && (
          <div style={{ marginTop: 12 }}>
            <div className="muted small">{syncGuide.intro}</div>
            <ol style={{ margin: '10px 0 0', paddingLeft: 20 }}>
              {syncGuide.steps.map((s, i) => (
                <li key={i} style={{ marginBottom: 10 }}>
                  <b>{s.title}</b>
                  <div className="muted small" style={{ whiteSpace: 'pre-wrap' }}>{s.body}</div>
                </li>
              ))}
            </ol>
            <div className="sec-title" style={{ marginTop: 12 }}>注意事项</div>
            <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
              {syncGuide.cautions.map((c, i) => (
                <li key={i} className="muted small" style={{ marginBottom: 6 }}>{c}</li>
              ))}
            </ul>
          </div>
        )}
      </div>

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
        <span className="dm-hint">同名跳过不覆盖 · 单文件 ≤ 2MB · 文件名是材料的身份，导入后别改名 · 未提取的可移除（进归档可找回）</span>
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
              {!f.extracted &&
                (confirmRemove === f.name ? (
                  <>
                    <button className="chip dm-danger" onClick={() => removeRaw(f.name)}>
                      确认移除
                    </button>
                    <button className="chip" onClick={() => setConfirmRemove(null)}>
                      取消
                    </button>
                  </>
                ) : (
                  <button
                    className="chip"
                    title="移入归档目录，可随时找回；已提取的材料不可移除"
                    onClick={() => setConfirmRemove(f.name)}
                  >
                    移除
                  </button>
                ))}
            </div>
          ))}
          {data && data.raw.length === 0 && (
            <div className="muted center" style={{ padding: 12 }}>
              还没有原材料——导入 .md 文档开始
            </div>
          )}
        </div>
      </div>

      <div className="sec-title">索引（nodes/*.md → graph.json）</div>
      <div className="card" style={{ padding: 12 }}>
        <button className="chip" onClick={reindex} disabled={busy || reindexing}>
          {reindexing ? '重建中…' : '重建索引'}
        </button>
        <span className="dm-hint">
          一般不用点：打开页面时服务会比对文件指纹，外部改过 md 或 git pull 过都会自动重扫。
          从备份恢复文件（时间戳没变）这类情况才需要手动来一次。只读，不会改任何节点。
        </span>
        {reindexNote && <div className="dm-hint">{reindexNote}</div>}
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
            {ex.last.failed?.length > 0 &&
              ` · 本篇跳过 ${ex.last.failed.length} 篇：${ex.last.failed.join('；')}`}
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
              将把当前仓库「{repos?.current ?? '…'}」的<b>节点图谱 + 提取缓存</b>移入该仓库的归档目录（时间戳子目录）
              ，然后从零开始{includeRaw ? '，连原材料一起归档' : '，原材料保留'}。只影响这个仓库，其他仓库不动。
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
