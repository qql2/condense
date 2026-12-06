package com.qql2.condense.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.qql2.condense.chat.AgentSessionFile
import com.qql2.condense.chat.AgentTurn
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 对话多选导出（S173）。
 *
 * ## 为什么抽成一份
 *
 * 「长按气泡 → 勾选 → 导出 Markdown」这件事，Agent 工作台和节点对话**都要有**：
 * 两边的消息模型本来就是同一个 [AgentTurn]，只是渲染不同。所以抽的是
 * **状态 + 选择栏 + 排版器**，不是气泡——气泡各自的提案卡/步骤条/引用芯片不同，
 * 硬合并会造出一堆 `if (isAgent)`（同 `ChatKit` 里那条判断）。
 *
 * ## 长按与选字的关系
 *
 * 长按原来归 `SelectionContainer`（选一句话），现在归**多选**。两者在同一个像素上
 * 必然打架，而多选是这个功能的入口，所以让位的是选字：需要选字时在气泡的
 * 「⋯」里点一次「选字」，那一条才挂上 `SelectionContainer`（见调用处）。
 * 这样做的好处是**能力没丢**，只是从"默认长按"变成"显式选字"。
 */
@Stable
class ChatSelection {

    /** 是否在多选模式。false 时各个气泡照常响应单击/长按。 */
    var active by mutableStateOf(false)
        private set

    /** 已勾选的消息（用 [AgentTurn.id]：只在本次会话里唯一，足够）。 */
    var selected by mutableStateOf(emptySet<Long>())
        private set

    val count: Int get() = selected.size

    /** 长按进入多选：被长按的那一条**默认勾上**——否则用户还要再点一次才看得见反馈。 */
    fun start(id: Long) {
        active = true
        selected = setOf(id)
    }

    fun toggle(id: Long) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun selectAll(ids: List<Long>) {
        selected = ids.toSet()
    }

    fun clear() {
        selected = emptySet()
    }

    fun exit() {
        active = false
        selected = emptySet()
    }
}

/** 一次多选的生命周期跟会话走：换会话/换节点就该从头开始。 */
@Composable
fun rememberChatSelection(vararg keys: Any?): ChatSelection =
    remember(*keys) { ChatSelection() }

/**
 * 多选操作条。**位置固定在该对话的输入区上方**：导出是从下往上的一次性动作，
 * 跟着列表滚会跑出屏幕；而它和输入区互斥（多选时不打字），所以正好占那个位置。
 */
@Composable
fun ChatSelectionBar(
    selection: ChatSelection,
    allIds: List<Long>,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allSelected = allIds.isNotEmpty() && selection.count == allIds.size
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            if (selection.count == 0) "选几条导出" else "已选 ${selection.count} 条",
            style = Ty.caption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        // 全选 = 一次把这段对话整体拿走；"取消全选"复用同一位置，不做两个按钮
        TextButton(
            onClick = { if (allSelected) selection.clear() else selection.selectAll(allIds) },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text(
                if (allSelected) "取消全选" else "全选",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        ActionPill(
            text = "导出",
            tone = PillTone.PRIMARY,
            enabled = selection.count > 0,
            onClick = onExport,
        )
        TextButton(
            onClick = { selection.exit() },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        ) {
            Text("退出", style = Ty.caption(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * 勾选框旁的按钮位：多选态下，气泡左侧（自己的消息是右侧）留一枚 Checkbox 的位置，
 * 让"这条被选中了"和"点它切换"是同一个视觉锚点。
 */
@Composable
fun SelectionSlot(selected: Boolean, onClick: () -> Unit) {
    androidx.compose.material3.Checkbox(
        checked = selected,
        onCheckedChange = { onClick() },
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

/**
 * Markdown 排版（纯函数、有单测）。
 *
 * 只写**用户和 Agent 说过的话**，加上能核对的旁注（引用、工具次数、提案标题）。
 * 不写思考链与工具原始输出：导出是拿去给人看的，"它搜了 3 次、改了 2 条"是结论，
 * 每次调用的完整返回是日志（日志在会话文件里，没丢）。
 */
object ChatExport {

    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    private val fileStamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US)

    /**
     * @param title 会话标题（Agent 会话用它自己的标题，节点对话用节点名）
     * @param source 来源的一句话（如「节点 · 三层交换机」）。null/空 = 不写
     * @param turns 已经按会话顺序排好、且**只含被选中的那些**
     */
    fun markdown(
        title: String,
        source: String?,
        turns: List<AgentTurn>,
        at: Long = System.currentTimeMillis(),
    ): String = buildString {
        val head = title.trim().ifBlank { "对话记录" }
        append("# ").append(head).append("\n\n")
        if (!source.isNullOrBlank()) append("- 来源：").append(source).append('\n')
        append("- 条数：").append(turns.size).append('\n')
        append("- 导出：").append(stamp.format(Date(at))).append("\n\n")
        turns.forEachIndexed { i, t ->
            append("## ").append(if (t.role == "user") "我" else "Agent")
            if (turns.size > 1) append(" · ").append(i + 1)
            append("\n\n")
            if (t.text.isNotBlank()) append(t.text.trimEnd()).append("\n\n")
            t.quotes.forEach { q ->
                append("> 引用：")
                append(q.label.ifBlank { q.node })
                append("\n\n")
            }
            val tools = t.steps.count { it.name != "思考" && it.name != "格式" }
            if (tools > 0) {
                append("- 工具 ").append(tools).append(" 次：")
                append(
                    t.steps.filter { it.name != "思考" && it.name != "格式" }
                        .joinToString("、") { it.name },
                )
                append("\n\n")
            }
            t.pendings.forEach { p ->
                append("- 提案：").append(p.proposal.headline)
                val state = when (p.state) {
                    "done" -> "已执行"
                    "skipped" -> "已跳过"
                    "failed" -> "失败"
                    "planned" -> "计划中"
                    else -> "待确认"
                }
                append("（").append(state).append("）\n")
            }
            if (t.plan) append("- 这一轮是方案，未执行\n")
            append("\n")
        }
    }.trimEnd() + "\n"

    /** 文件名：保留可读的中文前缀 + 时间戳；不含时间戳的文件名会在多次导出时互相覆盖。 */
    fun fileName(title: String, at: Long = System.currentTimeMillis()): String {
        val base = title.trim()
            .replace(Regex("[^\\p{L}\\p{N}]+"), "-")
            .trim('-')
            .take(40)
            .ifBlank { "对话" }
        return "$base-${fileStamp.format(Date(at))}.md"
    }

    /**
     * 写文件并调起系统分享（存到文件 / 发微信 / 发邮件都由系统面板决定）。
     *
     * 落到 `cacheDir/exports` 而不是公共目录：从 Android 11 起，往 Download 写要么走
     * MediaStore 要么要 MANAGE_EXTERNAL_STORAGE——前者对 `.md` 没有合适的 collection，
     * 后者是整机权限、不该为了一个导出扩大。分享面板自己会把它落到用户选的地方。
     */
    fun share(context: Context, fileName: String, markdown: String): Result<Unit> = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, fileName)
        f.writeText(markdown)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, markdown)
            putExtra(Intent.EXTRA_TITLE, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(send, "导出对话").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** 一次性把会话（或它的一个子集）导出。调用方只需给「哪些条」。 */
    fun exportSession(
        context: Context,
        session: AgentSessionFile,
        source: String?,
        ids: Set<Long>,
    ): Result<Unit> {
        val picked = session.turns.filter { it.id in ids }
        val md = markdown(session.title, source, picked)
        return share(context, fileName(session.title), md)
    }
}
