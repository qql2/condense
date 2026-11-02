package com.qql2.condense.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.ConflictResolver
import com.qql2.condense.data.KnowledgeStore
import com.qql2.condense.data.MergeConflict
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 冲突收件箱：把「两边都改过」的文件在手机上处理完。
 *
 * 三态：列表（还有几份）→ 详情（看差异、逐条选）→ 空（都处理完了）。
 *
 * **每一处冲突都必须由人点一下**，不给「一键接受全部」。理由：合并是有损的
 * （两边改了同一条陈述时只能留一个），替他选等于丢他的内容。能自动合的时候
 * 也只给一个「合并」按钮，而不是自动执行——动的是他的知识库。
 */
@Composable
fun ConflictScreen(
    conflicts: List<String>,
    onResolve: suspend (ConflictResolver.Pending, Map<String, Boolean>) -> ConflictResolver.Outcome,
    onClose: () -> Unit,
    onDone: () -> Unit,
) {
    // 返回键先关这一页（S33）：否则首页的「再按一次退出」会在这里先弹出来
    BackHandler { onClose() }

    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val nodesDir = remember(context) { KnowledgeStore.nodesDir(context) }

    var waiting by remember { mutableStateOf(true) }
    var pendings by remember { mutableStateOf<List<ConflictResolver.Pending>>(emptyList()) }
    var badNames by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var current by remember { mutableStateOf<ConflictResolver.Pending?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var isErr by remember { mutableStateOf(false) }
    var handled by remember { mutableStateOf(0) }

    LaunchedEffect(conflicts) {
        waiting = true
        val r = withContext(Dispatchers.IO) {
            ConflictResolver.analyzeAll(context, nodesDir, conflicts)
        }
        pendings = r.first
        badNames = r.second
        waiting = false
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (current == null) "同步冲突" else "处理冲突",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (waiting) "读取中…"
                    else "还剩 ${pendings.size} 份" + (if (handled > 0) " · 已处理 $handled" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = { if (current != null) current = null else onClose() }) {
                Text(if (current != null) "返回" else "关闭")
            }
        }
        HorizontalDivider()

        msg?.let {
            Text(
                it,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }

        when {
            waiting -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            pendings.isEmpty() && badNames.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("都处理完了", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "冲突副本都进了备份目录（backup/），合错了还能找回。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(onClick = onDone) { Text("回到知识库") }
                }
            }

            else -> {
                // 列表 ↔ 详情转场（S28）：原来 `when` 硬切，点开一份副本画面直接换掉，
                // 用户分不清「进到下一层了」还是「刷新了当前页」。
                // 用序号定方向：列表 = 0、详情 = 1，进详情从右推、返回从左推。
                // 合并完自动跳同一节点的下一份副本时，两个详情同序号 → 也走「前进」，
                // 读起来正好是「这份处理完，下一份推进来」。
                AnimatedContent(
                    targetState = current,
                    transitionSpec = slideFade { p -> if (p == null) 0 else 1 },
                    label = "conflictStage",
                ) { target ->
                if (target == null) {
                    ConflictList(
                        pendings = pendings,
                        badNames = badNames,
                        onOpen = { current = it; msg = null },
                    )
                } else {
                    ConflictDetail(
                        pending = target,
                        busy = busy,
                        onCancel = { current = null },
                        onConfirm = { decisions ->
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    try {
                                        val out = onResolve(target, decisions)
                                        Haptics.confirm(view)
                                        isErr = false
                                        msg = "已合并「${target.title}」" +
                                            (out.archived?.let { " · 副本已归档" } ?: "") +
                                            (if (out.remaining > 0) " · 还剩 ${out.remaining} 份同节点副本" else "")
                                        // 同一节点还有别的副本就直接进下一份：不然要回列表再找一遍，
                                        // 而「同一个节点反复冲突」正是副本多于一份的场景
                                        val next = pendings.firstOrNull {
                                            it.conflictName != target.conflictName && it.nodeName == target.nodeName
                                        }
                                        pendings = pendings.filterNot { it.conflictName == target.conflictName }
                                        handled += 1
                                        current = next
                                    } catch (e: Exception) {
                                        Haptics.reject(view)
                                        isErr = true
                                        // 错误留在详情页（不跳回列表）：人正看着这份内容
                                        msg = "合并失败：${e.message ?: e.javaClass.simpleName}"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        },
                    )
                }
                }
            }
        }
    }
}

@Composable
private fun ConflictList(
    pendings: List<ConflictResolver.Pending>,
    badNames: List<Pair<String, String>>,
    onOpen: (ConflictResolver.Pending) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(pendings, key = { it.conflictName }) { p ->
            Card(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp)
                    .clickable { onOpen(p) },
                colors = CardDefaults.cardColors(
                    containerColor = if (p.clean) MaterialTheme.colorScheme.surfaceVariant
                    else MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(p.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                    Text(
                        when {
                            p.mineMissing -> "本机还没有这个节点 · 直接采用副本内容"
                            p.clean -> "改动不重叠，可以自动合并"
                            else -> "有 ${p.conflicts.size} 处需要你定"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (p.clean) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.error,
                    )
                    Text(
                        // 没有基线时要说清楚：合并会退化成「两边的并集」，
                        // 可能把我删掉的内容加回来（但不丢东西）
                        //
                        // **这里说的是「合并基线」**（三方合并的 base，自动跟着刷新），
                        // 和数据页那个「同步起点」（点「标记已同步」才有的那枚指纹）**不是一回事**。
                        // 两处以前都叫「基线」，同一屏上就会出现「有基线」和「还没建立过同步基线」
                        // 并存——用户不知道该信谁，而它们其实都对。
                        if (p.hasBase) "有合并基线 · 三方合并" else "没有合并基线 · 退化成两边并集（不会丢内容）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (badNames.isNotEmpty()) {
            item {
                Text(
                    "${badNames.size} 份打不开（文件本身坏了，只能去电脑上看）",
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            items(badNames) { (name, err) ->
                Text(
                    "· $name\n  $err",
                    Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ConflictDetail(
    pending: ConflictResolver.Pending,
    busy: Boolean,
    onCancel: () -> Unit,
    onConfirm: (Map<String, Boolean>) -> Unit,
) {
    // 每一处冲突的选择：id → 是否用对方那版。默认不预设——
    // 预设「用我的」会让人在没注意的情况下跳过一处，等于替他决定。
    val decisions = remember(pending.conflictName) { mutableStateMapOf<String, Boolean>() }
    val allDecided = pending.conflicts.all { it.id() in decisions.keys }
    val scroll = rememberScrollState()

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(10.dp))
            Text(pending.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

            if (pending.merge.notes.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                pending.merge.notes.forEach {
                    Text(
                        "· $it",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (pending.clean) {
                Spacer(Modifier.height(14.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("没有需要选的地方", fontWeight = FontWeight.Medium)
                        Text(
                            "两边的改动落在不同地方，合并后两边的都会保留。" +
                                "副本会移进备份目录，合错了还能找回。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(10.dp))
                Text(
                    "下面 ${pending.conflicts.size} 处两边都改了，逐条选保留哪一边。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                pending.conflicts.forEach { c ->
                    ConflictRow(
                        conflict = c,
                        chosen = decisions[c.id()],
                        onChoose = { useTheirs -> decisions[c.id()] = useTheirs },
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onCancel, enabled = !busy) { Text("取消") }
            Spacer(Modifier.weight(1f))
            val canGo = !busy && (pending.clean || allDecided)
            Box(
                Modifier
                    .pillSurface(
                        if (canGo) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    .clickable(enabled = canGo) { onConfirm(decisions.toMap()) }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(
                    when {
                        busy -> "合并中…"
                        pending.clean -> "合并并写回"
                        allDecided -> "按上面的选择合并"
                        else -> "还有 ${pending.conflicts.count { it.id() !in decisions.keys }} 处没选"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (canGo) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 一处冲突：左右两版内容 + 两个按钮。
 *
 * 两版都完整显示（不截断到一行）——判「哪一版是我想留的」靠的就是读全文，
 * 截断了人只能凭猜测点，那不如不给他选。
 */
@Composable
private fun ConflictRow(
    conflict: MergeConflict,
    chosen: Boolean?,
    onChoose: (Boolean) -> Unit,
) {
    val (label, mineText, theirsText) = when (conflict) {
        is MergeConflict.Scalar -> Triple(
            conflict.field,
            conflict.mine.ifBlank { "（空）" },
            conflict.theirs.ifBlank { "（空）" },
        )
        is MergeConflict.Item -> Triple(
            "${conflict.field}「${conflict.key}」",
            conflict.mine ?: "（这一版删掉了）",
            conflict.theirs ?: "（那一版删掉了）",
        )
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (chosen == null) MaterialTheme.colorScheme.surfaceVariant
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)

            OptionRow(
                tag = "我这版",
                body = mineText,
                selected = chosen == false,
                onClick = { onChoose(false) },
            )
            OptionRow(
                tag = "对方那版",
                body = theirsText,
                selected = chosen == true,
                onClick = { onChoose(true) },
            )
        }
    }
}

@Composable
private fun OptionRow(tag: String, body: String, selected: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val src = remember { MutableInteractionSource() }
    // 选中过渡（S28）：底色 lerp + 圆点换字。原来是「换一个底色」，两档之间没有中间态，
    // 快速点几下会读成「界面在闪」。lerp 出来的那一段才让人看清「我选中了它」。
    val sel by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(Motion.FAST, easing = Motion.EASE),
        label = "optionSel",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                lerp(
                    MaterialTheme.colorScheme.surface,
                    MaterialTheme.colorScheme.primaryContainer,
                    sel,
                ),
            )
            .pressScale(src, pressedScale = 0.985f)
            // clickable 在 padding 之前：整块都是命中区
            .clickable(interactionSource = src, indication = null) {
                Haptics.tick(ctx)
                onClick()
            }
            .padding(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            if (selected) "●" else "○",
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(18.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                tag,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
    }
}
