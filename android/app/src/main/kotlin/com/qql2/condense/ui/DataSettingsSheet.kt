package com.qql2.condense.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.AgentLimits
import com.qql2.condense.chat.ChatConfig
import com.qql2.condense.data.AppPrefs
import com.qql2.condense.data.Diagnostics

/**
 * 知识库页的「设置」二级抽屉（S70）。
 *
 * 起因：那一页原本把 **9 项配置**平铺在正文里（模型 / 导入 / 外观 / 退出确认 / 库路径 /
 * 调试模式 / 用量与成本 / 诊断日志 / 同步指引）。它们把「材料」「统计」这些真正每天
 * 要看的东西挤到第二屏，而且彼此没有关系——用户的原话是「配置项是不是太多了」。
 *
 * 现在正文只留内容与状态，配置全在这一处，按**用的时候在想什么**分组：
 * - 模型：Key、模型名、花了多少钱（都是「模型这件事」）
 * - 知识库：换库、导入节点文件、同步到电脑（都是「这个库怎么来怎么走」）
 * - 外观与交互：外观、退出前确认（都是「这台机器的手感」）
 * - 开发者：调试模式、诊断日志（只有打开调试才出现）
 *
 * 分组不是按代码模块分的，是按「用户此刻的问题」分的——所以「用量」跟「模型」一组，
 * 而不是单独一张卡。
 */
@Composable
internal fun DataSettingsSheet(
    model: ChatConfig,
    onOpenModel: () -> Unit,
    onOpenCost: () -> Unit,
    libraryLabel: String,
    libraryPath: String?,
    onOpenLibraries: () -> Unit,
    onImport: () -> Unit,
    importing: Boolean,
    importMsg: String?,
    onOpenSync: () -> Unit,
    themeMode: ThemeMode,
    onCycleTheme: () -> Unit,
    /** 手别（S119）：同一组里的「外观」一样是"这台机器的手感"，所以放在一起。 */
    handedness: Handedness = Handedness.DEFAULT,
    onCycleHandedness: () -> Unit = {},
    exitConfirm: Boolean,
    onToggleExitConfirm: (Boolean) -> Unit,
    debug: Boolean,
    onToggleDebug: (Boolean) -> Unit,
    /** 诊断日志尾部（毫秒级流水），只在调试模式下展示 */
    diagTail: List<String>,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    CondenseSheet(
        title = "设置",
        subtitle = "这台机器的偏好，不同步到别的设备",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 16.dp)) {
            // ── 模型 ──
            GroupTitle("模型")
            SettingRow(
                title = "模型",
                detail = if (model.configured) model.model else "未配 Key，点这里",
                detailAccent = !model.configured,
                onClick = onOpenModel,
            )
            SettingRow(
                title = "用量与成本",
                detail = "看最近花了多少",
                onClick = onOpenCost,
            )

            // ── Agent 上限（S171）──
            GroupTitle("Agent")
            Text(
                "0 = 不限。数字越大越耗 token；改完立即生效，不用重启。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
            )
            AgentLimitRow("工具步数上限", AppPrefs.agentMaxSteps(ctx)) { v ->
                AppPrefs.setAgentMaxSteps(ctx, v); AgentLimits.load(ctx)
            }
            AgentLimitRow("审计节点上限", AppPrefs.agentAuditNodes(ctx)) { v ->
                AppPrefs.setAgentAuditNodes(ctx, v); AgentLimits.load(ctx)
            }
            AgentLimitRow("每节点陈述上限", AppPrefs.agentAuditStatements(ctx)) { v ->
                AppPrefs.setAgentAuditStatements(ctx, v); AgentLimits.load(ctx)
            }
            AgentLimitRow("列表条数上限", AppPrefs.agentListLimit(ctx)) { v ->
                AppPrefs.setAgentListLimit(ctx, v); AgentLimits.load(ctx)
            }
            AgentLimitRow("观察字符上限", AppPrefs.agentObserveChars(ctx)) { v ->
                AppPrefs.setAgentObserveChars(ctx, v); AgentLimits.load(ctx)
            }
            AgentLimitRow("单次工具结果上限", AppPrefs.agentToolResultChars(ctx)) { v ->
                AppPrefs.setAgentToolResultChars(ctx, v); AgentLimits.load(ctx)
            }

            // ── 知识库 ──
            GroupTitle("知识库")
            SettingRow(
                title = "当前库",
                detail = "$libraryLabel · 切换 / 新建 / 改名",
                onClick = onOpenLibraries,
            )
            // 和「材料」卡上的「导入」区分开：那个进 raw/（原材料），这个进 nodes/
            // （已经成型的节点文件）。同名会把两件事混成一件。
            SettingRow(
                title = "导入节点文件（.md）",
                detail = when {
                    importing -> "导入中…"
                    !importMsg.isNullOrBlank() -> importMsg
                    else -> "凝结导出过的那种"
                },
                detailAccent = !importMsg.isNullOrBlank(),
                enabled = !importing,
                onClick = onImport,
            )
            SettingRow(
                title = "同步到电脑",
                detail = "微力同步的配对步骤",
                onClick = onOpenSync,
            )
            libraryPath?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp, top = 2.dp, bottom = 4.dp),
                )
            }

            // ── 外观与交互 ──
            GroupTitle("外观与交互")
            SettingRow(
                title = "外观",
                detail = themeMode.label,
                onClick = onCycleTheme,
            )
            // 手别（S119）：一行两档，点了就切。不弹选择器——只有两档时，
            // 多一次弹出就是多一次"我到底该选哪个"的停顿。
            SettingRow(
                title = "用手习惯",
                detail = handedness.label,
                onClick = onCycleHandedness,
            )
            Text(
                "换手后：抽屉里的操作条换到另一侧，主操作贴着拇指。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
            )
            SwitchRow(
                title = "退出前确认",
                desc = "按返回先出「再按一次退出」，两秒内没再按就撤回；关掉则一按即退",
                checked = exitConfirm,
                onCheckedChange = onToggleExitConfirm,
            )

            // ── 复制 Markdown（S166）──
            // 同一组也出现在「长按节点 → 复制为 Markdown → 齿轮」那个小抽屉里，
            // 两个入口共用 [CopyMarkdownGroup]：改一处，两处同时变。
            GroupTitle("复制 Markdown")
            CopyMarkdownGroup()

            // ── 开发者（只有打开调试才出现）──
            GroupTitle("开发者")
            SwitchRow(
                title = "调试模式",
                desc = "打开后多出「手感」页，并在这里显示解析耗时、回传与失败明细",
                checked = debug,
                onCheckedChange = onToggleDebug,
            )
            if (debug && diagTail.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                SettingRow(
                    title = "诊断日志",
                    detail = if (open) "收起" else "最近 ${diagTail.size} 行 · 展开",
                    onClick = { open = !open },
                )
                if (open) {
                    diagTail.forEach { line ->
                        Text(
                            line,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 2.dp, top = 2.dp),
                        )
                    }
                    Diagnostics.filePath()?.let {
                        Text(
                            it,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 2.dp, top = 6.dp, bottom = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * S171：数字型上限。0 = 不限。
 * 用弹窗输入而不是 +/- 步进：上限可能到几百，点十几次才到很烦。
 */
@Composable
private fun AgentLimitRow(title: String, initial: Int, onSave: (Int) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    var editing by remember { mutableStateOf(false) }
    SettingRow(
        title = title,
        detail = if (value <= 0) "不限" else value.toString(),
        onClick = { editing = true },
    )
    if (editing) {
        var text by remember { mutableStateOf(if (value <= 0) "" else value.toString()) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(title) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit).take(6) },
                    singleLine = true,
                    label = { Text("0 = 不限") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = text.toIntOrNull() ?: 0
                    value = v
                    onSave(v)
                    editing = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun GroupTitle(text: String) {
    Spacer(Modifier.height(14.dp))
    Text(
        text,
        style = Ty.caption(),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 2.dp),
    )
    HorizontalDivider(Modifier.padding(bottom = 2.dp))
}

/**
 * 一行设置。`detail` 在右侧当「当前值 / 会发生什么」——
 * 设置项最怕的是「点进去才知道现在是什么」，所以当前值必须写在行上。
 */
@Composable
private fun SettingRow(
    title: String,
    detail: String? = null,
    detailAccent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = Ty.row(),
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (detail != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                detail,
                style = Ty.caption(),
                color = if (detailAccent) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                desc,
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
