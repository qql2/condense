package com.qql2.condense.brain

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 脑图布局（纯函数，不依赖 Android / Compose）。
 *
 * 从 `web-ui/src/views/BrainView.jsx` 的 `neighbors` + `pos` 两个 useMemo 平移。
 * 原样保留它的核心取舍：**固定视口、单圈、装不下就裁，绝不压缩重叠**。
 *
 * 为什么抽成纯函数：布局是整个脑图里唯一"错了会静默难看"的部分（节点叠在一起、
 * 或者被裁掉却不说），而它又完全由数字决定。抽出来就能在 JVM 里用真实数据跑断言，
 * 不用起模拟器截图肉眼比。
 *
 * ── 布局模型（一张图说清）────────────────────────────────────────────
 * ```
 *   ┌──────────────── EDGE_T ────────────────┐
 *   │  jump 行（关联节点，偶数下标）/ 可多行   │
 *   │ ┌──┐                          ┌──┐    │
 *   │ │父│       ┌ 中心带 ┐          │子│    │  ← 左右两列各占半个带
 *   │ │级│       │ CY±62  │          │级│    │
 *   │ │列│       └───────┘          │列│    │
 *   │ └──┘                          └──┘    │
 *   │  jump 行（关联节点，奇数下标）           │
 *   └──────────────── EDGE_B ───────────────┘
 * ```
 * 三段预算互不侵占：顶部让搜索/标题，底部让图例与抽屉把手，中间留给中心带。
 * 谁排不下谁进「未展开 N 个」，图例如实显示——**宁裁不压**。
 */

enum class Bucket { PARENT, CHILD, JUMP }

/** 邻居的一条边信息（一个节点可能有多条边，只保留优先级最高的那条）。 */
data class Neighbor(
    val title: String,
    val bucket: Bucket,
    val kind: String,
    val dir: String,
    val edgeType: String,
)

/** 节点框：折行后的文本、单行截断版（飞行时用）、尺寸。 */
data class Box(
    val lines: List<String>,
    val single: String,
    val w: Float,
    val h: Float,
    val lineHeight: Float,
)

data class Pt(val x: Float, val y: Float)

/** 量文字宽度的能力。Compose 里用 TextMeasurer 实现，测试里用等宽近似。 */
fun interface TextWidth {
    fun width(text: String, center: Boolean): Float
}

/**
 * 一条要画的边。depth=1 时全部从中心辐射；多层时 from 是各自的父节点。
 * `dir` 是这条边相对 to 的方向（出/入），关系标签要按它选词（父话题/子话题 vs 顶层/底层）。
 */
data class BrainEdge(val from: String, val to: String, val type: String, val dir: String = "out")

data class BrainLayout(
    val positions: Map<String, Pt>,
    val boxes: Map<String, Box>,
    val centerBox: Box,
    val cx: Float,
    val cy: Float,
    /** 没画出来的邻居数（配额裁掉的 + 排不下的）。图例要如实说「未展开 N 个」。 */
    val hidden: Int,
    /**
     * 要画的边（S87）。原来绘制层自己从 center 往每个邻居拉线，等于把「星形」写死在
     * 渲染里；多层之后边是树形的（子接父），所以边必须由布局产出。
     * 空表 = 老行为（绘制层退回从中心辐射），保证 depth=1 的路径一行都不用改。
     */
    val edges: List<BrainEdge> = emptyList(),
    /** 每个节点在第几层（S87）：绘制与字号要按层区分。空表 = 全是第 1 层。 */
    val depths: Map<String, Int> = emptyMap(),
)


/* ────────────────────────── CJK 禁则（S11-6） ────────────────────────── */

/**
 * 行首禁则字符：这些不该出现在一行开头（中文排版惯例，也是「看起来像换行错了」的主因）。
 * 只列常见的一批——收尾标点、闭括号、单位符号。
 */
private const val NO_LINE_START = "）】」』》〉〕｝、，。；：！？…·%℃″’”,.;:!?)]}"

/** 行尾禁则字符：开括号不该留在行尾（下一行开头才是它该在的位置）。 */
private const val NO_LINE_END = "（【「『《〈〔｛([{"

/**
 * 把硬折出来的行按禁则挪一个字。**只挪一个字符**，不做重排：
 * 挪完这一行可能超宽 1 个字，但比「标点孤零零挂在下一行开头」好看得多，
 * 而且不会改变行数（行数是布局的输入，改了会连带动位置）。
 */
fun applyCjkBreaks(lines: List<String>): List<String> {
    if (lines.size < 2) return lines
    val out = lines.toMutableList()
    for (i in 1 until out.size) {
        val prev = out[i - 1]
        val cur = out[i]
        if (cur.isEmpty() || prev.isEmpty()) continue
        // ① 行首是收尾标点 → 挪到上一行末尾
        if (cur[0] in NO_LINE_START) {
            out[i - 1] = prev + cur[0]
            out[i] = cur.substring(1)
            continue
        }
        // ② 上一行末尾是开括号 → 挪到本行开头
        if (prev.last() in NO_LINE_END) {
            out[i - 1] = prev.dropLast(1)
            out[i] = prev.last() + cur
        }
    }
    return out.filter { it.isNotEmpty() }.ifEmpty { lines }
}

object BrainConst {
    const val FLIP_MS = 460

    // 三段预算
    const val EDGE_T = 48f // 顶部净空
    const val EDGE_B = 92f // 底部净空（图例 + 把手）
    const val BAND = 62f // 中心带半高
    const val PAD = 10f // jump 行内节点间距
    const val ROW_GAP = 8f // jump 行间距
    const val COL_GAP = 14f // jump 行与列区之间的沟
    const val COL_X = 84f // 左右列的中心 x
    const val ROW_INSET = 66f // jump 行左右留白

    // 每个桶最多显示几个（从尾部淘汰）
    const val MAX_PARENT = 6
    const val MAX_CHILD = 8
    const val MAX_JUMP = 10

    fun maxShow(b: Bucket): Int = when (b) {
        Bucket.PARENT -> MAX_PARENT
        Bucket.CHILD -> MAX_CHILD
        Bucket.JUMP -> MAX_JUMP
    }

    private const val FONT_N = 13f
    private const val FONT_C = 15f
    private const val MAXW_C = 210f

    /**
     * 普通胶囊宽度上限随视口自适应。
     * 390 宽的手机上如果还按 165 排，jump 一行只放得下一个胶囊，高度被 jump 行吃光、
     * 列被裁成 0。**窄屏收窄胶囊换两列/行——宽度换高度。**
     */
    fun capNFor(vw: Float): Float = min(165f, max(118f, floor((vw - 132f) / 2f).toFloat() - 12f))

    /**
     * 标题排版：宽度超了就折行，最多 2 行；2 行仍装不下在第二行内截断加省略号。
     * 中英混排下「按字符数估宽」会错得离谱（"AR 眼镜" vs "ARGlass"），所以必须真量。
     */
    fun fitTitle(
        title: String,
        center: Boolean,
        capN: Float,
        measure: TextWidth,
        /** 缩放档位（S21）：字号已经由调用方缩过，这里缩的是**内边距与行高**。 */
        scale: Float = 1f,
    ): Box {
        // 空标题的节点**必须**有个占位名（S47）。
        // 不兜的话：`measure.width("") == 0` → `0 + padX <= maxW` 成立 →
        // 走单行分支，lines 是 [""]，于是画出一个**只有虚线框、没有一个字**的小胶囊。
        // 用户看到的就是"图上有个空节点"，无从判断它是数据坏了还是渲染坏了。
        val title = title.ifBlank { "（未命名）" }
        val maxW = if (center) MAXW_C * scale else capN
        val padX = (if (center) 34f else 26f) * scale
        val fontH = (if (center) FONT_C else FONT_N)
        val tw = measure.width(title, center)
        if (tw + padX <= maxW) {
            return Box(
                lines = listOf(title),
                single = title,
                w = ceil(tw + padX),
                h = (if (center) 44f else 34f) * scale,
                lineHeight = (if (center) 19f else 16f) * scale,
            )
        }
        val lines = mutableListOf<String>()
        var cur = ""
        // 单个 token 比可用宽度还宽时必须**硬拆**（S89）。
        //
        // tokenize 把连续的西文当成一个 token（不拆单词），所以
        // "Unity XR Interaction Toolkit（XRI）" 是**一个** 150dp 的 token。
        // 折行循环只在 `cur` 非空时才判断超宽，于是这一整条被塞进一行，
        // 横着捅出胶囊、跑到屏幕外——环 1 的框原来 ≥118dp，从来没触发过这个分支。
        val limitW = maxW - padX
        val toks = tokenize(title).flatMap { t ->
            if (measure.width(t, center) <= limitW) {
                listOf(t)
            } else {
                val pieces = mutableListOf<String>()
                var acc = ""
                for (ch in t) {
                    if (acc.isNotEmpty() && measure.width(acc + ch, center) > limitW) {
                        pieces.add(acc)
                        acc = ch.toString()
                    } else {
                        acc += ch
                    }
                }
                if (acc.isNotEmpty()) pieces.add(acc)
                pieces
            }
        }
        var i = 0
        while (i < toks.size) {
            val test = cur + toks[i]
            if (cur.isNotEmpty() && measure.width(test, center) > maxW - padX) {
                lines.add(cur)
                if (lines.size == 3) {
                    // 三行了：把最后一行收进省略号（原文的 "lines.length === 3" 分支）
                    var tail = lines.removeAt(lines.size - 1)
                    val rest = toks.subList(i, toks.size).joinToString("")
                    while (tail.length > 1 && measure.width(tail + rest + "…", center) > maxW - padX) {
                        tail = tail.substring(0, tail.length - 1)
                    }
                    lines.add(tail + "…")
                    cur = ""
                    break
                }
                cur = toks[i]
            } else {
                cur = test
            }
            i++
        }
        if (cur.isNotEmpty()) lines.add(cur)
        // CJK 禁则：上面是按宽度硬折，会把「）」这类收尾标点顶到下一行开头，
        // 或者让「（」留在行尾。真机上看到的「Hand Tracking（手部追踪 / ）」就是这么来的。
        val fixed = applyCjkBreaks(lines)
        lines.clear()
        lines.addAll(fixed)
        // 兜底（S47）：任何情况下都不许出现「有框没字」。
        // 空框在界面上是最难查的一种坏——它既不报错也点不动（命中框宽=内边距），
        // 用户只能看见一个空胶囊。宁可让文字溢出一点，也不能一个字都不画。
        if (lines.isEmpty()) {
            com.qql2.condense.data.Diagnostics.append(
                "空框兜底 title=[$title] toks=${tokenize(title).size} fixed=${fixed.size} " +
                    "maxW=$maxW padX=$padX tw=$tw",
            )
            lines.add(title)
        }
        val lw = lines.maxOfOrNull { measure.width(it, center) } ?: 0f

        // 单行截断版（飞行中的淡影 / 命中测试的近似框用）
        var s = title
        while (s.length > 1 && measure.width(s + "…", center) + padX > maxW) {
            s = s.substring(0, s.length - 1)
        }
        val n = lines.size
        return Box(
            lines = lines,
            single = s + "…",
            w = min(maxW, ceil(lw + padX)),
            h = (if (center) 44f + (n - 1) * 19f else 34f + (n - 1) * 16f) * scale,
            lineHeight = (if (center) 19f else 16f) * scale,
        )
    }

    /**
     * CJK 单字成 token，连续西文/数字成一个 token（单词不被拦腰切）。
     * 与 Web 版正则 `[\u4e00-\u9fff…]|[^…]+` 同语义。
     */
    fun tokenize(t: String): List<String> {
        if (t.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        fun flush() {
            if (sb.isNotEmpty()) {
                out.add(sb.toString())
                sb.clear()
            }
        }
        for (c in t) {
            if (isCjk(c)) {
                flush()
                out.add(c.toString())
            } else {
                sb.append(c)
            }
        }
        flush()
        return out
    }

    private fun isCjk(c: Char): Boolean =
        c in '\u4e00'..'\u9fff' || c in '\u3000'..'\u303f' || c in '\uff00'..'\uffef'
}

/**
 * 一圈邻居：合并出边/入边，按 parent > child > jump 定桶。
 *
 * `from`（来路）被提到所在桶的第一位——所有裁剪都是**从尾部淘汰**的，
 * 所以「排第一」就等于「免疫裁剪」，不用单写豁免逻辑。
 * 来路是用户唯一的回溯锚点，不能被挤掉。
 */
fun buildNeighbors(
    center: String,
    centerEdges: List<Triple<String, String, String>>, // (to, type, dir: "out"/"in")
    known: Set<String>,
): List<Neighbor> {
    val best = LinkedHashMap<String, Neighbor>()
    for ((title, type, dir) in centerEdges) {
        if (title == center || title !in known) continue
        val bucket = classify(type, dir)
        val kind = if (type == "Contradicts") "contradicts" else bucketName(bucket)
        val cur = best[title]
        if (cur == null) {
            best[title] = Neighbor(title, bucket, kind, dir, type)
        } else if (bucket.ordinal < cur.bucket.ordinal) {
            best[title] = Neighbor(title, bucket, kind, dir, type)
        }
    }
    return best.values.toList()
}

/** Child / Base 的方向语义（D25b 修过 Base，Child 漏改过一次——这里照抄现行规则）。 */
fun classify(type: String, dir: String): Bucket = when (type) {
    // Child：我→Y 表示我是 Y 的子项，Y 是父
    // Base：from 建立在 to 之上，to 是底层基础、from 是顶层构建者
    // —— 以基础为中心时，建立在其上的那个才是子级（S83 起线标签写「底层 / 顶层」）
    "Child", "Base" -> if (dir == "out") Bucket.PARENT else Bucket.CHILD
    else -> Bucket.JUMP
}

private fun bucketName(b: Bucket): String = when (b) {
    Bucket.PARENT -> "parent"
    Bucket.CHILD -> "child"
    Bucket.JUMP -> "jump"
}

/**
 * 布局主函数。
 *
 * @param neighbors 已合并好的全部邻居（顺序即优先级，前面的更不容易被裁）
 * @param from 来路节点标题；会被提到所在桶第一位并**不参与目标淡化**（本轮还没目标模式）
 */
@Deprecated(
    "S89 起脑图统一走 layoutVertical（父上/子下/关联左右）。这个带式布局留着只为对照与" +
        "回退，UI 已不再调用；下一轮清理时连同 BrainLayoutTest 一起删。",
)
fun layoutBrain(
    center: String,
    neighbors: List<Neighbor>,
    vw: Float,
    vh: Float,
    measure: TextWidth,
    from: String? = null,
    maxPerBucket: Boolean = true,
    /**
     * 缩放档位（S21）。**不是把画好的图缩小**，而是让这一遍布局用更小的尺寸重排：
     * 胶囊更窄 → 一行多放一个；行更矮 → 上下半带多塞几行。于是「看见更多节点」
     * 是真的多出来，而不是同一批节点被画小。
     */
    scale: Float = 1f,
): BrainLayout {
    val capN = BrainConst.capNFor(vw) * scale
    // 间距跟着一起缩，否则小胶囊之间留出大缝，一行反而少放
    val pad = BrainConst.PAD * scale
    val rowGap = BrainConst.ROW_GAP * scale
    val colGap = BrainConst.COL_GAP * scale
    val band = BrainConst.BAND * scale
    val inset = BrainConst.ROW_INSET * scale
    fun fit(t: String) = BrainConst.fitTitle(t, false, capN, measure, scale)
    val cx = vw / 2f
    val cy = vh / 2f

    // 1) 分桶 + 来路提首位 + 每桶配额（尾部淘汰）
    val byB = neighbors.groupBy { it.bucket }.toMutableMap()
    if (from != null) {
        for (b in Bucket.entries) {
            val arr = byB[b]?.toMutableList() ?: continue
            val k = arr.indexOfFirst { it.title == from }
            if (k > 0) {
                val item = arr.removeAt(k)
                arr.add(0, item)
            }
            byB[b] = arr
        }
    }
    val shown = mutableListOf<Neighbor>()
    for (b in Bucket.entries) {
        val arr = byB[b] ?: continue
        shown.addAll(if (maxPerBucket) arr.take(BrainConst.maxShow(b)) else arr)
    }

    val pos = LinkedHashMap<String, Pt>()
    val boxes = LinkedHashMap<String, Box>()

    val availW = vw - 2f * inset
    data class Row(val titles: List<String>, val h: Float)

    fun measureRows(titles: List<String>): List<Row> {
        val rows = mutableListOf<Row>()
        var cur = mutableListOf<String>()
        var curW = 0f
        for (t in titles) {
            val w = fit(t).w + pad
            if (cur.isNotEmpty() && curW + w > availW) {
                rows.add(Row(cur.toList(), cur.maxOf { fit(it).h }))
                cur = mutableListOf()
                curW = 0f
            }
            cur.add(t)
            curW += w
        }
        if (cur.isNotEmpty()) rows.add(Row(cur.toList(), cur.maxOf { fit(it).h }))
        return rows
    }

    fun placeRow(rows: List<Row>, yTop: Float, fromEnd: Boolean) {
        var y = yTop
        for (r in rows) {
            val totalW = r.titles.sumOf { (fit(it).w + pad).toDouble() }.toFloat() - pad
            var x = if (fromEnd) vw - inset - totalW else inset
            val cyRow = y + r.h / 2f
            for (t in r.titles) {
                val b = fit(t)
                pos[t] = Pt(x + b.w / 2f, cyRow)
                boxes[t] = b
                x += b.w + pad
            }
            y += r.h + rowGap
        }
    }

    fun rowsH(rows: List<Row>): Float =
        if (rows.isEmpty()) 0f else rows.sumOf { (it.h + rowGap).toDouble() }.toFloat() - rowGap

    /** 按行裁剪到预算内：整行保留/整行丢弃（半行会把字压扁）。 */
    fun cutRows(rows: List<Row>, budget: Float): List<Row> {
        val out = mutableListOf<Row>()
        var s = 0f
        for (r in rows) {
            val need = s + r.h + if (out.isNotEmpty()) rowGap else 0f
            if (need > budget) break
            s = need
            out.add(r)
        }
        return out
    }

    /** 半带高度装不下 titles 时裁到能放下的个数（宁裁不压）。 */
    fun fitCount(titles: List<String>, a: Float, b: Float): Int {
        val avail = max(0f, b - a)
        var s = 0f
        var n = 0
        for (t in titles) {
            val h = fit(t).h
            val need = s + h + if (n > 0) 6f else 0f
            if (need > avail) break
            s = need
            n++
        }
        return max(0, n)
    }

    /** 列在半带里的竖直需求（给 jump 行算预算用，6px 沟与 fitCount 一致）。 */
    fun colNeed(titles: List<String>, up: Boolean): Float {
        val upN = ceil(titles.size / 2.0).toInt()
        val its = if (up) titles.take(upN) else titles.drop(upN)
        if (its.isEmpty()) return 0f
        return its.sumOf { fit(it).h.toDouble() }.toFloat() + (its.size - 1) * 6f
    }

    /** 左右列：各自切成上下两半，填进中心带之外；装不下的裁尾。 */
    fun col(titles: List<String>, x: Float, y0: Float, y1: Float) {
        val upN = ceil(titles.size / 2.0).toInt()
        var upL = titles.take(upN)
        var downL = titles.drop(upN)
        upL = upL.take(fitCount(upL, y0, cy - band))
        downL = downL.take(fitCount(downL, cy + band, y1))

        fun place(its: List<String>, a: Float, b: Float, anchorBottom: Boolean) {
            if (its.isEmpty()) return
            val hs = its.map { fit(it).h }
            val sum = hs.sum()
            val gap = if (its.size > 1) max(6f, (b - a - sum) / (its.size - 1)) else 0f
            if (anchorBottom) {
                // 上半带贴着中心带上沿往上排：节点少时不至于飘到顶部净空里
                var y = b
                for (i in its.indices.reversed()) {
                    y -= hs[i]
                    pos[its[i]] = Pt(x, y + hs[i] / 2f)
                    boxes[its[i]] = fit(its[i])
                    y -= gap
                }
                return
            }
            var y = a
            for (i in its.indices) {
                pos[its[i]] = Pt(x, y + hs[i] / 2f)
                boxes[its[i]] = fit(its[i])
                y += hs[i] + gap
            }
        }
        place(upL, y0, cy - band, true)
        place(downL, cy + band, y1, false)
    }

    // 2) jump 行：按奇偶分成上下两组（视觉上围着中心散开，而不是全挤一边）
    val upJ = mutableListOf<String>()
    val downJ = mutableListOf<String>()
    shown.filter { it.bucket == Bucket.JUMP }.forEachIndexed { i, n ->
        if (i % 2 == 0) upJ.add(n.title) else downJ.add(n.title)
    }
    val upRowsAll = measureRows(upJ)
    val downRowsAll = measureRows(downJ)
    val pTitles = shown.filter { it.bucket == Bucket.PARENT }.map { it.title }
    val cTitles = shown.filter { it.bucket == Bucket.CHILD }.map { it.title }

    val upBudget = max(0f, cy - band - BrainConst.EDGE_T)
    val dnBudget = max(0f, vh - BrainConst.EDGE_B - (cy + band))

    /** jump 行配额：至少半带一半（关联要看得到），列需求小时可以多吃；不超过自己的预算。 */
    fun jumpBudget(budget: Float, need: Float): Float =
        if (need > 0f) max(floor(budget / 2f), min(budget, budget - need - colGap)) else budget

    val upRows = cutRows(upRowsAll, jumpBudget(upBudget, max(colNeed(pTitles, true), colNeed(cTitles, true))))
    val downRows = cutRows(downRowsAll, jumpBudget(dnBudget, max(colNeed(pTitles, false), colNeed(cTitles, false))))
    val upH = rowsH(upRows)
    val downH = rowsH(downRows)

    placeRow(upRows, BrainConst.EDGE_T, false)
    placeRow(downRows, vh - BrainConst.EDGE_B - downH, true)

    val colTop = if (upH > 0f) BrainConst.EDGE_T + upH + colGap else BrainConst.EDGE_T
    val colBottom = if (downH > 0f) vh - BrainConst.EDGE_B - downH - colGap else vh - BrainConst.EDGE_B
    col(pTitles, BrainConst.COL_X, colTop, colBottom)
    col(cTitles, vw - BrainConst.COL_X, colTop, colBottom)

    return BrainLayout(
        positions = pos,
        boxes = boxes,
        centerBox = BrainConst.fitTitle(center, true, capN, measure, scale),
        cx = cx,
        cy = cy,
        hidden = neighbors.size - pos.size,
        edges = neighbors.filter { pos.containsKey(it.title) }.map {
            BrainEdge(center, it.title, it.edgeType, it.dir)
        },
        depths = pos.keys.associateWith { 1 },
    )
}
