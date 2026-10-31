package com.qql2.condense.data

/**
 * 合并相关的**类型契约**（S12-6）。
 *
 * 算法已经搬进内核（`core/src/merge.rs`），这里只留类型：界面靠 `MergeConflict.id()`
 * 记住「这一处选了用对方的」，靠 `MergeResult` 渲染差异预览。类型留在前端、算法在内核，
 * 是因为类型是**界面与数据的约定**，而怎么算只有一份。
 */

/** 人需要裁决的一处冲突。 */
sealed interface MergeConflict {
    val field: String

    /**
     * 这处冲突的稳定标识（`scalar:标题` / `item:陈述:s1`）。
     *
     * 界面靠它记住「这一处选了用对方的」，再回传给内核的 apply。**不能用下标**：
     * 列表顺序会随合并过程变，用下标记选择会错位——人点的是「第二条用对方」，
     * 结果作用到第三条上。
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
