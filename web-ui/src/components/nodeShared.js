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

// 脚注 id 的短形：`arfoundation的xxx组件-s2` → `[s2]`。
// 只在**展示**时用（节点内部 sN 就是唯一编号），落盘/请求仍用完整 id。
export const shortFid = (id) => '[' + String(id || '').split('-').pop() + ']'

// 构建链 src 里的多来源指针：`并入 [^slug-s1]、[^slug-s3]` → `[^s1]、[^s3]`。
// 同样是展示用——完整 id 留在 md 里，溯源不靠肉眼。
export const shortSrc = (src) => (src || '').replace(/\[\^[^\]]*-(s\d+)\]/g, '[^$1]')

// 边的读法 / 类型标签：`源 —label→ 目标` 要能读成一句人话（A —基于→ B）。
// 类型下拉、ChatPanel 的「加一条关系」也用这张表。
// **不要**拿它当脑图的入边线标签：线标签说的是「对面那个节点是什么」，不是这条边叫什么。
export const EDGE_LABEL = {
  Base: '基于', Child: '子话题', Use: '用到', Mention: '提及', Contradicts: '矛盾',
}
// 脑图**出边**线标签（S81）：描述「对面节点」相对中心的身份，两个方向必须是同构词对。
// Base 语义是「A 建立在 B 之上」：中心是源（dir=out，对面=目标 B）→ B 是底层基础。
// 旧的「基座 / 基于」一个名词一个动词，且「基于」没有主语，最易读成「中心基于对面」
// ——上下正好说反。现在与 Android 的 Relations.edgeLabel 用同一对词。
// 2026-10-24 自查更正：初版把 dir 条件写反了，导致左区叫子话题、右区叫父话题。
export const EDGE_LABEL_REV = {
  Base: '底层', Child: '父话题', Use: '被用到', Mention: '被提及', Contradicts: '矛盾',
}
// 脑图**入边**线标签：中心是目标（dir=in，对面=源 A）→ A 是顶层构建者。
// 单独一张表，不与 EDGE_LABEL 合并——合并了浮层就会变成「A —顶层→ B」，读不通。
export const EDGE_LABEL_IN = {
  ...EDGE_LABEL,
  Base: '顶层',
}
// 中性类型名（与 Android 的 Relations.edgeTypeName 逐项对齐，S81）：只说「这是哪一类关系」，
// 不带方向。类型下拉 / 图例 / 只读类型徽章用这张；浮层读法和 AI 动作描述仍用 EDGE_LABEL。
// S83 起方向标签定稿「底层 / 顶层」（绝对端点，不再用「上下层」这种相对位置词）；
// 「基础」这层语义仍由这里的「基础依赖」补回，中性名没动。
export const EDGE_TYPE_NAME = {
  Base: '基础依赖', Child: '层级', Use: '使用', Mention: '提及', Contradicts: '矛盾',
}
// P1-5 结构编辑：边类型下拉（与后端 writeback::EDGE_TYPES 对齐）
export const EDGE_TYPES = ['Base', 'Child', 'Use', 'Mention', 'Contradicts']

// 构建记录的 via → 人话。用户的动作不止「口述」一种，改名/改边都得说清楚是谁干的
export const VIA_LABEL = {
  speak: '口述录入',
  absorb: '口述去重（并入旧陈述）',
  reflow: '外部讨论回流',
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


/* 目标档位的人话（D27 权重 3/2/1）。放这里而不是 GoalsPanel：
 * 现在有三处要用它（复习卡 / 节点头 / GoalsPanel 自己），而 GoalsPanel 是组件，
 * 从组件模块 import 常量属于借道——nodeShared 本来就是「两处共享」的模块。 */
export const LEVEL_LABEL = { 3: '核心', 2: '相关', 1: '了解' }

/* 活跃目标 + 它的权重表（Map<title, weight>）。没有激活目标 → null。
 * 三处消费：脑图滤镜、复习过滤、节点头的「在不在目标里」。
 * 判据只有一份，避免「脑图认为在目标里、抽屉认为不在」这种分裂。 */
export function activeGoal(graph) {
  const g = graph?.goals
  if (!g?.active) return null
  const goal = (g.goals || []).find((x) => x.id === g.active)
  if (!goal) return null
  return { goal, weights: new Map(Object.entries(goal.nodes || {})) }
}

/* 「下一个待处理」= 下一个候选节点（2026-10-25 修：原来两处裸 find 完全不看目标）。
 *
 * 判据是**排序**而不是**过滤**：目标内优先，目标内清完才轮到目标外。
 * 不过滤的理由——过滤掉目标外，用户就再也没法用这个按钮清全库了；
 * 不排序的理由就是这次 bug——519 个候选里目标外占 241 个，数组顺序第一个候选
 * 根本不在目标里，于是「下一个」几乎必然跳到淡化区。
 *
 * 目标集合从 graph.goals 自己算，所以 NodeDetail 和脑图抽屉自动一致，
 * 不用各传一遍 prop（少一个漏传的机会，v0.9.20 的 onDelStmt 就是这么漏的）。
 *
 * 返回 goalLeft / allLeft 给按钮文案用：跨越边界这件事必须说出来，
 * 悄悄跳到目标外和 bug 本身是同一个性质。
 */
export function nextPendingNode(graph, excludeTitle) {
  const activeId = graph?.goals?.active
  const goal = activeId ? (graph?.goals?.goals || []).find((g) => g.id === activeId) : null
  const goalSet = new Set(Object.keys(goal?.nodes || {}))
  const cand = (graph?.nodes || []).filter(
    (n) => n.status === '候选' && n.title !== excludeTitle,
  )
  const inGoal = goalSet.size ? cand.filter((n) => goalSet.has(n.title)) : []
  return {
    next: inGoal[0] || cand[0] || null,
    inGoal: inGoal.length > 0,
    goalLeft: inGoal.length,
    allLeft: cand.length,
    goalTitle: goal?.title || '',
  }
}

/* 成功提示停留多久（v0.9.39）。
 *
 * 为什么成功要自己消失、错误不用：成功是「知道了」的信息，它已经完成使命还占着
 * 屏幕，就是在逼用户多点一次 ×；错误是「要处理」的信息，用户可能需要对照着看、
 * 抄下来说给谁听，所以常驻 + 手动关。两种默认方向相反是有意的。
 *
 * 3.2s：够读完最长的一句「已认可「XXX」→ 正式（连带 5 条边）」，
 * 又短到不打断下一步操作。 */
export const MSG_OK_MS = 3200
