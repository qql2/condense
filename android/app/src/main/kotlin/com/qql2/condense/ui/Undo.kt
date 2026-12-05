package com.qql2.condense.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * 撤销条（S41）。
 *
 * ## 为什么先做「撤销」而不是「确认」
 *
 * 用户要的是「没有危险操作，就算做危险操作也可以 Undo」。这两句话里，
 * **Undo 是更便宜也更有效的那一半**：
 *
 * - 确认框是**事前拦**：它让每次正常操作都多一次点击，而对真正的误触只能拦一次；
 * - 撤销是**事后救**：正常路径零成本，误触了也能回去。
 *
 * 业界早就收敛到这条（Gmail 的「已归档 · 撤销」、Material 的 snackbar action）。
 * 所以本轮的策略是：**能撤销的就不弹确认**，只有不可撤销的才拦。
 *
 * ## 为什么只有 6 秒
 *
 * 短是刻意的：这一条占着屏幕底部，久留就是噪音。
 * 6 秒足够「哦不对」——真过了 6 秒，多半也不是误触了。
 *
 * ## 只支持一层
 *
 * 不排队。连续两个可撤销操作时，后一个顶掉前一个——
 * 排队的撤销条会让用户面对"我到底撤的是哪一次"，那比不给撤销更糟。
 */
class UndoController {

    internal data class Pending(val label: String, val undo: () -> Unit)

    internal var pending by mutableStateOf<Pending?>(null)
        private set

    /** 提交一个可撤销的动作。**调用方负责已经把事情做完**，这里只管"还能不能回去"。 */
    fun offer(label: String, undo: () -> Unit) {
        pending = Pending(label, undo)
    }

    fun perform() {
        val p = pending ?: return
        pending = null
        p.undo()
    }

    fun dismiss() {
        pending = null
    }
}

val LocalUndo = compositionLocalOf { UndoController() }

/**
 * 挂在 AppRoot 上的那一条。
 *
 * 和「再按一次退出」的提示条同一种形态（底部浮起、圆角、6 秒自己走），
 * 但它是**可点的**：右边那个「撤销」是整条的重点。
 */
@Composable
fun UndoHost(controller: UndoController, modifier: Modifier = Modifier) {
    val p = controller.pending
    LaunchedEffect(p) {
        if (p != null) {
            delay(6_000)
            controller.dismiss()
        }
    }
    AnimatedVisibility(
        visible = p != null,
        enter = fadeIn(tween(Motion.FAST, easing = Motion.EASE)) +
            slideInVertically(tween(Motion.BASE, easing = Motion.EASE)) { it },
        exit = fadeOut(tween(Motion.FAST, easing = Motion.EASE)) +
            slideOutVertically(tween(Motion.BASE, easing = Motion.EASE)) { it },
        modifier = modifier,
    ) {
        // 撤销条按 M3 snackbar 的视觉规范走：容器 inverseSurface + 文字 inverseOnSurface +
        // 动作 inversePrimary，颜色全部来自 scheme，深色自然成立。
        // 形状仍是 Rd.pill——它和 MainActivity 里那条「再按一次退出」是同一种形态，
        // 要换成 Snackbar 组件（默认小圆角）就得连那条一起改，不在这一轮的范围里。
        Surface(
            shape = Rd.pill,
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            tonalElevation = 4.dp,
            shadowElevation = 10.dp,
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(p?.label.orEmpty(), style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.width(10.dp))
                // 「撤销」是整条的重点，所以用 M3 TextButton 而不是裸 Text + clickable：
                // 命中区从字那么宽补到 48dp 的最小点击目标，role/状态层也由规范给
                TextButton(
                    onClick = { controller.perform() },
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.inversePrimary,
                    ),
                ) {
                    Text(
                        "撤销",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
