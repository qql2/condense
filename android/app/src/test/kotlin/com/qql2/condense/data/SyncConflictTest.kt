package com.qql2.condense.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步冲突副本 vs 节点（S7-A）。
 *
 * 这一组测试保护的是一个**静默数据错误**，不是显示问题：
 * 同步工具在「同一个文件两边都改过」时不会合并，而是把其中一边另存成
 * `<原名>.sync-conflict-<时间>-<设备ID>.md`。这个文件以 `.md` 结尾，
 * 里面的 `title:` 与原文件一模一样。放它进来就变成「两个文件、同一个 title」：
 *
 *   1. 脑图上两个同名节点，人分不出哪个是哪个；
 *   2. 写操作靠 title 反推路径，永远只命中主文件——副本改不到、也删不掉；
 *   3. 复习队列按 title 找节点且只取第一个，另一份永远复习不到。
 *
 * 三处都是**不报错**的错。所以判据要严，但**只能严在明确标记上**：
 * `xxx 2.md` 这种虽然可疑，却是合法节点名，判错的代价是「用户的节点凭空消失」。
 */
class SyncConflictTest {

    /* ────────────────── 认得出 ────────────────── */

    @Test
    fun `认得微力与 Syncthing 的冲突副本`() {
        // 微力同步是 Syncthing 的国产封装，命名一致
        assertTrue(
            isConflictCopyName(
                "XREAL SDK 的 Hand Tracking（手部追踪）.sync-conflict-20261029-201500-ABCDEFG.md",
            ),
        )
        assertTrue(isConflictCopyName("Planar Reprojection.sync-conflict-20261029-201500-XYZ2345.md"))
    }

    @Test
    fun `认得 Dropbox 与本地化的冲突副本`() {
        assertTrue(isConflictCopyName("Planar Reprojection (conflicted copy 2026-10-29).md"))
        assertTrue(isConflictCopyName("平面重投影（Planar Reprojection）(冲突副本).md"))
    }

    /* ────────────────── 不误伤（这条更重要） ────────────────── */

    @Test
    fun `不把合法节点名判成冲突副本`() {
        val ok = listOf(
            "浏览器重复下载看起来像的那样 2.md",
            "带 sync 字样的节点.md",
            "conflict 研究.md",
            "冲突处理.md",
            "A/B 测试（第二版）.md",
            "标题里有 .md 字样.md",
        )
        for (name in ok) {
            assertFalse("不该判成冲突副本: $name", isConflictCopyName(name))
            assertTrue("不该被判成非节点: $name", isNodeFileName(name))
        }
    }

    /* ────────────────── 节点判据三件事一起挡 ────────────────── */

    @Test
    fun `节点判据同时挡冲突副本与AppleDouble与临时文件`() {
        assertTrue(isNodeFileName("正常节点.md"))
        // macOS AppleDouble 残留
        assertFalse(isNodeFileName("._正常节点.md"))
        // 同步冲突副本
        assertFalse(isNodeFileName("正常节点.sync-conflict-20261029-201500-ABCDEFG.md"))
        // 非 md
        assertFalse(isNodeFileName("notes.txt"))
        assertFalse(isNodeFileName("正常节点.md.bak"))
        // 原子写的临时文件（扩展名不是 md，扫描不会当节点）
        assertFalse(isNodeFileName(".正常节点.md.tmp.lock.42"))
    }

    /* ────────────────── 第二道网：同 title 检测 ────────────────── */

    @Test
    fun `同title不同文件被抓出来`() {
        val parsed = listOf(
            "A.md" to readNode(md("同名")),
            "B.md" to readNode(md("同名")),
            "C.md" to readNode(md("另一个")),
        )
        val dup = groupDuplicateTitles(parsed)
        assertEquals(1, dup.size)
        assertEquals(listOf("A.md", "B.md"), dup["同名"])
    }

    @Test
    fun `正常语料不该有重复title`() {
        val parsed = listOf(
            "A.md" to readNode(md("甲")),
            "B.md" to readNode(md("乙")),
        )
        assertTrue(groupDuplicateTitles(parsed).isEmpty())
    }

    /* ────────────────── 工具 ────────────────── */

    private fun md(title: String): String = """
        ---
        title: $title
        status: 候选
        srs: {due: null, interval: 0, ease: 2.5, reps: 0}
        edges:
        built:
        ---

        # $title

        一句话。[^s1]

        <!-- ── 脚注区：正文不显示，点角标才展开 ── -->

        [^s1]: user · 2026-10-20T10:00 · me
    """.trimIndent() + "\n"
}
