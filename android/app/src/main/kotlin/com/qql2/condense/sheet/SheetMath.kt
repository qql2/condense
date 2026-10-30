package com.qql2.condense.sheet

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 底部抽屉的档位与手势判据（纯函数）。
 *
 * 从 `web-ui/src/lib/sheet.js` 平移。这里是整个 App 里最"有脾气"的一段算术：
 * 每一个常数都是用户连着三轮说「感受不出快慢 / 很割裂」之后量出来的，
 * 所以**一个字都不改**，只换语言。
 *
 * ── 三条从踩坑里得来的纪律 ──
 *
 * 1. **拖动期间只跟手，判据只在松手时跑**。v0.9.23 把判据写在 touchmove 里
 *    （超 28px 立刻换档），结果是抽屉瞬间跳档、手指没有反馈、也没法反悔。
 * 2. **一次手势只走一档**。跨档会跳过中间态（focus 一甩到底丢 browse），
 *    而「换档」与「收起」的行程必须相等，否则会出现
 *    「browse 下拉 48px 降档、peek 下拉 48px 不收」——同方向同位移不同结果。
 * 3. **向下收起看「下探深度」而不是总位移**。从 browse 拖到 peek 高度总位移 388px，
 *    但下探是 0；按总位移算会「一拖到 peek 就关掉」。
 */
enum class Snap { PEEK, BROWSE, FOCUS }

data class SheetHeights(val peek: Float, val browse: Float, val focus: Float) {
    operator fun get(s: Snap): Float = when (s) {
        Snap.PEEK -> peek
        Snap.BROWSE -> browse
        Snap.FOCUS -> focus
    }
}

object SheetMath {

    /** 手抖线，也是「甩一下」的下限：8px≈1.2mm，几乎只是抖一下。 */
    const val FLOOR = 8f

    /** 投影起算速度（0.08px/ms = 80px/s）。低于它完全不投影，免得手抖被当速度。 */
    const val V0 = 0.08f

    /** 速度换算成等效行程的时长（ms）。 */
    const val PROJ = 260f

    /** 速度钳制：再快也不把阈值压成负数。 */
    const val VMAX = 3.0f

    /**
     * 停住松手时换档要走的行程（110px ≈ 17mm）。
     *
     * **必须与 CLOSE_BASE 相等**：只加长收起就会出现
     * 「browse 下拉 48px 降档、peek 下拉 48px 不收」——同方向同位移不同结果，本身就是割裂。
     */
    const val STEP_BASE = 110f
    const val CLOSE_BASE = STEP_BASE

    /** 反向速度只算 15%：真实手指抬手前常有 1~3px 回收，归零会让快甩读成慢拖。 */
    private const val REV_DAMP = 0.15f

    /**
     * 三档高度。
     *
     * peek：只够看见标题 + 状态 + 一两句陈述。30vh 实测内容区只剩 100px
     * （头 + tabs 就吃掉 150px），读起来像坏掉的窗口；34vh 给到 ~135px，正好三行。
     * 320 小屏上 mini 头会折两行，用 240 兜底（实测 218 时内容区只剩 65px）。
     */
    fun heights(vh: Float, topbarH: Float): SheetHeights {
        val v = max(320f, (if (vh <= 0f) 800f else vh).roundToInt().toFloat())
        val top = max(0f, (if (topbarH <= 0f) 0f else topbarH).roundToInt().toFloat())
        return SheetHeights(
            peek = max(240f, (v * 0.34f).roundToInt().toFloat()),
            browse = (v * 0.8f).roundToInt().toFloat(),
            focus = max(240f, v - top),
        )
    }

    /**
     * 拖动 → 高度。手指位移直接映射成像素，夹在 [120, focus]。
     *
     * 下限留 120，让用户能把抽屉拖得很低、再由松手判据决定关不关——
     * **拖动中不提前消失**，否则想反悔的时候抽屉已经没了。
     */
    fun dragHeight(h0: Float, dy: Float, h: SheetHeights): Float =
        min(h.focus, max(120f, h0 + dy))

    /** 松手后「还会滑多远」的等效行程：超过 V0 的部分乘以投影时长。 */
    fun inertia(v: Float, proj: Float = PROJ): Float =
        min(max(abs(v) - V0, 0f), VMAX) * proj

    /** 给定「没有速度时需要的行程」，按松手速度折算。速度越快，需要的行程越短。 */
    fun needTravel(base: Float, v: Float, proj: Float = PROJ): Float =
        max(FLOOR, base - inertia(v, proj))

    /** 速度与位移方向一致 → 全额；反向 → 只算 15%。 */
    fun along(v: Float, d: Float): Float {
        val mag = abs(v)
        return if ((v > 0f) == (d > 0f)) mag else mag * REV_DAMP
    }

    /**
     * 松手落档。`dy` / `vy` 都是**向上为正**（与手指移动方向一致）。
     * 返回 null = 收起。
     *
     * 竖向只有这一条判据：内容区推、抓握条拖、单行头拖，全部走这里。
     * 要回答的问题只有一个——**这次位移够不够一格**。
     * 够就动一格，不够就回弹。
     */
    /**
     * 内容区下拉的两种行程**比把手长**（S11）。
     *
     * 理由不是手感偏好，是误触概率：把手只有 28dp，手指落在那里本身就是一个「我要动抽屉」
     * 的声明；而内容区占了整块屏幕，用户十次里有八次是想滚列表，只是恰好划到头。
     * 用同一个阈值，等于让「滚到顶继续划」和「我想收起抽屉」共用判据——前者必然误伤。
     */
    const val CONTENT_STEP_BASE = 150f
    const val CONTENT_CLOSE_BASE = 220f

    fun resolveDrag(
        snap: Snap,
        dy: Float,
        vy: Float,
        h: Float?,
        hs: SheetHeights,
        stepBase: Float = STEP_BASE,
        closeBase: Float = CLOSE_BASE,
    ): Snap? {
        val i = snap.ordinal
        val mag = abs(dy)

        // 位移不到手抖线 → 什么也不算。速度在这里不救场：
        // 一次真正的「甩」手指起码走十几像素，只走 5px 的是 tap
        // （tap 的 3~5px 抖动配上抖动的速度，会把点击读成翻页）。
        if (mag < FLOOR) return snap

        val up = dy > 0f
        val speed = along(vy, dy)

        if (up) {
            // 往上：focus 再往上什么都不做（上滑的语义是「还想看更大」，不是「想关掉」）
            if (snap == Snap.FOCUS) return snap
            return if (mag >= needTravel(stepBase, speed)) Snap.entries[i + 1] else snap
        }

        // 往下：先判「是不是已经越过 peek 很深了」。这一条既是 peek 的收起判据，
        // 也兜住「从 browse 一路拖到最底」。
        val droop = if (snap == Snap.PEEK) mag else if (h != null) hs.peek - h else 0f
        if (droop >= needTravel(closeBase, speed)) return null
        if (snap == Snap.PEEK) return snap // 再往下但不够 → 回弹

        return if (mag >= needTravel(stepBase, speed)) Snap.entries[i - 1] else snap
    }
}
