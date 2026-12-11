package com.qql2.condense.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.qql2.condense.chat.QuoteBasket
import com.qql2.condense.chat.Skill
import com.qql2.condense.chat.Skills
import com.qql2.condense.haptic.Haptics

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
 * 贴在输入框**正上方**、引用条下面：点它之后引用条在最上面长出一条，视觉上离手指最近，
 * 不用回来找「我刚才点的那条去哪了」。放在引用条上面则会因为它出现/消失把整排顶来顶去。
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
    val bg = Surface2.bar()
    val ctx = LocalContext.current

    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧名词：不写这一格，五枚胶囊看起来像五个并列的按钮，
        // 而它们其实都是「引用一个 Skill」这一件事的五个选项
        Text(
            "Skill",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.horizontalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Skills.all.forEach { s ->
                    val on = QuoteBasket.has(s.quote().key)
                    ChoiceChip(
                        label = s.title,
                        selected = on,
                        onClick = {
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
