package com.qql2.condense.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 全局反馈条（M3 重构）。
 *
 * ## 为什么从自绘 Surface 换成真 [Snackbar]
 *
 * 原来这里是自绘的 `Surface(inverseSurface) + Row + TextButton`：配色照抄 M3 snackbar 的角色，
 * 但**行为和语义对不上**——
 *
 *  1. 带 action 的条子 6 秒自己走了。M3 规范明确写着「带 action 的 snackbar 不该自动消失」：
 *     它得留到用户点了动作、或主动关掉。自动消失的「撤销」等于给了一个够不着的后悔药。
 *  2. 两条（撤销 / 再按一次退出）同时出现时靠手写偏移错开叠放。M3 规定**一次只一条**，
 *     连续的排队出现。叠放的两条用户得分开读，还各自占一截屏幕。
 *  3. 没有 `liveRegion`：读屏用户根本不知道屏幕底部冒出了一条消息。
 *  4. 形状是 `Rd.pill`（999dp）。M3 snackbar 是 4dp 圆角——它是个「条」不是「药丸」。
 *
 * ## 「后一个顶掉前一个」是刻意的，不是排队
 *
 * [offer] 先 `dismiss()` 当前那条再 show。M3 允许这样做（"a snackbar with updated
 * information can immediately replace an outdated snackbar"），而这里必须这样：
 * 排队的撤销条会让用户面对「我到底撤的是哪一次」，那比不给撤销更糟。
 *
 * ## 无 action 的提示
 *
 * [notify] 走 `SnackbarDuration.Short`（4 秒，M3 规定的下限）。原来手写的是 2 秒，
 * 低于规范下限——读屏念完一句话都要 2 秒以上，2 秒等于没给读屏用户留时间。
 */
class UndoController(private val scope: CoroutineScope) {

    internal val hostState = SnackbarHostState()

    /**
     * 提交一个可撤销的动作。**调用方负责已经把事情做完**，这里只管"还能不能回去"。
     *
     * 带 action 的 snackbar 走 [SnackbarDuration.Indefinite]：留到用户点「撤销」或关掉。
     */
    fun offer(label: String, undo: () -> Unit) {
        scope.launch {
            // 顶掉前一条，不排队（见类注释）
            hostState.currentSnackbarData?.dismiss()
            val r = hostState.showSnackbar(
                message = label,
                actionLabel = "撤销",
                withDismissAction = true,
                duration = SnackbarDuration.Indefinite,
            )
            if (r == SnackbarResult.ActionPerformed) undo()
        }
    }

    /** 一句不带动作的反馈（成功/失败都走这里）。4 秒，M3 规定的下限。 */
    fun notify(message: String) {
        scope.launch {
            hostState.currentSnackbarData?.dismiss()
            hostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    /**
     * 不会自己消失的一条：**错误**。
     *
     * 与 [notify] 的分工不是样式，是时间：成功是「知道了」，4 秒够；错误是「得处理」，
     * 自动吞掉等于没报。带一个「关闭」出口，用户看明白后自己收掉（M3 对带动作/带关闭
     * 的 snackbar 本来就要求不自动消失）。
     *
     * 为什么需要它：节点抽屉的「认可/改内容」原来把提示内联在操作条下面一行。
     * 那一行会把操作条所在的分块高度顶起来，而这块高度正参与抽屉的折叠计算——
     * 一行字出现/消失，整页内容就压一下再弹回去（用户报的 S174）。
     */
    fun notifyPersistent(message: String) {
        scope.launch {
            hostState.currentSnackbarData?.dismiss()
            hostState.showSnackbar(
                message = message,
                withDismissAction = true,
                duration = SnackbarDuration.Indefinite,
            )
        }
    }

    /** 立刻收掉当前这条（切页、关抽屉这类「上下文没了」的时刻）。 */
    fun dismiss() {
        scope.launch { hostState.currentSnackbarData?.dismiss() }
    }
}

val LocalUndo = compositionLocalOf<UndoController> {
    error("LocalUndo 没有被 provide——它必须挂在 AppRoot 上")
}

/**
 * 挂在 AppRoot 上的那一条。
 *
 * 颜色、形状、动作按钮的配色全部由 [Snackbar] 的默认值给（inverseSurface /
 * inverseOnSurface / inversePrimary）——不再手写，也就不再和主题漂移。
 * `liveRegion = Polite`：M3 要求 snackbar 出现时读屏**礼貌播报但不抢焦点**。
 */
@Composable
fun UndoHost(controller: UndoController, modifier: Modifier = Modifier) {
    SnackbarHost(
        hostState = controller.hostState,
        modifier = modifier,
    ) { data: SnackbarData ->
        // 用「自定义 action + content」这个重载（另一个重载 Snackbar(snackbarData) 已内置 action，
        // 两个重载互斥，不能同时给）。自定义只为了把「撤销」的命中区压到 48dp 并加粗，
        // 颜色仍走 snackbar 的 inversePrimary。
        Snackbar(
            // M3 要求 snackbar 的消息被 polite 播报：出现在屏幕上，但不打断用户正在做的事
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            action = {
                // 「撤销」是整条的重点：M3 TextButton（48dp 命中区 + 状态层）
                TextButton(
                    onClick = { data.performAction() },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.inversePrimary,
                    ),
                ) {
                    Text(
                        data.visuals.actionLabel.orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissAction = if (data.visuals.withDismissAction) {
                {
                    // 关闭入口：M3 规定带 action 的 snackbar 不该自动消失，
                    // 所以必须给一个「我不想管它」的出口
                    TextButton(
                        onClick = { data.dismiss() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        ),
                    ) { Text("关闭", style = MaterialTheme.typography.labelLarge) }
                }
            } else null,
        ) {
            // M3 规定 snackbar 最多两行，超出省略
            Text(
                data.visuals.message,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 建一个 [UndoController]（AppRoot 用）。scope 必须是进程级的，否则切页会取消。 */
@Composable
fun rememberUndoController(): UndoController {
    val scope = rememberCoroutineScope()
    return remember(scope) { UndoController(scope) }
}
