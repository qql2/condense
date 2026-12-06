package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * S169：通知栏恢复只认「有内容、且不是用户喊停」的断点。
 * 空断点、写了一半的 tmp、用户停掉的断点都不能自动再发请求（会白扣钱）。
 */
class ExtractCheckpointStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `pending只收有内容且未暂停的断点`() {
        val dir = tmp.newFolder("files")
        ExtractCheckpointStore.save(
            dir, ExtractCheckpoint(material = "可续.md", nodes = listOf("{\"title\":\"甲\"}"), at = System.currentTimeMillis()),
        )
        ExtractCheckpointStore.save(
            dir, ExtractCheckpoint(material = "暂停.md", nodes = listOf("{\"title\":\"乙\"}"), at = System.currentTimeMillis() - 1_000, paused = true),
        )
        ExtractCheckpointStore.save(dir, ExtractCheckpoint(material = "空.md", at = System.currentTimeMillis() - 2_000))
        val tmpFile = java.io.File(ExtractCheckpointStore.dir(dir), "坏.json.tmp")
        tmpFile.writeText("{")

        val pending = ExtractCheckpointStore.pending(dir)
        assertEquals(listOf("可续.md"), pending.map { it.material })
    }

    @Test
    fun `markPaused只改暂停标志不丢已收节点`() {
        val dir = tmp.newFolder("files")
        val node = "{\"title\":\"甲\"}"
        ExtractCheckpointStore.save(
            dir, ExtractCheckpoint(material = "停.md", nodes = listOf(node), edges = listOf("{\"from\":\"甲\"}"), at = System.currentTimeMillis()),
        )
        ExtractCheckpointStore.markPaused(dir, "停.md")

        assertTrue(ExtractCheckpointStore.pending(dir).isEmpty())
        val loaded = ExtractCheckpointStore.load(dir, "停.md", "")
        assertTrue(loaded!!.paused)
        assertEquals(listOf(node), loaded.nodes)
        assertEquals(1, loaded.edges.size)
    }

    @Test
    fun `老断点没有paused字段也能读出来`() {
        val dir = tmp.newFolder("files")
        val f = ExtractCheckpointStore.file(dir, "老.md")
        ExtractCheckpointStore.dir(dir).mkdirs()
        f.writeText("{\"material\":\"老.md\",\"srcHash\":\"h\",\"nodes\":[\"{}\"],\"at\":${System.currentTimeMillis()}}")
        val loaded = ExtractCheckpointStore.load(dir, "老.md", "h")
        assertFalse(loaded!!.paused)
        assertEquals(listOf("老.md"), ExtractCheckpointStore.pending(dir).map { it.material })
    }
}
