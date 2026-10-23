/* 节点详情共享常量/工具——NodeDetail 与脑图详情抽屉共用（D26 组件抽包） */

export const KIND_META = {
  ai_written: { label: 'AI 新加', cls: 'k-written' },
  ai_inferred: { label: 'AI 推断 ⚠', cls: 'k-inferred' },
  user: { label: '已认可', cls: 'k-user' },
  fused: { label: '融合', cls: 'k-fused' },
}

/* P1-2b：替换成功后告诉用户旧版是什么（旧段进历史，kind 留痕） */
export const OLD_KIND_LABEL = {
  ai_written: 'AI 有据的旧版',
  ai_inferred: 'AI 推断的旧版',
  user: '你的旧版',
}

export const fmtTime = (t) => (t || '').replace('T', ' ')

export const EDGE_LABEL = {
  Base: '基于', Child: '子话题', Use: '用到', Mention: '提及', Contradicts: '矛盾',
}
// P1-5 结构编辑：边类型下拉（与后端 writeback::EDGE_TYPES 对齐）
export const EDGE_TYPES = ['Base', 'Child', 'Use', 'Mention', 'Contradicts']

// 构建记录的 via → 人话。用户的动作不止「口述」一种，改名/改边都得说清楚是谁干的
export const VIA_LABEL = {
  speak: '口述录入',
  replace: '替换陈述',
  merge: '融合陈述',
  rename: '改名',
  add_edge: '加关系',
  remove_edge: '删关系',
  edit_edge: '改关系',
  extract: 'AI 提取',
  delete_stmt: '删陈述',
  move_stmt: '挪陈述',
  split_stmt: '拆陈述',
  create_node: '建节点',
  delete_node: '删节点',
  delete_node_cascade: '删节点连带清边',
}

/* D20 融合历史：从 built.src「融合自『节点』[^id]：原句、…」解析来源指针
 * （第 3 组 = 原句快照——执行融合删掉旧条后 graph 查不到，快照兜底） */
export const parseMergeRefs = (src) => {
  const out = []
  const re = /『(.+?)』\[\^(.+?)\](?:[：:](.*?)(?=、『|$))?/g
  let m
  while ((m = re.exec(src || '')) !== null) out.push({ node: m[1], fid: m[2], text: (m[3] || '').trim() || null })
  return out
}

