package com.qql2.condense.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网关预设与老地址迁移（S232）。
 *
 * 这批断言的价值不在「函数写对了」，而在**以后加预设时别把配置搞废**：
 * 地址必须是完整 URL（ChatApi 不拼路径）、默认值必须和某个预设一致
 * （否则一升级地址栏就显示「自定义」，用户以为自己配错了）、
 * 老地址必须被迁走（老域名已停服，留着就是静默全挂）。
 */
class ChatPresetTest {

    @Test
    fun `老域名会被迁到新域名`() {
        assertEquals(
            ChatSettings.DEFAULT_ENDPOINT,
            ChatSettings.migrateLegacyEndpoint("https://www.packyapi.ai/v1/chat/completions"),
        )
        // 用户可能只填了域名，或带了尾斜杠 / 空白
        assertEquals(
            ChatSettings.DEFAULT_ENDPOINT,
            ChatSettings.migrateLegacyEndpoint("  https://www.packyapi.ai  "),
        )
        assertEquals(
            ChatSettings.DEFAULT_ENDPOINT,
            ChatSettings.migrateLegacyEndpoint("https://www.packyapi.ai/"),
        )
        assertEquals(
            ChatSettings.DEFAULT_ENDPOINT,
            ChatSettings.migrateLegacyEndpoint("https://api.packyapi.ai/v1/chat/completions"),
        )
    }

    @Test
    fun `自己填的地址不会被迁移动到`() {
        assertNull(ChatSettings.migrateLegacyEndpoint("https://my-gateway.example.com/v1/chat/completions"))
        // 新地址本身当然也不该被改
        assertNull(ChatSettings.migrateLegacyEndpoint(ChatSettings.DEFAULT_ENDPOINT))
        // 没配过（null / 空）：交给 load 的 ifBlank 兜底，这里不动
        assertNull(ChatSettings.migrateLegacyEndpoint(null))
        assertNull(ChatSettings.migrateLegacyEndpoint("   "))
    }

    @Test
    fun `默认地址必须命中一个预设`() {
        // 命不中就意味着：用户什么都没改，设置页里却没有任何芯片是亮的，
        // 看着像「你配的东西不在列表里」。
        assertNotNull(matchPreset(ChatSettings.DEFAULT_ENDPOINT))
        assertEquals("packycode-cn", matchPreset(ChatSettings.DEFAULT_ENDPOINT)?.id)
        // 默认模型也要和这个预设的建议值一致，否则点一下就被改掉
        assertEquals(
            ChatSettings.DEFAULT_MODEL,
            matchPreset(ChatSettings.DEFAULT_ENDPOINT)?.defaultModel,
        )
    }

    @Test
    fun `预设地址都是完整可直连的 URL`() {
        assertTrue(CHAT_PRESETS.isNotEmpty())
        CHAT_PRESETS.forEach { p ->
            assertTrue("${p.id} 必须以 https:// 开头", p.endpoint.startsWith("https://"))
            // ChatApi 直接 openConnection，不拼 /v1/chat/completions，少了就是 404
            assertTrue("${p.id} 缺完整路径", p.endpoint.endsWith("/v1/chat/completions"))
            assertTrue("${p.id} 标签不能为空", p.label.isNotBlank())
        }
        // id 不许重复——UI 靠 id 判断哪个芯片是亮的
        assertEquals(CHAT_PRESETS.size, CHAT_PRESETS.map { it.id }.toSet().size)
    }

    @Test
    fun `比对地址时忽略尾斜杠与空白`() {
        val p = CHAT_PRESETS.first()
        assertEquals(p, matchPreset("  ${p.endpoint}  "))
        assertEquals(p, matchPreset("${p.endpoint}/"))
        // 路径不同就不是同一个网关
        assertNull(matchPreset(p.endpoint.replace("/v1/chat/completions", "")))
    }

    @Test
    fun `切预设时模型名跟着走，但用户手填的不动`() {
        val packy = CHAT_PRESETS.first { it.id == "packycode-cn" }
        val openai = CHAT_PRESETS.first { it.id == "openai" }

        // 空 → 用预设的建议值
        assertEquals(openai.defaultModel, presetModelFor("", openai))
        assertEquals(openai.defaultModel, presetModelFor("   ", openai))

        // 还停在别的预设的默认值 → 跟着换（不然 deepseek-flash 打到 OpenAI 会 404）
        assertEquals(openai.defaultModel, presetModelFor(packy.defaultModel, openai))

        // 用户自己填的 → 一个字都不动
        assertEquals("my-own-model", presetModelFor("my-own-model", openai))
        // 大小写不同也算用户的选择，不强行归一
        assertEquals("DeepSeek-Flash", presetModelFor("DeepSeek-Flash", openai))
    }
}
