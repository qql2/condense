package com.qql2.condense.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.qql2.condense.ExtractService
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import com.qql2.condense.data.A11yKeep
import com.qql2.condense.data.TextNoise
import com.qql2.condense.data.VendorKeepAlive
import java.util.Locale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.produceState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import com.qql2.condense.haptic.Haptics
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.ChatApi
import com.qql2.condense.chat.ChatDelta
import com.qql2.condense.chat.ChatResult
import com.qql2.condense.chat.ChatSettings
import com.qql2.condense.chat.ExtractCheckpoint
import com.qql2.condense.chat.ExtractCheckpointStore
import com.qql2.condense.chat.ExtractStream
import com.qql2.condense.chat.ChunkedResult
import com.qql2.condense.chat.ChunkLimits
import com.qql2.condense.chat.TextChunker
import com.qql2.condense.chat.runChunked
import com.qql2.condense.chat.Naming
import com.qql2.condense.data.CoreOps
import com.qql2.condense.data.Diagnostics
import com.qql2.condense.data.ImageCaption
import com.qql2.condense.data.ImportSize
import com.qql2.condense.data.Materials
import com.qql2.condense.data.SafName
import com.qql2.condense.data.UsageLog
import com.qql2.condense.data.AppPrefs
import com.qql2.condense.data.UsageEntry
import com.qql2.condense.data.MaterialName
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.KnowledgeSnapshot
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.ChangeSet
import com.qql2.condense.data.LibraryRoot
import com.qql2.condense.data.NodeStatus
import com.qql2.condense.data.Sync
import com.qql2.condense.data.SyncBaseline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 数据页（S1）：证明「手机能独立把本地 md 读成知识库」。
 *
 * 这一页不是给人长期用的界面（长期是脑图），它是**验收工具**：
 * - 节点数 / 陈述数要和 PC 端 `graph.json` 的 counts 对得上；
 * - 解析耗时要在可接受区间（冷启动一次几百毫秒可以，超过 1 秒就得做磁盘索引）；
 * - 解析失败必须显式列出，而不是安静少几个节点——少节点是最难发现的坏。
 */
@Composable
fun DataScreen(
    snapshot: KnowledgeSnapshot?,
    loading: Boolean,
    onReload: () -> Unit,
    /** 迁移结果（一次性提示）。搬完才不为空。 */
    migrateMsg: String? = null,
    /** 刚从系统设置回来、刚拿到权限时回调：调用方负责搬运 + 重扫。 */
    onAccessGranted: () -> Unit = {},
    /** 进入冲突收件箱 */
    onOpenConflicts: () -> Unit = {},
    /**
     * 提取入口交给 Agent（S256）：传要提取的材料名，调用方开一段**新会话**并当场开跑。
     *
     * 原来这颗按钮直接跑旧的 `ExtractRunner` 流水线（固定分片 + 固定提示词），
     * 和 Agent 里的 `extract.*` 是两套做法。现在统一到 Agent：
     * 材料清单带过去，读原文/暂存/落盘全部走 `extract.read/stage/apply`，
     * 过程在会话里可见、可中断、可并行。
     */
    onExtractViaAgent: (List<String>) -> Unit = {},
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onCycleTheme: (ThemeMode) -> Unit = {},
    /** 调试模式：决定「手感」这类开发者页面是否出现在顶部 Tab 里。 */
    debug: Boolean = false,
    onToggleDebug: (Boolean) -> Unit = {},
    /** 返回键退出前要不要再确认一次（S33）。本机偏好，不同步。 */
    exitConfirm: Boolean = true,
    onToggleExitConfirm: (Boolean) -> Unit = {},
    /** 点列表里的一行：跳到脑图并把这个节点放到中心。 */
    onOpenNode: (String) -> Unit = {},
    /** 可切换的知识库（>1 才显示切换入口）。 */
    libraries: List<com.qql2.condense.data.LibraryRoot.Library> = emptyList(),
    /** 当前生效的库根目录，用来判断哪个是选中项。 */
    currentLibrary: java.io.File? = null,
    onSwitchLibrary: (java.io.File) -> Unit = {},
    /** 新建知识库：传名字，调用方负责建目录 + 切过去 + 重扫。 */
    onCreateLibrary: (String) -> Unit = {},
    /** 给知识库改名（S24）：传（库目录, 新名字）。改的是目录名，库的身份就是目录。 */
    onRenameLibrary: (java.io.File, String) -> Unit = { _, _ -> },
    /** 所有目标（goals.json 里的），用来在数据页切换。 */
    goals: com.qql2.condense.data.GoalsFile = com.qql2.condense.data.GoalsFile.EMPTY,
    /** 当前生效的目标 id（null = 不限目标）。与复习页是同一个偏好。 */
    currentGoalId: String? = null,
    /**
     * 管理目标（S247）：直接弹独立面板 GoalsSheet。
     * 新建 / 改名 / 删除 / 切换都在面板里；这一页只做入口与当前状态。
     */
    onManageGoals: () -> Unit = {},
    /** 手别（S119）：只影响界面镜像与底部拇指区的主次侧。 */
    handedness: Handedness = Handedness.DEFAULT,
    /** 切换手别：右手 ↔ 左手。写在本机偏好里，不同步。 */
    onCycleHandedness: (Handedness) -> Unit = {},
) {
    /** 成本明细抽屉（S34） */
    var showCost by remember { mutableStateOf(false) }

    /** 切库抽屉。提到页面级（S41）：页头状态条上的「库」也要能点开它。 */
    var pick by remember { mutableStateOf(false) }

    val s = snapshot
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // 新建知识库的输入与错误（名字不合法、重名都在这里说清楚）
    // 同步指引（S26）：文案来自内核，这页只负责展示
    var showSync by remember { mutableStateOf(false) }
    var syncGuide by remember { mutableStateOf<com.qql2.condense.data.CoreOps.SyncGuide?>(null) }
    var syncErr by remember { mutableStateOf<String?>(null) }
    // 改名对话框：目标是哪个库 + 输入 + 错误
    var renameTarget by remember { mutableStateOf<com.qql2.condense.data.LibraryRoot.Library?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var renameErr by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    var newErr by remember { mutableStateOf<String?>(null) }
    // 模型配置（S62）：从数据页也能配 Key
    var showModel by remember { mutableStateOf(false) }
    // 设置抽屉（S70）：所有配置项都收在这里
    var showSettings by remember { mutableStateOf(false) }
    var modelCfg by remember { mutableStateOf(com.qql2.condense.chat.ChatSettings.load(ctx)) }

    // 诊断日志（对齐 Web 的 DiagPanel）：只在调试模式下出现，看的人只有我一个。
    var diagTail by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(debug) {
        if (debug) withContext(Dispatchers.IO) { diagTail = Diagnostics.tail(40) }
    }
    // 最近的对话：`sessions/<id>.json` 的摘要（与 Web 端同一批文件）。
    // 换库要重读——不同库的 sessions 目录是分开的。
    var sessions by remember(currentLibrary) { mutableStateOf<List<com.qql2.condense.data.SessionMeta>>(emptyList()) }
    LaunchedEffect(currentLibrary) {
        withContext(Dispatchers.IO) {
            runCatching { CoreOps.sessions(KnowledgeStore.nodesDir(ctx)) }
                .onSuccess { sessions = it }
        }
    }
    var importMsg by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    // 提取过程（S35）：面板只读这份状态，不自己推算进度

    // 导入：系统文件选择器多选，逐个校验能不能解析成节点。
    // 选完立刻读内容（ContentResolver 的临时授权只在这一刻有效）。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        importing = true
        importMsg = null
        scope.launch {
            val (files, unreadable) = withContext(Dispatchers.IO) {
                val ok = mutableListOf<Pair<String, String>>()
                var bad = 0
                for (u in uris) {
                    val name = SafName.displayName(ctx, u) ?: "(未命名)"
                    val size = runCatching {
                        ctx.contentResolver.openFileDescriptor(u, "r")?.use { it.statSize }
                    }.getOrNull() ?: -1L
                    if (size > ImportSize.MAX_BYTES) {
                        bad++
                        continue
                    }
                    val text = runCatching {
                        ctx.contentResolver.openInputStream(u)?.use { ImportSize.readText(it) }
                    }.getOrNull()
                    if (text == null) bad++ else ok += name to text
                }
                ok to bad
            }
            // 逐个走内核 import_node：校验（能不能解析）与落盘（撞名跳过）都在内核，
            // 这里只负责把「第几个失败、为什么」收集成一句人话。
            val (added, failedItems) = withContext(Dispatchers.IO) {
                val dir = KnowledgeStore.nodesDir(ctx)
                val addedOk = mutableListOf<String>()
                val failedList = mutableListOf<Pair<String, String>>()
                for ((fname, text) in files) {
                    runCatching { CoreOps.importNode(dir, text) }
                        .onSuccess { addedOk += it }
                        .onFailure { failedList += fname to (it.message ?: "导入失败") }
                }
                addedOk to failedList
            }
            importing = false
            importMsg = buildString {
                if (added.isNotEmpty()) append("已导入 ${added.size} 个节点")
                if (failedItems.isNotEmpty()) {
                    if (isNotEmpty()) append("；")
                    // 说清「为什么没进来」，而不是笼统一句「不是节点文件」——
                    // 导入失败的原因至少三类：解析不了、已有同名、读不出来。
                    append("跳过 ${failedItems.size} 个：${failedItems.first().second}")
                }
                if (unreadable > 0) {
                    if (isNotEmpty()) append("；")
                    append("$unreadable 个读不出来")
                }
                if (isEmpty()) append("没有可导入的文件")
            }
            if (added.isNotEmpty()) onReload()
        }
    }
    // 搜索：537 个节点铺成一张常驻长表，在手机上只是噪音（用户原话「有什么意义吗」）。
    // 列表唯一的用途是「找到某个节点」，所以它必须由**输入**触发。
    var query by remember { mutableStateOf("") }
    // 状态筛选（S14，对齐 Web 图谱页）：候选/正式/你的。
    // 手机上没有独立的「图谱」页（列表就在数据页里），所以筛选也放这里。
    //
    // **筛选和搜索都只在「有输入时」生效**：537 个节点铺成常驻长表在手机上只是噪音
    // （用户原话「有什么意义吗」）。所以选了一个状态但不打字，仍然不列表——
    // 想按状态看，先输入一个字，或者点「全部候选」这类快捷入口。
    var statusFilter by remember { mutableStateOf<String?>(null) }
    val hits = remember(s?.nodes, query, statusFilter) {
        val q = query.trim()
        var all = s?.nodes.orEmpty()
        if (statusFilter != null) all = all.filter { it.status.label == statusFilter }
        if (q.isEmpty() && statusFilter == null) {
            emptyList()
        } else {
            all.filter { n ->
                q.isEmpty() ||
                    n.title.contains(q, ignoreCase = true) ||
                    n.statements.any { it.text.contains(q, ignoreCase = true) }
            }.take(60)
        }
    }

    // 整页可滚。之前是「一堆固定卡片 + LazyColumn(weight(1f))」：卡片总高一旦超过屏高，
    // weight 会被压成 0，列表就整块不可滚——开调试模式多两张卡正好越过这条线。
    // 现在卡片和结果都在同一个滚动容器里，多高都能滚。
    //
    // S119：外面套一层 Box，底部那 72dp 让给拇指区（[ThumbDock]）。
    // 页头的「设置 / 重新读取」整块挪进 dock——它们原来在 S70 被放到页头，
    // 理由是"放页尾要滚一屏才够得着"；但页头本身就是屏幕另一端，
    // 单手够不着和要滚一屏是同一件事的两种表现。固定在底部两条都解决。
    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            // 顶部安全区**放在 verticalScroll 之后**（S73）：它是滚动内容的内边距，
            // 滚上去时跟着一起走，页头就能穿过状态栏/挖孔区。
            // 放到 verticalScroll 前面就变回「固定留白、内容进不去」。
            .padding(top = topSafeInset())
            // 最后一段内容别被 dock 盖住：dock 是叠在滚动层之上的固定条
            .padding(bottom = 72.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("凝结", style = Ty.screen())
                // 状态条（S41）：一屏只此一条，永远在同一位置。
                // 以前这里是**目录绝对路径**——一条既读不懂也用不上的灰字，
                // 占着最贵的那行位置。路径挪到设置卡里当元信息。
                // 状态条只留「库」：节点数、候选数在下面的统计卡里已经报过一遍，
                // 同一屏出现两次就是噪声（少字原则）。库名是入口不是统计，必须留。
                StatusStrip(
                    segments = listOf(
                        Triple(
                            "库",
                            libraries.firstOrNull { it.root == currentLibrary }?.label ?: "默认",
                            { pick = true },
                        ),
                    ),
                )
            }
        }

        // 切库入口收进「设置」抽屉（S70）。页头状态条上那个「库」仍然是一键直达，
        // 这里不再重复铺一行——配置项只留一处。
        run {
            if (pick) {
                // 弹窗 → 抽屉（S32）：上面那行「知识库 默认 / 切换」正被弹窗盖住，
                // 而用户恰恰要看着它确认自己在哪个库。
                CondenseSheet(
                    title = "切换知识库",
                    onDismiss = { pick = false },
                ) {
                        Column(Modifier.padding(horizontal = 18.dp)) {
                            libraries.forEach { lib ->
                                val on = lib.root == currentLibrary
                                // 可点行 = M3 1.5.0 新重载的 onClick 变体（自带 48dp 命中区、role、状态层）：
                                // 原来是一行裸 Row + 手写 clickable，只包住文字，够不着的空白处点了没反应。
                                ListItem(
                                    onClick = {
                                        pick = false
                                        if (!on) onSwitchLibrary(lib.root)
                                    },
                                    leadingContent = {
                                        // 选中态用 M3 标准图标，不再靠「✓ 」前缀拼字符串
                                        if (on) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = "当前库",
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        } else {
                                            Spacer(Modifier.width(24.dp))
                                        }
                                    },
                                    trailingContent = {
                                        // 改名：显式入口，不做隐藏手势（长按在对话框里没人会想到）
                                        TextButton(
                                            onClick = {
                                                renameTarget = lib
                                                renameDraft = lib.label
                                                renameErr = null
                                                pick = false
                                            },
                                        ) { Text("改名") }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                ) {
                                    Text(
                                        lib.label,
                                        style = Ty.row(),
                                        color = if (on) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            HorizontalDivider(Modifier.padding(vertical = 10.dp))
                            OutlinedTextField(
                                value = newName,
                                onValueChange = {
                                    newName = it
                                    newErr = null
                                },
                                label = { Text("新建知识库", style = MaterialTheme.typography.labelSmall) },
                                placeholder = {
                                    Text("名字：字母/数字/汉字/-/_", style = MaterialTheme.typography.labelSmall)
                                },
                                singleLine = true,
                                isError = newErr != null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            newErr?.let {
                                Text(
                                    it,
                                    style = Ty.caption(),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Spacer(Modifier.weight(1f))
                                // 动作一律走 M3 按钮：禁用态、命中区、涟漪由规范给，
                                // 不再用「灰色文字 + clickable」假装一个按钮
                                TextButton(
                                    onClick = {
                                        runCatching { onCreateLibrary(newName.trim()) }
                                            .onSuccess {
                                                newName = ""
                                                newErr = null
                                                pick = false
                                            }
                                            .onFailure { newErr = it.message ?: "创建失败" }
                                    },
                                    enabled = newName.isNotBlank(),
                                ) { Text("创建并切换") }
                            }
                        }
                }
            }

            // 改名对话框（S24）：改的是目录名——库的身份就是目录，显示名和目录名分家
            // 之后，PC 端、换台手机、手动看目录三处会各说各话。
            renameTarget?.let { lib ->
                // 弹窗 → 抽屉（S32）：改名要一边看着目录名一边改，弹窗正好把那行盖住。
                CondenseSheet(
                    title = "给知识库改名",
                    onDismiss = { renameTarget = null },
                ) {
                        Column(Modifier.padding(horizontal = 18.dp)) {
                            // 目录名会一起改是跨设备后果（别的设备看到新库名），属于知情权，留一句。
                            Text(
                                "目录名会一起改（${lib.root.name}）。",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = renameDraft,
                                onValueChange = {
                                    renameDraft = it
                                    renameErr = null
                                },
                                label = { Text("新名字", style = MaterialTheme.typography.labelSmall) },
                                singleLine = true,
                                isError = renameErr != null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            renameErr?.let {
                                Text(
                                    it,
                                    style = Ty.caption(),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Spacer(Modifier.weight(1f))
                                TextButton(
                                    onClick = {
                                        runCatching { onRenameLibrary(lib.root, renameDraft) }
                                            .onSuccess {
                                                renameTarget = null
                                                renameErr = null
                                            }
                                            .onFailure { renameErr = it.message ?: "改名失败" }
                                    },
                                ) { Text("确定改名") }
                            }
                        }
                }
            }
        }

        // 同步（S26）：一条入口 + 一次弹窗。文案来自 core::sync_guide，
        // 和 Web 端是同一份——两边说法不一致的代价是「第一次同步就对错层」。
        run {
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()
            if (showSync && syncGuide == null && syncErr == null) {
                LaunchedEffect(Unit) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            com.qql2.condense.data.CoreOps.syncGuide(
                                com.qql2.condense.data.KnowledgeStore.nodesDir(ctx),
                            )
                        }
                    }.onSuccess { syncGuide = it }
                        .onFailure { syncErr = it.message ?: "读取失败" }
                }
            }
            // 「同步」入口在设置 → 知识库（S70）；这里只留对话框与取文案的副作用
            if (showSync) {
                SyncGuideDialog(
                    guide = syncGuide,
                    err = syncErr,
                    onDismiss = { showSync = false },
                )
            }
            // 引用了 scope 只为让 lint 不抱怨（这里不需要协程作用域，LaunchedEffect 自管）
            if (false) scope.launch { }
        }

        // 目标（S66）：**永远显示**。
        //
        // 原来整块被 `if (goals.goals.isNotEmpty())` 包着——新建的库（比如 repos/通用知识）
        // 里没有 goals.json，于是「建目标」的入口跟着一起消失了。用户换库之后
        // 无论怎么翻都找不到建目标和切目标的地方：入口被「还没有目标」这个状态本身藏起来了。
        //
        // 分工（S247）：这里只做「入口 + 当前状态」。切换/新建/改名/删除都由
        // 这个入口直接弹 GoalsSheet——目标管理是本机配置，跟 AI 无关，不再进对话。
        run {
            val cur = goals.goals.firstOrNull { it.id == currentGoalId }
            // 整块可点 = M3 Card(onClick=)：点击语义、状态层、圆角裁剪都由规范给，
            // 不再是「Card 里套 Row + 手写 clickable」（涟漪会溢出卡片圆角）。
            Card(
                onClick = onManageGoals,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
                shape = Rd.card,
                colors = CardDefaults.cardColors(containerColor = Surface2.card()),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(Sp.cardPad),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "目标",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            // 三种状态必须分开说（S66）：
                            // 有目标但没选 ≠ 一个目标都没有 —— 前者的正确说法是「不限目标」，
                            // 写成「还没有目标」会让用户以为目标丢了。
                            when {
                                cur != null -> cur.title
                                goals.goals.isEmpty() -> "还没有目标"
                                else -> "不限目标（全部节点）"
                            },
                            style = Ty.row(),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        // 空的时候直接写「新建」，不写「管理」——
                        // 用户此刻要的是从零建一个，不是去管理一组不存在的东西
                        if (goals.goals.isEmpty()) "新建" else "管理",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // 最近的对话：Web 端有会话列表/搜索，手机端原来只有「打开某个节点才看得到」。
        // 只列最近 5 条，按更新时间倒序——手机上一屏放不下更多，也没必要。
        // 诊断日志：Web 端有 DiagPanel（客户端错误上报），手机端的 Diagnostics 一直在写盘，
        // 但没有任何「看」的入口——排查时只能 adb logcat，而 vivo 之类的机器会屏蔽第三方日志。
        // 诊断日志（S41）：默认**收起**。
        // 它原来一次铺 40 行，把整个知识库页推到第二屏以后——开发者诊断主导了主界面，
        // 这本身就是最严重的一处"主次不分"。
        if (showModel) {
        SettingsDialog(
            cfg = modelCfg,
            onDismiss = { showModel = false },
            onSave = { newCfg ->
                com.qql2.condense.chat.ChatSettings.save(ctx, newCfg)
                // 配好就关，不做额外提示：设置卡那一行的副标题会立刻变成模型名，
                // 那就是反馈。多一个 toast 反而要用户再读一遍同样的信息。
                modelCfg = com.qql2.condense.chat.ChatSettings.load(ctx)
                showModel = false
            },
        )
    }

    // 删目标要先问一遍：不可撤销（但节点和陈述不受影响，只删这层「学习计划」）
        if (sessions.isNotEmpty()) {
            SectionCard(
                title = "对话记录",
                trailing = { Text("${sessions.size} 个", style = Ty.caption()) },
            ) {
                sessions.take(5).forEach { m ->
                    // 可点行 → RowItem（底层 M3 ListItem）。没绑定节点的会话不可点：
                    // 原来用 clickable(enabled = …) 表达，现在直接不给 onClick。
                    RowItem(
                        title = m.node.ifBlank { "（未命名）" },
                        hint = "${m.turns} 条 · ${m.updated.take(16).replace('T', ' ')}",
                        onClick = if (m.node.isNotBlank()) ({ onOpenNode(m.node) }) else null,
                    )
                }
            }
        }

        // 搜索框常驻在顶部：它是这一页最常用的动作（找节点），不该藏在卡片下面
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = 2.dp),
            placeholder = { Text("搜节点", style = MaterialTheme.typography.bodySmall) },
            leadingIcon = {
                Icon(
                    Icons.Default.Search,
                    // 装饰性图标：旁边的 placeholder 已经把用途说清了，读屏不重复念
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            singleLine = true,
            trailingIcon = {
                if (query.isNotEmpty()) {
                    // 清除 = M3 IconButton（48dp 命中区 + contentDescription），
                    // 原来是「清除」两个字 + clickable，命中区只有字那么宽
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "清除搜索")
                    }
                }
            },
        )

        // 状态筛选（对齐 Web 图谱页的 候选/正式/你的）。一直显示：用户得先看见
        // 有哪些状态可筛。选中后即使不打字也会列出来——那是「按状态找」的正当用法。
        if (s != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(null, "候选", "正式", "你的").forEach { st ->
                    androidx.compose.material3.FilterChip(
                        selected = statusFilter == st,
                        onClick = { statusFilter = if (statusFilter == st) null else st },
                        shape = Rd.pill,
                        label = {
                            Text(
                                st ?: "全部",
                                style = Ty.caption(),
                            )
                        },
                    )
                }
            }
        }

        // 有输入或选了状态才出结果：不输入时这一页只有「状态与设置」，没有长列表。
        if ((query.isNotBlank() || statusFilter != null) && s != null) {
            val q = query.trim()
            HorizontalDivider(Modifier.padding(top = 6.dp))
            if (hits.isEmpty()) {
                Text(
                    if (q.isEmpty()) "没有「${statusFilter}」状态的节点" else "没有匹配「$q」的节点",
                    style = Ty.body(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                )
            } else {
                hits.forEach { n -> NodeRow(n, onOpenNode) }
                // 只在真的被截断时说「只显示前 60 个」——有结果时条数由列表自己表达，
                // 再报一遍「N 个匹配」是同一个信息的第二次出现。
                if (hits.size >= 60) {
                    Text(
                        "只显示前 60 个",
                        style = Ty.caption(),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
        }

        // 搜索时不显示设置与状态卡：它们会把结果往下推，而搜索时人只关心结果。
        if (query.isBlank()) {
        if (s == null) {
            // 读盘进度走 M3 CircularProgressIndicator + 一句说明（原来是光秃秃一行灰字，
            // 分不清「正在读」还是「读完了但是空」）
            Column(
                Modifier.fillMaxWidth().padding(vertical = Sp.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Sp.sm),
            ) {
                CircularProgressIndicator()
                Text("读取中…", style = Ty.caption())
            }
            return@Column
        }

        // 材料 → 图谱：手机端自己跑提取（S10-6）。
        // 放在设置卡下面、统计卡上面：它是「往库里加东西」的动作，属于最常用的一类。
        MaterialsCard(
            s,
            libraryKey = currentLibrary?.absolutePath ?: "",
            onChanged = onReload,
            onExtractViaAgent = onExtractViaAgent,
        )

        StatsCard(s, debug = debug)

        // 位置卡片放在最上面一屏能看见的地方：没权限就同步不了，
        // 而「开了权限」这件事用户得自己去系统设置做，界面不提醒就永远不会发生。
        LocationCard(migrateMsg, onAccessGranted)

        // 冲突副本必须排在同步卡片**前面**：它是「有一份改动还没进来」，
        // 比「这轮改了什么」紧急，不能让人滚过一屏才看见。
        if (s.conflicts.isNotEmpty() || s.duplicateTitles.isNotEmpty()) {
            ConflictCard(s, onOpenConflicts)
        }

        // 「回传到电脑」整块收进调试模式：微力同步已经接管传输（S7），
        // 这里剩下的只有「导出改动包给人手工合」，是开发期的退路，不是普通用户该看见的东西。
        if (debug) SyncCard()

        // 设置抽屉（S70）：入口在页头那枚「设置」药丸
        if (showSettings) {
            DataSettingsSheet(
                model = modelCfg,
                onOpenModel = {
                    showSettings = false
                    showModel = true
                },
                onOpenCost = {
                    showSettings = false
                    showCost = true
                },
                libraryLabel = libraries.firstOrNull { it.root == currentLibrary }?.label ?: "默认",
                libraryPath = s?.root?.absolutePath,
                onOpenLibraries = {
                    showSettings = false
                    pick = true
                },
                onImport = { picker.launch(arrayOf("*/*")) },
                importing = importing,
                importMsg = importMsg,
                onOpenSync = {
                    showSettings = false
                    showSync = true
                },
                themeMode = themeMode,
                onCycleTheme = { onCycleTheme(themeMode.next()) },
                handedness = handedness,
                onCycleHandedness = { onCycleHandedness(handedness.next()) },
                exitConfirm = exitConfirm,
                onToggleExitConfirm = onToggleExitConfirm,
                debug = debug,
                onToggleDebug = onToggleDebug,
                diagTail = diagTail,
                onDismiss = { showSettings = false },
            )
        }

        if (showCost) CostSheet(onDismiss = { showCost = false })


        if (s.errors.isNotEmpty()) {
            ErrorCard(s)
        }

        if (s.nodes.isEmpty()) {
            EmptyHint(s, debug = debug)
        }
        }
    }

    // ── 底部拇指区（S119）────────────────────────────────────────────
    //
    // 这里放三件事：**换库 / 重新读取 / 设置**。判据是"改变接下来看什么"——
    // 换库换的是整页的数据来源，重新读取会改变所有卡片上的数字，
    // 设置则是这一页唯一的配置入口。三者都属于每天会用、但原来都在屏幕顶端的动作。
    //
    // S132：三个动作按拇指弧排——「重新读取」居中（这一页每天用），
    // 换库与设置上抬、缩小、压淡。不再按手别贴边：贴边是角，角是拇指要伸直才够到的地方，
    // 主操作不该待在那儿；左右手共用同一条弧。
    ThumbDock(Modifier.align(Alignment.BottomCenter)) {
        val libPill: @Composable () -> Unit = {
            ActionPill(
                // S134：固定 3 个字。当前库名已经显示在页面里（libraryLabel），
                // 底栏再带一遍长库名会把按钮挤到换行——信息重复，代价是排版。
                text = "切换库",
                onClick = { pick = true },
            )
        }
        val reloadPill: @Composable () -> Unit = {
            ActionPill(
                text = if (loading) "读取中…" else "重新读取",
                onClick = onReload,
                enabled = !loading,
            )
        }
        val settingsPill: @Composable () -> Unit = {
            ActionPill(text = "设置", onClick = { showSettings = true })
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Sp.sm),
        ) {
            // S133：三段式——「重新读取」严格居中（左右等宽）；换库/设置靠内，
            // 只降对比度，不上抬、不缩放。横平竖直，整条底栏一条基线。
            Box(
                Modifier.weight(1f).thumbSide(),
                contentAlignment = Alignment.CenterEnd,
            ) { libPill() }
            Box(Modifier.weight(1.2f), contentAlignment = Alignment.Center) { reloadPill() }
            Box(
                Modifier.weight(1f).thumbSide(),
                contentAlignment = Alignment.CenterStart,
            ) { settingsPill() }
        }
    }
    }
}

/**
 * 同步卡片（回传的前半截）：相对「上次同步」改了什么，能不能导出成包。
 *
 * 手机没有 git，PC 也没法主动连手机（用户的硬约束是手机不依赖外部服务器）。
 * 所以回传只能这样：**手机上攒改动 → 导出成包 → 人拿到 PC → PC 端 git status 看一眼再提交**。
 * 这一页只负责「攒」和「导出」，合并留给 PC 上的人——文件级冲突机械覆盖会丢东西。
 *
 * 为什么不自动同步：同步要 PC 在线，那就违反了「手机独立可用」；而且自动合并 md
 * 一旦合出非法结构，代价是打不开节点。
 */
@Composable
private fun SyncCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val nodesDir = remember(context) { KnowledgeStore.nodesDir(context) }
    // 操作结果走全局 snackbar（M3）；失败仍留内联
    val undo = LocalUndo.current
    var baseline by remember { mutableStateOf<SyncBaseline?>(null) }
    var changes by remember { mutableStateOf<ChangeSet?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var isErr by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            busy = true
            val r = withContext(Dispatchers.IO) {
                val b = Sync.readBaseline(context)
                b to Sync.diff(b, Sync.fingerprint(nodesDir))
            }
            baseline = r.first
            changes = r.second
            busy = false
        }
    }

    LaunchedEffect(nodesDir) { refresh() }

    // 卡片统一走 SectionCard 基元（底层 M3 Card，容器色 surfaceContainerLow）
    SectionCard(title = "回传到电脑") {
            val b = baseline
            val c = changes
            if (b == null || c == null) {
                Text("读取中…", style = Ty.caption())
            } else if (b.files.isEmpty()) {
                Text("还没标记过同步起点。", style = Ty.body())
            } else {
                Text(
                    if (c.isEmpty) "和上次同步一致（起点 ${b.at}）"
                    else "相对上次同步（${b.at}）：新增 ${c.added.size} · 修改 ${c.modified.size} · 删除 ${c.deleted.size}",
                    style = Ty.body(),
                    color = if (c.isEmpty) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.primary,
                )
                if (!c.isEmpty) {
                    Spacer(Modifier.height(6.dp))
                    // 只列前 6 个：手机屏小，剩下的是「还有 N 个」。
                    // 增/改/删用 M3 图标而不是「＋/～/－」字符：字符和文件名连在一起读起来像
                    // 文件名的一部分，图标有固定视觉框，一眼能分出「这是什么」和「这是哪个文件」。
                    val preview = c.added.map { Icons.Default.Add to it } +
                        c.modified.map { Icons.Default.Edit to it } +
                        c.deleted.map { Icons.Default.Remove to it }
                    preview.take(6).forEach { (icon, name) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                name,
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (preview.size > 6) {
                        Text(
                            "…还有 ${preview.size - 6} 个",
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            msg?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = Ty.caption(),
                    color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            val r = withContext(Dispatchers.IO) {
                                runCatching { Sync.writeBaseline(context, nodesDir) }
                            }
                            // M3 分流：**成功是瞬时操作结果 → snackbar**（undo.notify），
                            // 失败留内联——错误不能只靠 4 秒的条子，M3 要求自动消失的信息
                            // 必须同时有内联反馈。
                            r.onSuccess {
                                isErr = false
                                msg = null
                                undo.notify("已把当前状态记为同步起点（${it.at}）")
                            }.onFailure {
                                isErr = true
                                msg = "标记失败：${it.message ?: it.javaClass.simpleName}"
                            }
                            refresh()
                        }
                    },
                    enabled = !busy,
                ) { Text("标记已同步") }

                val c2 = changes
                val canExport = !busy && c2 != null && !c2.isEmpty
                // 主操作（导出）用 FilledTonalButton，次操作（标记起点）用 OutlinedButton：
                // 同一张卡上两个按钮的语气必须分得开，否则用户得每次重新判断哪个是主路径
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            isErr = false
                            val r = withContext(Dispatchers.IO) {
                                runCatching { Sync.exportChanges(context, nodesDir, c2!!) }
                            }
                            // M3 分流：成功 → snackbar；失败 → 内联（见上面「标记已同步」的同一条理由）
                            r.onSuccess {
                                msg = null
                                undo.notify("已导出：${it.absolutePath}")
                            }.onFailure {
                                isErr = true
                                msg = "导出失败：${it.message ?: it.javaClass.simpleName}"
                            }
                            busy = false
                        }
                    },
                    enabled = canExport,
                ) { Text(if (busy) "处理中…" else "导出改动包") }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "包里是 nodes/ 下改动过的文件 + 一份 CHANGES.md。拿到电脑后先 git status 看一眼，" +
                    "再决定怎么合——同一个文件两边都改过的情况要人来判断，机械覆盖会丢东西。",
                style = Ty.caption(),
            )
    }
}

/**
 * 沿 `baseContext` 往上找 Activity。LocalContext 常被主题包成 ContextThemeWrapper，
 * 直接 `as Activity` 会 ClassCastException。
 */
private fun android.content.Context.findComponentActivity(): androidx.activity.ComponentActivity? {
    var c: android.content.Context = this
    while (c is android.content.ContextWrapper) {
        if (c is androidx.activity.ComponentActivity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 知识库现在放在哪 —— 以及「要同步就得搬家」这件事。
 *
 * 三态：
 * 1. **系统版本不支持**（Android 11 以下）：说明清楚为什么不行。不显示「去授权」按钮——
 *    给一个点了没用的按钮比不给更糟（S5-e 的教训）；
 * 2. **支持但没权限**：这是唯一的可操作态。讲清「为什么要这个权限」和「代价是什么」，
 *    再给一个直达系统设置的按钮；
 * 3. **已有权限**：只显示路径（顶栏已经显示了），不再啰嗦。
 *
 * 权限是 App 切到后台、用户去设置里改的，所以必须监听 ON_RESUME 重查：
 * 不重查的话，人开完权限切回来看到界面没变，会以为没开成功，然后反复去开。
 */
@Composable
private fun LocationCard(migrateMsg: String?, onAccessGranted: () -> Unit) {
    val context = LocalContext.current
    var hasAccess by remember { mutableStateOf(LibraryRoot.hasAccess(context)) }
    // 不引 LocalLifecycleOwner（这个工程没依赖 lifecycle-runtime-compose，ui 里的那个已废弃）：
    // 直接从 Context 往上找 Activity 拿 lifecycle。LocalContext 在多主题包装下可能是
    // ContextThemeWrapper，所以要沿着 baseContext 爬，不能直接强转。
    val activity = remember(context) { context.findComponentActivity() }

    DisposableEffect(activity) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val now = LibraryRoot.hasAccess(context)
                // 只在「从无到有」时回调：每次回前台都搬一次是白费力气，
                // 而且会把 migrateMsg 反复覆盖
                if (now && !hasAccess) onAccessGranted()
                hasAccess = now
            }
        }
        activity?.lifecycle?.addObserver(obs)
        onDispose { activity?.lifecycle?.removeObserver(obs) }
    }

    if (!LibraryRoot.supported()) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
            shape = Rd.card,
            colors = CardDefaults.cardColors(containerColor = Surface2.inset()),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(Modifier.padding(Sp.cardPad), verticalArrangement = Arrangement.spacedBy(Sp.xs)) {
                Text("这个系统版本不能放到公共目录", style = Ty.row())
                Text("同步用不了；数据、改、复习都正常。", style = Ty.body())
            }
        }
        return
    }

    if (hasAccess) {
        // 已授权：路径在顶栏，这里只在刚搬完时给一句结果，之后整块消失
        val m = migrateMsg ?: return
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
            shape = Rd.card,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Text(
                m,
                modifier = Modifier.padding(Sp.cardPad),
                style = Ty.body(),
            )
        }
        return
    }

    // 需要授权：这张卡唯一的动作就是「去系统设置」，所以整张卡用 tertiaryContainer
    // 提示「这是个待办」，按钮给 filled 的主操作语气
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Sp.screen, vertical = Sp.xs),
        shape = Rd.card,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.padding(Sp.cardPad), verticalArrangement = Arrangement.spacedBy(Sp.sm)) {
            Text("要同步，得先把知识库搬到公共目录", style = Ty.section())
            Text(
                "微力同步读不到 App 私有目录。授权后知识库会放到 " +
                    LibraryRoot.publicRoot().absolutePath + "，微力那边指向同一个目录就行。",
                style = Ty.body(),
            )
            // 权限范围是不可逆操作的代价，属于知情权，不算「UI 味」——留。
            Text(
                "这个权限是「所有文件访问」，范围是全机。本应用只碰 Condense 这一个子目录，" +
                    "但权限本身收不窄。",
                style = Ty.caption(),
            )
            Button(onClick = { LibraryRoot.openSettings(context) }) {
                Text("去系统设置授权")
            }
        }
    }
}

/**
 * 同步冲突（S7-A）。
 *
 * 两种异常，后果都不是「显示不对」而是**数据进不来**：
 *
 * 1. **冲突副本**：同步工具在「同一个文件两边都改过」时不会合并，把其中一边
 *    另存成 `<原名>.sync-conflict-<时间>-<设备ID>.md`。判据已把它排除在节点之外
 *    （否则会出现两个同名节点、写操作只能命中主文件），但**里面的改动也还没进来**，
 *    所以必须报出来。
 * 2. **同名节点**：两个文件声明同一个 title。写操作靠 title 反推路径，
 *    这时只能命中一个。这是比冲突副本更早的警报——任何来源都可能造出来。
 *
 * 现在只能看见、还不能自动合（合并是 S7-C 的事）。所以文案写清「去电脑上看」，
 * 不写「即将支持」——说了要做的功能没做，比不说更消耗信任。
 */
@Composable
private fun ConflictCard(s: KnowledgeSnapshot, onOpen: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (s.conflicts.isNotEmpty()) {
                Text("${s.conflicts.size} 份同步冲突副本", fontWeight = FontWeight.Medium)
                // 标题已经说了「冲突副本」，下面这句是同义复述（少字原则）。
                // 真正要留的是「改动还没进来」这个后果——它是用户判断要不要处理的依据。
                Text("里面的改动还没进图谱。", style = Ty.body())
                // 只列前 5 份：这一页是验收页，不是日志查看器
                s.conflicts.take(5).forEach {
                    Text(
                        "· $it",
                        style = Ty.caption(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (s.conflicts.size > 5) {
                    Text("…还有 ${s.conflicts.size - 5} 份", style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.height(6.dp))
                // 动作走 ActionPill(PillTone.DANGER)：整颗药丸都是命中区（原来靠
                // 「clickable 在 padding 之前」手动保证），命中区/禁用态/语气由基元统一给；
                // 危险语气仍是 error 色，不换成通用色。
                ActionPill(
                    text = "逐份处理",
                    onClick = onOpen,
                    tone = PillTone.DANGER,
                )
            }
            if (s.duplicateTitles.isNotEmpty()) {
                if (s.conflicts.isNotEmpty()) Spacer(Modifier.height(6.dp))
                Text("${s.duplicateTitles.size} 组同名节点", fontWeight = FontWeight.Medium)
                Text("写操作只能命中其中一个，另一个改不到。", style = Ty.body())
                s.duplicateTitles.entries.take(3).forEach { (title, files) ->
                    Text(
                        "「$title」← ${files.joinToString(" / ")}",
                        style = Ty.caption(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsCard(s: KnowledgeSnapshot, debug: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        // 静态分层用容器角色（surfaceContainerLow），不再直接铺 surfaceVariant
        colors = CardDefaults.cardColors(containerColor = Surface2.card()),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                // 数字滚一下（S28）：「重新读取」之后四个数一起跳，读者分不清
                // 是「数据变了」还是「页面换了」。滚动把变化限制在数字本身。
                StatNum("节点", s.nodes.size)
                StatNum("陈述", s.statementCount)
                StatNum("边", s.edgeCount)
                StatNum("正式", s.formalCount)
            }
            // 耗时是「两份实现是否一致」的体温计，只有开发者要读。
            // 普通用户看到 380ms 的解析时间只会怀疑「是不是卡」。
            if (debug) {
                Text(
                    // 内核引擎一趟读完（不区分扫/解），分开报「扫描 0ms」会让人以为省了时间
            if (s.scanMs == 0L) "内核一次读取 ${s.parseMs}ms · ${s.fileCount} 个文件"
            else "扫描 ${s.scanMs}ms · 解析 ${s.parseMs}ms · ${s.fileCount} 个文件" +
                        (if (s.skippedJunk > 0) " · 忽略 ${s.skippedJunk} 个系统元数据（._*）" else "") +
                        (if (s.errors.isEmpty()) "" else " · ${s.errors.size} 个失败"),
                    style = Ty.body(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 失败率是「两份实现是否一致」的体温计：一个大于 0 就要查，不能当噪声。
            // 只报一句（少字原则）：原来这里和下面各有一条说同一件事的失败提示。
            if (s.errors.isNotEmpty()) {
                Text(
                    "${s.errors.size} 个文件读不出来",
                    style = Ty.body(),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, style = Ty.section(), fontWeight = FontWeight.SemiBold)
        Text(label, style = Ty.caption(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 会滚的数字。字数变化时不跳版（比如 999 → 1000），因为它滚的是「值」不是「字符串」。 */
@Composable
private fun StatNum(label: String, value: Int) {
    val v by animateIntAsState(
        targetValue = value,
        // 数字滚上去是效果量（没有空间位移），走 effects 档不回弹。
        animationSpec = Motion.slowEffects(),
        label = "stat_$label",
    )
    Stat(label, "$v")
}

@Composable
private fun ErrorCard(s: KnowledgeSnapshot) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${s.errors.size} 个文件解析失败", fontWeight = FontWeight.Medium)
            // 只列前 5 条：这一页是验收用的，不是日志查看器
            s.errors.take(5).forEach { e ->
                Text("· ${e.file}", style = MaterialTheme.typography.bodySmall)
                Text("  ${e.message}", style = MaterialTheme.typography.labelSmall)
            }
            if (s.errors.size > 5) {
                Text("…还有 ${s.errors.size - 5} 个", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun EmptyHint(s: KnowledgeSnapshot, debug: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        // 静态分层用容器角色（surfaceContainerLow），不再直接铺 surfaceVariant
        colors = CardDefaults.cardColors(containerColor = Surface2.card()),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("这个目录里还没有 md", fontWeight = FontWeight.Medium)
            // 普通用户的解法是「导入」或等同步；adb push 是开发者才有的手段
            if (debug) {
                Text(
                    "adb push <PC 的 nodes 目录>/. ${s.root.absolutePath}/",
                    style = Ty.body(),
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
            } else {
                Text("用「导入」把节点拿进来，或配好微力同步。", style = Ty.body())
            }
        }
    }
}

/* 状态色统一走 Theme.kt 的 nodeStatusColor()（S48）：原来这里和抽屉各有一份
 * 相同的 when，脑图还有第三份，改一处必然漏另外两处。 */

@Composable
private fun NodeRow(n: CondenseNode, onOpen: (String) -> Unit) {
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    // 用「最近一次构建的方式」当副标记：extract / reflow / merge 一眼能看出这节点怎么来的。
    // 静态分层走容器角色（surfaceContainerHigh）+ M3 形状阶，不再铺 surfaceVariant / 手写圆角。
    // 没有构建记录时不传 trailingContent：M3 的尾槽自带内边距，空槽会白占一截。
    val builtBadge: (@Composable () -> Unit)? =
        if (n.built.isNotEmpty()) ({
            Box(
                Modifier
                    .background(Surface2.inset(), Rd.small)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(n.built.last().via, style = MaterialTheme.typography.labelSmall)
            }
        }) else null
    // 可点行 = M3 1.5.0 新重载的 onClick + onLongClick 变体：
    // 点=去脑图看它（这一行的下一件事一定是「看内容」），长按=复制标题
    // （手机上没有「复制节点名」的路子，而引用一个概念最先要的就是名字）。
    // 命中区、role、状态层、长按的读屏标签全部由规范给，不再外挂 combinedClickable。
    ListItem(
        onClick = {
            Haptics.confirm(view)
            onOpen(n.title)
        },
        onLongClick = {
            clipboard.setText(AnnotatedString(n.title))
            Haptics.confirm(view)
        },
        onLongClickLabel = "复制标题",
        supportingContent = {
            Text(
                "${n.status.label} · ${n.statements.size} 条陈述" +
                    if (n.edges.isEmpty()) "" else " · ${n.edges.size} 条边",
                style = Ty.caption(),
            )
        },
        leadingContent = {
            // 状态圆点：颜色是**信息**（nodeStatusColor 的语义色），不是装饰——只换容器，不换结构
            Box(Modifier.size(8.dp).background(nodeStatusColor(n.status), CircleShape))
        },
        trailingContent = builtBadge,
        modifier = Modifier.fillMaxWidth(),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text(
            n.title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 材料 → 图谱（S10-6）。
 *
 * Web 端这条路是「导入原材料 → 点提取 → 后台逐篇调模型」。手机端要能独立完成同一件事，
 * 否则「独立可用」只做到「读和改」，加不了新知识。
 *
 * 三条与 Web 端对齐的纪律：
 *  1. **文件名是材料的身份**，同名不覆盖；提取过的用标记文件记住（原文一个字节都不改）；
 *  2. 提取是**逐篇串行**：一篇失败不拖累整批，进度必须看得见（模型一篇要几十秒）；
 *  3. 出来的节点一律「候选」，且每条陈述带引文或明确标成推断——「可核对」是底线。
 */
/** S53：单篇提取的硬超时。正常耗时实测 22~190 秒，这里留足余量，
 * 但远早于「让人等一小时」—— 实测出现过 5055 秒才抛超时的情形。 */
private const val EXTRACT_HARD_TIMEOUT_MS = 20 * 60 * 1000L

/**
 * 材料正文超过「一段半」（1.5 × 每段字数）就**直接分段**，不去先试一次整篇（S192 / S236）。
 *
 * 起因：真机实测（vivo PD2408，2026-12-07）8k 字的整篇请求在 11~100 秒之间被系统掐断、
 * 0 个节点可捡；同一时期 13 秒内跑完的请求一次都没断。所以这条线划在「必定超时」的区间上，
 * 而不是等它失败一次再切段——那一次整篇的钱是白花的。
 *
 * 原来是写死的 1500（= 900 的 1.67 倍）。S236 把段大小做成可调之后，门槛必须跟着走：
 * 写死 1500 的话，用户把段调到 400 想要更稳，1200 字的材料仍会先整篇跑一次，设置等于没生效。
 */
private fun directSplitThreshold(target: Int): Int = target * 5 / 3

/** S140：面板只保留两路流最近这么多字。正文可能是几万字 JSON，不能全量塞进 Compose state。 */
private const val LIVE_TAIL_CHARS = 1_200

/**
 * S230：进行中通知的**兜底刷新**间隔。
 *
 * 流式帧到来时（约 100ms 一帧）每 5 秒推一次通知就够了；但当模型在想、在重连、
 * 或者网关卡住时，onDelta 根本不来——通知就停在最后一次推送的那一刻，
 * 用户盯着一条几分钟不动的「正在提取」，判断不出是还在跑还是死了。
 *
 * 所以再加一条只跟时间有关的节拍：每 10 秒推一次当前字数，并在正文里写
 * 「N 秒无新数据」。数字停了但有节拍 = 还活着只是没数据；节拍也没了 = 进程出事。
 * 10 秒是折中：再密会被系统限流，再疏则「卡住」和「在跑」在体感上分不开。
 */
private const val NOTIF_TICK_MS = 10_000L

@Composable
private fun MaterialsCard(
    s: KnowledgeSnapshot?,
    libraryKey: String,
    onChanged: () -> Unit,
    /** S256：提取入口交给 Agent（材料名 → 开新会话开跑）。 */
    onExtractViaAgent: (List<String>) -> Unit = {},
) {
    val ctx = LocalContext.current
    // S59：**不能是 rememberCoroutineScope()**。切 tab 时 Pager 把这页从组合里摘掉，
    // Composable 的 scope 跟着取消，提取就成了半截。交给进程级的 ExtractRunner。
    val scope = ExtractRunner.scope
    // 用库路径做 key：切库之后材料列表必须重读，否则显示的是上一个库的原材料。
    //
    // S181：**不能在组合里同步读**。`Materials.list` 走 JNI op 读 `raw/`，
    // 在 MediaProvider 忙的时候一次要几百毫秒到几秒；而它原来写在 remember 的
    // 初始化里 —— 每次这页被 Pager 组合出来，主线程就卡在那儿。真机 ANR 堆栈
    // （2026-12-06 23:41）= 主线程卡在 CoreBridge.nativeOp → materialList。
    // 现在初值给空表，进组合后异步读，回来再换。
    var list by remember(libraryKey) { mutableStateOf(emptyList<CoreOps.Material>()) }
    val loadScope = rememberCoroutineScope()
    var busy by ExtractRunner.busyState
    // S49：提取一篇要等 2~3 分钟，屏幕一灭 App 就退到后台，长连接容易被系统回收。
    // 只在提取/导入期间保持常亮，结束立刻放开——这是 App 自己的窗口属性，
    // 不碰用户的系统设置（屏幕超时、亮度一律不动）。
    val rootView = LocalView.current
    DisposableEffect(busy) {
        rootView.keepScreenOn = busy
        onDispose { rootView.keepScreenOn = false }
    }
    var progress by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var isErr by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    // 粘贴文字导入（S30）
    var showPaste by remember { mutableStateOf(false) }
    // 抽屉收起不丢稿（S32）：这里的 rememberSaveable 由 SavedSheet 负责存/还。
    val sheetHolder = rememberSaveableStateHolder()

    // 提取过程（S35）：面板只读这份状态，不自己推算进度
    // S59：这三个原本是 remember —— 切 tab 回来全变回 null/false，
    // 任务还在后台跑，面板却是空的。委托到进程级单例，与 scope 同生命周期。
    var extract by ExtractRunner.runState
    var showExtract by ExtractRunner.showState
    /** 正在等第二下的材料名（移除是两下确认，S39） */
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    /** 全局撤销条（S41）：移除是可撤销的，条子挂在 AppRoot 上 */
    val undo = LocalUndo.current
    var extractJob by ExtractRunner.jobState
    // S53：当前在飞的请求对象。取消 / 硬超时要能 disconnect 它——
    // 协程取消只能把 Job 标成 cancelled，中断不了阻塞的 socket read。
    // S57 最后一环：Realme/ColorOS 的后台管控无视前台服务 + CPU/Wi-Fi 锁
    // （实测三层全在仍 95 秒 abort），只有进了电池优化白名单才能后台跑完
    // （实测加白名单后 187 秒 HTTP 200）。所以面板里要给用户一个可执行的入口。
    // S161：同一个事实的**肯定式**说法。失败提示里要判断「在不在白名单」，
    // 用否定式推（!batteryWarning）容易在低版本上反过来。
    val ignoringBatteryOpt = VendorKeepAlive.isInBatteryWhitelist(ctx)
    // S162：提示条件从「不在白名单」扩成「不在白名单 **或** 这台机器有第二层管控」。
    //
    // vivo V2408A 实测（2026-12-11）：`dumpsys deviceidle whitelist` 命中、
    // 前台服务 isForeground=true、Wi-Fi 锁在、CPU 锁也取了——息屏 3 分钟后
    // `dumpsys power` 里这盏锁被标成 `DISABLED mIsFrozen`，`/proc/<pid>/stat`
    // 的 utime 连续十几分钟零增长。也就是说**白名单开了照样被冻**，
    // 原来那句「请允许忽略电池优化」在这类机器上会把人引到一个已经开着的开关，
    // 用户按提示做完、问题照旧，比不提示更糟。
    val vendorLayer = VendorKeepAlive.hasVendorLayer()
    // S227：唯一实测有效的开关是「系统绑定一个无障碍服务」。
    //
    // 对照实验（vivo PD2408 / Funtouch 15，同一 app 四个子进程，同时切后台，
    // 同时读 cgroup.freeze）：只开 specialUse 前台服务 = 冻；加静音音频 = 冻；
    // 加 location 类型与 60 秒定位订阅 = 冻；加一个被系统绑定的**空**无障碍服务
    // = 不冻。反过来把定位权限撤掉、只留无障碍，四个进程全都不冻；关掉无障碍
    // 再测，全部 15～30 秒内冻住。结论：绑定即可，跟声明什么类型、有没有在放
    // 音频 / 定位无关，而且是**整个 UID** 生效，不只是那个子进程。
    val a11yOn = A11yKeep.isEnabled(ctx)
    val batteryWarning = !a11yOn && (!ignoringBatteryOpt || vendorLayer)
    // S162：按钮文字必须和它真正会打开的那个页面一致，否则「去开启」点进去是
    // 一个已经开着的开关，用户会以为点错了。
    val batteryAction = if (ignoringBatteryOpt) "去设置" else "去开启"
    // 面板上那句话必须按「这台机器真正缺哪一层」来写。
    val batteryHint = when {
        !ignoringBatteryOpt && vendorLayer ->
            "切到后台会被这台手机掐断连接。先允许「忽略电池优化」，再到电池设置里允许后台高耗电。"
        !ignoringBatteryOpt ->
            "切到后台会被这台手机掐断连接，请允许「忽略电池优化」。"
        vendorLayer ->
            // S226/S227 真机实测（vivo PD2408 / Funtouch 15）：`KEYCODE_HOME` 切到桌面
            // 约 15 秒后进程被冻，`cgroup.freeze` 变 1；唤醒锁、前台服务、
            // 「允许后台高耗电」、自启动、最近任务锁定、换前台服务类型、静音音频、
            // 定位订阅——一个都没挡住。唯一有效的是下面这条路。
            "这台手机切到后台约 15 秒就会冻结凝结，提取停在原地，切回来才继续。" +
                "实测唯一有效的是开系统「无障碍」里的那个开关：点「去开启」→ 找到" +
                "「凝结后台保活」→ 打开。它不读屏幕内容、不执行任何操作，只让系统别冻结本应用；" +
                // S229：别再说「去系统那一页关掉」——现在升级/强制停止后会自动写回，
                // 在系统页关掉下次冷启动还会长回来。要关就在这里关（设置 → 后台保活），
                // 那条路会把系统里的绑定一起摘掉。说错了比不提示更糟。
                "要关的时候在「设置 → 后台保活」里关（会连系统里的绑定一起摘掉）。"
        else ->
            "这台手机切到后台约 15 秒就会冻结凝结，提取停在原地，切回来才继续" +
                "（实测电池白名单、允许后台高耗电、前台服务类型都挡不住）。" +
                "点「去设置」可以再试着开「自启动 / 后台运行」；" +
                "不开也能用，只是切后台期间会暂停。"
    }

    /**
     * 打开能真正解决问题的那个开关。
     *
     * S162：原来只有 AOSP 的「忽略电池优化」一条路——在 vivo 上这条路终点是
     * 「已允许」，用户点完什么也没改变。
     *
     * S226：vivo 上真正能用的入口是隐式 action
     * `com.iqoo.powersaving.battery.high.power.jump`（落到 `BackgroundHighUsageActivity`，
     * 一张带开关的应用列表）。**标准 action 在 vivo 上会开出一个纯黑屏**，
     * 详见 [VendorKeepAlive.openHighPowerSettings] 的实测表。
     */
    fun openBatterySettings() {
        // S227：厂商管控机型上先把用户送到唯一有效的那个开关——系统无障碍页。
        // 送不到（极少见，标准 action 各 ROM 都实现了）再退回原来的电池链路。
        if (vendorLayer && !a11yOn && A11yKeep.openSettings(ctx)) return
        if (!ignoringBatteryOpt) {
            if (VendorKeepAlive.openBatteryOptimization(ctx)) return
        }
        if (VendorKeepAlive.openHighPowerSettings(ctx)) return
        // 高耗电页进不去就退到自启动管理：有些 ROM 只有那一层拦后台。
        if (VendorKeepAlive.openAutoStartSettings(ctx)) return
        // S166：最后一层。到这里说明厂商页面在这台机器上一个都解析不到，
        // 与其点了没反应，不如送到应用详情页——「电池」和「耗电管理」都在里面。
        VendorKeepAlive.openAppDetails(ctx)
    }

    var activeApi by ExtractRunner.apiState
    // S57：通知权限在点「提取」时才问——此时用户知道为什么要通知。
    // 拒绝也不拦提取：前台服务的保活不依赖通知能不能显示，只是用户看不见进度。
    val notifPerm = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 拒绝就拒绝，不二次打扰 */ }

    fun refresh() {
        loadScope.launch {
            val l = withContext(Dispatchers.IO) { Materials.list(ctx) }
            list = l
        }
    }
    LaunchedEffect(libraryKey) { refresh() }

    // 从后台回来时重读一次（S60）。提取可能整炉都在后台跑完，
    // 那期间的 refresh() 用户没看见；回来时 Activity 只是 resume，
    // Composable 不重组，list 就一直停在离开前的旧值。
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 确认态 5 秒后自己撤回：用户点了「移除」又改主意，不留一个一直等着被点的按钮。
    // 5 秒而不是 3 秒：3 秒是「刚看清这几个字就得抬手」，实测自己都会错过（见 progress S39）。
    LaunchedEffect(confirmRemove) {
        if (confirmRemove != null) {
            delay(5_000)
            confirmRemove = null
        }
    }

    // 这里**不能**取消提取（S59 第二轮修复）。
    //
    // 原来写的是「卡片被移出组合时（切库、退出页面）把任务停掉」。问题是
    // Composable 分不清「切 tab」和「换库」—— Pager 摘页和换库走的是**同一个
    // onDispose**。用户切几下 tab，提取就在后台被杀，切回来看到「已停止」。
    //
    // S59 第一轮只把 scope 和状态搬到进程级（ExtractRunner），漏了这里：
    // Job 没被 scope 取消，却被 onDispose 主动 cancel 了。上一轮的插桩验证还
    // 假阳性通过了——因为切得不够狠，数据页压根没被销毁。
    //
    // 真正该停的只有两处，都放在明确的地方：
    //   · 用户点「停止」→ ExtractSheet 的 onCancel
    //   · 换库 → MainActivity 的切库回调（旧库的提取写不进新库）
    // 切 tab / 退出页面**不该停**：前台服务还在，用户就该能切回来看进度。

    LaunchedEffect(libraryKey) { refresh() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        importing = true
        msg = null
        scope.launch {
            val (ok, bad) = withContext(Dispatchers.IO) {
                var added = 0
                val problems = mutableListOf<String>()
                for (u in uris) {
                    // 名字必须查 OpenableColumns（S37）：`lastPathSegment` 在 SAF 里是
                    // provider 的内部 id（`msf:1000000184`），拿它判扩展名会把**所有**文件拒掉。
                    val picked = SafName.displayName(ctx, u)
                    val name = SafName.materialName(picked)
                    if (name == null) {
                        problems += "「${picked ?: "未命名"}」不是 .md / .txt"
                        continue
                    }
                    // 体积闸（S111）：先看大小，超限就不读——读进来才判超限的话，
                    // 用户点错一个大文件就是一次 OOM 崩溃，而且崩在导入回调里。
                    val size = runCatching {
                        ctx.contentResolver.openFileDescriptor(u, "r")?.use { it.statSize }
                    }.getOrNull() ?: -1L
                    ImportSize.rejectIfTooBig(size)?.let {
                        problems += "$name：$it"
                        return@let
                    }
                    if (size > ImportSize.MAX_BYTES) continue
                    val text = runCatching {
                        ctx.contentResolver.openInputStream(u)?.use { ImportSize.readText(it) }
                    }.getOrNull()
                    if (text == null) {
                        problems += "$name 超过 2MB 或读不出来"
                        continue
                    }
                    val err = Materials.put(ctx, name, text)
                    if (err == null) added++ else problems += "$name：$err"
                }
                added to problems
            }
            importing = false
            refresh()
            isErr = ok == 0 && bad.isNotEmpty()
            msg = buildString {
                if (ok > 0) append("已收 $ok 篇材料")
                if (bad.isNotEmpty()) {
                    if (isNotEmpty()) append("；")
                    append(bad.take(2).joinToString("；"))
                    if (bad.size > 2) append("…（共 ${bad.size} 个没收进来）")
                }
            }
        }
    }

    /**
     * 逐篇提取（S35 重写：过程可见、可停）。
     *
     * 串行是刻意的：并发打网关既容易撞限流，也看不出「卡在哪一篇」。
     *
     * 三件事和以前不一样：
     *  1. 每一步都把状态写进 [run]（第几篇 / 哪一段 / 带了什么去 / 模型回了什么），
     *     面板只是**读**它，不做自己的进度推算；
     *  2. 可以停：停 = 不再开始下一篇。正在等模型的那一篇会完整收尾——
     *     半途丢掉比多等十几秒更糟（那次调用已经付过钱了）；
     *  3. 每篇开始前先量一遍原文（行数、疑似噪声行），**发出去之前**就能看到。
     */
    // S140：通知推送从这里的 LaunchedEffect 搬进 runExtract 的任务循环。
    // 旧版带 `showExtract` 条件：切 tab（组合被摘）或收起面板后就再也不 notify，
    // 前台服务还在后台跑，通知却定格在最后一次文案——这正是「出错还显示提取中」的一半原因。

    fun runExtract(targets: List<CoreOps.Material>) {
        if (targets.isEmpty()) return
        // 防重入（S111）：按钮虽然写了 enabled = !busy，但那个 `busy` 是**组合期**的值，
        // 同一帧里连点两下，第二次拿到的还是 false —— 两炉提取会同时跑、同一篇提两遍、
        // 还互相覆盖 extract 状态。状态本身是唯一的判据，就在入口再判一次。
        if (busy) return
        val cfg = ChatSettings.load(ctx)
        if (!cfg.configured) {
            isErr = true
            msg = "还没有配模型：先在脑图里打开一个节点的「对话」，填一次 Key（存在本机，不上传）"
            return
        }
        busy = true
        isErr = false
        msg = null
        ExtractRunner.stopRequested = false
        ExtractRunner.abortRequested = false
        val t0 = System.currentTimeMillis()
        extract = ExtractRun(
            total = targets.size,
            startedAt = t0,
            itemStartedAt = t0,
            log = listOf("${clock(t0)} 开始，共 ${targets.size} 篇"),
        )
        showExtract = true
        // 用 applicationContext：提取能跑十几分钟，Activity 期间可能被回收，
        // 通知/服务调用不该攥着一个可能已销毁的 Activity。
        val appCtx = ctx.applicationContext
        // 通知标题也是状态：出现过失败就一直带「提取出现问题」，
        // 直到整批结束——不能下一篇一开始又变回「正在提取」把错误盖掉。
        // S140 QA：放进程级，面板「停止」按钮才能改，5 秒节流推送也不会覆盖回去。
        ExtractRunner.notifTitle = TITLE_RUNNING
        fun pushNotif(text: String, title: String? = null) =
            ExtractService.update(appCtx, text, title ?: ExtractRunner.notifTitle)
        /**
         * S230：进行中通知的唯一出口——流式帧每 5 秒一次、兜底节拍每 10 秒一次，
         * 两路都走这里，才不会出现「一个说有分段、一个说没有」这种自相矛盾。
         *
         * 标题带会动的数字，正文只留明细；分段跑的篇在正文前面缀上「分段 x / y」。
         */
        fun pushStreamNotif(index: Int, stage: ExtractStage, think: Int, text: Int, idle: Int = -1) {
            val chunk = extract?.chunkLabel.orEmpty()
            val line = extractNotifLine(index, targets.size, stage, think, text, idle)
            pushNotif(
                if (chunk.isBlank()) line else "$chunk · $line",
                extractNotifTitle(ExtractRunner.notifTitle, index, targets.size, think, text),
            )
        }
        // S57：S56 在 Realme 上 4/4 复现——点完提取只要切走（哪怕 30 秒），
        // 回来那一秒连接就被系统 abort。提取一开始就抬成前台服务，
        // 让这几分钟里进程一直保持前台优先级。
        ExtractService.start(
            appCtx,
            extractNotifLine(0, targets.size, ExtractStage.PREPARE, 0, 0),
            // S230：起手这一条也带篇数——多篇时「第 1 / 25 篇」比光秃秃的「正在提取」
            // 能让人一眼确认自己点的是整批还是单篇。
            extractNotifTitle(TITLE_RUNNING, 0, targets.size, 0, 0),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // 流式节流：IO 线程算时间戳，主线程写 state
        var lastDeltaPush = 0L
        var lastNotifPush = 0L
        /**
         * S230：最后一次真正收到数据的墙钟时刻。给通知里的「N 秒无新数据」用。
         *
         * 用 AtomicLong 而不是普通 var：写的是 IO 线程（onDelta 回调），读的是主线程
         * 的兜底节拍，两个线程之间没有别的同步点。这里只需要「大致准」，
         * 不需要拿锁去争——它只影响一句话要不要显示。
         */
        val lastDataAt = java.util.concurrent.atomic.AtomicLong(0L)
        /** S230：兜底节拍协程，整炉共用一条；收尾时取消。 */
        var notifTicker: kotlinx.coroutines.Job? = null
        /** 最后一帧的累计字数：整段收齐后强制 flush，补上节流吃掉的尾部。 */
        var lastDeltaSeen: ChatDelta? = null
        /** 每篇递增：让迟到的主线程 post 旧快照失效，不覆盖 flush 后的最终值。 */
        val streamGen = java.util.concurrent.atomic.AtomicInteger(0)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        // S140：两路流的尾部窗口只在 IO 线程累加；主线程只接 600ms 一次的快照。
        // 只保留最近 LIVE_TAIL_CHARS 字，长 JSON 不会把整块状态搬来搬去。
        val thinkingBuf = StringBuilder()
        val textBuf = StringBuilder()
        var lastAttempt = 0
        fun appendTail(sb: StringBuilder, chunk: String) {
            sb.append(chunk)
            if (sb.length > LIVE_TAIL_CHARS) sb.delete(0, sb.length - LIVE_TAIL_CHARS)
        }
        extractJob = scope.launch {
            // 账本要在 finally 里读得到，所以放在 try 外。S140：连初始化也进 try，
            // 以前 ChatApi/nodesDir/rawDir 抛异常时 finally 根本不执行——busy 不复位、
            // 通知不撤、错误不显示，按钮永远显示「提取中…」。
            var tally = ExtractTally()
            var fatal: String? = null
            try {
                val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
                // S53：把 api 暴露给「停止」按钮和超时看门狗，好让它们能真正断开连接。
                activeApi = api
                // 累计账本从 runExtract 里搬进 ExtractTally（S112）：纯数据 + 纯函数才测得了。
                val nodesDir = KnowledgeStore.nodesDir(ctx)
                val rawDir = Materials.rawDir(ctx)
                // S230：通知的兜底节拍。
                //
                // 为什么需要：流式帧到来时每 5 秒会推一次通知，但帧**不来**的时候
                // （模型长思考、网关断线重连、网络被掐住）onDelta 一声不响，
                // 通知就冻在最后一次推送的那句话上——用户盯着一条几分钟不变的
                // 「正在提取」，判断不出是还在跑还是已经死了。多篇提取尤其明显：
                // 单篇时他大概还在盯着面板，多篇时他切走了，只剩通知这一条线索。
                //
                // 这条只跟时间走：每 10 秒推一次当前字数，安静超过 15 秒就在正文里
                // 写「N 秒无新数据」。于是三种状态可分：
                //   字数在涨        = 正在收；
                //   字数不动、秒数在涨 = 进程活着，但模型/网络那头停了；
                //   通知彻底不动     = 进程出事了（这时该看 diag.log）。
                notifTicker = launch {
                    while (true) {
                        delay(NOTIF_TICK_MS)
                        val r = extract ?: break
                        // 出错 / 停止中：标题是结论，不能被「第几篇」盖回去。
                        if (ExtractRunner.notifTitle != TITLE_RUNNING) continue
                        if (r.finished) break
                        // 只在「等模型」阶段补：准备与落盘都是几秒钟的事，
                        // 那会儿新消息很快就来，不需要节拍插嘴。
                        if (r.stage != ExtractStage.WAIT) continue
                        val idle = ((System.currentTimeMillis() - lastDataAt.get()) / 1000).toInt()
                        pushStreamNotif(r.index, r.stage, r.thinkingChars, r.streamChars, idle)
                        // 只在「安静」时记账。正常输出时每 10 秒一条会把 diag.log 刷满
                        // （那个文件只留最后 120 行），而真正要事后回答的问题是
                        // 「那一炉到底卡了多久」——正好是这一条。
                        if (idle >= NOTIF_QUIET_SEC) {
                            Diagnostics.append(
                                "extract 通知节拍：${idle}s 无新数据（第 ${r.index + 1}/${r.total} 篇，" +
                                    "已收 ${r.streamChars} 字）",
                            )
                        }
                    }
                }
                for ((i, m) in targets.withIndex()) {
                    // S140 QA：点停止 = 不再开始下一篇。用标志拦在循环开头，
                    // 不 cancel Job，当前篇才能把已付费的回复收完并落盘。
                    if (ExtractRunner.stopRequested) {
                        extract = extract?.copy(cancelled = true, finished = true)
                        break
                    }
                    ensureActive() // 切库等外部取消仍走原来的路径
                    val it0 = System.currentTimeMillis()
                    extract = extract?.copy(
                        index = i,
                        name = m.name,
                        stage = ExtractStage.PREPARE,
                        itemStartedAt = it0,
                        facts = PromptFacts(),
                        promptSystem = "",
                        promptUser = "",
                        replyChars = 0,
                        replyHead = "",
                        streamChars = 0,
                        streamTail = "",
                        thinkingChars = 0,
                        thinkingText = "",
                        streamText = "",
                        streamPhase = StreamPhase.IDLE,
                        hasThinking = false,
                        // S230：新的一篇从「没在分段」起算，别把上一篇的段号带过来。
                        chunkLabel = "",
                        log = (extract?.log ?: emptyList()) + "${clock(it0)} 第 ${i + 1} 篇：${m.name}",
                    )
                    pushStreamNotif(i, ExtractStage.PREPARE, 0, 0)
                    // 新的一篇：两路流清空，别把上一篇的尾巴留在新一篇的面板上。
                    thinkingBuf.clear()
                    textBuf.clear()
                    lastAttempt = 0
                    lastDeltaPush = 0L
                    lastDeltaSeen = null
                    streamGen.incrementAndGet()

                    // ── 1. 准备：读原文 + 扫噪声 + 拼提示词 ──
                    val prep: Result<Triple<String, CoreOps.ExtractPrompt, TextNoise.Report>> =
                        withContext(Dispatchers.IO) {
                            runCatching<Triple<String, CoreOps.ExtractPrompt, TextNoise.Report>> {
                                val text = Materials.file(ctx, m.name).readText()
                                // S147：空材料先拦下，绝不发给模型（真机实测会凭空生成节点并标已提取）。
                                blankMaterialReason(text)?.let { throw IllegalStateException(it) }
                                val prompt = CoreOps.extractPrompt(rawDir, nodesDir, m.name).getOrThrow()
                                Triple(text, prompt, TextNoise.scan(text))
                            }
                        }
                    val (srcText, prompt, noise) = prep.getOrElse { e ->
                        val why = e.message ?: e.javaClass.simpleName
                        extract = failOne(extract, i, m.name, why)
                        tally = tally.fail(m.name, why)
                        ExtractRunner.notifTitle = "提取出现问题"
                        pushNotif("第 ${i + 1} / ${targets.size} 篇失败：$why")
                        continue
                    }
                    // 用户消息里的「已知概念」段：数一下有几个，让摘要说得出话
                    val concepts = prompt.user.lineSequence()
                        .count { it.trimStart().startsWith("- ") }
                    extract = extract?.copy(
                        promptSystem = prompt.system,
                        promptUser = prompt.user,
                        facts = PromptFacts(
                            sourceLines = srcText.split('\n').size,
                            systemChars = prompt.system.length,
                            userChars = prompt.user.length,
                            knownConcepts = concepts,
                            noise = noise,
                        ),
                        log = (extract?.log ?: emptyList()) + "${clock(System.currentTimeMillis())} 准备好了：原文 ${
                            srcText.split('\n').size
                        } 行，疑似噪声 ${noise.noiseLines} 行，概念 $concepts 个",
                    )

                    // ── 2. 等模型（最久的一段，也是唯一不可细分的等待） ──
                    extract = extract?.copy(stage = ExtractStage.WAIT)
                    pushStreamNotif(i, ExtractStage.WAIT, 0, 0)
                    val sentAt = System.currentTimeMillis()
                    // S192：先决定这篇走哪条路。
                    //
                    // **长材料直接分段**：真机实测（vivo PD2408，2026-12-07）整篇 8k 字的请求
                    // 在 11~100 秒之间被系统掐断，同一时期 13 秒内跑完的请求一次都没断。
                    // 也就是说断的是「长连接」，不是「请求」。长材料整篇提，等于把把都赌
                    // 这条流能活三分钟——实测四次全输。所以长材料一开始就切段，
                    // 不再先白花一次整篇的钱。
                    //
                    // 短材料仍然整篇提（质量最好），只有整篇失败且 0 个节点时才切段兜底。
                    // 流式回调只写一份：整篇路径与分段兜底共用（S192）。
                    // 写两份的下场是「分段的字数不进面板、通知停在段末」——
                    // 用户看到的是卡住，不是失败。
                    var onStreamDelta: (ChatDelta) -> Unit = { d ->
                        lastDeltaSeen = d
                        // S230：记一笔「有数据了」，兜底节拍靠它判断安静了多久。
                        lastDataAt.set(System.currentTimeMillis())
                        // onDelta 在 IO 线程回调，Compose 的 state 只能主线程写。
                        // attempt 变了 = 网关断线重连、模型从头重发：缓冲必须清空，
                        // 否则用户会看到同一段字出现两遍。
                        if (d.attempt != lastAttempt) {
                            lastAttempt = d.attempt
                            thinkingBuf.clear()
                            textBuf.clear()
                            lastDeltaPush = 0L
                        }
                        val isThink = d.kind == ChatDelta.Kind.THINK
                        appendTail(if (isThink) thinkingBuf else textBuf, d.chunk)
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastDeltaPush >= 600) {
                            lastDeltaPush = nowMs
                            val think = thinkingBuf.toString()
                            val out = textBuf.toString()
                            val tChars = d.textChars
                            val hChars = d.thinkingChars
                            val phase = if (isThink) StreamPhase.THINKING else StreamPhase.WRITING
                            val gen = streamGen.get()
                            mainHandler.post {
                                // 迟到的旧快照不能覆盖篇末 flush 的最终值。
                                if (gen == streamGen.get()) {
                                    extract = extract?.copy(
                                        streamChars = tChars,
                                        streamTail = if (isThink) (extract?.streamTail.orEmpty())
                                        else d.chunk.takeLast(90),
                                        thinkingChars = hChars,
                                        thinkingText = think,
                                        streamText = out,
                                        streamPhase = phase,
                                        hasThinking = hChars > 0,
                                        // 又收到帧了 = 已经从「等前台」里恢复
                                        holdNote = null,
                                    )
                                }
                            }
                        }
                        // 通知 5 秒一推：任务在后台、面板收起时也要看得见状态在动。
                        // 不跟着 600ms 刷——通知栏频繁重绘会被系统限流。
                        //
                        // S230：篇数与字数挪进**标题**（extractNotifTitle），正文只留明细。
                        // 折叠状态下只露标题，数字留在正文里等于没显示——这是
                        // 「多篇时看不出还在不在工作」的直接原因。
                        if (nowMs - lastNotifPush >= 5_000) {
                            lastNotifPush = nowMs
                            // S230：篇数与字数挪进**标题**（extractNotifTitle），正文只留明细。
                            // 折叠状态下只露标题，数字留在正文里等于没显示——这是
                            // 「多篇时看不出还在不在工作」的直接原因。
                            pushStreamNotif(i, ExtractStage.WAIT, d.thinkingChars, d.textChars)
                        }
                    }
                    // 断点必须**在这里**就绑到盘上（S193 修正）：以前只在「整篇」分支里赋值，
                    // 而长材料（≥1500 字）走的是分段分支——分段路径拿到的 saveCkpt 是空 lambda，
                    // 节点只在内存里滚，盘上一个断点都没有。实测（RMX3357, 2026-12-08 00:42）
                    // 提取到一半 force-stop 后 `files/extract_ckpt` 目录根本不存在，
                    // 冷启动续跑无从谈起。也就是「杀后台就白跑」坏在这一行。
                    var saveCkpt: (ExtractCheckpoint) -> Unit = { cp ->
                        ExtractCheckpointStore.save(ctx.filesDir, cp)
                    }
                    val srcHash = ExtractCheckpointStore.hashOf(srcText)
                    val ckpt = ExtractCheckpointStore.load(ctx.filesDir, m.name, srcHash)
                        ?: ExtractCheckpoint(material = m.name, srcHash = srcHash)
                    if (!ckpt.isEmpty) {
                        // S169：进程被杀/后台超时后从盘上接着跑，日志要能证明
                        // 「这一轮不是从零开始」——否则只能靠节点数猜。
                        Diagnostics.append(
                            "extract 断点载入：${ckpt.nodeCount} 节点 / ${ckpt.edges.size} 边 · ${m.name}",
                        )
                    }
                    // S236：段大小由设置决定（设置 → 提取 → 分段大小），默认 900 与旧常量一致。
                    // 触发分段的门槛也跟着段大小走：材料超过「一段半」就直接切，不去先试一次整篇——
                    // 否则用户把段调到 400（想要更稳）时，一篇 1200 字还是先整篇跑一次，等于设置没生效。
                    val limits = ChunkLimits.of(AppPrefs.extractChunkChars(ctx))
                    val chunks = TextChunker.split(srcText, limits)
                    val directSplitChars = directSplitThreshold(limits.target)
                    val startChunked = chunks.size > 1 && srcText.length >= directSplitChars
                    if (startChunked) {
                        Diagnostics.append(
                            "extract 长材料直接分段：${srcText.length} 字 → ${chunks.size} 段" +
                                "（每段 ${limits.target} 字，上限 ${limits.max}）",
                        )
                    }
                    var outcome: ExtractStream.Outcome = if (startChunked) {
                        // 合成一个「没跑过」的失败，直接进下面的分段分支——
                        // 分段只有一条实现，不许出现第二份。
                        ExtractStream.Outcome.Failed("长材料直接分段（${srcText.length} 字）", 0, 0, 0, 0)
                    } else {
                    // S53：硬超时看门狗。readTimeout=900s 在真实网络里靠不住——实测有一次
                    // 挂到 5055 秒（84 分钟）才抛 SocketTimeoutException，用户眼里就是「一直在跑」。
                    // 而且协程取消中断不了阻塞的 socket，所以从另一条协程调 cancel() 断开连接。
                    val watchdog = launch {
                        delay(EXTRACT_HARD_TIMEOUT_MS)
                        Diagnostics.append("extract 硬超时 ${EXTRACT_HARD_TIMEOUT_MS / 1000} 秒，主动断开")
                        // 明确标成超时：用户没点停止，报「已取消」会让他以为自己取消了
                        api.cancel(ChatApi.CancelReason.TIMEOUT)
                    }
                    // S192：断点与流式回调提到 try 外面——分段兜底在 try 之后就发生，
                    // 它要用同一个断点、同一个回调。放里面的话「整篇失败 → 切段」那一步
                    // 根本拿不到这些，编译期就报「未解析的引用」（比运行期发现好）。
                    try {
                        // NonCancellable：用户点停止（或看门狗断开）后，这一块要把结果跑完再退出。
                        // 否则协程一取消就抛 CancellationException，下面的 UsageLog.append 永不执行——
                        // 实测 21:04 那次超时在 usage.jsonl 里就没落账，账单上凭空少了一次调用。
                        // S63：改成流式。非流式时这条 TCP 上 16 分钟没有一个字节，
                        // NAT / 运营商 / 省电任何一环都能把它当空闲连接回收
                        // （实测 994 秒后 SocketException: Software caused connection abort）。
                        // 流式后每几十毫秒有 data: 帧流过，连接不会被判空闲；
                        // 顺带把「模型正在写什么」显示给用户。
                        //
                        // S161：包一层 [ExtractStream]——断流了不从头再来，
                        // 而是把**已经完整收到的节点**带进下一次请求，只让模型补剩下的。
                        // 修复前这里是「重发整个 body」：真机实测主力机第一遍跑 272 秒被
                        // 系统 abort，重试从零再来还是断 → 整篇 0 节点、钱全白花。
                        val runner = ExtractStream(
                            call = { system, userText, onDelta ->
                                api.complete(
                                    system,
                                    userText,
                                    stream = true,
                                    onDelta = onDelta,
                                    // 思考写死开（2026-12-02 用户要求）：提取是「读懂材料」的活，
                                    // 关掉思考省下的那点时间，换的是漏概念、关系断。
                                    // 网关只有开/关两档，enabled 就是最大级（budget_tokens 被忽略）。
                                    thinking = true,
                                    // 收到一部分就交出去续，**不要**在这里从零重发。
                                    stopOnPartial = true,
                                )
                            },
                            // S161：用户喊停就别再发新一轮了。
                            // 断点每轮都写盘，下次提取从那儿接着来。
                            shouldStop = { ExtractRunner.stopRequested },
                            // S164：后台重发必被系统再掐一次——实测一炉 4 次请求全空。
                            // 什么都不捞到时先等回到前台，再发下一轮。
                            isForeground = { ExtractRunner.appInForeground },
                            onHold = { note ->
                                extract = extract?.copy(holdNote = note.ifBlank { null })
                            },
                        )
                        withContext(Dispatchers.IO + NonCancellable) {
                            runner.run(
                                checkpoint = ckpt,
                                system = prompt.system,
                                user = prompt.user,
                                onDelta = onStreamDelta,
                                onCheckpoint = saveCkpt,
                            )
                        }
                    } finally {
                        watchdog.cancel()
                    }
                    }
                    // ── S192：整篇一次都没跑通 → 切成几段再跑 ──
                    //
                    // 判据刻意窄：**失败且一个节点都没捡回来**。捞到过节点说明这条流
                    // 至少跑出过东西，续跑比切段更省；而「0 节点」意味着模型还在思考阶段
                    // 就被掐了，重发只是再买一次同样的失败（真机实测一炉 4 次全空）。
                    var chunked: ChunkedResult? = null
                    if (outcome is ExtractStream.Outcome.Failed && outcome.salvaged == 0 &&
                        !ExtractRunner.stopRequested && !ExtractRunner.abortRequested
                    ) {
                        // S237：「整篇」档（段大小 ≈ 1M 上下文）下 chunks 只有 1 段，拿它兜底
                        // 等于把同一个大请求原样再买一次——用户选整篇是想要一次更高的质量，
                        // 不是想被同一个请求反复卖。所以兜底一律换成默认 900 字切；
                        // 短材料（本来就切不出第二段）依旧返回 1 段，行为与以前一致。
                        val retryChunks = if (chunks.size > 1) chunks
                        else TextChunker.splitAsFallback(srcText)
                        if (!startChunked) {
                            Diagnostics.append(
                                "extract 整篇失败（${outcome.reason}），改分段：${retryChunks.size} 段 × ${retryChunks.joinToString("/") { it.length.toString() }}字",
                            )
                            extract = extract?.copy(
                                log = (extract?.log ?: emptyList()) +
                                    "${clock(System.currentTimeMillis())} 整篇一次没跑通，改成分 ${retryChunks.size} 段重跑",
                            )
                        }
                        run {
                            val chunkWatchdog = launch {
                                delay(EXTRACT_HARD_TIMEOUT_MS)
                                Diagnostics.append("extract 分段硬超时 ${EXTRACT_HARD_TIMEOUT_MS / 1000} 秒，主动断开")
                                api.cancel(ChatApi.CancelReason.TIMEOUT)
                            }
                            chunked = try {
                                withContext(Dispatchers.IO + NonCancellable) {
                                    runChunked(
                                        chunks = retryChunks,
                                        materialName = m.name,
                                        promptFor = { idx, total, text ->
                                            CoreOps.extractPromptText(
                                                rawDir, nodesDir,
                                                "${m.name}（第 ${idx + 1} / ${total} 段）", text,
                                            ).map { it.system to it.user }
                                        },
                                        call = { system, userText, onDelta ->
                                            api.complete(
                                                system, userText, stream = true,
                                                onDelta = onDelta, thinking = true, stopOnPartial = true,
                                            )
                                        },
                                        checkpoint = ckpt,
                                        onCheckpoint = saveCkpt,
                                        onChunk = { idx, total ->
                                            extract = extract?.copy(
                                                chunkLabel = "分段 ${idx + 1} / $total",
                                                log = (extract?.log ?: emptyList()) +
                                                    "${clock(System.currentTimeMillis())} 开始第 ${idx + 1} / $total 段",
                                            )
                                            pushStreamNotif(i, ExtractStage.WAIT, 0, 0)
                                        },
                                        onDelta = onStreamDelta,
                                        shouldStop = { ExtractRunner.stopRequested },
                                        isForeground = { ExtractRunner.appInForeground },
                                        onHold = { note ->
                                            extract = extract?.copy(holdNote = note.ifBlank { null })
                                        },
                                    )
                                }
                            } finally {
                                chunkWatchdog.cancel()
                            }
                            Diagnostics.append(
                                "extract 分段结果：完成 ${chunked.done}/${chunked.total} 段 · 节点 ${chunked.salvaged} · ${chunked.reason ?: "全部跑完"}",
                            )
                            outcome = when {
                                chunked.stopped -> ExtractStream.Outcome.Stopped(
                                    chunked.reason ?: "已停止",
                                    outcome.attempts + chunked.attempts, chunked.salvaged,
                                    outcome.inTok + chunked.inTok, outcome.outTok + chunked.outTok,
                                )
                                chunked.content != null -> ExtractStream.Outcome.Done(
                                    chunked.content,
                                    outcome.attempts + chunked.attempts, chunked.salvaged,
                                    outcome.inTok + chunked.inTok, outcome.outTok + chunked.outTok,
                                )
                                else -> ExtractStream.Outcome.Failed(
                                    chunked.reason ?: outcome.reason,
                                    outcome.attempts + chunked.attempts, chunked.salvaged,
                                    outcome.inTok + chunked.inTok, outcome.outTok + chunked.outTok,
                                )
                            }
                        }
                    }
                    // 分段信息定值：后面几处要读它，直接用可变变量会踩「捕获后无法 smart cast」。
                    val chunksInfo = chunked
                    // S140 QA：600ms 节流会吃掉最后一帧，短回复尤其明显
                    // （实测思考 57 字，面板只显示 19 字）。整段收齐后强制写最终快照，
                    // 让面板字数与通知、diag.log 对得上；递增 gen 让排队中的旧 post 失效。
                    streamGen.incrementAndGet()
                    lastDeltaSeen?.let { d ->
                        extract = extract?.copy(
                            streamChars = d.textChars,
                            thinkingChars = d.thinkingChars,
                            thinkingText = thinkingBuf.toString(),
                            streamText = textBuf.toString(),
                            streamPhase = StreamPhase.WRITING,
                            hasThinking = d.thinkingChars > 0,
                            holdNote = null,
                        )
                    }
                    UsageLog.append(
                        ctx,
                        UsageEntry(
                            ts = System.currentTimeMillis(),
                            tag = "提取",
                            model = cfg.model,
                            // 跨轮累加：续跑是好几次模型调用，每次都花了钱。
                            // 只记最后一轮的话，账单上会凭空少掉前几轮（S63 踩过）。
                            inTok = outcome.inTok,
                            outTok = outcome.outTok,
                            ok = outcome is ExtractStream.Outcome.Done,
                            note = m.name,
                        ),
                    )
                    extract = extract?.copy(
                        log = (extract?.log ?: emptyList()) + buildString {
                            append(clock(System.currentTimeMillis())).append(" 模型回了（等 ")
                            append((System.currentTimeMillis() - sentAt) / 1000).append(" 秒")
                            if (outcome.attempts > 1) {
                                // 断了又续上了，要让用户看见：这是「断点续跑」在起作用，
                                // 不是模型忽然变快了。
                                append(" · 断了 ").append(outcome.attempts - 1).append(" 次，续跑保住了 ")
                                append(outcome.salvaged).append(" 个节点")
                            }
                            append("）")
                        },
                    )
                    // S126/S161：截断与失败都由 [ExtractStream] 兜住了——
                    // 截断当半截处理（捞出完整的那些，下一轮补齐），
                    // 失败则把原因原样带出来。
                    if (outcome is ExtractStream.Outcome.Stopped) {
                        // S161：用户喊停**不是失败**。
                        //
                        // 这一篇不落盘（回复不完整，落地会把它标成「已提取」，
                        // 后半篇知识静默丢失——S126 踩过的坑）。但已经收到的那些
                        // 存进了断点，下次提取从这儿接着来。
                        // 列表头已经写了「已停止 N 篇」，这里只说**这一篇**的情况，
                        // 别再重复一遍「已停止」——那三个字连着出现两次很别扭。
                        val why = if (outcome.salvaged > 0) {
                            "已收到 ${outcome.salvaged} 个概念存着了，下次提取接着来"
                        } else {
                            "这一篇还没收到完整内容，下次提取从头再来"
                        }
                        extract = stopOne(extract, i, m.name, why)
                        tally = tally.stop(m.name, why)
                        ExtractRunner.notifTitle = "已停止"
                        pushNotif(why)
                        // 切库等硬中断：断点**不能**带过去——
                        // 那一炉读的是旧库的料，带过去就是串库。
                        if (ExtractRunner.abortRequested) {
                            ExtractCheckpointStore.clear(ctx.filesDir, m.name)
                        } else if (ExtractRunner.stopRequested) {
                            // S169：用户自己喊停 ≠ 后台被掐。断点留着，但通知栏
                            // 点回来不能自作主张再发一次（那是在用户说停之后又扣钱）。
                            ExtractCheckpointStore.markPaused(ctx.filesDir, m.name)
                        }
                        // 后台超时 / 等前台超时留下的断点不 paused，通知栏可续。
                        continue
                    }
                    if (outcome is ExtractStream.Outcome.Failed) {
                        // S161：失败原因要能指出**下一步做什么**。
                        // 「连接被掐 + 不在电池白名单」是唯一有确定解法的一种，
                        // 说出来比只丢一句 SocketException 有用得多。
                        val hint = batteryCutHint(
                            outcome.reason,
                            ignoringBatteryOpt,
                            vendorLayer,
                            VendorKeepAlive.cutFixAdvice(ignoringBatteryOpt, a11yOn),
                        )
                        val rejected = buildString {
                            append(outcome.reason)
                            if (hint != null) append("。").append(hint)
                            if (outcome.salvaged > 0) {
                                append("（已保住 ").append(outcome.salvaged)
                                append(" 个节点，下次提取会从这里接着来，不用从头再来）")
                            }
                        }
                        extract = failOne(extract, i, m.name, rejected)
                        tally = tally.fail(m.name, rejected)
                        ExtractRunner.notifTitle = "提取出现问题"
                        pushNotif("第 ${i + 1} / ${targets.size} 篇失败：$rejected")
                        // 切库等硬中断：那一炉读的是旧库的料，断点不能带过去（串库）。
                        if (ExtractRunner.abortRequested) {
                            ExtractCheckpointStore.clear(ctx.filesDir, m.name)
                        }
                        continue
                    }
                    val reply = (outcome as ExtractStream.Outcome.Done).content
                    // S169：断点必须等**落库成功**之后再清（原来清在这里）。
                    // 真机实测：清掉断点后、out 缓存写完前进程被杀，库里留下 32 个
                    // 半截节点、材料却回到「未提取」，且没有断点可续——比不续更糟。
                    // 清断点放到 applied.onSuccess 且 st.nodes > 0 的分支里。
                    extract = extract?.copy(
                        replyChars = reply.length,
                        replyHead = reply.take(4000),
                        stage = ExtractStage.APPLY,
                        streamPhase = StreamPhase.WRITING,
                    )
                    pushStreamNotif(
                        i, ExtractStage.APPLY,
                        extract?.thinkingChars ?: 0, reply.length,
                    )

                    // ── 3. 解析 + 合并 + 落盘（内核一次做完，判据也在那边） ──
                    // S140 QA：用户点「停止」后父 Job 已取消，但这一篇的钱已经花了、
                    // 回复也已收齐。落盘必须在 NonCancellable 里跑完，否则
                    // 面板写着「完整收尾」而磁盘上一片空白（真机实测）。
                    val applied = withContext(NonCancellable) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                CoreOps.extractApply(
                                    rawDir, nodesDir, Materials.outDir(ctx), m.name, reply, cfg.model,
                                    // S192：分段没跑完就**不写缓存**——缓存就是「已提取」的物证，
                                    // 少了几段却标成已提取，那几段的知识会被静默跳过（S112 同一个坑）。
                                    // 节点照常入库，下次重提会接着补（同一材料已贡献的陈述不会重复）。
                                    noCache = chunksInfo != null && chunksInfo.done < chunksInfo.total,
                                ).getOrThrow()
                            }
                        }
                    }
                    applied.onSuccess { st ->
                        if (chunksInfo != null && chunksInfo.done < chunksInfo.total) {
                            // 分段跑到一半停了：节点已经入库，但材料**没提完**。
                            // 不说清楚的话，用户会以为这篇已经提完（缓存没写，列表里却看不出差别）。
                            val why = buildString {
                                append("只跑完 ").append(chunksInfo.done).append(" / ").append(chunksInfo.total)
                                append(" 段（").append(chunksInfo.reason ?: "中途停下").append("）")
                                if (st.nodes > 0) {
                                    append("；已把收到的 ").append(st.nodes)
                                    append(" 个节点入库，这篇仍算未提取，下次接着提")
                                }
                            }
                            extract = failOne(extract, i, m.name, why)
                            tally = tally.fail(m.name, why)
                            ExtractRunner.notifTitle = "提取出现问题"
                            pushNotif("第 ${i + 1} / ${targets.size} 篇：$why")
                            refresh()
                            return@onSuccess
                        }
                        if (st.nodes == 0) {
                            // 内核现在**不写缓存**（S112），所以这篇材料仍是「未提取」，
                            // 真的可以直接再提一次。把这句话说出来，用户才知道下一步做什么。
                            val why = "这篇没切出任何节点（材料仍算未提取，可以直接重提）"
                            extract = failOne(extract, i, m.name, why)
                            tally = tally.fail(m.name, why)
                            // S140 QA：这也是失败分支。以前漏了推送，第 1 篇失败后
                            // 通知一直显示「正在提取」，直到整批结束才报结果。
                            ExtractRunner.notifTitle = "提取出现问题"
                            pushNotif("第 ${i + 1} / ${targets.size} 篇失败：$why")
                        } else {
                            // S169：到这里节点已经写进库里、out 缓存也已落盘，
                            // 断点才算完成使命。清早了会在「落库中途被杀」时丢掉续跑资格。
                            ExtractCheckpointStore.clear(ctx.filesDir, m.name)
                            tally = tally.plus(m.name, st)
                            extract = extract?.copy(
                                stage = ExtractStage.DONE,
                                doneNames = (extract?.doneNames ?: emptyList()) + m.name,
                                log = (extract?.log ?: emptyList()) + buildString {
                                    append(clock(System.currentTimeMillis())).append(" 完成：新增 ")
                                    append(st.newNodes).append(" 个节点、合并 ").append(st.mergedNodes).append(" 个、")
                                    // S51：关系条数必须写在这里。提取面板是用户唯一能看到「这一篇发生了什么」的地方，
                                    // 只报节点和陈述，用户就没法判断「0 条关系」是模型没给还是被丢了。
                                    append(st.edges).append(" 条关系")
                                    if (st.edges == 0) {
                                        // 四种可能都要说：字段名不对 / 源节点不存在 /
                                        // 已存在被去重 / 模型没给。漏掉「去重」会让人白重提一次（S112）。
                                        val why = noEdgeReason(
                                            st.skipped.size, st.danglingEdges.size, st.dupEdges,
                                        )
                                        append(if (why != null) "（$why）" else "（模型这次没给关系）")
                                    }
                                    append("、").append(st.statements).append(" 条陈述")
                                    if (st.citationErrors.isNotEmpty()) {
                                        append("，").append(st.citationErrors.size).append(" 条引文对不上")
                                    }
                                },
                            )
                        }
                    }.onFailure { e ->
                        val why = e.message ?: e.javaClass.simpleName
                        extract = failOne(extract, i, m.name, why)
                        tally = tally.fail(m.name, why)
                        ExtractRunner.notifTitle = "提取出现问题"
                        pushNotif("第 ${i + 1} / ${targets.size} 篇失败：$why")
                    }
                    refresh()
                }
            } catch (e: CancellationException) {
                extract = extract?.copy(cancelled = true, finished = true)
                throw e
            } catch (e: Exception) {
                // S140：初始化在 try 里了，抛异常也要留下一句人能看懂的话，
                // 而不是让通知和按钮永远停在「提取中」。
                fatal = e.message ?: e.javaClass.simpleName
                runCatching { Diagnostics.append("extract 异常终止：$fatal") }
            } finally {
                // S230：兜底节拍必须在贴终态通知之前停掉——不然它可能在
                // 「提取完成」之后又推一条「等模型 · 已收 …」，把结论盖回进行中。
                notifTicker?.cancel()
                busy = false
                // S51：每次提取留一行账。diag.log 是唯一能事后回答
                // 「这次为什么一条关系都没有」的地方——vivo 屏蔽第三方 logcat。
                runCatching {
                    Diagnostics.append(
                        "extract 完成：节点+${tally.nodesNew} 合并${tally.nodesMerged} 关系+${tally.edgesNew} " +
                            "去重${tally.dupEdges} 悬空${tally.dangling} 跳过${tally.skipped} " +
                            "失败${tally.failed.size}",
                    )
                }
                onChanged()
                // S140 QA：只有一篇时，点停止后循环自然结束、不会走到开头的标志检查。
                // 这里补一次判定，否则整批明明被用户叫停，标题却写「提取完成」。
                // S151：abortRequested 是独立标志，不受 stop()/catch 写 runState 的竞态影响。
                // S153：判据抽成纯函数 wasCancelled()，生产与测试共用，不再抄表达式。
                val wasCancelled = wasCancelled(
                    extract, ExtractRunner.stopRequested, ExtractRunner.abortRequested,
                )
                extract = extract?.copy(
                    finished = true,
                    cancelled = wasCancelled,
                    streamPhase = StreamPhase.DONE,
                )
                // S140：成功 / 失败 / 停止 / 异常四种结局都贴一条明确终态通知，
                // 再停服务放锁。文案来自纯函数，不让通知栏和面板说两样话。
                val f = fatal
                val (nTitle, nText) = if (f != null) {
                    "提取异常" to "任务中断：${f.take(120)}"
                } else {
                    extractFinishNotice(
                        extract ?: ExtractRun(total = targets.size, finished = true),
                    )
                }
                ExtractService.finish(appCtx, nTitle, nText)
                isErr = tally.failed.isNotEmpty() || f != null
                msg = if (f != null) "提取异常终止：$f" else extractSummary(tally, wasCancelled)
            }
        }
    }

    // S169：通知栏恢复。旧连接随进程/Activity 销毁已断，续不了那条流；能续的是
    // 盘上断点里已经收好的节点与边。只在「没有一炉在跑」时发起，重复点通知也
    // 只会消费一次标志；已提取（out 缓存存在）的断点直接清掉，避免重复写库。
    LaunchedEffect(ExtractRunner.resumeRequested.value) {
        if (!ExtractRunner.resumeRequested.value) return@LaunchedEffect
        ExtractRunner.resumeRequested.value = false
        // 扫描 + 续跑交给**进程级 scope**（S193）。
        //
        // 真机现场（RMX3357, 2026-12-08 00:50）：冷启动时这张卡片会先离开组合再重建
        // （首帧数据没到、Pager 重排），LaunchedEffect 的协程当场被取消，抛
        // `ExitedCompositionCancellationException`——日志停在「断点 1 个」，续跑静默消失。
        // 挂在这张卡片上的协程本来就不该承载「必须跑完」的活（同 S59 的道理）。
        ExtractRunner.scope.launch {
            if (busy || ExtractRunner.running()) return@launch
            // S193：这条链以前是静默的——冷启动扫到断点没有、扫到了为什么没续，
            // 事后只能靠猜。真机复现时日志里只有 reload，无处可查。
            Diagnostics.append(
                "extract 续跑检查：收到请求 busy=$busy job=${ExtractRunner.running()}",
            )
            val pending = ExtractCheckpointStore.pending(ctx.filesDir)
            Diagnostics.append(
                "extract 续跑检查：断点 ${pending.size} 个" +
                    pending.joinToString("") {
                        " · ${it.material}（${it.nodeCount} 节点 / at=${it.at} / tries=${it.autoTries}）"
                    },
            )
            if (pending.isEmpty()) return@launch
            // S193：整段包起来记异常。LaunchedEffect 里抛出去的异常是**静默**的
            // （只取消这个协程），真机上表现为「启动 App 什么都不发生、日志停在上一行」。
            val now = try {
                withContext(Dispatchers.IO) { Materials.list(ctx) }
            } catch (e: Throwable) {
                Diagnostics.append("extract 续跑读材料失败：${e.javaClass.simpleName}: ${e.message}")
                return@launch
        }
        Diagnostics.append("extract 续跑检查：材料 ${now.size} 篇")
        var target: Pair<CoreOps.Material, ExtractCheckpoint>? = null
        for (cp in pending) {
            val m = now.firstOrNull { it.name == cp.material }
            if (m == null || m.extracted) {
                Diagnostics.append("extract 续跑跳过：${cp.material}（材料不存在或已提取）")
                ExtractCheckpointStore.clear(ctx.filesDir, cp.material)
                continue
            }
            // 自动续跑最多 3 次：落库一直失败时，不能每次打开 App 都再买一次。
            if (cp.autoTries >= 3) {
                Diagnostics.append("extract 续跑跳过：${cp.material}（自动续跑已试 3 次）")
                ExtractCheckpointStore.markPaused(ctx.filesDir, cp.material)
                continue
            }
            target = m to cp
            break // 只续最近的一篇，避免一次把整批都重新发出去
        }
        val t = target
        if (t == null) {
            Diagnostics.append("extract 续跑：没有可续的材料")
        } else {
            Diagnostics.append("extract 续跑启动：${t.first.name}（从 ${t.second.nodeCount} 节点接着跑）")
            ExtractCheckpointStore.save(ctx.filesDir, t.second.copy(autoTries = t.second.autoTries + 1))
            runExtract(listOf(t.first))
        }
        }
    }

    SectionCard(
        title = "材料",
        trailing = {
            // 两个入口**同级**（S30）：粘一段文字和挑一个文件是同一件事的两种来源。
            // S41 起它们从「卡片第一行的分栏按钮」变成标题右侧的两个药丸：
            // 卡片终于有了标题，动作也终于和「这张卡在讲什么」分开了。
            ActionPill(
                text = if (importing) "收取中…" else "导入",
                onClick = { picker.launch(arrayOf("*/*")) },
                enabled = !busy && !importing,
            )
            Spacer(Modifier.width(6.dp))
            ActionPill(
                text = "粘贴",
                onClick = { Haptics.tick(ctx); showPaste = true },
                tone = PillTone.PRIMARY,
                enabled = !busy && !importing,
            )
        },
    ) {
            // 不放说明小字（少字原则）：「导入」「粘贴」两个按钮已经说清了怎么进材料，
            // 「原文 .md / .txt…提取在手机上跑…同名不覆盖」是教用户用 UI 的旁白。
            // 「同名不覆盖」这类会影响结果的信息，等真的撞名了再在反馈里说。
            // 材料读写只有内核一份实现（S12-6）。内核没加载时列表是空的，
            // 不说清楚就会变成「明明导过材料却一篇都不显示」——静默失败最难查。
            Materials.unavailableReason()?.let { why ->
                Text(
                    "材料读写不可用：$why",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            }

            if (list.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                // 全部列出（S39）：以前只显示前 8 篇，第 9 篇起连「移除」都够不着。
                // 材料一般只有几篇到几十篇，整页本来就会滚，截断没有收益。
                list.forEach { m ->
                    RowItem(
                        title = m.name,
                        // 状态用视觉表达（少字原则）：默认态（未提取）不写小字，
                        // 只在偏离默认时标一句。20 行全是「未提取」时那 20 句就是噪声。
                        hint = if (m.extracted) "已提取" else null,
                        leadingContent = if (m.extracted) null else {
                            {
                                // 未提取 = 待办：左侧一个空心点，和已提取的行拉开一眼可辨的差
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .pillSurface(MaterialTheme.colorScheme.outlineVariant),
                                )
                            }
                        },
                    ) {
                        // 移除（S39）：**两下确认**——第一下把按钮变成「确认移除」，3 秒不动自己撤回。
                        // 不弹确认框：材料列表一行行挨在一起，误触到隔壁行是很正常的手指抖动，
                        // 而这个动作本身可逆（移到 raw/.archive，不删）。
                        // 动作是 trailingContent 里的真按钮（TextButton）：命中区/禁用态由 M3 给，
                        // 不再用「灰字 + clickable」——那种命中区只有字那么宽。
                        val pending = confirmRemove == m.name
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                if (!pending) {
                                    confirmRemove = m.name
                                    return@TextButton
                                }
                                confirmRemove = null
                                val err = Materials.archive(ctx, m.name)
                                if (err == null) {
                                    refresh()
                                    // 不写「已移除」的静态提示，改成**可撤销的条子**（S41）：
                                    // 能点回去，比读一句话有用。已提取的补一句「节点仍在」，
                                    // 否则用户会以为图谱里那批节点也跟着消失了。
                                    undo.offer(
                                        if (m.extracted) "已移除「${m.name}」（节点仍在图谱）"
                                        else "已移除「${m.name}」",
                                    ) {
                                        val back = Materials.unarchive(ctx, m.name)
                                        // M3 分流：撤销成功是瞬时结果 → snackbar；失败留内联
                                        if (back == null) {
                                            msg = null
                                            isErr = false
                                            undo.notify("已恢复「${m.name}」")
                                        } else {
                                            msg = "撤销失败：$back"
                                            isErr = true
                                        }
                                        refresh()
                                    }
                                } else {
                                    msg = "移除失败：$err"
                                    isErr = true
                                }
                            },
                        ) {
                            Text(
                                if (pending) "确认移除" else "移除",
                                style = Ty.caption(),
                                color = if (pending) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                val pending = list.filter { !it.extracted }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            // S256：提取搬进 Agent——按钮留着（用户习惯在这里找它），
                            // 点下去开一段新会话，把这批材料交给 extract 技能。
                            onExtractViaAgent(pending.map { it.name })
                        },
                        enabled = !busy && pending.isNotEmpty(),
                    ) {
                        Text(if (busy) "提取中…" else "提取未提取的（${pending.size}）")
                    }
                    // 面板收起来时，进度得有个地方能看见、能点回去（S35）。
                    // 不能只靠「提取中…」四个字——那等于又把它藏起来了。
                    // 可点文字 → M3 TextButton：命中区 48dp、role、状态层由规范给
                    extract?.takeIf { !it.finished }?.let { r ->
                        TextButton(
                            onClick = { showExtract = true },
                        ) {
                            Text(
                                "第 ${(r.index + 1).coerceAtMost(r.total)}/${r.total} 篇 · ${r.stage.label}",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            progress?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            }
            msg?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
            // S144：这个入口必须在 `if (list.isNotEmpty())` 外面。
            // 切库中断后新库可能一篇材料都没有，旧版整行被隐藏，
            // 用户只剩一句紫色状态字（点不动），通知却写着「点开看过程」。
            if (shouldShowReviewEntry(extract, showExtract)) {
                // 可点文字 → M3 TextButton：命中区 48dp、role、状态层由规范给
                TextButton(
                    onClick = { showExtract = true },
                    modifier = Modifier.padding(horizontal = 14.dp),
                ) {
                    Text(
                        "看过程",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

    // S60：**不管用哪条路径收起抽屉**（点「收起」/ 返回键 / 点遮罩），都重读材料。
    //
    // 原来只想在 onDismiss 按钮里刷，实测返回键关抽屉根本不走那个回调
    // （复现时 refresh 次数纹丝不动）。状态变化才是唯一可靠的观测点。
    // 抽屉可能在后台提取完成后就一直开着，收起那一刻必须把外面的列表对齐——
    // 否则「抽屉说完成、卡片说未提取」是同一屏上的两个事实。
    LaunchedEffect(showExtract) {
        if (!showExtract && extract?.finished == true) refresh()
    }

    // 提取面板（S35）：运行时可见、可停；收起只是收起，任务还在跑
    extract?.let { r ->
        if (showExtract) {
            ExtractSheet(
                run = r,
                batteryWarning = batteryWarning,
                batteryHint = batteryHint,
                batteryAction = batteryAction,
                onOpenBatterySettings = { openBatterySettings() },
                // S140 QA：停止 = 不再开始下一篇；正在等模型的那一篇**继续收完并落盘**。
                // 旧版先 `api.cancel()` 断开 socket，把已付费的回复丢掉；改版试过
                // `job.cancel()`，实测在 suspend 点抛 CancellationException，节点仍为 0，
                // 而面板一直承诺「完整收尾」。现在只置标志：循环开头拦下一篇，
                // 当前篇正常跑到 finally。前台服务保持，通知标题同步且不回退。
                //
                // ── S161 改 ──────────────────────────────────────────────
                // 「只置标志」在 S161 之后变成了**没有效果**：面板要等这一篇
                // 跑完（真网关上一篇 3~4 分钟）才变样，用户全程看的是「点了没反应」；
                // 而且有了断点续跑之后，一篇材料最多会发 3 轮请求，标志只拦得住
                // 「下一篇」，拦不住「这一篇的后两轮」——那是在继续烧钱。
                //
                // S140 当年不敢断连，是因为断了就丢掉已付费的回复。
                // 现在断点能存住已收到的部分（S161），断了不亏：
                // 已收到的存进断点，下次提取从那儿接着来。
                onCancel = {
                    ExtractRunner.stopRequested = true
                    ExtractRunner.notifTitle = "正在停止"
                    // 立刻断掉当前连接。这一篇当场结束，不用干等。
                    activeApi?.cancel(ChatApi.CancelReason.USER)
                    // 面板立刻给反馈：按钮变成「停止中…」，不等这一篇走完收尾流程。
                    extract = extract?.copy(stopping = true)
                    ExtractService.update(
                        ctx.applicationContext,
                        "正在停止：已收到的内容存着，下次提取接着来",
                        "正在停止",
                    )
                },
                onDismiss = { showExtract = false },
            )
        }
    }

    // 粘贴导入（S30）：**落在 Card 外面**——它在 Dialog 里，不该被卡片的布局约束。
    // 误触遮罩/滑一下就把抽屉收起来是常事——粘了一半的正文不能因此丢掉。
    SavedSheet(sheetHolder, "data.pasteMaterial", showPaste) {
        PasteMaterialDialog(
            existing = list.map { it.name }.toSet(),
            onDismiss = { showPaste = false },
            onImported = { name ->
                showPaste = false
                refresh()
                isErr = false
                // 说清下一步：材料进库 ≠ 进图谱。不说这句，用户会以为导入完就等于加进去了，
                // 然后去脑图里找不到——这条提示比「已收 1 篇」重要。
                msg = "已收 1 篇材料：$name · 点下面「提取未提取的」才会进图谱"
            },
        )
    }
}

/**
 * 粘贴一段文字收成材料（S30）。
 *
 * 为什么是「材料」而不是「节点」：材料是原文，节点是提炼过的结构。粘进来的通常是
 * 别人的文章或一段笔记——它是原料，要走同一套「提取」才会变成图谱（逐篇调模型、
 * 出候选、带引文）。绕过提取直接建节点，等于跳过了「可核对」那一步。
 *
 * 三条口径：
 *  1. **名字就是身份**（内核按名字判重，引文也靠它对回原文），所以名字露出来让用户改，
 *     而不是替他编一个——编出来的名字以后会出现在每条引文里。
 *  2. **默认名取正文第一行**：粘贴一整篇文章时，第一行几乎总是标题；
 *     不是标题也不亏，改一个字比从零起名便宜。
 *  3. 用户一旦自己改过名字，就不再跟着正文自动变（否则打着字名字一直在跳）。
 */
@Composable
private fun PasteMaterialDialog(
    /** 库里已有的材料名。本地先查一遍，给的话比内核的 ERR 更好读 */
    existing: Set<String>,
    onDismiss: () -> Unit,
    onImported: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // 草稿用 rememberSaveable（S32）：误触收起时 SavedSheet 会把它存下来，
    // 再拉开就是刚才那段文字，不用重新粘一遍。
    var text by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var nameEdited by rememberSaveable { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    /** null = 空闲；"naming" = 正在让模型起名；"saving" = 正在落盘 */
    var phase by remember { mutableStateOf<String?>(null) }
    val cfg = remember { ChatSettings.load(ctx) }
    val stamp = remember { LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd-HHmm")) }
    // 粘贴进来的往往是整页网页（S35）：进来之前就告诉用户「这里面有多少是外壳、有多少是图」，
    // 而不是等提取完了再说。防抖 300ms —— 正文可能是几万字，每敲一个字扫一遍受不了。
    var scan by remember { mutableStateOf<TextNoise.Report?>(null) }
    // 粘贴时补了图注要说出来，并且给一键撤销（S36）。改了用户的字，必须能退回去。
    var clipNote by remember { mutableStateOf<String?>(null) }
    var undoClipText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        if (text.isBlank()) {
            scan = null
            return@LaunchedEffect
        }
        delay(300)
        scan = withContext(Dispatchers.IO) { TextNoise.scan(text) }
    }

    /** 让模型起名。失败一律返回 null，调用方退回首行名——起名不该挡住「收材料」。 */
    suspend fun aiName(body: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val api = ChatApi(cfg.endpoint, cfg.apiKey, cfg.model)
            // thinking=false（S92）：起名只要一行标题，思考只会把 token 烧光。
            // 之前 32 token 全被推理吃掉、正文为空，旧 ChatApi 还把"只有思考"当成功，
            // 于是文件名变成了「模型只返回了思考过程，没有正式回答」。
            val r = api.complete(
                Naming.SYSTEM, Naming.user(body), Naming.MAX_TOKENS, Naming.TIMEOUT_MS,
                thinking = false,
            )
            // 记账（S34）：失败也记——失败的请求在网关那侧通常也计费了
            UsageLog.append(
                ctx,
                UsageEntry(
                    ts = System.currentTimeMillis(),
                    tag = "起名",
                    model = cfg.model,
                    inTok = (r as? ChatResult.Ok)?.inTokens ?: 0,
                    outTok = (r as? ChatResult.Ok)?.outTokens ?: 0,
                    ok = r is ChatResult.Ok,
                ),
            )
            when (r) {
                is ChatResult.Ok -> Naming.parse(r.reply, stamp).also {
                    if (it == null) {
                        com.qql2.condense.data.Diagnostics.append(
                            "起名解析不出名字 guess=[${r.reply.take(60)}] truncated=${r.truncated}",
                        )
                    }
                }
                is ChatResult.Fail -> null.also {
                    com.qql2.condense.data.Diagnostics.append("起名失败：${r.reason}")
                }
            }
        }.getOrNull()
    }

    /**
     * 从剪贴板取正文（S36）。
     *
     * 网页复制会丢掉图片，只留文字；有的站点会留 `![说明](url)`。
     * 两条路都接住，但**位置只在自己能给的时候才给**：
     *  - 正文里本来就带 `![](…)` 的，就地换成 `〔图：说明〕`，位置不变；
     *  - 只有 HTML 里有 `<img alt>` 的，位置对不上（纯文本里它根本不存在）→ 追加在末尾。
     * 改了用户的字，就给撤销。
     */
    fun pasteFromClipboard() {
        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
            as? android.content.ClipboardManager
        val item = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val plain = item?.coerceToText(ctx)?.toString()
        if (plain.isNullOrBlank()) {
            err = "剪贴板里没有文字"
            return
        }
        val (inline, replaced) = ImageCaption.inlineize(plain)
        val captions = ImageCaption.fromHtml(runCatching { item?.htmlText }.getOrNull())
        val merged = inline + ImageCaption.appendix(captions)
        text = merged
        if (!nameEdited) name = MaterialName.fromFirstLine(merged, stamp)
        clipNote = when {
            captions.isNotEmpty() && replaced > 0 ->
                "已把 $replaced 处图片换成图注，并在末尾补了 ${captions.size} 条图片说明"
            captions.isNotEmpty() -> "已在末尾补了 ${captions.size} 条图片说明（来自网页的图注）"
            replaced > 0 -> "已把 $replaced 处图片标记换成图注"
            else -> null
        }
        undoClipText = if (clipNote != null) plain else null
        err = null
        Haptics.tick(ctx)
    }

    /**
     * 收起材料。**用户没起名时让 AI 起**（S31）。
     *
     * 为什么不在提取时顺带起名（那样能省一次调用）：提取提示词第一行就是
     * 「原材料文件：{name}」，模型会把 name 抄进每条引文。提取完再改名，
     * 所有引文都指向一个不存在的文件——引文是「可核对」的全部依据。
     * 名字必须在提取之前定，也就只能在这一刻定。
     *
     * 起名失败/没配模型/文本太短，一律**静默退回**首行名：它是「收材料」的辅助，
     * 不该因为它让材料收不进来。
     */
    fun submit() {
        if (busy) return
        val body = text.trim()
        if (body.isEmpty()) {
            err = "还没有内容"
            return
        }
        val typed = name.trim()
        val fallback = if (typed.isEmpty()) MaterialName.fromFirstLine(body, stamp) else MaterialName.finish(typed, stamp)
        busy = true
        err = null
        // 进程级作用域（S92）：粘贴面板关掉、切 Tab、切后台都会让这个子树离开组合，
        // 挂在 rememberCoroutineScope 上的请求随之取消 —— 用户的材料就停在"正在起名…"。
        com.qql2.condense.chat.AiJobs.scope.launch {
            var n = fallback
            // 「用户没起名」的唯一判据：他没动过那个输入框。动过就是他要的名字，
            // 不管 AI 觉得多不合适——名字是他的东西，不是我们的。
            // 判据是 `typed` 而不是 `nameEdited`：删空之后 nameEdited 已经是 false，
            // 但这里用 typed 更直白——它问的是「用户到底给了个名字没有」。
            if (typed.isEmpty() && body.length >= Naming.MIN_CHARS && cfg.configured) {
                phase = "naming"
                n = aiName(body) ?: fallback
            }
            // 查重在**起名之后**：名字可能被 AI 换掉，撞的车也就不一样了
            if (n in existing) {
                busy = false
                phase = null
                // 内核也会拒，但它只回一句「同名」，而用户真正需要知道的是
                // 「名字就是身份，所以它不覆盖」。
                err = "「$n」已经有一篇了——名字就是材料的身份，不覆盖。换个名字，或者先把旧的归档。"
                return@launch
            }
            phase = "saving"
            val e = withContext(Dispatchers.IO) { Materials.put(ctx, n, body) }
            busy = false
            phase = null
            if (e == null) onImported(n) else err = e
        }.also { job ->
            // 任何一条路径（含异常/取消）都要把面板从"正在收…"放回来，
            // 否则抽屉会永久卡住、连关都关不掉（S92）
            job.invokeOnCompletion {
                busy = false
                if (phase == "naming" || phase == "saving") phase = null
            }
        }
    }

    // 弹窗 → 抽屉（S32）：粘贴是「往库里放东西」的连续动作，不该把人钉在一个盖住上下文的框里。
    // fullHeight 是因为正文框要吃满剩余高度；误触收起后文字还在（状态由 SavedSheet 保住）。
    CondenseSheet(
        title = "粘贴文字",
        onDismiss = { if (!busy) onDismiss() },
        fullHeight = true,
    ) {
            Column(Modifier.fillMaxSize()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        // 只有**写了字**才算「用户起了名」。删空是「我不想自己起」，
                        // 不是「我要一个空名字」—— 那种情况该让 AI 起（S31），
                        // 而不是拿首行名凑合，更不该在说明里写「用你改过的这个名字」。
                        nameEdited = it.isNotBlank()
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    label = { Text("名字", style = MaterialTheme.typography.labelSmall) },
                    singleLine = true,
                    enabled = !busy,
                )
                // 只在「名字会被改掉」时提示（少字原则）：用户改过名 → 不说；
                // 没改名且会由 AI 起名 → 说一句，否则收完发现名字变了会以为点错。
                if (!nameEdited && cfg.configured) {
                    Text(
                        "没改名字，收进时由 AI 起一个",
                        style = Ty.caption(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        if (!nameEdited) name = MaterialName.fromFirstLine(it, stamp)
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                    label = { Text("正文", style = MaterialTheme.typography.labelSmall) },
                    placeholder = { Text("把文章 / 笔记整段粘到这里…", style = MaterialTheme.typography.labelSmall) },
                    enabled = !busy,
                )
                (err ?: when {
                    phase == "naming" -> "AI 正在起名…"
                    phase == "saving" -> "正在写入 raw/…"
                    text.isBlank() -> null
                    else -> "已输入 ${text.length} 字"
                })?.let { line ->
                    Text(
                        line,
                        style = Ty.caption(),
                        color = when {
                            err != null -> MaterialTheme.colorScheme.error
                            phase != null -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                // 材料体检（S35）：网页全选复制会带进导航、页脚、脚注、图片标记。
                // 这里先摊开说清楚——想在导入前自己删掉也来得及。
                scan?.let { r ->
                    if (r.noiseLines > 0 || r.images > 0) {
                        Text(
                            buildString {
                                append("体检：${r.totalLines} 行里 ${r.noiseLines} 行像网页外壳")
                                append("（${(r.ratio * 100).toInt()}%）")
                                if (r.images > 0) append("，含 ${r.images} 处图片（图里的内容不会进库）")
                                append("。提取时按外壳跳过，原文不动")
                            },
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        )
                    }
                }
                // 粘贴时补了图注要说出来，并且能一键退回去（S36）：动过用户的字，就得能还原
                clipNote?.let { note ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            note,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        // 可点文字 → M3 TextButton：命中区 48dp、role、状态层由规范给
                        TextButton(
                            onClick = {
                                undoClipText?.let { text = it }
                                clipNote = null
                                undoClipText = null
                            },
                        ) {
                            Text(
                                "撤销",
                                style = Ty.caption(),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { pasteFromClipboard() }, enabled = !busy) {
                        Text("从剪贴板粘贴")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { submit() }, enabled = !busy && text.isNotBlank()) {
                        Text(
                            when (phase) {
                                "naming" -> "AI 起名中…"
                                "saving" -> "写入中…"
                                else -> "收进材料"
                            },
                        )
                    }
                }
            }
    }
}

/**
 * 微力同步指引弹窗（S26）。
 *
 * 文案全部来自内核（`core::sync_guide`），这里只排版：
 * 编号步骤 + 「注意事项」两条分隔。**不在这里写任何操作细节**——
 * 一旦本地补充一句，Web 端就少一句，两端又开始各说各话。
 */
@Composable
private fun SyncGuideDialog(
    guide: com.qql2.condense.data.CoreOps.SyncGuide?,
    err: String?,
    onDismiss: () -> Unit,
) {
    // 弹窗 → 抽屉（S32）：这是一篇要照着做的长文，抽屉里能一口气滚到底，
    // 弹窗只能在一个 480dp 的小框里滚。
    CondenseSheet(
        title = "配置微力同步",
        onDismiss = onDismiss,
    ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
            ) {
                when {
                    err != null -> Text(
                        "读不到指引：$err",
                        style = Ty.body(),
                        color = MaterialTheme.colorScheme.error,
                    )
                    guide == null -> Text(
                        "正在读…",
                        style = Ty.body(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> {
                        Text(
                            guide.intro,
                            style = Ty.body(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        guide.steps.forEachIndexed { i, (title, body) ->
                            Row(Modifier.padding(bottom = 10.dp)) {
                                Text(
                                    "${i + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.width(18.dp),
                                )
                                Column {
                                    Text(
                                        title,
                                        style = Ty.row(),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        body,
                                        style = Ty.body(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        Text(
                            "注意事项",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        guide.cautions.forEach {
                            Text(
                                "· $it",
                                style = Ty.body(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                    }
                }
            }
    }
}

/**
 * 用量与成本卡片（S34）。
 *
 * 为什么值得有一页：提取一次是整篇 + 大 token 预算，一次几毛到几块。
 * 这个钱是在**手机上**花出去的，但之前只有网关后台能看到——用户拿着手机用了半个月，
 * 唯一的反馈是「余额怎么没了」。
 */
@Composable
/** 千分位不搞了：一位小数的 k 足够读，也短。 */
private fun fmtTok(n: Long): String =
    if (n < 1000) "$n" else String.format(Locale.CHINA, "%.1fk", n / 1000.0)

private fun fmtMoney(v: Double): String =
    if (v > 0 && v < 0.01) "<¥0.01" else String.format(Locale.CHINA, "¥%.2f", v)

/**
 * 成本明细（S34）。
 *
 * 三件事按这个顺序：**今天多少 → 钱花在哪一路 → 单价是多少**。
 * 最后才是流水。反过来（先给一串流水）用户看不出结论。
 *
 * 单价放在页面上而不是设置里：它是**估算假设**，必须和那个金额出现在同一屏，
 * 否则用户会拿一个自己不知道按什么价算出来的数字去对账。
 */
@Composable
private fun CostSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var reload by remember { mutableStateOf(0) }
    val entries by produceState(emptyList<UsageEntry>(), reload) {
        value = withContext(Dispatchers.IO) { UsageLog.read(ctx, 5000) }
    }
    var priceIn by rememberSaveable { mutableStateOf(trimNum(AppPrefs.priceIn(ctx))) }
    var priceOut by rememberSaveable { mutableStateOf(trimNum(AppPrefs.priceOut(ctx))) }
    var askClear by remember { mutableStateOf(false) }

    val pin = priceIn.toDoubleOrNull() ?: 0.0
    val pout = priceOut.toDoubleOrNull() ?: 0.0
    val now = System.currentTimeMillis()
    val today = UsageLog.since(entries, UsageLog.dayStart(now))
    val month = UsageLog.since(entries, UsageLog.monthStart(now))

    @Composable
    fun rangeRow(label: String, list: List<UsageEntry>) {
        val (i, o) = UsageLog.tokens(list)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${list.size} 次 · 输入 ${fmtTok(i)} / 输出 ${fmtTok(o)}",
                    style = Ty.caption(),
                )
            }
            Text(
                "≈ ${fmtMoney(UsageLog.cost(list, pin, pout))}",
                style = Ty.row(),
                fontWeight = FontWeight.Medium,
            )
        }
    }

    CondenseSheet(
        title = "用量与成本",
        onDismiss = onDismiss,
    ) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            rangeRow("今天", today)
            HorizontalDivider()
            rangeRow("本月", month)
            HorizontalDivider()
            rangeRow("累计", entries)

            Spacer(Modifier.height(10.dp))
            Text(
                "按用途",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val tags = UsageLog.byTag(month)
            if (tags.isEmpty()) {
                Text(
                    "本月还没有调用",
                    style = Ty.body(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                tags.forEach { (tag, count, toks) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(tag, style = Ty.body(), modifier = Modifier.width(64.dp))
                        Text(
                            "$count 次 · ${fmtTok(toks.first)} / ${fmtTok(toks.second)}",
                            style = Ty.body(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "≈ ${fmtMoney(UsageLog.cost(month.filter { it.tag == tag }, pin, pout))}",
                            style = Ty.body(),
                        )
                    }
                }
            }
            // 不解释「判卷为什么不在表里」（少字原则）：表里没有的东西不需要说明它为什么没有。
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Text(
                "单价（元 / 百万 token）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = priceIn,
                    onValueChange = {
                        priceIn = it
                        it.toDoubleOrNull()?.let { v -> AppPrefs.setPriceIn(ctx, v) }
                    },
                    label = { Text("输入", style = MaterialTheme.typography.labelSmall) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = priceOut,
                    onValueChange = {
                        priceOut = it
                        it.toDoubleOrNull()?.let { v -> AppPrefs.setPriceOut(ctx, v) }
                    },
                    label = { Text("输出", style = MaterialTheme.typography.labelSmall) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "最近 ${minOf(entries.size, 20)} 条",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            entries.take(20).forEach { e ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(
                        UsageLog.stamp(e.ts),
                        style = Ty.caption(),
                        modifier = Modifier.width(84.dp),
                    )
                    Text(
                        e.tag,
                        style = Ty.caption(),
                        modifier = Modifier.width(40.dp),
                    )
                    Text(
                        if (e.ok) "${fmtTok(e.inTok.toLong())} / ${fmtTok(e.outTok.toLong())}"
                        else "失败（可能已计费）",
                        style = Ty.caption(),
                        color = if (e.ok) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    if (e.note.isNotEmpty()) {
                        Text(
                            e.note,
                            style = Ty.caption(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(90.dp),
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Spacer(Modifier.weight(1f))
                // 两下确认（**不自动撤回**：这一条故意留到用户再点一次为止）——
                // 危险动作走 M3 TextButton + error 语气：命中区/状态层由规范给，
                // 不再用「红字 + clickable」。
                TextButton(
                    onClick = {
                        if (askClear) {
                            UsageLog.clear(ctx)
                            askClear = false
                            reload++
                        } else {
                            askClear = true
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(
                        if (askClear) "再点一次清空" else "清空记录",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/** `2.0` → `2`：输入框里带着多余的 `.0` 很难看。 */
private fun trimNum(v: Double): String =
    if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()

/** 面板上的钟点，`13:41:02`。日志靠它排序，所以只写时刻不写日期。 */
private fun clock(ts: Long): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(ts))

/** 记一篇失败：账面上留痕，但整批不停。 */
private fun failOne(run: ExtractRun?, idx: Int, name: String, why: String): ExtractRun? =
    run?.copy(
        stage = ExtractStage.DONE,
        failed = run.failed + "$name：$why",
        // 记下是第几篇：进度条靠它把这一格涂成红的。不记就只能按「成功的篇数」
        // 往后数，中间一篇失败会让后面每一格都错位（S112）。
        failedIdx = run.failedIdx + idx,
        log = run.log + "${clock(System.currentTimeMillis())} 失败：$name · $why",
    )

/**
 * 记一篇被用户叫停（S161）。
 *
 * 与 [failOne] 分开：叫停不是失败，混进 `failed` 里会让用户以为这一篇坏了，
 * 进度条也会把它涂成报错的红。单独一列，涂中性色。
 */
private fun stopOne(run: ExtractRun?, idx: Int, name: String, why: String): ExtractRun? =
    run?.copy(
        stage = ExtractStage.DONE,
        stopped = run.stopped + "$name：$why",
        stoppedIdx = run.stoppedIdx + idx,
        log = run.log + "${clock(System.currentTimeMillis())} 停止：$name · $why",
    )
