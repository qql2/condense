package com.qql2.condense.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qql2.condense.data.CondenseNode
import com.qql2.condense.data.Mentions
import com.qql2.condense.data.NodeStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * S262：隐式提及链接只占蓝字本身，旁边白字仍归父级（展开/收起）。
 *
 * 复现的口径：链接是 2 个汉字，mDPI 下宽 28px；Android 最小触控目标 48dp=48px
 * 会把链接左右各外扩 10px，而相邻白字中心离链接边界只有半个字宽（7px）——
 * 修复前点「到」会跳走；修复后同一点击应落到父级 clickable。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-mdpi")
class MentionTextClickTest {

    @get:Rule
    val compose = createComposeRule()

    private val sentence = "甲一：走到宅邸墙边"
    private val node = "宅邸"

    private fun layoutOf(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val config = compose.onNodeWithText(sentence, useUnmergedTree = true)
            .fetchSemanticsNode().config
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.first()
    }

    @Test
    fun white_text_next_to_link_clicks_row_not_link() {
        val mentions = Mentions.build(
            listOf(
                CondenseNode(title = node, status = NodeStatus.FORMAL),
                CondenseNode(title = "甲", status = NodeStatus.FORMAL),
            ),
        )
        var jumps = 0
        var rowClicks = 0
        compose.setContent {
            CondenseTheme(mode = ThemeMode.DARK, dynamicColor = false) {
                Column(
                    Modifier.width(411.dp).clickable { rowClicks++ },
                ) {
                    MentionText(
                        text = sentence,
                        mentions = mentions,
                        selfTitle = "甲",
                        onOpenNode = { jumps++ },
                    )
                }
            }
        }
        compose.waitForIdle()

        val layout = layoutOf()
        val linkStart = sentence.indexOf(node)
        require(linkStart > 0) { "样例句必须含节点名" }
        val whiteBox = layout.getBoundingBox(linkStart - 1)
        val linkBox = layout.getBoundingBox(linkStart)

        // 白字「到」的中心：修复前落在链接 48dp 外扩区内，会误跳
        compose.onNodeWithText(sentence, useUnmergedTree = true).performTouchInput {
            click(Offset(whiteBox.center.x, whiteBox.center.y))
        }
        compose.waitForIdle()
        assertEquals("点旁边白字不该跳节点", 0, jumps)
        assertEquals("点旁边白字应触发行展开", 1, rowClicks)

        // 蓝字「宅邸」中心：链接本身仍要能跳，且不该同时触发父级
        compose.onNodeWithText(sentence, useUnmergedTree = true).performTouchInput {
            click(Offset(linkBox.center.x, linkBox.center.y))
        }
        compose.waitForIdle()
        assertEquals("点蓝字应跳到节点", 1, jumps)
        assertEquals("点蓝字不该同时触发行展开", 1, rowClicks)
    }
}
