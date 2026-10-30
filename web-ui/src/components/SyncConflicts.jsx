import { useCallback, useEffect, useState } from 'react'

/**
 * 同步冲突（Web 收件箱）。
 *
 * 与手机端的冲突收件箱、CLI 的 `condense merge` 用**同一套**分析逻辑
 * （`sync_merge::analyze`）——三处结论必须一致，否则「网页说能合、命令行说不能合」
 * 会让人不知道该信谁。
 *
 * 两条克制，和手机端一致：
 * - **不给「一键全部接受」**：合并是有损的（两边改了同一条陈述时只能留一个），
 *   替他选就是丢他的内容；
 * - **能自动合也只给一个按钮**，不自动执行——动的是他的知识库。
 */

const label = (c) => (c.kind === 'scalar' ? c.field : `${c.field}「${c.key}」`)

const show = (v) => (v == null || v === '' ? '（这一版删掉了）' : v)

export function SyncConflicts({ onMerged }) {
  const [list, setList] = useState(null)
  const [broken, setBroken] = useState([])
  const [err, setErr] = useState(null)
  const [current, setCurrent] = useState(null)
  const [decisions, setDecisions] = useState({})
  const [busy, setBusy] = useState(false)
  const [msg, setMsg] = useState(null)

  const load = useCallback(async () => {
    try {
      const r = await fetch('/api/sync/conflicts')
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '读取失败')
      setList(j.conflicts)
      setBroken(j.broken || [])
      setErr(null)
    } catch (e) {
      setErr(e.message)
      setList([])
    }
  }, [])

  useEffect(() => {
    load()
  }, [load])

  // 成功提示自己消失：合并完列表空了，留一块「同步冲突（0 份）」比不显示更吵
  useEffect(() => {
    if (!msg) return
    const t = setTimeout(() => setMsg(null), 4000)
    return () => clearTimeout(t)
  }, [msg])

  const open = (p) => {
    setCurrent(p)
    setDecisions({})
    setMsg(null)
  }

  const merge = async () => {
    if (!current) return
    setBusy(true)
    setMsg(null)
    try {
      const r = await fetch('/api/sync/merge', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ conflict_file: current.conflict_file, decisions }),
      })
      const j = await r.json()
      if (!j.ok) throw new Error(j.error || '合并失败')
      setMsg(`已合并「${current.title}」${j.archived ? ' · 副本已归档' : ''}`)
      setCurrent(null)
      await load()
      onMerged?.()
    } catch (e) {
      setMsg('合并失败：' + e.message)
    } finally {
      setBusy(false)
    }
  }

  if (!list) return null
  // 没有冲突就整块不渲染——这一页是日常验收用的，不该常驻一块「一切正常」。
  // 刚合完的那几秒留一条成功提示，然后自动消失。
  if (list.length === 0 && broken.length === 0) {
    if (!msg && !err) return null
    return (
      <div className="card" style={{ padding: 12, marginTop: 8 }}>
        <span style={{ fontSize: 13, color: msg ? 'var(--accent, #534AB7)' : 'var(--danger, #A32D2D)' }}>
          {msg || err}
        </span>
      </div>
    )
  }

  if (current) {
    const need = current.conflicts.length
    const decided = current.conflicts.filter((c) => c.id in decisions).length
    const canGo = !busy && (need === 0 || decided === need)
    return (
      <>
        <div className="sec-title">
          处理冲突：{current.title}
          <button className="chip" style={{ marginLeft: 8 }} onClick={() => setCurrent(null)}>
            返回
          </button>
        </div>
        <div className="card" style={{ padding: 12 }}>
          {current.notes.map((n, i) => (
            <div key={i} className="dm-hint" style={{ marginLeft: 0 }}>
              · {n}
            </div>
          ))}
          {need === 0 && (
            <div className="dm-hint" style={{ marginLeft: 0 }}>
              两边的改动落在不同地方，合并后两边的都会保留。副本会移进 backup/，合错了还能找回。
            </div>
          )}
          {/* 有没有基线决定了这次是「三方合并」还是「两边取并集」——
              不说清楚，用户看到「删掉的内容又回来了」会以为是 bug。
              手机端冲突页有这行，两处措辞保持一致（合并基线，区别于数据页的「同步起点」）。 */}
          <div className="dm-hint" style={{ marginLeft: 0 }}>
            {current.has_base
              ? '有合并基线 · 三方合并（能分清哪边改的）'
              : '没有合并基线 · 退化成两边并集（可能把你删掉的内容加回来，但不会丢内容）'}
          </div>
          {current.conflicts.map((c) => (
            <div key={c.id} style={{ marginTop: 10 }}>
              <div style={{ fontSize: 12, color: 'var(--text-dim)', marginBottom: 4 }}>
                {label(c)} — 两边都改了，留哪一边？
              </div>
              {[
                { tag: '我这版', val: c.mine, use: false },
                { tag: '对方那版', val: c.theirs, use: true },
              ].map((o) => {
                const on = decisions[c.id] === o.use
                return (
                  <div
                    key={o.tag}
                    onClick={() => setDecisions((d) => ({ ...d, [c.id]: o.use }))}
                    style={{
                      cursor: 'pointer',
                      padding: '6px 8px',
                      marginBottom: 4,
                      borderRadius: 8,
                      border: `1px solid ${on ? 'var(--accent, #534AB7)' : 'var(--line, #ddd)'}`,
                      background: on ? 'var(--accent-soft, rgba(83,74,183,.10))' : 'transparent',
                    }}
                  >
                    <div style={{ fontSize: 11, color: 'var(--text-dim)' }}>
                      {on ? '●' : '○'} {o.tag}
                    </div>
                    <div style={{ fontSize: 13, whiteSpace: 'pre-wrap' }}>{show(o.val)}</div>
                  </div>
                )
              })}
            </div>
          ))}
          {msg && <div className="dm-hint" style={{ marginLeft: 0, color: 'var(--danger, #A32D2D)' }}>{msg}</div>}
          <div className="dm-btns" style={{ marginTop: 10 }}>
            <button className="chip" onClick={merge} disabled={!canGo}>
              {busy
                ? '合并中…'
                : need === 0
                  ? '合并并写回'
                  : decided === need
                    ? '按上面的选择合并'
                    : `还有 ${need - decided} 处没选`}
            </button>
            <span className="dm-hint" style={{ marginLeft: 0 }}>
              副本会归档到 backup/（不删）——合并有损，被丢掉的那一版只在那里
            </span>
          </div>
        </div>
      </>
    )
  }

  return (
    <>
      <div className="sec-title">同步冲突（{list.length} 份）</div>
      <div className="card" style={{ padding: 12 }}>
        <div className="dm-hint" style={{ marginLeft: 0, marginBottom: 8 }}>
          同一个文件两边都改过，同步工具没有合并，只把其中一边另存成了副本。
          这些副本没有被当成节点（否则会出现两个同名节点），但里面的改动也还没进来。
        </div>
        {msg && <div className="dm-hint" style={{ marginLeft: 0, color: 'var(--accent, #534AB7)' }}>{msg}</div>}
        {err && <div className="dm-hint" style={{ marginLeft: 0, color: 'var(--danger, #A32D2D)' }}>{err}</div>}
        {list.map((p) => (
          <div
            key={p.conflict_file}
            onClick={() => open(p)}
            style={{
              cursor: 'pointer',
              padding: '8px 10px',
              marginBottom: 6,
              borderRadius: 8,
              border: '1px solid var(--line, #ddd)',
            }}
          >
            <div style={{ display: 'flex', gap: 8, alignItems: 'baseline' }}>
              <b style={{ fontSize: 13 }}>{p.title}</b>
              <span
                style={{
                  fontSize: 11,
                  color: p.clean ? 'var(--text-dim)' : 'var(--danger, #A32D2D)',
                }}
              >
                {p.mine_missing
                  ? '本机还没有这个节点 · 直接采用副本内容'
                  : p.clean
                    ? '改动不重叠，可以自动合并'
                    : `有 ${p.conflicts.length} 处需要你定`}
              </span>
            </div>
            <div style={{ fontSize: 11, color: 'var(--text-dim)', marginTop: 2 }}>
              {p.has_base ? '有合并基线 · 三方合并' : '没有合并基线 · 退化成两边并集（不会丢内容）'}
            </div>
          </div>
        ))}
        {broken.length > 0 && (
          <div className="dm-hint" style={{ marginLeft: 0, color: 'var(--danger, #A32D2D)' }}>
            {broken.length} 份打不开（文件本身坏了，只能去电脑上看）：
            {broken.map((b) => (
              <div key={b.conflict_file} style={{ fontSize: 11 }}>
                · {b.conflict_file} — {b.error}
              </div>
            ))}
          </div>
        )}
      </div>
    </>
  )
}
