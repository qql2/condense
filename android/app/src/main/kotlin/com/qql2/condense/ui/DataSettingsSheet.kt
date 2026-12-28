package com.qql2.condense.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.qql2.condense.chat.AgentLimits
import com.qql2.condense.chat.ChatConfig
import com.qql2.condense.chat.ChunkLimits
import com.qql2.condense.chat.TextChunker
import com.qql2.condense.data.A11yKeep
import com.qql2.condense.data.A11yKeeper
import com.qql2.condense.data.AppPrefs
import com.qql2.condense.data.Diagnostics
import com.qql2.condense.update.UpdateCenter
import com.qql2.condense.update.UpdateState

/**
 * 知识库页的「设置」二级抽屉（S70）。
 *
 * 起因：那一页原本把 **9 项配置**平铺在正文里（模型 / 导入 / 外观 / 退出确认 / 库路径 /
 * 调试模式 / 用量与成本 / 诊断日志 / 同步指引）。它们把「材料」「统计」这些真正每天
 * 要看的东西挤到第二屏，而且彼此没有关系——用户的原话是「配置项是不是太多了」。
 *
 * 现在正文只留内容与状态，配置全在这一处，按**用的时候在想什么**分组：
 * - 模型：Key、模型名、花了多少钱（都是「模型这件事」）
 * - 提取：分段大小（「这一次请求读多少字」——它只影响提取，不影响对话）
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
    // S229：开关的真相是「系统里那条绑定在不在」，不是我们存的值。
    // 用户可能就在系统设置页把它关掉，这里必须跟着变，否则会出现
    // 「App 显示开着、实际什么都没开」这种最误导人的状态。
    var a11yOn by remember { mutableStateOf(A11yKeep.isEnabled(ctx)) }
    // 有没有 WRITE_SECURE_SETTINGS 决定这一下是「直接写」还是「跳系统页」。
    val keeperGranted = remember { A11yKeeper.granted(ctx) }
    // 从系统设置页回来时 Activity 只是 resume，Composable 不重组，所以补一次重读。
    // 用 platform 包的那个 LocalLifecycleOwner：仓库没引 lifecycle-runtime-compose，
    // 换成新包要先加依赖，为一行观察者不值得（DataScreen 里也是这个用法）。
    @Suppress("DEPRECATION")
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) a11yOn = A11yKeep.isEnabled(ctx)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    CondenseSheet(
        title = "设置",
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

            // ── 提取（S236）──
            // 紧跟「模型」：它俩是同一个管线的上下游（key/模型决定发给谁，段大小决定一次发多少）。
            // 用户来这儿调的动机是「提取老断 / 想要更全的关系」——不能压在六行 Agent 上限后面，
            // 那要滑一屏才找得到。
            GroupTitle("提取")
            ChunkSizeRow()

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

            // ── 后台保活（S229）──
            // 为什么放在「设置」里而不是提取面板里：它是**这台机器的手感**，不是某一炉的
            // 事；而且掉线之后用户得有个地方能重新打开，不能只有提取跑着时才找得到。
            //
            // 不放进「外观与交互」组：那一组是纯本机偏好，这一项会改系统无障碍设置，
            // 权限等级完全不同，混在一起会让「随手点点」变成系统级副作用。
            GroupTitle("后台保活")
            Text(
                "这台手机切到后台约 15 秒就会冻结凝结（实测电池白名单、允许后台高耗电、" +
                    "前台服务类型都挡不住）。唯一有效的是让系统绑定一个**什么也不做**的" +
                    "无障碍服务：它不读屏幕内容、不点任何东西，只让系统别冻结本应用。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
            )
            SwitchRow(
                title = "后台保活（无障碍）",
                desc = when {
                    // 没授权：只能把用户送到系统页手动开一次。
                    !keeperGranted -> "点开后会跳到系统「无障碍」，找到「凝结后台保活」打开即可；要关就回这个开关这里关"
                    // 有授权：能自己写回，升级 / 强制停止后不会掉。
                    a11yOn -> "已开启，且升级或被强制停止后会自动写回；关掉只是切后台会暂停提取"
                    else -> "已授权自动恢复，但当前没开着；点一下直接开"
                },
                checked = a11yOn,
                onCheckedChange = { want ->
                    if (want) {
                        // 有 WRITE_SECURE_SETTINGS 就直接写系统设置；没有再送用户去系统页。
                        val written = A11yKeeper.enable(ctx)
                        a11yOn = A11yKeep.isEnabled(ctx)
                        if (!written) A11yKeep.openSettings(ctx)
                    } else {
                        // 先清标记再摘条目：不会「说了不要又长回来」。
                        A11yKeeper.disable(ctx)
                        a11yOn = A11yKeep.isEnabled(ctx)
                    }
                },
            )

            // ── 关于与更新（S 更新）──
            // 放这儿而不是首页：更新是「想到了才点一次」的事。但一旦有新版本，
            // 这一行就是入口本身——状态、进度、安装都在同一行上，不进二级页。
            GroupTitle("关于与更新")
            UpdateGroup()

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
                            modifier = Modifier.padding(start = 2.dp, top = 2.dp),
                        )
                    }
                    Diagnostics.filePath()?.let {
                        Text(
                            it,
                            style = Ty.caption(),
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
        // 数字输入也走 ImeSafeAlertDialog（S165）：数字键盘同样会把普通对话框顶出去
        ImeSafeAlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(title, style = MaterialTheme.typography.headlineSmall) },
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
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit).take(6) },
                singleLine = true,
                label = { Text("0 = 不限") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
}

/**
 * S236：分段大小。这条设置以前硬编码在 `TextChunker.TARGET` 里（900）。
 *
 * 为什么值得给用户：它决定「一次请求读多少字」，而这一件事同时牵着两个相反的后果——
 * 段越小，单次请求越短、越不容易被系统掐断，但段数变多、跨段的概念关系变少；
 * 段越大反过来。哪个更值取决于用户的网络、网关和耐心，不是开发者的机器能替他定的。
 *
 * 档位只放四个常用值 + 「整篇」+ 自定义：真正常调的区间就 400~2500，做成一排芯片比让人
 * 每次弹数字键盘快；要精确值再点输入框。
 *
 * 「整篇」（S237）不是「更大的 2500」，是另一个语义：切段这件事完全不发生，一次请求吃下
 * 1M 上下文。用户提的原话是「能填满一兆上下文的分段，就接近于不分段的效果」。
 */
@Composable
private fun ChunkSizeRow() {
    val ctx = LocalContext.current
    var value by remember { mutableStateOf(AppPrefs.extractChunkChars(ctx)) }
    var editing by remember { mutableStateOf(false) }
    SettingRow(
        title = "分段大小",
        // S237：「整篇」不显示成「500000 字 / 段」——那个数字对用户没有意义，
        // 他选的是「不分段」这件事。
        detail = if (ChunkLimits.isWhole(value)) "整篇（≈不分段）" else "$value 字 / 段",
        onClick = { editing = true },
    )
    Text(
        "材料长过这么多字就切成几段、每段发一次请求。调小：单次请求更短、更不容易被掐断，" +
            "但段数变多、跨段的概念关系会少一些。调大：关系更全，但单次请求更久。" +
            "「整篇」就是一次把 1M 上下文塞满——质量最好，也最容易被系统掐断" +
            "（实测四五千字整篇会十几秒断甚至挂死）；掐了会自动退回 900 字分段重跑，不会白等。" +
            "改完下一次提取生效。",
        style = Ty.caption(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
    )
    if (editing) {
        var text by remember { mutableStateOf(value.toString()) }
        val picked = text.toIntOrNull()
        ImeSafeAlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("分段大小", style = MaterialTheme.typography.headlineSmall) },
            confirmButton = {
                TextButton(onClick = {
                    // 填了非法值就当成「没改」，不要静默改成 300 —— 用户会以为设置坏了。
                    val v = text.toIntOrNull() ?: value
                    val clamped = v.coerceIn(ChunkLimits.MIN_TARGET, ChunkLimits.MAX_TARGET)
                    value = clamped
                    AppPrefs.setExtractChunkChars(ctx, clamped)
                    editing = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "每段多少字。900 是旧默认值（实测出来的），不知道自己该填多少就留 900。",
                    style = Ty.caption(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // S237：最后一档「整篇」= 500000 字（≈1M 上下文）。它不是「更大的 2500」，
                    // 而是另一种语义：切段这件事整个不发生。所以单独一档，标签也不是数字。
                    listOf(400, 900, 1_500, 2_500, ChunkLimits.WHOLE_TARGET).forEach { preset ->
                        FilterChip(
                            selected = picked == preset,
                            onClick = { text = preset.toString() },
                            label = {
                                Text(
                                    when (preset) {
                                        TextChunker.TARGET -> "$preset 默认"
                                        ChunkLimits.WHOLE_TARGET -> "整篇 1M"
                                        else -> "$preset"
                                    },
                                    style = Ty.caption(),
                                )
                            },
                        )
                    }
                }
                Text(
                    "整篇 = 约 50 万字（DeepSeek 1M 上下文的 0.5~0.8M token），" +
                        "现实材料在这一档下永远不会被切开。",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter(Char::isDigit).take(6) },
                    singleLine = true,
                    label = { Text("300 起；${ChunkLimits.WHOLE_TARGET} = 整篇") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }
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
    // 分隔线走共享的 Hairline（底层 M3 HorizontalDivider，1dp + outlineVariant）
    Hairline(Modifier.padding(bottom = 2.dp))
}

/**
 * 一行设置。`detail` 在右侧当「当前值 / 会发生什么」——
 * 设置项最怕的是「点进去才知道现在是什么」，所以当前值必须写在行上。
 *
 * 底层是 M3 [ListItem]：整行都是命中区、48dp 最小点击目标、role 与状态层由规范给；
 * 原来是一行裸 `Row + clickable`，命中区只有文字那么高。
 * `enabled` 原样搬进 `clickable(enabled = …)`，行不可点时标题降一档灰。
 */
@Composable
private fun SettingRow(
    title: String,
    detail: String? = null,
    detailAccent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // M3 1.5.0 新重载的 onClick 变体：整行都是命中区、48dp 最小点击目标、role 与状态层由规范给。
    // `enabled` 直接交给 ListItem（禁用态由规范给），不再自己判 clickable(enabled = …)。
    ListItem(
        onClick = onClick,
        enabled = enabled,
        trailingContent = detail?.let {
            {
                Text(
                    it,
                    style = Ty.caption(),
                    color = if (detailAccent) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text(
            title,
            style = Ty.row(),
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 开关行。**只有开关本身可点**（原来就是这样）：整行不接 clickable，
 * 免得用户在行上误触把「调试模式」这类开关翻了。
 */
@Composable
internal fun SwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        supportingContent = { Text(desc, style = Ty.caption()) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onCheckedChange) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) { Text(title, style = Ty.row()) }
}

/**
 * 关于与更新（S 更新）：一行版本 + 一条进度。
 *
 * ## 为什么所有信息都压在这一行
 *
 * 这个抽屉的老毛病是「点进去才知道现在是什么」（见 [SettingRow] 的注释）。更新更是
 * 如此：用户唯一想知道的是「有没有新版 / 下到哪了 / 该点哪儿」。所以状态写在右侧
 * `detail` 上，点击的含义**随状态变**：
 *
 * - 无新版 → 点一下 = 检查（可重复点，不怕）
 * - 有新版本 → 点一下 = 开始下载（顺手把「安装未知应用」授权页带出来）
 * - 下完了 → 点一下 = 拉起系统安装器
 * - 下载中 → 行不可点（不然就是「点了没反应」或重复起下载）
 *
 * ## 为什么不显示「跳过此版本 / 稍后提醒」
 *
 * 这个 App 是自用工具，没有「骚扰式升级」的问题；加这些只会多两个要维护的状态。
 * 真正需要的是「别在我不知道的时候偷偷装」——所以安装那一步永远是用户点的。
 */
@Composable
private fun UpdateGroup() {
    val ctx = LocalContext.current
    val st by UpdateCenter.state.collectAsState()
    // 装上新包会重启进程，所以版本号在一个进程里是常量，记住就行，不用每次重组都查包管理器
    val cur by remember { mutableStateOf(UpdateCenter.currentVersion(ctx)) }
    val curName = cur.first

    val detail = when (val s = st) {
        UpdateState.Idle -> "点这里检查更新"
        UpdateState.Checking -> "检查中…"
        is UpdateState.UpToDate -> "已是最新"
        is UpdateState.Available -> "有新版本 ${s.info.versionName}"
        is UpdateState.Downloading ->
            if (s.progress >= 0) "下载中 ${s.progress}%" else "下载中 ${s.bytes / 1024 / 1024} MB"
        is UpdateState.Ready -> "已下载，点这里安装"
        is UpdateState.Failed -> s.message
    }

    SettingRow(
        title = "版本 $curName",
        detail = detail,
        detailAccent = st is UpdateState.Available ||
            st is UpdateState.Ready ||
            st is UpdateState.Failed,
        enabled = st !is UpdateState.Checking && st !is UpdateState.Downloading,
        onClick = {
            when (val s = st) {
                is UpdateState.Available -> UpdateCenter.download(ctx, s.info)
                is UpdateState.Ready -> UpdateCenter.install(ctx, s.file)
                else -> UpdateCenter.check(ctx)
            }
        },
    )

    // 进度条只在真下载时出现：其它状态都是「一句话就说完了」，多一条进度条反而更吵
    (st as? UpdateState.Downloading)?.let { d ->
        val mod = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 6.dp)
        if (d.progress >= 0) {
            LinearProgressIndicator(progress = { d.progress / 100f }, modifier = mod)
        } else {
            // 总长度未知（GitHub 偶尔不给 content-length）：走不确定态，别假装知道百分比
            LinearProgressIndicator(modifier = mod)
        }
    }

    val note = when {
        // 第一次更新必过这一关：per-app 的「安装未知应用」默认是关的
        st is UpdateState.Ready && !UpdateCenter.canInstall(ctx) ->
            "安装前要允许「安装未知应用」：点上面那行会跳到系统页，打开后回来再点一次。"
        else ->
            "从 GitHub Release 下载（${com.qql2.condense.update.ReleaseFeed.OWNER}/" +
                "${com.qql2.condense.update.ReleaseFeed.REPO}）。下载在后台进行，切走也会继续；安装那一步系统会再问一次。"
    }
    Text(
        note,
        style = Ty.caption(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 2.dp, top = 4.dp, bottom = 4.dp),
    )
}
