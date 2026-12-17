package com.qql2.condense.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.AgentRunner
import com.qql2.condense.data.A11yKeepService
import com.qql2.condense.data.VendorKeepAlive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 一段会话的运行状态语（S258）。
 *
 * 顶栏不再有「并行会话」条；并行状态搬进会话列表的每一行。文案只从
 * [AgentRunner.RunRecord] 的真实状态与心跳间隔算出来，不猜、不靠界面记得点过什么。
 */
internal enum class RunTone { LIVE, WARN, ERROR, MUTED }

internal data class RunBadge(val label: String, val tone: RunTone)

/**
 * 一段会话当前显示什么状态。没有登记记录（普通历史会话）返回 null，不硬凑状态。
 *
 * 「活跃」按最后一次真的收到东西的时间算；90 秒没动静改成「心跳停 Ns」——
 * 它不是「一定死了」（模型可能正在长思考），但用户该看见这个数字。
 */
internal fun sessionBadge(rec: AgentRunner.RunRecord?, now: Long): RunBadge? {
    if (rec == null) return null
    if (rec.state == "running") {
        val age = (now - rec.lastEventAt).coerceAtLeast(0) / 1000
        return if (age >= 90) RunBadge("心跳停 ${age}s", RunTone.WARN)
        else RunBadge("活跃 · ${age}s", RunTone.LIVE)
    }
    return when (rec.state) {
        "stopped" -> RunBadge("已停止", RunTone.MUTED)
        "error" -> RunBadge("出错", RunTone.ERROR)
        "done" -> RunBadge("已完成", RunTone.MUTED)
        else -> null
    }
}

/** 状态色：活跃走主题主色，心跳停走琥珀，出错走错误色，结束走次要文字色。 */
@Composable
internal fun RunTone.color(): Color = when (this) {
    RunTone.LIVE -> MaterialTheme.colorScheme.primary
    RunTone.WARN -> Color(0xFFE0A800)
    RunTone.ERROR -> MaterialTheme.colorScheme.error
    RunTone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 状态文字的字重：运行中/出错更醒目，结束态不抢戏。 */
internal fun RunTone.weight(): FontWeight = when (this) {
    RunTone.LIVE, RunTone.WARN, RunTone.ERROR -> FontWeight.SemiBold
    RunTone.MUTED -> FontWeight.Normal
}

/**
 * 保活状态条（S256）。
 *
 * 回答的是「切到后台还跑不跑得动」——提取/Agent 长任务真正失败的地方从来不是模型，
 * 是进程被厂商 freezer 冻住。三行事实：
 * 1. 无障碍服务**是否真的被系统绑着**（唯一实测有效的防冻结手段）；
 * 2. 本进程当前 `cgroup.freeze` 的读数（0 = 没被冻，1 = 冻了）；
 * 3. 正在跑的那段多久没产出了（心跳年龄）。
 *
 * S258：只剩保活这一行；「几个会话在跑、各自状态」改在会话列表里看。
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
    if (live.isEmpty() && freeze != "1") return
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildString {
                append(if (a11y) "保活正常" else "无障碍未绑定")
                if (freeze == "1") append(" · 已冻结")
                if (age != null) append(" · 心跳 ${age}s 前")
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
