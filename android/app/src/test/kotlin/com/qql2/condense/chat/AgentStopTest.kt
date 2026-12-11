package com.qql2.condense.chat

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * S212：Agent 对话要有停止键，而且按下去**真的停**。
 *
 * 用户原话：「Condense Agent 对话的时候要有停止按钮，能够停止 Agent 的对话和思考。」
 *
 * 这里钉三件事，都不是"按钮画出来了"这种表面验收：
 * 1. 停止是**几秒内**返回，不是等模型把这一轮说完才停——
 *    S140 的老语义就栽在这：标志只在下一轮开头看，用户盯着屏幕以为点了没反应；
 * 2. 停止**不是失败**：不写 error（界面上不该出现红字「已取消」）；
 * 3. 按归属认人：节点对话点停止不能把 Agent 页那一炉误杀。
 *
 * 假网关刻意做成「收下请求、但一直不说话」：测试必须等到网关确认收到请求
 * （[arrived]）再点停止。只等「已登记」是不够的——那时可能还没真正发出去，
 * 停止拦住的只是"下一轮"，根本没验证到「打断正在等回复的那条连接」。
 */
class AgentStopTest {

    private var server: HttpServer? = null
    /** 网关收到请求了（请求真的发出去了）。 */
    private var arrived: CountDownLatch? = null
    /** 放行网关回话（收尾用，不让用例干等）。 */
    private var release: CountDownLatch? = null

    /** 起一个「收到请求后一直不回话」的网关：模拟深想档那几十秒的静默期。 */
    private fun silentGateway(): String {
        val got = CountDownLatch(1)
        val gate = CountDownLatch(1)
        arrived = got
        release = gate
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/v1/chat/completions") { ex ->
            runCatching { ex.requestBody.readBytes() }
            got.countDown()
            gate.await(60, TimeUnit.SECONDS)
            val body = """{"choices":[{"message":{"role":"assistant","content":"来晚了"},"finish_reason":"stop"}]}"""
                .toByteArray()
            runCatching {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.write(body)
                ex.close()
            }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/v1/chat/completions"
    }

    private fun lib(): File = File.createTempFile("condense-stop", "").let {
        it.delete()
        it.mkdirs()
        File(it, "nodes").mkdirs()
        it
    }

    private fun req(endpoint: String, root: File, owner: String) = AgentRunner.RunRequest(
        cfg = ChatConfig(endpoint, "test-key", "test-model"),
        libraryRoot = root,
        libraryLabel = "测试库",
        task = "帮我看看这个节点",
        turns = listOf(AgentTurn(1L, "user", "帮我看看这个节点")),
        owner = owner,
    )

    private val sink = object : AgentRunner.RunSink {
        override fun onResetStream() {}
        override fun onDelta(delta: ChatDelta) {}
        override fun onStep(step: AgentStep) {}
        override fun onPending(pending: AgentPending) {}
        override fun onUsage(tag: String, res: ChatResult) {}
    }

    @After
    fun tearDown() {
        // 顺序要紧：先放行网关，否则客户端还挂在 read 上，server.stop 也送不走它
        release?.countDown()
        server?.stop(0)
        server = null
        arrived = null
        release = null
    }

    /** 等到网关**真的收到请求**。false = 这一炉压根没发出去。 */
    private fun awaitSent(): Boolean = arrived?.await(10, TimeUnit.SECONDS) ?: false

    @Test
    fun `停止能打断正在等回复的那一轮 且不算失败`() = runBlocking {
        val url = silentGateway()
        var out: AgentRunner.RunResult? = null
        val job = launch(Dispatchers.IO) { out = AgentRunner.run(req(url, lib(), OWNER), sink) }

        assertTrue("请求应该已经发到网关（否则停止键拦的只是下一轮）", awaitSent())
        assertTrue("正在跑的那一路，停止必须打得中", AgentChat.stop())

        val returned = withTimeoutOrNull(15_000) { job.join(); true }
        assertNotNull("停止后应在几秒内返回，而不是等模型把这一轮说完", returned)

        val r = out!!
        assertTrue("这一轮应被标成 stopped", r.stopped)
        assertNull("停止不是失败，不能写 error（界面上不该出红字）", r.error)
        assertEquals("停止也要留一条回合：空内容时写「已停止」", AgentRunner.STOPPED_NOTE, r.turn.text)
    }

    @Test
    fun `别的入口点停止不会误杀这一路`() = runBlocking {
        val url = silentGateway()
        var out: AgentRunner.RunResult? = null
        val job = launch(Dispatchers.IO) { out = AgentRunner.run(req(url, lib(), OWNER), sink) }

        assertTrue(awaitSent())
        // 节点对话那边点停止：这一路不是它的，必须打空
        assertFalse("别人的停止不该打到这一路", AgentRunner.stop(NODE_OWNER))
        assertNull("没打到就不该已经返回", out)

        assertTrue("自己这一路要打得中", AgentChat.stop())
        assertNotNull("停止后应即时返回", withTimeoutOrNull(15_000) { job.join(); true })
        assertTrue(out!!.stopped)
    }

    @Test
    fun `没在跑的时候点停止不会炸`() {
        assertNull("空转时没有人归属", AgentRunner.currentOwner())
        assertFalse("空转时停止应当打空，而不是抛异常", AgentChat.stop())
        assertFalse(AgentRunner.stop(OWNER))
    }

    @Test
    fun `已收到的正文要保留并标明已停止`() {
        assertEquals(AgentRunner.STOPPED_NOTE, AgentRunner.stoppedTurnText(""))
        assertEquals(AgentRunner.STOPPED_NOTE, AgentRunner.stoppedTurnText("   \n "))
        assertEquals(
            "这个节点讲的是响应式对象。\n\n" + AgentRunner.STOPPED_NOTE,
            AgentRunner.stoppedTurnText("这个节点讲的是响应式对象。\n\n"),
        )
    }

    private companion object {
        /** 两路的归属名，必须和界面上传的一致（AgentChat 页 / 节点对话）。 */
        const val OWNER = "Agent"
        const val NODE_OWNER = "节点对话"
    }
}
