package com.qql2.condense.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.ui.semantics.Role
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
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    // 操作结果走全局 snackbar（M3）；错误仍留内联，见 onConfirm 里的注释
    val undo = LocalUndo.current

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

    // 顶部安全区（S73）：MainActivity 不再统一留白，这一页是固定头 + 列表，标题自己避开。
    Column(Modifier.fillMaxSize().navigationBarsPadding().padding(top = topSafeInset())) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (current == null) "同步冲突" else "处理冲突",
                    style = Ty.section(),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (waiting) "读取中…"
                    else "还剩 ${pendings.size} 份" + (if (handled > 0) " · 已处理 $handled" else ""),
                    style = Ty.caption(),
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
                style = Ty.caption(),
                color = if (isErr) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }

        when {
            waiting -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                // M3 Expressive 的 LoadingIndicator（整屏等待用它的默认 48dp 一档）
                LoadingIndicator()
            }

            pendings.isEmpty() && badNames.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                // 空状态统一走共享基元 EmptyState：一句话 + 一条出路。
                // 「合错了还能找回」这句结论原样留着——它决定用户敢不敢点合并。
                EmptyState(
                    title = "都处理完了",
                    hint = "冲突副本都进了备份目录（backup/），合错了还能找回。",
                    action = { OutlinedButton(onClick = onDone) { Text("回到知识库") } },
                )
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
                                        // M3 重构：成功是**瞬时操作结果** → 走 snackbar（undo.notify），
                                        // 不再占详情页一截内联文字。M3 规范：操作结果用 snackbar 报，
                                        // 且它不打断用户——合并完直接进下一份，条子在底部自己走。
                                        undo.notify(
                                            "已合并「${target.title}」" +
                                                (out.archived?.let { " · 副本已归档" } ?: "") +
                                                (if (out.remaining > 0) " · 还剩 ${out.remaining} 份同节点副本" else ""),
                                        )
                                        msg = null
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
                                        // 错误**留在详情页**（不跳回列表、不进 snackbar）：人正看着这份内容，
                                        // 而 M3 要求自动消失的信息必须同时有内联反馈——错误恰好是那种
                                        // 「不能只靠 4 秒的条子」的信息。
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
            // 可点卡 → M3 Card(onClick=)：命中区/涟漪/role 由规范给，
            // 原来是 Card + 外挂 clickable（涟漪会画到卡片形状外面）。
            // 底色分两档：能自动合的走容器角色 Surface2.card()；
            // 要人定的那份保留 errorContainer —— 那是**语义**（这份需要你处理），不是装饰。
            Card(
                onClick = { onOpen(p) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (p.clean) Surface2.card()
                    else MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(p.title, style = Ty.section(), fontWeight = FontWeight.Medium)
                    Text(
                        when {
                            p.mineMissing -> "本机还没有这个节点 · 直接采用副本内容"
                            p.clean -> "改动不重叠，可以自动合并"
                            else -> "有 ${p.conflicts.size} 处需要你定"
                        },
                        style = Ty.body(),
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
                        style = Ty.caption(),
                    )
                }
            }
        }
        if (badNames.isNotEmpty()) {
            item {
                Text(
                    "${badNames.size} 份打不开（文件本身坏了，只能去电脑上看）",
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            items(badNames) { (name, err) ->
                Text(
                    "· $name\n  $err",
                    Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                    style = Ty.caption(),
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
            Text(pending.title, style = Ty.section(), fontWeight = FontWeight.SemiBold)

            if (pending.merge.notes.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                pending.merge.notes.forEach {
                    Text(
                        "· $it",
                        style = Ty.caption(),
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
                            "两边的改动落在不同地方，合并后都会保留。",
                            style = Ty.body(),
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(10.dp))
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
            // 主操作 → 共享基元 ActionPill(PRIMARY)（原来是 pillSurface + clickable(enabled = canGo)）：
            // 禁用态的容器色/字色由 M3 Button 给，不再自己铺 primary / surfaceVariant。
            // 「不能走的时候写清为什么」这条不变：文案仍然报还剩几处没选。
            ActionPill(
                text = when {
                    busy -> "合并中…"
                    pending.clean -> "合并并写回"
                    allDecided -> "按上面的选择合并"
                    else -> "还有 ${pending.conflicts.count { it.id() !in decisions.keys }} 处没选"
                },
                onClick = { onConfirm(decisions.toMap()) },
                tone = PillTone.PRIMARY,
                enabled = canGo,
            )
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
            // 还没选 = 内嵌一档（Surface2.inset，实色，更"重"）；选完了 = 退成普通卡片档
            // （Surface2.card）。原来是 surfaceVariant / 它叠 50% 半透明——半透明叠在背景上，
            // 背景一换（尤其动态取色）层次就没了。
            containerColor = if (chosen == null) Surface2.inset() else Surface2.card(),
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
    // 选中过渡（S28）：底色 lerp + 圆点换图标。原来是「换一个底色」，两档之间没有中间态，
    // 快速点几下会读成「界面在闪」。lerp 出来的那一段才让人看清「我选中了它」。
    val sel by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        // 这条 lerp 出来的是**容器底色**（surface → primaryContainer），属效果量：走 effects 档，
        // 阻尼 1 不回弹。颜色回弹会像「没做完又弹回来」。
        animationSpec = Motion.fastEffects(),
        label = "optionSel",
    )
    // 可点行 → M3 ListItem（原来是 Row + 手写 clickable）：56dp 最小高度、
    // headline/supporting 的字阶、48dp 命中区都由规范给。
    // 点击语义换成 selectable(role = RadioButton)：两版二选一，读屏该听到「单选」而不是「按钮」。
    //
    // 为什么不迁到带 onClick/selected 的新重载：那一档的点击语义是 clickable（读屏念「按钮」），
    // 二选一在这里必须是「单选」。所以保留静态重载 + 外挂 selectable，
    // 但把 headlineContent 从具名参数换成尾随 content —— 具名那档在 1.5.0 已弃用。
    ListItem(
        supportingContent = { Text(body, style = MaterialTheme.typography.bodySmall) },
        leadingContent = {
            // 选中指示器用 M3 标准单选图标，不再靠「● / ○」两个字符拼
            Icon(
                if (selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
                // 装饰性图标：行内的「我这版 / 对方那版」已经把选项说清了
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(Rd.small)
            .pressScale(src, pressedScale = 0.985f)
            // selectable 在内边距之前：整块都是命中区（ListItem 自带内边距，不再手写 padding）
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                interactionSource = src,
                indication = null,
            ) {
                Haptics.tick(ctx)
                onClick()
            },
        // 选中态的容器色交给 ListItem 自己的 colors，而不是在外面手铺一层 background：
        // 组件内部的容器色会跟着它的形状裁，状态层/涟漪也不会溢出圆角。
        colors = ListItemDefaults.colors(
            containerColor = lerp(
                MaterialTheme.colorScheme.surface,
                MaterialTheme.colorScheme.primaryContainer,
                sel,
            ),
        ),
    ) {
        Text(tag, style = Ty.caption())
    }
}
