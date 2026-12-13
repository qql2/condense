package com.qql2.condense.data

import android.content.Context
import com.qql2.condense.brain.BrainZoom
import com.qql2.condense.chat.ChunkLimits
import com.qql2.condense.chat.TextChunker
import com.qql2.condense.ui.AnimSpeed

/**
 * 本机偏好（不是知识库的一部分，**不参与同步**）。
 *
 * 只放「打开 App 时应该恢复成什么样」这件事：
 *  - 上次停在哪个 Tab、脑图看的是哪个节点 —— 关掉再打开不该回到别的地方；
 *  - 外观（跟随系统 / 浅色 / 深色）；
 *  - 调试模式开关 —— 决定「手感」这类开发者页面要不要出现在 Tab 里。
 *
 * 为什么用 SharedPreferences 而不是 DataStore：这里全是几个标量、同步读一次就够，
 * 引入 DataStore 的协程与序列化成本换不来任何东西。而且**启动首帧就要读**，
 * 异步读会先画一帧默认状态再跳，反而更难看。
 *
 * 为什么不放在 `nodes/` 或知识库里：它是「这台手机的界面偏好」，
 * 电脑和手机的看法可以不同（比如手机上深色、电脑上浅色），同步过去只会打架。
 */
object AppPrefs {

    private const val FILE = "condense_app"

    private const val K_SCREEN = "last_screen"
    private const val K_CENTER = "last_center"
    private const val K_THEME = "theme_mode"
    private const val K_DEBUG = "debug_mode"
    private const val K_REVIEW_GOAL = "review_goal"
    private const val K_LIBRARY = "library_path"
    private const val K_BRAIN_LAYERS = "brain_layers"
    private const val K_BRAIN_ZOOM = "brain_zoom"
    private const val K_ANIM_SPEED = "anim_speed"
    private const val K_EXIT_CONFIRM = "exit_confirm"
    private const val K_PRICE_IN = "price_in"
    private const val K_PRICE_OUT = "price_out"
    private const val K_REVIEW_ORDER = "review_order"
    private const val K_HANDEDNESS = "handedness"
    private const val K_FINE_DRAFT = "fine_draft"
    private const val K_COPY_SOURCE = "copy_with_source"
    private const val K_COPY_HISTORY = "copy_with_history"
    private const val K_AGENT_STEPS = "agent_max_steps"
    private const val K_AGENT_AUDIT_NODES = "agent_audit_nodes"
    private const val K_AGENT_AUDIT_STMTS = "agent_audit_statements"
    private const val K_AGENT_LIST = "agent_list_limit"
    private const val K_AGENT_OBSERVE = "agent_observe_chars"
    private const val K_AGENT_TOOL_RESULT = "agent_tool_result_chars"
    private const val K_DYNAMIC_COLOR = "dynamic_color"
    private const val K_RECENT_NODES = "recent_nodes"
    private const val K_A11Y_KEEP = "a11y_keep_wanted"
    private const val K_CHUNK_CHARS = "extract_chunk_chars"

    private fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /* ── 上次的界面位置 ── */

    /**
     * 复习队列的排序口径（S117）。
     *
     * 存字符串而不是枚举序号：以后再加一档、或调换顺序，老值不会被解释成别的一档。
     * 读到不认识的值由 `ReviewOrder.of` 兜回「到期」。
     */
    fun reviewOrder(ctx: Context): String? = p(ctx).getString(K_REVIEW_ORDER, null)

    fun setReviewOrder(ctx: Context, wire: String) {
        p(ctx).edit().putString(K_REVIEW_ORDER, wire).apply()
    }

    /**
     * 用手习惯（S119）：`"right"` / `"left"`。没存过 = 右手（既有用户不受影响）。
     *
     * 存 wire 字符串而不是枚举序号，理由同 [reviewOrder]：以后若加「双手」之类的一档，
     * 老值不会被解释成别的一档。读到不认识的值由 `Handedness.of` 兜回右手。
     */
    fun handedness(ctx: Context): String? = p(ctx).getString(K_HANDEDNESS, null)

    fun setHandedness(ctx: Context, wire: String) {
        p(ctx).edit().putString(K_HANDEDNESS, wire).apply()
    }

    fun lastScreen(ctx: Context): String? = p(ctx).getString(K_SCREEN, null)
    fun setLastScreen(ctx: Context, name: String) {
        p(ctx).edit().putString(K_SCREEN, name).apply()
    }

    fun lastCenter(ctx: Context): String? = p(ctx).getString(K_CENTER, null)

    /** 空串表示「用户把中心留空过」，与「没记录」区分开；调用方按需处理。 */
    fun setLastCenter(ctx: Context, title: String) {
        p(ctx).edit().putString(K_CENTER, title).apply()
    }

    /* ── 最近访问的节点（S173） ── */

    /**
     * 搜面板空着时要先回答的那个问题：「我刚才在看哪儿」。
     *
     * 存在本机、不跟着库同步：这是**这台手机的浏览历史**，与节点内容无关。
     * 编解码与去重口径在 [RecentNodes]（纯函数、有单测），这里只管存取。
     */
    fun recentNodes(ctx: Context): List<String> =
        RecentNodes.decode(p(ctx).getString(K_RECENT_NODES, null))

    fun recordVisit(ctx: Context, title: String) {
        val current = recentNodes(ctx)
        val next = RecentNodes.push(current, title)
        if (next == current) return
        p(ctx).edit().putString(K_RECENT_NODES, RecentNodes.encode(next)).apply()
    }

    /* ── 外观 ── */

    /** 存的是 [com.qql2.condense.ui.ThemeMode] 的枚举名，读不到就回落到跟随系统。 */
    fun themeName(ctx: Context): String = p(ctx).getString(K_THEME, null) ?: "SYSTEM"

    fun setThemeName(ctx: Context, name: String) {
        p(ctx).edit().putString(K_THEME, name).apply()
    }

    /**
     * Material You 动态取色（Android 12+）。**默认开**——这是 M3 的规范行为：
     * 系统壁纸 → 整套色板。语义色（脑图关系色、来源标签）不受它影响。
     *
     * 给开关的理由：有人就是认那套品牌紫，动态取色会把界面染成壁纸的颜色。
     */
    fun dynamicColor(ctx: Context): Boolean = p(ctx).getBoolean(K_DYNAMIC_COLOR, true)

    fun setDynamicColor(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_DYNAMIC_COLOR, on).apply()
    }

    /* ── 读库引擎（S12-4）：kotlin | rust ── */

    /**
     * 默认走内核（S12-4b）。切换条件已经满足：
     *  - 同设备对账 545 / 1556 / 649 三项一致；
     *  - 冲突副本、目标、复习队列、同步基线都在内核引擎下验证过；
     *  - 失败会静默回落到 Kotlin（手感页能看见原因），不是硬依赖。
     *
     * 留开关的理由：回退要能在手机上一条点击完成，不必等我发版。
     */
    /* ── 选中的知识库（多库切换） ── */

    /** 存**绝对路径**而不是名字：同名目录可能出现在不同父目录下，路径是唯一身份。 */
    fun libraryPath(ctx: Context): String? = p(ctx).getString(K_LIBRARY, null)

    fun setLibraryPath(ctx: Context, path: String?) {
        p(ctx).edit().apply {
            if (path == null) remove(K_LIBRARY) else putString(K_LIBRARY, path)
        }.apply()
    }

    /* ── 复习页选中的目标 ── */

    /** null = 「全部」（不按目标过滤）。存 id 而不是标题：标题会改，id 不会。 */
    fun reviewGoal(ctx: Context): String? = p(ctx).getString(K_REVIEW_GOAL, null)

    fun setReviewGoal(ctx: Context, id: String?) {
        p(ctx).edit().apply {
            if (id == null) remove(K_REVIEW_GOAL) else putString(K_REVIEW_GOAL, id)
        }.apply()
    }

    /* ── 调试模式 ── */

    fun debug(ctx: Context): Boolean = p(ctx).getBoolean(K_DEBUG, false)

    fun setDebug(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_DEBUG, on).apply()
    }

    /* ── 脑图图层开关（S20） ── */

    /** 没存过就用默认（克制那一套，见 [BrainLayers]）。 */
    fun brainLayers(ctx: Context): BrainLayers =
        BrainLayers.parse(p(ctx).getString(K_BRAIN_LAYERS, null))

    fun setBrainLayers(ctx: Context, layers: BrainLayers) {
        p(ctx).edit().putString(K_BRAIN_LAYERS, layers.encode()).apply()
    }

    /* ── 退出前确认（S33） ── */

    /**
     * 返回键退出 App 前要不要再确认一次。**默认开**。
     *
     * 为什么默认开：返回键在首页是最容易误触的一颗键——手指从屏幕右边缘往里划
     * 划深了一点、或者只是想「回到上一层」结果已经在第一层。退出的代价是
     * 「重新打开 + 等一次 500 多个节点的解析」（实测 8~15 秒），一次误触就赔掉这些。
     *
     * 为什么给开关：有人就是天天按返回退出，每次都要按两下会烦。
     * 这是本机偏好，不同步——它跟屏幕尺寸和握持习惯有关，跟知识库无关。
     */
    /**
     * 目标起草要不要细到「每条陈述 / 每条关系」（S158）。
     *
     * 默认关：细粒度会把核心节点逐个读给模型，请求数从 1 次变成「1 + 核心数/6」次，
     * 成本和耗时都翻好几倍。这是用户有权自己决定的取舍，不要替他默认打开。
     */
    fun fineGrainDraft(ctx: Context): Boolean = p(ctx).getBoolean(K_FINE_DRAFT, false)

    fun setFineGrainDraft(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_FINE_DRAFT, on).apply()
    }

    fun exitConfirm(ctx: Context): Boolean = p(ctx).getBoolean(K_EXIT_CONFIRM, true)

    fun setExitConfirm(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_EXIT_CONFIRM, on).apply()
    }

    /* ── 模型单价（S34，元 / 百万 token） ── */

    /**
     * 默认 2 / 8：DeepSeek 官方 V3 一档的公开价（缓存未命中）。
     *
     * 为什么给个默认值而不是留空：留空的话「成本」页第一眼是一片「未设置」，
     * 用户还得先去查一遍自己的网关单价才能看到一个数字。给个默认值 + 在数字旁边
     * 把假设写出来（「按 2/8 元每百万，可改」），比空着更有用，也不会让人误以为
     * 这是账单——真正的账单在网关后台。
     */
    fun priceIn(ctx: Context): Double = p(ctx).getFloat(K_PRICE_IN, 2.0f).toDouble()

    fun setPriceIn(ctx: Context, v: Double) {
        p(ctx).edit().putFloat(K_PRICE_IN, v.toFloat()).apply()
    }

    fun priceOut(ctx: Context): Double = p(ctx).getFloat(K_PRICE_OUT, 8.0f).toDouble()

    fun setPriceOut(ctx: Context, v: Double) {
        p(ctx).edit().putFloat(K_PRICE_OUT, v.toFloat()).apply()
    }

    /* ── 脑图缩放档位（S21） ── */

    fun brainZoom(ctx: Context): BrainZoom = BrainZoom.parse(p(ctx).getString(K_BRAIN_ZOOM, null))

    fun setBrainZoom(ctx: Context, zoom: BrainZoom) {
        p(ctx).edit().putString(K_BRAIN_ZOOM, zoom.name).apply()
    }

    /* ── 脑图动画速度（S97）── */

    fun animSpeed(ctx: Context): AnimSpeed = AnimSpeed.parse(p(ctx).getString(K_ANIM_SPEED, null))

    fun setAnimSpeed(ctx: Context, speed: AnimSpeed) {
        p(ctx).edit().putString(K_ANIM_SPEED, speed.name).apply()
    }

    /* ── 复制 Markdown（S166） ── */

    /**
     * 复制节点时带不带**陈述的原文**（引文逐字 + 《文件:行》）。
     *
     * 默认带：原文是「这句话凭什么这么说」的唯一凭据，复制出去最常就是拿去核对的。
     */
    fun copyWithSource(ctx: Context): Boolean = p(ctx).getBoolean(K_COPY_SOURCE, true)

    fun setCopyWithSource(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_COPY_SOURCE, on).apply()
    }

    /**
     * 复制节点时带不带**构建历史**（谁在什么时候用什么模型、从哪份材料建的）。
     *
     * 默认不带：账本是给自己查的，贴给人看时多数是噪声。要看时一次打开就够，
     * 不需要每次复制都带着。
     */
    fun copyWithHistory(ctx: Context): Boolean = p(ctx).getBoolean(K_COPY_HISTORY, false)

    fun setCopyWithHistory(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_COPY_HISTORY, on).apply()
    }

    /* ── Agent 上限（S171）：0 = 不限 ── */

    // 以前这些是硬编码的 6 步 / 8 条 / 200 条，长任务在出提案前就把步数用完了。
    // 现在全部可由用户改；0 表示不限，由用户自己承担 token 成本。
    fun agentMaxSteps(ctx: Context): Int = p(ctx).getInt(K_AGENT_STEPS, 0)
    fun setAgentMaxSteps(ctx: Context, v: Int) = p(ctx).edit().putInt(K_AGENT_STEPS, v.coerceAtLeast(0)).apply()

    fun agentAuditNodes(ctx: Context): Int = p(ctx).getInt(K_AGENT_AUDIT_NODES, 0)
    fun setAgentAuditNodes(ctx: Context, v: Int) = p(ctx).edit().putInt(K_AGENT_AUDIT_NODES, v.coerceAtLeast(0)).apply()

    fun agentAuditStatements(ctx: Context): Int = p(ctx).getInt(K_AGENT_AUDIT_STMTS, 0)
    fun setAgentAuditStatements(ctx: Context, v: Int) = p(ctx).edit().putInt(K_AGENT_AUDIT_STMTS, v.coerceAtLeast(0)).apply()

    fun agentListLimit(ctx: Context): Int = p(ctx).getInt(K_AGENT_LIST, 0)
    fun setAgentListLimit(ctx: Context, v: Int) = p(ctx).edit().putInt(K_AGENT_LIST, v.coerceAtLeast(0)).apply()

    fun agentObserveChars(ctx: Context): Int = p(ctx).getInt(K_AGENT_OBSERVE, 0)
    fun setAgentObserveChars(ctx: Context, v: Int) = p(ctx).edit().putInt(K_AGENT_OBSERVE, v.coerceAtLeast(0)).apply()

    fun agentToolResultChars(ctx: Context): Int = p(ctx).getInt(K_AGENT_TOOL_RESULT, 0)
    fun setAgentToolResultChars(ctx: Context, v: Int) = p(ctx).edit().putInt(K_AGENT_TOOL_RESULT, v.coerceAtLeast(0)).apply()

    /* ── 提取分段大小（S236） ── */

    /**
     * 一次分段请求读多少字。默认 [TextChunker.TARGET] = 900（S192 用真机实测反推的值）。
     *
     * 为什么让用户改：900 是在「vivo PD2408 + 会掐长流的系统」上量出来的，
     * 换网络、换网关、甚至换个不提质量的口径，最优值都不一样。写死等于把别人的实测结论
     * 当成普适真理。范围由 [ChunkLimits] 夹住——超出范围的存进来也只会被夹回去。
     */
    fun extractChunkChars(ctx: Context): Int =
        p(ctx).getInt(K_CHUNK_CHARS, TextChunker.TARGET)

    fun setExtractChunkChars(ctx: Context, v: Int) {
        p(ctx).edit()
            .putInt(K_CHUNK_CHARS, v.coerceIn(ChunkLimits.MIN_TARGET, ChunkLimits.MAX_TARGET))
            .apply()
    }

    /* ── 后台保活（S229） ── */

    /**
     * 用户想不想让「凝结后台保活」那条无障碍绑定一直活着。
     *
     * **为什么这件事非得自己记一笔**：系统设置里「用户主动关掉」和「系统强制停止摘掉」
     * 表现完全一样（列表里没我们了），没法区分。所以「要不要」由 App 记，
     * 系统那边只当临时状态，掉了就按这个标记补回去（见 [A11yKeeper]）。
     *
     * 写入只有两处：服务真被系统绑上（= 用户确实打开了）、用户在设置里关掉（= 不要了）。
     * 默认 false：没开过就不去碰系统设置。
     */
    fun a11yKeepWanted(ctx: Context): Boolean = p(ctx).getBoolean(K_A11Y_KEEP, false)

    fun setA11yKeepWanted(ctx: Context, on: Boolean) {
        p(ctx).edit().putBoolean(K_A11Y_KEEP, on).apply()
    }
}
