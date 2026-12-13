package com.qql2.condense.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qql2.condense.data.Goal

/**
 * 目标管理卡（S239）：**原来那块独立面板，现在只在对话里出现**。
 *
 * 由 Agent 调 `goal.manage` 触发——AI 说「目标在这」，界面就在这一轮里摆出这张卡。
 * 触发时机是对话，不是某个页面的按钮，所以它不会在任何地方单独弹出来。
 *
 * 卡上能做的事分两类，边界是照搬的、不是新定的：
 * - **目标这一层的配置**（切换 / 新建 / 改名 / 删除）：直接落盘，和原来面板里点一下等价。
 *   它们不碰任何节点内容，不需要「AI 提案 + 确认」那道门。
 * - **补节点 / 挑条目**：仍然走 AI 的工具和提案卡（`goal.batch` / `goal.items.*`），
 *   在这一轮的正文下面，不在这张卡里。
 *
 * 只渲染「当前状态」：数据由调用方（`MainActivity` 的 goals 快照 + 选中的 id）传进来，
 * 历史消息里的卡跟着一起更新——旧卡不会显示一个早就不存在的目标。
 */
@Composable
internal fun GoalManageCard(
    goals: List<Goal>,
    currentGoalId: String?,
    onSwitch: (String?) -> Unit,
    onCreate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Goal?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Goal?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = Rd.card,
        colors = CardDefaults.cardColors(containerColor = Surface2.card()),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.padding(Sp.cardPad)) {
            Text("学习目标", style = Ty.section())
            Text(
                if (goals.isEmpty()) {
                    "还没有目标。新建一个，AI 就会按它挑节点。"
                } else {
                    "${goals.size} 个 · 点一行切过去，AI 按选中的那个干活"
                },
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(Modifier.height(Sp.sm))

            GoalRow(
                label = "全部节点",
                detail = "不按目标过滤",
                selected = currentGoalId == null,
                onSelect = { onSwitch(null) },
            )
            goals.forEach { g ->
                GoalRow(
                    label = g.title,
                    detail = "${g.nodes.size} 个节点 · ${g.itemTotal} 条",
                    selected = currentGoalId == g.id,
                    onSelect = { onSwitch(g.id) },
                    onRename = {
                        renameText = g.title
                        renaming = g
                    },
                    onDelete = { deleting = g },
                )
            }

            err?.let {
                Text(
                    it,
                    style = Ty.caption(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = Sp.xs),
                )
            }

            Spacer(Modifier.height(Sp.sm))
            if (!creating) {
                OutlinedButton(
                    onClick = {
                        creating = true
                        newTitle = ""
                        err = null
                    },
                    shape = Rd.inner,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Sp.xs))
                    Text("新建目标", style = Ty.row())
                }
            } else {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it.take(40) },
                    singleLine = true,
                    placeholder = { Text("比如：XREAL 渲染管线", style = Ty.caption()) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.padding(top = Sp.xs),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionPill(
                        text = "创建",
                        tone = PillTone.PRIMARY,
                        onClick = {
                            // 空名 / 重名由内核拒，原因要原样显示在卡上——
                            // 静默失败会让用户以为「点了没反应」。
                            val t = newTitle.trim()
                            if (t.isEmpty()) {
                                err = "目标名字不能为空"
                            } else {
                                runCatching { onCreate(t) }
                                    .onSuccess {
                                        creating = false
                                        newTitle = ""
                                        err = null
                                    }
                                    .onFailure { err = it.message ?: "新建失败" }
                            }
                        },
                    )
                    ActionPill(text = "取消", onClick = { creating = false })
                }
            }

            Text(
                "想补节点就说「把新学的补进来」，AI 会读候选、在这轮下面给一张勾选卡。" +
                    "要细到每条陈述，同样直接说。",
                style = Ty.caption(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Sp.sm),
            )
        }
    }

    renaming?.let { g ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("改目标名字", style = MaterialTheme.typography.headlineSmall) },
            confirmButton = {
                TextButton(onClick = {
                    val t = renameText.trim()
                    if (t.isEmpty()) {
                        err = "目标名字不能为空"
                        renaming = null
                    } else {
                        runCatching { onRename(g.id, t) }
                            .onSuccess { renaming = null; err = null }
                            .onFailure {
                                err = it.message ?: "改名失败"
                                renaming = null
                            }
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it.take(40) },
                    singleLine = true,
                    label = { Text("目标名字") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    deleting?.let { g ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除目标", style = MaterialTheme.typography.headlineSmall) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { onDelete(g.id) }
                        .onSuccess { deleting = null; err = null }
                        .onFailure {
                            err = it.message ?: "删除失败"
                            deleting = null
                        }
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
            text = {
                Text(
                    "「${g.title}」会被删掉；节点和陈述都不动，只是这层学习计划没了。这一步不可撤销。",
                    style = Ty.body(),
                )
            },
        )
    }
}
