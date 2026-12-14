package dev.aigw.core.provider.opencodezen

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import dev.aigw.core.gateway.GatewayEngine
import dev.aigw.core.provider.ErrorKind
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.store.KeyValueStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

/**
 * 供应商端到端：目录 → 按模型分流 → 三条链路的响应都还原成 OpenAI 语义。
 *
 * 这里用一个本地 HTTP 服务器扮演 Zen（目录与两个协议端点），`endpointRewrite` 把目录里的
 * 真实域名换成本地端口——生产路径的 URL 拼装逻辑不变，只是域名不同。
 */
class OpenCodeZenProviderTest {

    private val catalogJson = """
        {"object":"list","data":[
          {"id":"big-pickle","name":"Big Pickle","type":"chat","recommended_api":"chat-completions",
           "api":{"chat-completions":{"base_url":"https://opencode.ai/inference/openai/v1"}},
           "limit":{"context":200000},"capabilities":{"tools":{"supported":true}}},
          {"id":"claude-opus-5","name":"Claude Opus 5","type":"chat","recommended_api":"messages",
           "api":{"messages":{"base_url":"https://opencode.ai/inference/anthropic/v1"}},
           "limit":{"context":1000000}},
          {"id":"gpt-5.5","name":"GPT 5.5","type":"chat","recommended_api":"responses",
           "api":{"responses":{"base_url":"https://opencode.ai/inference/openai/v1"}},
           "limit":{"context":272000}},
          {"id":"gemini-3.5-flash","name":"Gemini 3.5 Flash","type":"chat","recommended_api":"interactions",
           "api":{"generate-content":{"base_url":"https://opencode.ai/inference/google/v1beta"}}}
        ]}
    """.trimIndent()

    private val authHeader = AtomicReference<String>()
    private val lastRequestBody = AtomicReference<String>()

    private fun handler(contentType: String, body: String): HttpHandler = HttpHandler { exchange ->
        authHeader.set(exchange.requestHeaders.getFirst("Authorization"))
        lastRequestBody.set(exchange.requestBody.use { it.readBytes().toString(StandardCharsets.UTF_8) })
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun sse(vararg frames: String): String = frames.joinToString("") { "data: $it\n\n" }

    private fun withServer(block: (OpenCodeZenProvider, ProviderAccount) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/zen/v1/models", handler("application/json", catalogJson))
        server.createContext(
            "/inference/openai/v1/chat/completions",
            handler(
                "text/event-stream",
                sse(
                    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"big-pickle",""" +
                        """"choices":[{"index":0,"delta":{"role":"assistant","content":"Hi Zen"},"finish_reason":null}]}""",
                    """{"id":"c1","object":"chat.completion.chunk","created":1,"model":"big-pickle",""" +
                        """"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
                ) + "data: [DONE]\n\n",
            ),
        )
        server.createContext(
            "/inference/anthropic/v1/messages",
            handler(
                "text/event-stream",
                sse(
                    """{"type":"message_start","message":{"usage":{"input_tokens":5,"output_tokens":1}}}""",
                    """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                    """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello Claude"}}""",
                    """{"type":"content_block_stop","index":0}""",
                    """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":4}}""",
                    """{"type":"message_stop"}""",
                ),
            ),
        )
        server.createContext(
            "/inference/openai/v1/responses",
            handler(
                "text/event-stream",
                sse(
                    """{"type":"response.created"}""",
                    """{"type":"response.output_text.delta","delta":"Hi GPT"}""",
                    """{"type":"response.completed","response":{"status":"completed",""" +
                        """"usage":{"input_tokens":3,"output_tokens":2}}}""",
                ),
            ),
        )
        server.start()
        try {
            val port = server.address.port
            val provider = OpenCodeZenProvider(
                endpointRewrite = { url -> url.replace("https://opencode.ai", "http://127.0.0.1:$port") },
            )
            val account = provider.importCredentials("zen_test_key_123456")
            assertNotNull(account)
            block(provider, account!!)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `内置供应商里登记了 opencode-zen`() {
        val store = object : KeyValueStore {
            private val map = LinkedHashMap<String, String>()
            override fun read(key: String): String? = map[key]
            override fun write(key: String, value: String) { map[key] = value }
            override fun delete(key: String) { map.remove(key) }
            override fun keys(prefix: String): List<String> = map.keys.filter { it.startsWith(prefix) }
        }
        val engine = GatewayEngine(store)
        assertNotNull(engine.registry.get("opencode-zen"))
    }

    @Test
    fun `目录只暴露网关能承接的协议，Gemini 不进列表`() {
        withServer { provider, account ->
            val view = provider.listModels(account)
            val ids = view.models.map { it.id }
            assertTrue(ids.contains("big-pickle"))
            assertTrue(ids.contains("claude-opus-5"))
            assertTrue(ids.contains("gpt-5.5"))
            assertTrue(ids.none { it == "gemini-3.5-flash" })
            // 目录里的协议要带给界面：同是 chat 模型，走的端点并不相同
            assertEquals(
                "messages",
                view.models.first { it.id == "claude-opus-5" }.extra["api"],
            )
        }
    }

    @Test
    fun `chat-completions 模型走直连并还原成 OpenAI completion`() {
        withServer { provider, account ->
            val call = provider.openChat(
                account,
                """{"model":"big-pickle","stream":false,"messages":[{"role":"user","content":"hi"}]}""",
            )
            assertEquals(200, call.status)
            val completion = JsonParser.parseString(call.aggregated!!).asJsonObject
            val message = completion.getAsJsonArray("choices")[0].asJsonObject.getAsJsonObject("message")
            assertEquals("Hi Zen", message.get("content").asString)
            assertEquals("Bearer zen_test_key_123456", authHeader.get())
            // 发给上游的模型名不能带网关前缀
            assertEquals("big-pickle", JsonParser.parseString(lastRequestBody.get()).asJsonObject.get("model").asString)
        }
    }

    @Test
    fun `Claude 走 messages 端点并翻译回 OpenAI SSE`() {
        withServer { provider, account ->
            val call = provider.openChat(
                account,
                """{"model":"claude-opus-5","stream":false,"max_tokens":1024,
                   "messages":[{"role":"user","content":"hi"}]}""",
            )
            assertEquals(200, call.status)
            val completion = JsonParser.parseString(call.aggregated!!).asJsonObject
            val choice = completion.getAsJsonArray("choices")[0].asJsonObject
            assertEquals("Hello Claude", choice.getAsJsonObject("message").get("content").asString)
            assertEquals("stop", choice.get("finish_reason").asString)
            // 请求体已翻成 Anthropic 形状：有 system 才写、max_tokens 必填、stream 强制 true
            val sent = JsonParser.parseString(lastRequestBody.get()).asJsonObject
            assertEquals("claude-opus-5", sent.get("model").asString)
            assertEquals(1024, sent.get("max_tokens").asInt)
            assertTrue(sent.get("stream").asBoolean)
            assertNotNull(sent.getAsJsonArray("messages"))
        }
    }

    @Test
    fun `GPT 走 responses 端点并翻译回 OpenAI completion`() {
        withServer { provider, account ->
            val call = provider.openChat(
                account,
                """{"model":"gpt-5.5","stream":false,"messages":[{"role":"user","content":"hi"}]}""",
            )
            assertEquals(200, call.status)
            val completion = JsonParser.parseString(call.aggregated!!).asJsonObject
            assertEquals(
                "Hi GPT",
                completion.getAsJsonArray("choices")[0].asJsonObject
                    .getAsJsonObject("message").get("content").asString,
            )
            // Responses 协议的请求体里是 input 数组，不是 messages
            val sent = JsonParser.parseString(lastRequestBody.get()).asJsonObject
            assertNotNull(sent.getAsJsonArray("input"))
            assertNull(sent.get("messages"))
        }
    }

    @Test
    fun `Gemini 模型明确报不支持，而不是悄悄改道`() {
        withServer { provider, account ->
            val call = provider.openChat(
                account,
                """{"model":"gemini-3.5-flash","stream":false,"messages":[{"role":"user","content":"hi"}]}""",
            )
            assertEquals(400, call.status)
            assertTrue(call.errorBody.contains("generate-content"))
        }
    }

    @Test
    fun `流式请求原样透传 SSE`() {
        withServer { provider, account ->
            val call = provider.openChat(
                account,
                """{"model":"big-pickle","stream":true,"messages":[{"role":"user","content":"hi"}]}""",
            )
            assertEquals(200, call.status)
            val streamed = call.stream!!.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            assertTrue(streamed.contains("Hi Zen"))
            assertTrue(streamed.trimEnd().endsWith("data: [DONE]"))
        }
    }

    @Test
    fun `错误分类 401 才算登录失效，403 是模型级策略`() {
        withServer { provider, _ ->
            assertEquals(ErrorKind.SESSION_DEAD, provider.classify(401, "unauthorized").kind)
            assertEquals(ErrorKind.QUOTA, provider.classify(402, "insufficient balance").kind)
            assertEquals(ErrorKind.CLIENT, provider.classify(403, "model disabled for workspace").kind)
            assertEquals(ErrorKind.NOT_FOUND, provider.classify(404, "no such model").kind)
            assertEquals(ErrorKind.SOFT_RATE, provider.classify(429, "free usage limit").kind)
            assertEquals(ErrorKind.SERVER, provider.classify(503, "upstream down").kind)
            // 上游的 error.message 要原样透给用户
            assertEquals(
                "Insufficient balance",
                provider.classify(402, """{"error":{"message":"Insufficient balance"}}""").message,
            )
        }
    }

    @Test
    fun `粘贴裸 Key 或 JSON 都能导入，uid 不含明文`() {
        val provider = OpenCodeZenProvider(endpointRewrite = { it })
        val bare = provider.importCredentials("zen_test_key_123456")
        assertNotNull(bare)
        assertEquals("zen_test_key_123456", JsonParser.parseString(bare!!.secret).asJsonObject.get("apiKey").asString)
        assertTrue(bare.uid.startsWith("zen-"))
        assertTrue(!bare.uid.contains("test_key"))

        val json = provider.importCredentials("""{"apiKey":"zen_json_key_654321"}""")
        assertNotNull(json)
        assertEquals(json!!.uid, provider.importCredentials("zen_json_key_654321")!!.uid)
        assertNull(provider.importCredentials("short"))
        assertNull(provider.importCredentials(""))
    }

    @Test
    fun `没有账号时不打上游目录，对话直接按缺少 Key 拒绝`() {
        withServer { provider, _ ->
            // 模型页每轮会对所有供应商调一次 listModels：没配账号就该立刻返回空，而不是每次刷新都出网
            val view = provider.listModels(null)
            assertTrue(view.models.isEmpty())
            assertEquals("", view.error)
            assertNull(authHeader.get())

            val anonymous = ProviderAccount(
                providerId = OpenCodeZenProvider.ID,
                uid = "zen-anon",
                nickname = "Zen",
                secret = "",
            )
            val call = provider.openChat(anonymous, """{"model":"big-pickle","messages":[]}""")
            assertEquals(401, call.status)
        }
    }
}
