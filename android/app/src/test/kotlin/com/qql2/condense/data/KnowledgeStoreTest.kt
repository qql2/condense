package com.qql2.condense.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「哪些文件算节点」这条判断的测试。
 *
 * 它值得单独测：一个真实的坑是 macOS 的 `._X.md`（AppleDouble）。
 * 实测把 537 个节点 `tar` 到模拟器后，目录里变成 1074 个 .md，
 * 一半解析失败、页面红成一片——用户会以为知识库坏了，其实是打包带出来的元数据。
 */
class KnowledgeStoreTest {

    @Test
    fun `普通 md 算节点`() {
        assertTrue(isNodeFileName("XREAL 1S.md"))
        assertTrue(isNodeFileName("带 空格 和 中文.md"))
    }

    @Test
    fun `macOS 的 AppleDouble 不算节点`() {
        // 从 macOS 打包/rsync/U 盘带出来的二进制元数据，同样以 .md 结尾
        assertFalse(isNodeFileName("._XREAL 1S.md"))
        assertFalse(isNodeFileName("._ADB Logcat.md"))
    }

    @Test
    fun `非 md 不算节点`() {
        assertFalse(isNodeFileName("graph.json"))
        assertFalse(isNodeFileName("XREAL 1S.md.bak"))
        assertFalse(isNodeFileName("README"))
    }
}
