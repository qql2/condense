package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.AgentChatRuntime
import com.qql2.condense.chat.AgentRunner
import com.qql2.condense.data.A11yKeepService
import com.qql2.condense.data.VendorKeepAlive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 并行会话条（S256）。
 *
 * 一行一段会话，每段带**事实状态**：活跃（心跳 N 秒）、已停止、出错。
 * 状态不来自「界面记得它点过什么」，而来自 [AgentRunner] 的运行登记表——
 * 那段里真的还有 socket 在跑才叫活跃；最后一次收到东西的时间就是心跳。
 *
 * 点一行切过去；末尾「＋」开新的一段（两段可以同时跑）。
 */
@Composable
internal fun SessionStrip(
    runtimes: List<AgentChatRuntime>,
    activeId: String,
    states: List<AgentRunner.RunRecord>,
    now: Long,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        runtimes.forEach { rt ->
            val rec = states.firstOrNull { it.session == rt.id }
            val (label, tone) = statusOf(rt, rec, now)
            val selected = rt.id == activeId
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer
                        else Surface2.card(),
                    )
                    .clickable { onPick(rt.id) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(tone),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    rt.label,
                    style = Ty.caption(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 120.dp),
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                )
                if (label.isNotEmpty()) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        label,
                        style = Ty.caption(),
                        color = if (rec?.state == "error") MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        ActionPill(text = "＋ 并行会话", onClick = onNew)
    }
}

/** 一段会话的状态：只看运行登记表与真实心跳间隔，不猜。 */
@Composable
private fun statusOf(
    rt: AgentChatRuntime,
    rec: AgentRunner.RunRecord?,
    now: Long,
): Pair<String, Color> {
    val running = rec?.state == "running"
    if (running) {
        val age = (now - rec.lastEventAt).coerceAtLeast(0) / 1000
        // 90 秒没有任何产出 = 心跳停了。它不是「一定死了」（模型可能正在长思考），
        // 但用户该看见这个数字——而不是一个永远在转的圈。
        val label = if (age >= 90) "心跳停 ${age}s" else "活跃 · ${age}s"
        val tone = if (age >= 90) Color(0xFFE0A800) else MaterialTheme.colorScheme.primary
        return label to tone
    }
    return when (rec?.state) {
        "stopped" -> "已停止" to MaterialTheme.colorScheme.onSurfaceVariant
        "error" -> "出错" to MaterialTheme.colorScheme.error
        "done" -> "已完成" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "" to MaterialTheme.colorScheme.outline
    }
}

/**
 * 保活状态条（S256）。
 *
 * 回答的是「切到后台还跑不跑得动」——提取/Agent 长任务真正失败的地方从来不是模型，
 * 是进程被厂商 freezer 冻住。三行事实：
 * 1. 无障碍服务**是否真的被系统绑着**（唯一实测有效的防冻结手段）；
 * 2. 本进程当前 `cgroup.freeze` 的读数（0 = 没被冻，1 = 冻了）；
 * 3. 正在跑的那段多久没产出了（心跳年龄）。
 */
@Composable
internal fun KeepAliveLine(now: Long, states: List<AgentRunner.RunRecord>) {
    val ctx = LocalContext.current
    var a11y by remember { mutableStateOf(A11yKeepService.isConnected()) }
    var freeze by remember { mutableStateOf<String?>(null) }
    var battery by remember { mutableStateOf(false) }
    var keepWanted by remember { mutableStateOf(false) }
    // 冻结的**间接证据**：这个页面每 3 秒写一次心跳，如果两次之间隔了几十秒，
    // 说明进程在那段时间里根本没被调度（被冻 / 被挂起）。系统不给我们读 cgroup，
    // 这条间隔就是 App 自己能拿到的、符合事实的证据。
    var lastTick by remember { mutableStateOf(System.currentTimeMillis()) }
    var maxGap by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) {
                a11y = A11yKeepService.isConnected()
                keepWanted = com.qql2.condense.data.AppPrefs.a11yKeepWanted(ctx)
                battery = runCatching { VendorKeepAlive.isInBatteryWhitelist(ctx) }.getOrDefault(false)
                freeze = readFreeze()
            }
            delay(3000)
            val t = System.currentTimeMillis()
            val gap = t - lastTick
            if (gap > 8_000) maxGap = maxOf(maxGap, gap)
            lastTick = t
        }
    }
    val live = states.filter { it.state == "running" }
    val beat = live.maxOfOrNull { it.lastEventAt }
    val age = beat?.let { (now - it).coerceAtLeast(0) / 1000 }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildString {
                append("保活 ")
                append(if (a11y) "无障碍✅" else if (keepWanted) "无障碍未绑定❌" else "无障碍未开")
                // cgroup.freeze 在 ColorOS/Android 15 上对普通 App 是 Permission denied，
                // 读不到就照实写「系统不开放」，不拿它假装「没被冻」。
                append(" · 冻结 ")
                append(
                    when (freeze) {
                        "1" -> "1（被冻）"
                        "0" -> "0（未冻）"
                        else -> "系统不开放"
                    },
                )
                append(" · 心跳最长间隔 ${maxGap / 1000}s")
                append(" · 电池白名单 ").append(if (battery) "有" else "无")
                if (age != null) append(" · 心跳 ${age}s 前") else append(" · 空闲")
            },
            style = Ty.caption(),
            color = if (a11y && freeze != "1") MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 读本进程的 cgroup.freeze（0/1）。读不到返回 null——不要瞎猜成「没冻」。
 *
 * 两个层级都试：有的 ROM 只暴露 uid 级文件（ColorOS 实测 `/sys/fs/cgroup/uid_<uid>/
 * cgroup.freeze` 可读，per-pid 那个目录里没有这个文件）。哪个读到算哪个，
 * 两个都是「本进程是否被冻」的同一个开关。
 */
internal fun readFreeze(): String? {
    val uid = android.os.Process.myUid()
    val pid = android.os.Process.myPid()
    val paths = listOf(
        "/sys/fs/cgroup/uid_$uid/pid_$pid/cgroup.freeze",
        "/sys/fs/cgroup/uid_$uid/cgroup.freeze",
    )
    for (p in paths) {
        val v = runCatching {
            val f = File(p)
            if (!f.isFile) null else f.readText().trim().ifEmpty { null }
        }.getOrNull()
        if (v != null) return v
    }
    return null
}
