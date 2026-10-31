package com.qql2.condense.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.qql2.condense.data.CoreSnapshot
import com.qql2.condense.data.KnowledgeStore
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.qql2.condense.haptic.Haptics
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 手感实验室（S0 的验收工具，也是 S2 手势的雏形）。
 *
 * 三件事要在这里验掉：
 * 1. **触感映射对不对**：认可/拒绝/区间切换/阻尼，四种感觉要能用手区分开。
 * 2. **跟手是否真的跟手**：拖拽走 `graphicsLayer.translationY`（不触发布局），
 *    松手才交给弹簧，并且把手指速度传过去（velocity handoff）。
 * 3. **120Hz 下不掉帧**：用 `Modifier.graphicsLayer` 而不是改 layout 的 `offset`。
 */
@Composable
fun HapticsLab(onReload: () -> Unit = {}) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    // 设备能力：不同机型差异很大，先让它们可见，别让「怎么不振」变成玄学
    val hasVibrator = remember { Haptics.hasVibrator(context) }
    val hasAmplitude = remember { Haptics.hasAmplitudeControl(context) }
    val hasEnvelope = remember { Haptics.supportsEnvelope(context) }

    var lastAction by remember { mutableStateOf("（还没点）") }

    // 跟手位移：负数是往下拖。用 Animatable 统一「拖动中」和「松手后」两个阶段
    val offsetY = remember { Animatable(0f) }
    val thresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 96.dp.toPx() }
    // 上一次给过阻尼触感的位置，避免每帧都振（马达会被连续振动搞哑）
    var lastHapticAt by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // 状态栏 inset 由 MainActivity 顶栏负责（两处都加会双倍留白），
            // 这里只让开导航栏
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("凝结 · 手感实验室", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "S0 验收用：确认 Compose 能做到「跟手 + 物理回弹 + 触感」，再往下做脑图。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ── 设备能力 ──
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("设备能力", fontWeight = FontWeight.Medium)
                Text("Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）", style = MaterialTheme.typography.bodySmall)
                Text("马达：${if (hasVibrator) "有" else "没有（触感会静默失效）"}", style = MaterialTheme.typography.bodySmall)
                Text("振幅控制：${if (hasAmplitude) "支持（能表达强弱）" else "不支持（强度会被拉满）"}", style = MaterialTheme.typography.bodySmall)
                Text("波形包络 envelope：${if (hasEnvelope) "支持（API 36+）" else "不支持，阻尼会降级成单次 tick"}", style = MaterialTheme.typography.bodySmall)
                // 内核自检（S12-3b）：这一行能显示出 Rust 的版本串，就说明 .so 加载 + JNI 调用通了。
                // 失败也要显示原因——「内核没生效」不该是靠猜的。
                val coreVersion = com.qql2.condense.core.CoreBridge.version()
                val coreError = com.qql2.condense.core.CoreBridge.loadError
                Text(
                    "内核：" + when {
                        coreVersion != null -> "$coreVersion（Rust）"
                        coreError != null -> "未加载 · $coreError"
                        else -> "未加载"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (coreVersion != null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
            }
        }

        // ── 四种触感 ──
        // ── 内核对账（S12-4）──
        // 同一批文件走两条路径：Rust 内核（整库 JSON）vs 现有 Kotlin 解析。
        // 比的是「节点/陈述/边」三个数 + 各自耗时——数字相等才说明两个实现真的等价。
        Spacer(Modifier.height(14.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            ),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("内核对账", fontWeight = FontWeight.Medium)
                Text(
                    "同一批文件：Rust 内核（一次整库 JSON）对比现有 Kotlin 解析。数字相等才算等价。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val ctx = LocalContext.current
                val scope = rememberCoroutineScope()
                var busy by remember { mutableStateOf(false) }
                var report by remember { mutableStateOf<String?>(null) }
                var ok by remember { mutableStateOf(true) }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        report = null
                        scope.launch {
                            val dir = com.qql2.condense.data.KnowledgeStore.nodesDir(ctx)
                            // 全部在 Dispatchers.Default 上测。**线程必须一致**：
                            // 内核那一次如果留在 Main 上跑，会被 UI 线程的高优先级
                            // （THREAD_PRIORITY_DISPLAY）抬快 60%+（实测 1185 vs 1975），
                            // 而用户真实读库永远发生在 Default 上。拿 UI 线程的数字跟
                            // 后台线程的数字比，等于在两个赛道各测各的。
                            val (a, b) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                // 两条路径各自 GC 之后再测：先跑的那条会留下 560 个节点对象 +
                                // 一份 2MB 字符串，后跑的那条撞 GC 会凭空多出几百毫秒。
                                System.gc()
                                Thread.sleep(80)
                                val x = com.qql2.condense.data.CoreSnapshot.load(dir)
                                System.gc()
                                Thread.sleep(80)
                                val y = com.qql2.condense.data.KnowledgeStore.load(ctx)
                                x to y
                            }
                            val sb = StringBuilder()
                            if (a == null) {
                                ok = false
                                sb.append("内核快照失败：${com.qql2.condense.core.CoreBridge.loadError ?: "返回空"}")
                            } else {
                                val sa = a.nodes.sumOf { it.statements.size }
                                val ea = a.nodes.sumOf { it.edges.size }
                                val sbN = b.nodes.sumOf { it.statements.size }
                                val eb = b.nodes.sumOf { it.edges.size }
                                val same = a.nodes.size == b.nodes.size && sa == sbN && ea == eb
                                ok = same
                                sb.append("内核：${a.nodes.size} 节点 / $sa 陈述 / $ea 边 · ${a.totalMs} ms\n")
                                // 走内核时 scanMs 恒为 0（扫描发生在 Rust 里），Kotlin 路径扫 560 个文件
                                // 不可能 0ms。所以这一行能直接看出「现有」到底走了哪条路——对账最怕
                                // 两条都走内核却以为在对比，那数字好看但什么也没证明。
                                val viaCore = b.scanMs == 0L
                                sb.append(
                                    "现有：${b.nodes.size} 节点 / $sbN 陈述 / $eb 边 · " +
                                        "${b.scanMs + b.parseMs} ms（scan ${b.scanMs} + parse ${b.parseMs}，" +
                                        "路径：${if (viaCore) "内核" else "Kotlin"}）\n",
                                )
                                sb.append(if (same) "✓ 三项计数一致" else "✗ 计数不一致（绝不能切换）")
                            }
                            report = sb.toString()
                            busy = false
                        }
                    },
                ) { Text(if (busy) "对账中…" else "跑一次对账") }
                // 引擎切换（S12-4b）：对账通过之后才允许切。切完提示「重新读取」，
                // 不自动刷——用户得看见切换前后的数字，而不是被悄悄换掉。
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val ctx2 = LocalContext.current
                    // **必须是 state，不能直接读**：直接读 preferences 只在首次组合时取一次，
                    // 点完按钮值变了但界面不重组，显示的还是旧引擎——实测骗了自己两次，
                    // 以为「点击没生效」，重启后才发现早就切过去了。
                    var engine by remember { mutableStateOf(com.qql2.condense.data.AppPrefs.coreEngine(ctx2)) }
                    Text(
                        "当前引擎：${if (engine == "rust") "Rust 内核" else "Kotlin"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (engine == "rust") MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        val next = if (engine == "rust") "kotlin" else "rust"
                        com.qql2.condense.data.AppPrefs.setCoreEngine(ctx2, next)
                        engine = next
                        onReload()
                    }) { Text(if (engine == "rust") "切回 Kotlin" else "切到内核") }
                }
                report?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("触感", fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { Haptics.confirm(view); lastAction = "确认（CONFIRM）" }) { Text("确认") }
            Button(onClick = { Haptics.reject(view); lastAction = "拒绝（REJECT）" }) { Text("拒绝") }
            Button(onClick = { Haptics.segmentTick(view); lastAction = "区间切换（SEGMENT_TICK）" }) { Text("换档") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { Haptics.tick(context); lastAction = "轻点（TICK）" }) { Text("轻点") }
            OutlinedButton(onClick = { Haptics.dragResistance(context, 0.5f); lastAction = "阻尼 50%（envelope）" }) { Text("阻尼 50%") }
            OutlinedButton(onClick = { Haptics.dragResistance(context, 1f); lastAction = "阻尼 100%（envelope）" }) { Text("阻尼 100%") }
        }
        Text("最近一次：$lastAction", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        // ── 跟手 + 回弹 ──
        Text("跟手与回弹", fontWeight = FontWeight.Medium)
        Text(
            "往上拖（像拉开抽屉），越界会按比例给阻尼触感；松手交给弹簧并带上手指速度。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    // 关键：只动 graphicsLayer，不触发布局/重组
                    .graphicsLayer { translationY = offsetY.value }
                    .pointerInput(thresholdPx) {
                        detectVerticalDragGestures(
                            onDragStart = { Haptics.segmentTick(view) },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                scope.launch {
                                    val next = offsetY.value + dragAmount
                                    // 顶到上限就停在 -260，往下最多回 0（这是「抽屉」，不是自由拖拽）
                                    offsetY.snapTo(next.coerceIn(-260f, 0f))
                                }
                                // 越界（超过阈值）按比例给阻尼：每移动 12px 最多给一次
                                val over = -offsetY.value
                                if (over > thresholdPx && abs(over - lastHapticAt) > 12f) {
                                    lastHapticAt = over
                                    val intensity = ((over - thresholdPx) / (260f - thresholdPx)).coerceIn(0f, 1f)
                                    Haptics.dragResistance(context, intensity)
                                }
                            },
                            onDragEnd = {
                                lastHapticAt = 0f
                                val target = if (-offsetY.value > thresholdPx) -260f else 0f
                                // 只做「吸附」，不做自由惯性：抽屉的语义是「归位或展开」，不是滚动
                                scope.launch {
                                    offsetY.animateTo(target, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium))
                                }
                                if (target != 0f) Haptics.confirm(view)
                            },
                            onDragCancel = {
                                lastHapticAt = 0f
                                scope.launch { offsetY.animateTo(0f, spring()) }
                            },
                        )
                    },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(
                    Modifier.fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("拖我", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.size(6.dp))
                    Text(
                        "阈值 ${96}dp · 当前 ${(-offsetY.value).roundToInt()}px",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Text(
            "验收标准：① 四种触感闭眼能区分；② 拖动时卡片跟手指在同一像素上（不是「追」）；" +
                "③ 松手没有一帧回跳；④ 连续拖 30 秒不掉帧。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
