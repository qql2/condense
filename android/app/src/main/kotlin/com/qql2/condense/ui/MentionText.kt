package com.qql2.condense.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.qql2.condense.data.Mentions

/**
 * 把一段正文渲染成「带隐式提及链接」的文本（S202）。
 *
 * 链接是 [LinkAnnotation.Clickable]：Compose 的 `Text` 自己处理点击，
 * **不需要**在整段文字上盖一层 `pointerInput`。盖一层会吃掉父级的点击/长按
 * （陈述行点一下展开、长按引用给 AI 都在父级），而链接只该占命中的那几个字。
 *
 * 视觉上是主色 + 下划线：下划线是「这里可以点」的通用语言，主色把它和正文分开，
 * 但不加底色——一句话里提到三四个节点时，底色块会把正文切碎。
 *
 * `mentions` 为 null / 没有命中时退化成普通 `Text`，样式与旧实现完全一致。
 */
@Composable
fun MentionText(
    text: String,
    mentions: Mentions.Index?,
    /** 当前节点标题：不链回自己 */
    selfTitle: String,
    onOpenNode: (String) -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    // 回调每次重组都可能是新的 lambda；把它放进 state，长文本的 AnnotatedString
    // 才不会因为回调换了实例而整段重建（重建会丢点击位置之外的东西：滚动里的复用）。
    val open = rememberUpdatedState(onOpenNode)
    val annotated = remember(text, mentions, selfTitle, linkColor) {
        val hits = mentions?.find(text, selfTitle).orEmpty()
        if (hits.isEmpty()) {
            AnnotatedString(text)
        } else {
            buildAnnotatedString {
                var last = 0
                for (h in hits) {
                    append(text.substring(last, h.start))
                    pushLink(
                        LinkAnnotation.Clickable(
                            tag = "mention:" + h.target,
                            linkInteractionListener = { open.value(h.target) },
                        ),
                    )
                    withStyle(
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ) {
                        append(text.substring(h.start, h.end))
                    }
                    pop()
                    last = h.end
                }
                append(text.substring(last))
            }
        }
    }
    Text(
        text = annotated,
        modifier = modifier,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
    )
}
