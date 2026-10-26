import { useState } from 'react'
import { goto } from '../App.jsx'
import { NodeHead } from '../components/NodeHead.jsx'
import { StmtList } from '../components/StmtList.jsx'
import { EdgeList } from '../components/EdgeList.jsx'
import { ChatPanel } from '../components/ChatPanel.jsx'

/* 节点详情页：从「整块实现」瘦身为「组装层」（D26 组件抽包）。
 * 头卡/陈述/对话费曼/关系四块全部来自 src/components/，脑图详情抽屉复用同一批——
 * 两处功能必须永远一致（qql2 的一致性铁律），改一处即可。 */
export default function NodeDetail({
  node,
  graph,
  onApprove,
  onSpeak,
  onReplace,
  onRename,
  onEdge,
  onDelStmt,
  onGraphOp,
  onReload,
  onGoal,
  focusFid,
  initialSession,
}) {
  // 「用我的话说」的焦点：{footnote_id, text} | null（P1-2b，决策 #6）
  const [target, setTarget] = useState(null)

  const startReplace = (s) => {
    setTarget({ footnote_id: s.footnote_id, text: s.text })
    // 对话面板在陈述列表下方，滚过去让用户直接开始说
    setTimeout(
      () => document.getElementById('chat-panel')?.scrollIntoView({ behavior: 'smooth', block: 'start' }),
      0
    )
  }

  return (
    <>
      <button className="back" onClick={() => goto('graph')}>← 返回图谱</button>
      <button className="back brain-from-detail" onClick={() => goto('brain', node.title)}>🧠 脑图视图</button>

      <NodeHead
        node={node}
        graph={graph}
        onApprove={onApprove}
        onRename={onRename}
        onNext={(t) => { location.hash = `#/node/${encodeURIComponent(t)}` }}
        onGoal={onGoal}
      />

      <StmtList node={node} graph={graph} onDelStmt={onDelStmt} onReplaceStart={startReplace} focusFid={focusFid} />

      <div id="chat-panel">
        <ChatPanel
          node={node}
          target={target}
          onCancelTarget={() => setTarget(null)}
          onSpeak={onSpeak}
          onReplace={onReplace}
          onRename={onRename}
          onEdge={onEdge}
          onDelStmt={onDelStmt}
          onGraphOp={onGraphOp}
          graph={graph}
          onReload={onReload}
          initialSession={initialSession}
        />
      </div>

      <EdgeList node={node} graph={graph} onEdge={onEdge} />
    </>
  )
}
