package com.qql2.condense.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.AppPrefs
import com.qql2.condense.data.NodeSearch
import com.qql2.condense.data.NodeStatus

/**
 * 节点搜索（S40）。
 *
 * ## 它补的是脑图的一个结构性缺口
 *
 * 脑图固定视口、只画「中心 + 一跳邻居」。孤立节点（没有任何连线）**永远画不出来**，
 * 离得远的节点要一跳一跳跳过去、而中间那跳可能没被画出来。所以搜索不只是"便利功能"，
 * 它是**让每个节点都可达**的唯一入口。
 *
 * ## 空查询时给什么
 *
 * 给「最近访问」+「孤立节点」+「全部节点」三档：
 * - 最近访问（S173）回答「我刚才在看哪儿」——离开一个节点后想回去，靠回忆比靠搜索慢；
 * - 孤立节点是上面那个洞的直接答案（这些节点平时在图上看不到）；
 * - 全部节点让这个抽屉兼作**索引**——不想搜、只想翻的时候也能用。
 *
 * ## 为什么正文也进索引
 *
 * 「我记得有句话说过 X，但那节点叫什么我忘了」是查证时最常见的状态。
 * 命中标题时高亮那几个字；命中正文时把**那一句**带出来，用户一眼能确认是不是要找的。
 */
@Composable
fun BrainSearchSheet(
    nodes: List<CondenseNode>,
    /** 当前中心：列表里标出来，省得「搜到了自己现在站的地方」 */
    current: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    /** 当前目标的名字；null = 没选目标，不显示「目标内」这一档 */
    goalTitle: String? = null,
    /** 当前目标里的节点名（Goal.items 的键） */
    goalNodeTitles: Set<String> = emptySet(),
) {
    var q by remember { mutableStateOf("") }
    // 「全部 / 目标内」筛选（S185）。只在有目标时出现：没目标时给一个只有一档的选择器
    // 只是噪音。目标内 = 这个目标里有条目的节点（Goal.items 的键）。
    var onlyGoal by remember { mutableStateOf(false) }
    val pool = remember(nodes, onlyGoal, goalNodeTitles) {
        if (onlyGoal) nodes.filter { it.title in goalNodeTitles } else nodes
    }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current

    // 最近访问（S173）：只留**这个库里还真是节点**的标题——节点被删/改名后，
    // 历史里那一条点进去就是空图，不如不显示。取的时候现读一次，
    // 抽屉每次打开都是一次新的组合，不会把上一轮的列表带进来。
    val recent = remember(nodes, pool) {
        val exists = pool.mapTo(HashSet()) { it.title }
        AppPrefs.recentNodes(context).filter { it in exists }
    }

    // 打开就能打字：搜索面板最烦的是「先点一下输入框」
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val hits = remember(q, pool) { NodeSearch.search(pool, q, limit = 40) }
    val iso = remember(pool) { NodeSearch.isolated(pool) }
    val isoAlone = if (iso.isEmpty()) emptyList() else iso

    CondenseSheet(
        title = "找节点",
        subtitle = when {
            q.isNotBlank() -> "找到 ${hits.size} 个"
            onlyGoal -> "只在「${goalTitle ?: "目标"}」里搜"
            else -> "搜节点名或正文里的一句话；孤立节点也在下面"
        },
        onDismiss = onDismiss,
        fullHeight = true,
        headerActions = {
            if (q.isNotBlank()) {
                TextButton(onClick = { q = "" }) { Text("清空") }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            OutlinedTextField(
                value = q,
                onValueChange = { q = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = {
                    Text("例如：手部追踪 / 延迟预算", style = MaterialTheme.typography.labelSmall)
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                label = { Text("搜索", style = MaterialTheme.typography.labelSmall) },
            )
            // 目标筛选：只有选了目标才给。两枚药丸而不是分段按钮——
            // 这里只有两档，且它们同时是「范围 + 数量」，药丸能带数字。
            if (goalTitle != null) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionPill(
                        text = "全部节点 ${nodes.size}",
                        tone = if (!onlyGoal) PillTone.PRIMARY else PillTone.NORMAL,
                        onClick = { onlyGoal = false },
                    )
                    ActionPill(
                        text = "目标内 ${nodes.filter { it.title in goalNodeTitles }.size}",
                        tone = if (onlyGoal) PillTone.PRIMARY else PillTone.NORMAL,
                        onClick = { onlyGoal = true },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            LazyColumn(Modifier.fillMaxWidth()) {
                if (q.isBlank()) {
                    // ── 最近访问 ──
                    // 放在最上面：它是「接着上次看」的入口，比"全部节点"更接近当下那件事。
                    if (recent.isNotEmpty()) {
                        item {
                            SectionHead(
                                "最近访问 ${recent.size} 个",
                                "按访问顺序",
                            )
                        }
                        items(recent) { title ->
                            val n = nodes.firstOrNull { it.title == title }
                            SearchHitRow(title, current, null, "", onPick, status = n?.status)
                        }
                        item { Hairline(Modifier.padding(vertical = 6.dp)) }
                    }
                    // ── 孤立节点 ──
                    if (isoAlone.isNotEmpty()) {
                        item {
                            SectionHead(
                                if (onlyGoal) "目标内孤立 ${isoAlone.size} 个"
                                else "孤立节点 ${isoAlone.size} 个",
                                if (onlyGoal) "在本目标范围内没有连线"
                                else "没有任何连线，平时在图上看不到",
                            )
                        }
                        items(isoAlone) { title ->
                            SearchHitRow(title, current, null, q, onPick)
                        }
                        item { Hairline(Modifier.padding(vertical = 6.dp)) }
                    }
                    item {
                        SectionHead(
                            if (onlyGoal) "目标内 ${pool.size} 个" else "全部节点 ${pool.size} 个",
                            if (onlyGoal) "这个目标里有条目的节点" else "按名字排",
                        )
                    }
                    items(pool.sortedBy { it.title }) { n ->
                        SearchHitRow(
                            n.title.ifBlank { "（未命名节点）" },
                            current, null, q, onPick, status = n.status,
                        )
                    }
                } else if (hits.isEmpty()) {
                    item {
                        Text(
                            "没有匹配。换个说法试试。",
                            style = Ty.body(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                } else {
                    items(hits) { h ->
                        val n = nodes.firstOrNull { it.title == h.title }
                        SearchHitRow(
                            title = h.title,
                            current = current,
                            snippet = h.snippet,
                            needle = q,
                            onPick = onPick,
                            inTitle = h.inTitle,
                            status = n?.status,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun SectionHead(title: String, hint: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.fillMaxWidth(0.02f))
        Text(
            hint,
            style = Ty.caption(),
        )
    }
}

/**
 * 结果列表里的一行。
 *
 * 底层是 M3 [ListItem]：整行都是命中区、48dp 最小点击目标、role 与状态层由规范给；
 * 原来是一行裸 `Row + clickable`，命中区只有文字那么高。
 *
 * **不用共享的 `RowItem`**：那一枚的标题槽位是 `String`，而这里要的是字符级染色的
 * [AnnotatedString]（见 [highlight]），共享版没有这个槽位。所以这里保留一枚私有的行，
 * 名字也换掉，免得和同包里的共享 `RowItem` 撞名。
 */
@Composable
private fun SearchHitRow(
    title: String,
    current: String,
    snippet: String?,
    needle: String,
    onPick: (String) -> Unit,
    inTitle: Boolean = true,
    status: NodeStatus? = null,
) {
    // 尾槽：没有内容就不传——M3 的尾槽自带内边距，空槽会白占一截、把标题挤短
    val trailing: (@Composable () -> Unit)? =
        if (title == current) {
            {
                Text(
                    "现在这里",
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else if (status != null && status != NodeStatus.FORMAL) {
            {
                Text(
                    status.wire,
                    style = Ty.caption(),
                )
            }
        } else {
            null
        }
    // M3 1.5.0 的新重载自带点击语义（onClick 变体）：命中区、role、状态层都由规范给，
    // 不再需要外挂 clickable。headlineContent 变成尾随 content lambda。
    // 旧重载已弃用（编译器警告），这一处迁到新重载。
    ListItem(
        onClick = { onPick(title) },
        supportingContent = snippet?.let {
            {
                Text(
                    "…${it.take(60)}",
                    style = Ty.caption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailingContent = trailing,
        modifier = Modifier.fillMaxWidth(),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) {
        Text(
            highlight(title, if (inTitle) needle else "", MaterialTheme.colorScheme.primary),
            style = Ty.row(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 标题里命中的那几个字染色加粗。
 *
 * 做**字符级**而不是整段：一串相似标题里（「手部追踪的一个坑」「手部追踪的实现」），
 * 整段加粗等于没加粗——眼睛分不出哪几个字是你打的。
 */
private fun highlight(title: String, needle: String, accent: androidx.compose.ui.graphics.Color): AnnotatedString {
    if (needle.isBlank()) return AnnotatedString(title)
    val at = title.lowercase().indexOf(needle.lowercase())
    if (at < 0) return AnnotatedString(title)
    val end = (at + needle.length).coerceAtMost(title.length)
    return buildAnnotatedString {
        append(title.substring(0, at))
        withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) {
            append(title.substring(at, end))
        }
        append(title.substring(end))
    }
}
