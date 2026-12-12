package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.chat.Skill
import com.qql2.condense.chat.Skills
import com.qql2.condense.haptic.Haptics
import kotlinx.coroutines.launch

/**
 * 输入栏上方那排 Skill（S213）。
 *
 * ## 为什么是「一排可横滑的胶囊」而不是按钮/菜单
 *
 * 用户的原话是「像选择目标的时候一样」——那套是：左边一个名词标签，右边一排可横滑的选项，
 * 选中的那枚主色淡底。它在这里刚好成立，因为 Skill 是**可切换的引用**，不是一次性的动作：
 * 点一下 = 引用这一条，再点一下 = 取消，状态留在原地能被看见。
 *
 * 用菜单（点开一个列表再选）会多出两步，而且选完菜单就关了，看不出「现在引用了什么」——
 * 而「这一轮按什么做法做」恰恰是用户需要一眼确认的事。
 *
 * ## 位置
 *
 * 2026-12-12 起它**住在输入框容器里**（S218）：紧贴文字区上方，和引用条同一块。
 * 参考产品（千问 / 文心的框内一行动作、Kimi 的「选择项目 / 插件」副行）都是这个做法——
 * 框外每多一条独立的 bar，消息区就少一条 bar 的高度，而它说的是「这句话怎么做」，
 * 本来就是这句话的一部分。
 *
 * 点它之后引用条在同一条通道的最上方长出一枚 chip，视觉上离手指最近，
 * 不用回来找「我刚才点的那条去哪了」。
 */
@Composable
fun SkillRail(
    modifier: Modifier = Modifier,
    /** 点一枚 Skill 时怎么办。默认 = 切换引用（进 [QuoteBasket]，随下一句话发出去）。 */
    onToggle: (Skill) -> Unit = { s -> QuoteBasket.toggle(s.quote()) },
) {
    val scroll = rememberScrollState()
    // 右端渐隐：五个胶囊一定排不下一行，直接裁会在半个汉字上断开，看着像界面坏了。
    // 渐隐同时告诉人「右边还有」——和目标导轨同一个做法。
    val more = remember { derivedStateOf { scroll.value < scroll.maxValue } }
    // 渐隐用的底色必须等于它背后那一层（输入框容器），否则会显出一条色带
    val bg = Surface2.inset()
    val ctx = LocalContext.current

    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧名词：不写这一格，五枚胶囊看起来像五个并列的按钮，
        // 而它们其实都是「引用一个 Skill」这一件事的五个选项。
        //
        // 这块也要能拖：它紧挨着一排胶囊（只隔 8dp），手指落在三个字母上是常事。
        // 不接管的话，这一小块就变成「整页左右切换」的入口——真机验收时就是这么跳到别的页的。
        // 接过来之后行为一致：在这里拖，滚的还是这一排。
        val scope = rememberCoroutineScope()
        val drag = rememberDraggableState { d -> scope.launch { scroll.scrollBy(-d) } }
        Text(
            "Skill",
            modifier = if (more.value || scroll.value > 0) {
                Modifier.draggable(drag, Orientation.Horizontal)
            } else {
                Modifier
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .weight(1f)
                // 真机验收时发现的：这一排滚到两端之后，**多出来的那点位移会漏给整页的左右切换**，
                // 于是一次长滑既滚了这一排、又顺手把页面切走了（往左滑跳到「手感」，往右滑回到「知识库」）。
                // 原因不是这排没吃到手势，而是 Compose 的嵌套滚动按顺序派发：
                // 它自己滚到头 → 剩下的 delta 继续往上传 → 被外层 Pager 当成分页手势。
                // 所以这里挂一个连接，把「这排滚不动之后剩下的横向位移」就地吃掉。
                // 只在 maxValue > 0（真的能滚）时才吃：排得下的时候不抢整页的左右切换。
                .nestedScroll(rememberSwallowHorizontal(scroll)),
        ) {
            Row(
                Modifier.horizontalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Skills.all.forEach { s ->
                    val on = QuoteBasket.has(s.quote().key)
                    TextToggle(
                        title = s.title,
                        selected = on,
                        onToggle = {
                            Haptics.tick(ctx)
                            onToggle(s)
                        },
                    )
                }
            }
            if (more.value) {
                // 外层 matchParentSize：不参与父盒子的测量（写 fillMaxHeight 会被当成无限高）
                Box(Modifier.matchParentSize()) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .width(22.dp)
                            .fillMaxHeight()
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, bg))),
                    )
                }
            }
        }
    }
}

/**
 * 只吃「横向的残余」，纵向与其它情况一概不碰。
 *
 * 两处都要挡：`onPostScroll` 挡手指拖动，`onPostFling` 挡甩出去之后的速度——
 * 只挡前者的话，快速一甩仍会把页面带过去（甩动的速度是先派发再衰减的）。
 */
@Composable
private fun rememberSwallowHorizontal(scroll: ScrollState): NestedScrollConnection = remember(scroll) {
    object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            // maxValue <= 0 = 这一排本来就排得下，那不该抢整页的左右切换
            if (scroll.maxValue > 0 && available.x != 0f) Offset(available.x, 0f) else Offset.Zero

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
            if (scroll.maxValue > 0 && available.x != 0f) Velocity(available.x, 0f) else Velocity.Zero
    }
}

/**
 * Skill 排收起之后，留在动作行里的那枚入口（S220）。
 *
 * ## 为什么是一枚文字，不是图标
 *
 * 它和右边的「先出方案」是同一类东西——「这句话按什么做法做」。两枚用同一种字面量并列，
 * 读起来是一句话的两个开关；换成齿轮 / 三条杠 / ＋ 之后，一个是图标一个是文字，
 * 人得先猜图标是什么，再回来对位置。
 *
 * ## 为什么带数量
 *
 * 收起状态下，「这一轮带了哪些 Skill」只剩引用条上的 chip 能看出来（一按发送就清空了）。
 * 数量是给还没发送的那一刻用的：装备了 2 个却忘了装第 3 个，是这一屏最贵的错。
 *
 * 命中区仍是 48dp；视觉上只有几个字，和 [TextToggle] 完全同高同色，不会多出一条基线。
 */
@Composable
internal fun SkillEntry(count: Int, onOpen: () -> Unit) {
    Row(
        Modifier
            .minimumInteractiveComponentSize()
            .clip(Rd.pill)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (count > 0) "Skill · $count" else "Skill",
            style = MaterialTheme.typography.labelLarge,
            // 带了 Skill 就用主色：和「先出方案」开着时同一套信号（颜色 = 这一句的属性变了）
            color = if (count > 0) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (count > 0) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * 一枚无框的开关：只有文字，没有底色、没有描边。
 *
 * 2026-12-12 用户裁定「功能按钮做成背景透明的，不需要放个框」：
 * 五枚描边胶囊并排，视觉上等于五个并列的按钮，而它们其实只是**一句话的五个可选做法**。
 * 去掉容器之后，这一排读起来像一行说明文字，选中的那枚变主色——这才是它真实的重量。
 *
 * 选中只改颜色与字重，**不加对勾也不加底色**：
 * - 加对勾会在切换时改变宽度，整排会左右跳一下（手指还停在上面时最明显）；
 * - 加底色又变回「框」了，和这次的要求相反。
 *
 * 同一副形状也给输入框动作行里的「先出方案」用（S218）：它和 Skill 是同一类东西——
 * 一句话的开关，不是一次性动作。全库只留这一种写法，免得两处各画一份。
 *
 * 命中区仍是 48dp（`minimumInteractiveComponentSize`），涟漪裁在 pill 圆角里——
 * 视觉上是文字，手指上是按钮。
 */
@Composable
internal fun TextToggle(
    title: String,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val color = if (selected) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .minimumInteractiveComponentSize()
            // clip 只为了把涟漪收在这几个字周围，并不画任何底色
            .clip(Rd.pill)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            // 左右 8dp 是这一排自己的节奏：无框之后不能靠容器分隔，只能靠间距
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = color,
            maxLines = 1,
            softWrap = false,
        )
    }
}
