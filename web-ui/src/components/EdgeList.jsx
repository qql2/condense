import { useState } from 'react'
import { goto } from '../App.jsx'
import { EDGE_TYPE_NAME, EDGE_TYPES, VIA_LABEL, fmtTime } from './nodeShared.js'

/* 关系列表卡：出边（可改/删/加，带 datalist 补全）+ 入边（只读，去源头节点改）。
 * D26 从 NodeDetail 原样抽出（JSX 逐行保留），详情页与脑图抽屉共用。 */
export function EdgeList({ node, graph, onEdge }) {
  const [edgeForm, setEdgeForm] = useState(null) // {note_id, type, note} 正在编辑的那条边
  const [adding, setAdding] = useState(false)
  const [addForm, setAddForm] = useState({ to: '', type: 'Use', note: '' })
  const [edgeErr, setEdgeErr] = useState(null)

  // 入边明细（qql2 2026-10-17：看 B 时要能看到 A→B）。边是源节点文件的字段，
  // graph.json 里每个节点只带自己的出边——入边只能扫全图算（与 Recall 邻居区同一条路）。
  // 只读展示，编辑去源节点——边归源节点所有，不在两处开两个写入口。
  const incomingEdges = (graph?.nodes || [])
    .filter((x) => x.title !== node.title)
    .flatMap((x) =>
      (x.edges || [])
        .filter((e) => e.to === node.title)
        .map((e) => ({ from: x.title, type: e.type, note_text: e.note_text, status: e.status, note_id: e.note_id })),
    )

  const saveEdge = async (note_id) => {
    setEdgeErr(null)
    try {
      await onEdge('edit', node.title, { note_id, type: edgeForm.type, note: edgeForm.note })
      setEdgeForm(null)
    } catch (e) {
      setEdgeErr(e.message)
    }
  }

  const delEdge = async (note_id) => {
    setEdgeErr(null)
    try {
      await onEdge('remove', node.title, { note_id })
    } catch (e) {
      setEdgeErr(e.message)
    }
  }

  const submitAdd = async () => {
    setEdgeErr(null)
    try {
      await onEdge('add', node.title, addForm)
      setAddForm({ to: '', type: 'Use', note: '' })
      setAdding(false)
    } catch (e) {
      setEdgeErr(e.message)
    }
  }

  return (
    <>
      <div className="card">
        <h3 className="sec-title">指出的关系（出边 {node.edges.length}）· 可直接改</h3>
        {node.edges.map((e, i) => {
          const editing = edgeForm && edgeForm.note_id === e.note_id
          // 边状态标注（qql2 TODO3）：候选边高亮 + 「AI 加的 · 待认可」/「已认可」
          const isCand = e.status === '候选'
          const aiMade = (node.built || []).some(
            (b) => b.by === 'ai' && (b.targets || []).includes(e.note_id)
          )
          return (
            <div key={i} className={`edge-item${isCand ? ' edge-cand' : ''}`}>
              <select
                className="edge-sel"
                value={editing ? edgeForm.type : e.type}
                disabled={!editing}
                onChange={(ev) => setEdgeForm({ ...edgeForm, type: ev.target.value })}
              >
                {EDGE_TYPES.map((t) => (
                  <option key={t} value={t}>
                    {EDGE_TYPE_NAME[t] || t}
                  </option>
                ))}
              </select>
              <span className="edge-to" onClick={() => goto('node', e.to)} title="点开看那个节点">
                → {e.to}
              </span>
              {editing ? (
                <>
                  <input
                    className="chat-input edge-note-input"
                    value={edgeForm.note}
                    onChange={(ev) => setEdgeForm({ ...edgeForm, note: ev.target.value })}
                    placeholder="一句话说清这两个概念到底是什么关系"
                  />
                  <button className="rn-now" onClick={() => saveEdge(e.note_id)}>
                    保存
                  </button>
                  <button className="org-cancel" onClick={() => setEdgeForm(null)}>
                    取消
                  </button>
                </>
              ) : (
                <>
                  <div className="edge-note">{e.note_text}</div>
                  {isCand && (
                    <span className={`badge ${aiMade ? 'k-inferred' : 's-cand'}`} style={{ marginRight: 6 }}>
                      {aiMade ? 'AI 加的 · 待认可' : '待认可'}
                    </span>
                  )}
                  {(() => {
                    // 边的构建链（T2）：这条边何时建立/被谁改过
                    const ev = (node.built || []).filter((b) => (b.targets || []).includes(e.note_id))
                    return (
                      ev.length > 0 && (
                        <div className="muted small" style={{ marginTop: 4 }}>
                          来源：{ev.map((b, i) => `${VIA_LABEL[b.via] || b.via} · ${fmtTime(b.at)}`).join('；')}
                        </div>
                      )
                    )
                  })()}
                  <button
                    className="replace-btn"
                    title="改这条边的类型或关系说明（不经过 AI）"
                    onClick={() => setEdgeForm({ note_id: e.note_id, type: e.type, note: e.note_text })}
                  >
                    改
                  </button>
                  <button
                    className="replace-btn"
                    title="删这条边（它的说明脚注会一起删，不留孤儿）"
                    onClick={() => delEdge(e.note_id)}
                  >
                    删
                  </button>
                </>
              )}
            </div>
          )
        })}
        {node.edges.length === 0 && <div className="muted">暂无边</div>}

        <div className="edge-add">
          {adding ? (
            <>
              <input
                className="chat-input"
                list="condense-node-titles"
                value={addForm.to}
                onChange={(e) => setAddForm({ ...addForm, to: e.target.value })}
                placeholder="目标节点名（必须已存在）"
              />
              <datalist id="condense-node-titles">
                {(graph?.nodes || []).map((n) => (
                  <option key={n.title} value={n.title} />
                ))}
              </datalist>
              <select
                className="edge-sel"
                value={addForm.type}
                onChange={(e) => setAddForm({ ...addForm, type: e.target.value })}
              >
                {EDGE_TYPES.map((t) => (
                  <option key={t} value={t}>
                    {EDGE_TYPE_NAME[t] || t}
                  </option>
                ))}
              </select>
              <input
                className="chat-input edge-note-input"
                value={addForm.note}
                onChange={(e) => setAddForm({ ...addForm, note: e.target.value })}
                placeholder="一句话说清什么关系（写不出具体关系就别建这条边）"
              />
              <button className="approve-btn" onClick={submitAdd} disabled={!addForm.to.trim()}>
                加这条边
              </button>
              <button className="org-cancel" onClick={() => setAdding(false)}>
                取消
              </button>
            </>
          ) : (
            <button className="replace-btn" onClick={() => setAdding(true)}>
              + 加一条关系
            </button>
          )}
        </div>
        {edgeErr && <div className="err-line">{edgeErr}</div>}

        <h3 className="sec-title">被指向的关系（入边 {incomingEdges.length}）· 只读，去源头节点改</h3>
        {incomingEdges.length === 0 && (
          <div className="muted">暂时没有别的节点指向「{node.title}」</div>
        )}
        {incomingEdges.map((e, i) => {
          // 入边同款状态标注（qql2 TODO3 一致性）：AI 加的候选边高亮区分
          const isCand = e.status === '候选'
          const aiMade = (graph?.nodes.find((n) => n.title === e.from)?.built || []).some(
            (b) => b.by === 'ai' && (b.targets || []).includes(e.note_id)
          )
          return (
            <div key={i} className={`edge-item edge-in${isCand ? ' edge-cand' : ''}`}>
              <span className="edge-sel edge-type-ro">{EDGE_TYPE_NAME[e.type] || e.type}</span>
              <span className="edge-to" onClick={() => goto('node', e.from)} title="点开看那个节点（关系在它那边编辑）">
                ← {e.from}
              </span>
              <div className="edge-note">{e.note_text}</div>
              {isCand && aiMade ? (
                <span className="badge k-inferred" style={{ marginRight: 6 }}>AI 加的 · 待认可</span>
              ) : null}
              <span className={'badge s-' + (e.status === '正式' ? 'ok' : e.status === '你的' ? 'mine' : 'cand')}>
                {e.status}
              </span>
            </div>
          )
        })}
      </div>
    </>
  )
}
