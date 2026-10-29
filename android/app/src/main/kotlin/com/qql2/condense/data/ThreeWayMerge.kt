package com.qql2.condense.data

/**
 * 三方合并：基线 + 我这边 + 对方（同步工具造的冲突副本）。
 *
 * 为什么需要基线：Syncthing / 微力只给**两个版本**，不告诉你「各自改了什么」。
 * 没有基线，"这条陈述变了" 就无法区分「我改的」和「对方改的」，只能二选一。
 *
 * 为什么能做得比文本合并好：节点是**结构化**的。`status`、每条陈述的复习排期
 * （`srs_stmt.<id>`）、每条边各自独立，所以「手机认可了节点 + 电脑复习了其中一条」
 * 根本不是冲突，两个字段各归各的。文件级比对会把这类全判成冲突，条目级只剩
 * 「两边动了同一条陈述」这一种真冲突。
 *
 * 判断规则对每个字段都是同一套三路逻辑：
 *
 * | 我方 | 对方 | 结果 |
 * |---|---|---|
 * | 没动 | 没动 | 保留 |
 * | 改了 | 没动 | 用我的 |
 * | 没动 | 改了 | 用对方的 |
 * | 都改了且相同 | | 保留（不算冲突） |
 * | 都改了且不同 | | **冲突**，摆给人看 |
 */
object ThreeWayMerge {

    /**
     * 合并。返回的节点可以直接 `writeNode` 落盘；`conflicts` 非空说明有需要人裁决的地方，
     * 此时 [MergeResult.merged] 里放的是「按我方优先」的临时结果——**不要直接写盘**，
     * 先让人选。
     *
     * [preferTheirs] 是「人对每处冲突的裁决」：返回 true 表示这一处用对方的版本。
     * 为什么做成参数而不是事后打补丁：合并的每一步（标量 / 增删 / 改值）都有「该取哪边」
     * 的分岔，事后去 merged 上改值要重新处理「一边删了」的情形，比在这里一次判清更绕。
     * 界面上逐条选完再调一次 `merge`，拿到的是和裁决完全一致的节点。
     */
    fun merge(
        base: CondenseNode,
        mine: CondenseNode,
        theirs: CondenseNode,
        preferTheirs: (MergeConflict) -> Boolean = { false },
    ): MergeResult {
        val conflicts = mutableListOf<MergeConflict>()
        val notes = mutableListOf<String>()

        val title = mergeScalar("标题", base.title, mine.title, theirs.title, preferTheirs, conflicts)
            ?: mine.title

        // 认可程度是**有序**的（候选 < 正式 < 你的），所以「一边正式一边你的」不该算冲突：
        // 取更高的那个就是正确答案，问人只会让人烦。这是唯一一条业务规则压过严格三路的地方。
        val status = maxStatus(base.status, mine.status, theirs.status)
        // 只有「结果不是我这边的」才需要说一声——是我这边的话我本来就知道
        if (status != mine.status) {
            notes += "认可程度取了更高的「${status.wire}」（对方那一版更高）"
        }

        // 节点级 srs：D19 之后细颗粒是唯一调度，这个字段基本不用了。严格三路，不特殊处理。
        val srs = if (mine.srs == theirs.srs) mine.srs
        else if (mine.srs == base.srs) theirs.srs
        else if (theirs.srs == base.srs) mine.srs
        else {
            val c = MergeConflict.Item("节点级复习排期", "srs", mine.srs.toString(), theirs.srs.toString())
            conflicts += c
            if (preferTheirs(c)) theirs.srs else mine.srs
        }

        // 复习排期：两边都给同一张卡评过分时，取**进度更靠前**的那次（reps 大的）。
        // 复习是单调推进的动作，「复习了两次」比「复习了一次」信息量更大，不算冲突。
        val srsStmt = mergeMap(
            base.srsStmt, mine.srsStmt, theirs.srsStmt, "复习排期", conflicts, preferTheirs,
            render = { "复习过 ${it.reps.toInt()} 次 · 下次 ${it.due ?: "未排"}" },
        ) { m, t ->
            if (m.reps >= t.reps) m else t
        }
        val srsEdge = mergeMap(
            base.srsEdge, mine.srsEdge, theirs.srsEdge, "边复习排期", conflicts, preferTheirs,
            render = { "复习过 ${it.reps.toInt()} 次 · 下次 ${it.due ?: "未排"}" },
        ) { m, t ->
            if (m.reps >= t.reps) m else t
        }

        // 边：键是 (type, to) —— 同一个类型指向同一个节点，业务上就是同一条边。
        // 两边都改了同一条边时按字段合：说明取有内容的，认可状态取更高的。
        val edgesByKey = { n: CondenseNode -> n.edges.associateBy { "${it.type}|${it.to}" } }
        val edges = mergeMap(
            edgesByKey(base), edgesByKey(mine), edgesByKey(theirs), "关系", conflicts, preferTheirs,
            render = { "${it.type} → ${it.to}（${it.status}）${if (it.noteText.isNotBlank()) "：" + it.noteText else ""}" },
        ) { m, t ->
            val note = if (m.noteText.isNotBlank()) m.noteText else t.noteText
            val noteId = if (m.noteText.isNotBlank()) m.noteId else t.noteId
            Edge(
                type = m.type,
                to = m.to,
                status = maxEdgeStatus(m.status, t.status),
                noteId = noteId,
                noteText = note,
            )
        }.values.toList()

        // 陈述：键是脚注 id（具名脚注是稳定标识，序号会漂）。
        // 同一条陈述两边改了不同内容 —— **这是唯一剩下的真冲突**，必须问人。
        val stByKey = { n: CondenseNode -> n.statements.associateBy { it.footnoteId } }
        val statements = mergeMap(
            stByKey(base), stByKey(mine), stByKey(theirs), "陈述", conflicts, preferTheirs,
            render = { it.text },
        ) { m, t ->
            if (m.text == t.text) m else null // null → 记为冲突，按裁决取一边
        }

        val footnotes = mergeFootnotes(mine, theirs, statements.values.toList(), edges)

        val aliases = (mine.aliases + theirs.aliases).distinct()
        val built = (mine.built + theirs.built).distinct()

        return MergeResult(
            merged = CondenseNode(
                title = title,
                status = status,
                aliases = aliases,
                srs = srs,
                srsStmt = srsStmt,
                srsEdge = srsEdge,
                edges = edges,
                built = built,
                statements = statements.values.toList(),
                footnotes = footnotes,
            ),
            conflicts = conflicts,
            notes = notes,
        )
    }

    /* ────────────────── 内部 ────────────────── */

    private fun mergeScalar(
        field: String,
        base: String,
        mine: String,
        theirs: String,
        preferTheirs: (MergeConflict) -> Boolean,
        conflicts: MutableList<MergeConflict>,
    ): String? = when {
        mine == theirs -> mine
        mine == base -> theirs
        theirs == base -> mine
        else -> {
            val c = MergeConflict.Scalar(field, base, mine, theirs)
            conflicts += c
            if (preferTheirs(c)) theirs else mine
        }
    }

    /**
     * 通用的按键三路合并。
     *
     * `onBothChanged` 在「两边都改了这个键」时被调用，返回合并结果；
     * 返回 `null` 表示没法自动合（真冲突），此时记一条冲突、按裁决取一边。
     */
    private fun <V> mergeMap(
        base: Map<String, V>,
        mine: Map<String, V>,
        theirs: Map<String, V>,
        field: String,
        conflicts: MutableList<MergeConflict>,
        preferTheirs: (MergeConflict) -> Boolean,
        /**
         * 冲突要给人看的那段文字。**不能用默认的 `toString()`**：`Statement(text=…,
         * footnoteId=…)` 这种是调试信息，界面上照抄出来人根本读不懂「哪一版是我想留的」。
         */
        render: (V) -> String,
        onBothChanged: (mine: V, theirs: V) -> V?,
    ): Map<String, V> {
        val out = LinkedHashMap<String, V>()
        // 键集合按 mine → theirs → base 的顺序，保证输出顺序稳定（写回时行序不会乱跳）
        val keys = LinkedHashSet<String>().apply {
            addAll(mine.keys)
            addAll(theirs.keys)
            addAll(base.keys)
        }
        for (k in keys) {
            val b = base[k]
            val m = mine[k]
            val t = theirs[k]
            when {
                m == t -> if (m != null) out[k] = m
                m == b -> if (t != null) out[k] = t // 只有对方改
                t == b -> if (m != null) out[k] = m // 只有我改
                m == null || t == null -> {
                    // 一边删、一边改：删掉会丢对方的改动，留着会无视我的删除。只能问人。
                    val c = MergeConflict.Item(field, k, m?.let(render), t?.let(render))
                    conflicts += c
                    val pick = if (preferTheirs(c)) t else m
                    if (pick != null) out[k] = pick
                }
                else -> {
                    val merged = onBothChanged(m, t)
                    if (merged != null) {
                        out[k] = merged
                    } else {
                        val c = MergeConflict.Item(field, k, render(m), render(t))
                        conflicts += c
                        out[k] = if (preferTheirs(c)) t else m
                    }
                }
            }
        }
        return out
    }

    /**
     * 脚注按「合并后的陈述」重建。
     *
     * 为什么不能直接合并脚注列表：陈述和脚注是一对一绑定的。陈述用了我方版本、
     * 脚注取了对方版本，就会出现「正文说的是 A、引文是 B」。所以脚注跟着陈述走。
     *
     * 另外两条：
     * - **边的 noteId 也要有脚注**，否则那条边指向一个不存在的说明；
     * - **history 取并集**：两边各自改过一次就都留着，历史只能累加不能丢。
     */
    private fun mergeFootnotes(
        mine: CondenseNode,
        theirs: CondenseNode,
        statements: List<Statement>,
        edges: List<Edge>,
    ): List<Footnote> {
        val mineFn = mine.footnotes.associateBy { it.id }
        val theirsFn = theirs.footnotes.associateBy { it.id }
        val needed = LinkedHashSet<String>().apply {
            statements.forEach { add(it.footnoteId) }
            edges.forEach { if (it.noteId.isNotBlank()) add(it.noteId) }
        }
        return needed.mapNotNull { id ->
            val m = mineFn[id]
            val t = theirsFn[id]
            when {
                m == null -> t
                t == null -> m
                // 正文/引文以我方为准（陈述也是我方优先），历史两边都留
                else -> m.copy(history = (m.history + t.history).distinct())
            }
        }
    }

    private fun maxStatus(a: NodeStatus, b: NodeStatus, c: NodeStatus): NodeStatus =
        listOf(a, b, c).maxByOrNull { statusRank(it) } ?: a

    /** 认可程度的序：候选 < 正式 < 你的 <b>（未知值排最低，不会压过已知状态）。 */
    private fun statusRank(s: NodeStatus): Int = when (s) {
        NodeStatus.YOURS -> 3
        NodeStatus.FORMAL -> 2
        NodeStatus.CANDIDATE -> 1
        else -> 0
    }

    private fun maxEdgeStatus(a: String, b: String): String =
        if (edgeStatusRank(a) >= edgeStatusRank(b)) a else b

    private fun edgeStatusRank(s: String): Int = when (s) {
        "你的" -> 3
        "正式" -> 2
        "候选" -> 1
        else -> 0
    }
}

/** 人需要裁决的一处冲突。 */
sealed interface MergeConflict {
    val field: String

    /**
     * 这处冲突的稳定标识（`scalar:标题` / `item:陈述:s1`）。
     *
     * 界面靠它记住「这一处选了用对方的」，然后回传给 [ThreeWayMerge.merge] 的
     * `preferTheirs`。**不能用下标**：列表顺序会随合并过程变，用下标记选择会错位——
     * 人点的是「第二条用对方」，结果作用到第三条上。
     *
     * 做成函数而不是 `val id get()`：**在属性的 getter 里 `field` 是 Kotlin 的隐式
     * backing field 关键字**，写 `"scalar:$field"` 会被解析成「引用一个不存在的
     * backing field」而不是本类的 `field` 属性，编译器报的是 "Property must be
     * initialized"。普通方法里没有这个歧义。
     */
    fun id(): String

    /** 标量字段（标题这种）两边都改了且不同。 */
    data class Scalar(
        override val field: String,
        val base: String,
        val mine: String,
        val theirs: String,
    ) : MergeConflict {
        override fun id(): String = "scalar:$field"
    }

    /** 条目级（一条陈述 / 一条边 / 一张卡的排期）。null 表示那一侧把它删了。 */
    data class Item(
        override val field: String,
        val key: String,
        val mine: String?,
        val theirs: String?,
    ) : MergeConflict {
        override fun id(): String = "item:$field:$key"
    }
}

/**
 * 合并结果。
 *
 * `merged` 即使有冲突也是可用的（冲突处按我方优先），但**有冲突时不要直接写盘**——
 * 那是「替用户做了决定」，而他可能正想保留对方那一版。
 */
data class MergeResult(
    val merged: CondenseNode,
    val conflicts: List<MergeConflict>,
    /** 自动处理掉的、值得说一声的地方（如「认可程度取了更高的正式」） */
    val notes: List<String>,
) {
    val clean: Boolean get() = conflicts.isEmpty()
}
