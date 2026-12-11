package dev.aigw.core.provider.kiro

import com.google.gson.JsonParser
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class KiroProviderTest {

    @Test
    fun `GatewayEngine 内置供应商包含 kiro 且不包含 agentrouter`() {
        val store = object : KeyValueStore {
            private val map = LinkedHashMap<String, String>()
            override fun read(key: String): String? = map[key]
            override fun write(key: String, value: String) { map[key] = value }
            override fun delete(key: String) { map.remove(key) }
            override fun keys(prefix: String): List<String> = map.keys.filter { it.startsWith(prefix) }
        }
        val engine = GatewayEngine(store)
        assertNotNull(engine.registry.get("kiro"))
        assertNull(engine.registry.get("checkin:agentrouter"))
    }

    @Test
    fun `KiroConverter 转换 system、tool_calls、超长工具名与 thinking`() {
        val longToolName = "mcp__plugin_very_long_server_name__extremely_long_tool_operation_identifier"
        val openAiBody = """
            {
              "model": "claude-sonnet-4.5",
              "reasoning_effort": "medium",
              "messages": [
                {"role": "system", "content": "You are helpful."},
                {"role": "user", "content": "Check weather"},
                {
                  "role": "assistant",
                  "content": "",
                  "tool_calls": [
                    {
                      "id": "call_1",
                      "type": "function",
                      "function": {"name": "$longToolName", "arguments": "{\"city\":\"Beijing\"}"}
                    }
                  ]
                },
                {"role": "tool", "tool_call_id": "call_1", "content": "Sunny 25C"},
                {"role": "user", "content": "Thanks"}
              ],
              "tools": [
                {
                  "type": "function",
                  "function": {
                    "name": "$longToolName",
                    "description": "Get weather",
                    "parameters": {"type": "object", "properties": {"city": {"type": "string"}}}
                  }
                }
              ]
            }
        """.trimIndent()

        val converted = KiroConverter.convert(openAiBody, "claude-sonnet-4.5", "arn:aws:codewhisperer:us-east-1:123456789012:profile/TEST")
        assertTrue(converted.thinkingEnabled)
        assertEquals(1, converted.toolNameRestore.size)
        val safeName = converted.toolNameRestore.keys.first()
        assertTrue(safeName.length <= 64)
        assertEquals(longToolName, converted.toolNameRestore[safeName])

        val root = JsonParser.parseString(converted.body).asJsonObject
        val state = root.getAsJsonObject("conversationState")
        val history = state.getAsJsonArray("history")
        val headUser = history[0].asJsonObject.getAsJsonObject("userInputMessage")
        assertTrue(headUser.get("content").asString.contains("<thinking_mode>enabled</thinking_mode><max_thinking_length>20000</max_thinking_length>"))
        assertTrue(headUser.get("content").asString.contains("You are helpful."))
        assertEquals("I will follow these instructions.", history[1].asJsonObject.getAsJsonObject("assistantResponseMessage").get("content").asString)

        val currentUser = state.getAsJsonObject("currentMessage").getAsJsonObject("userInputMessage")
        assertEquals("Thanks", currentUser.get("content").asString)
        val tools = currentUser.getAsJsonObject("userInputMessageContext").getAsJsonArray("tools")
        assertEquals(safeName, tools[0].asJsonObject.getAsJsonObject("toolSpecification").get("name").asString)
    }

    @Test
    fun `KiroSseInputStream 正确解码 AWS EventStream 文本、思考与工具调用`() {
        val streamBytes = ByteArrayOutputStream().apply {
            write(buildEventFrame("assistantResponseEvent", """{"content":"<thinking>plan</thinking>Hello "}"""))
            write(buildEventFrame("assistantResponseEvent", """{"content":"world"}"""))
            write(buildEventFrame("toolUseEvent", """{"toolUseId":"call_9","name":"short_tool","input":"{\"x\":1}"}"""))
            write(buildEventFrame("metadataEvent", """{"stopReason":"end_turn","tokenUsage":{"inputTokens":12,"outputTokens":8}}"""))
        }.toByteArray()

        val sse = KiroSseInputStream(
            upstream = ByteArrayInputStream(streamBytes),
            model = "claude-sonnet-4.5",
            toolNameRestore = mapOf("short_tool" to "original_long_tool"),
            parseThinkTags = true,
        ).bufferedReader(StandardCharsets.UTF_8).readText()

        assertTrue(sse.contains("\"reasoning_content\":\"plan\""))
        assertTrue(sse.contains("\"content\":\"Hello \""))
        assertTrue(sse.contains("\"content\":\"world\""))
        assertTrue(sse.contains("\"name\":\"original_long_tool\""))
        assertTrue(sse.contains("\"finish_reason\":\"tool_calls\""))
        assertTrue(sse.contains("data: [DONE]"))
    }

    @Test
    fun `KiroProvider openChat 非流式与 classify 正常`() {
        val frameBytes = ByteArrayOutputStream().apply {
            write(buildEventFrame("assistantResponseEvent", """{"content":"Hi from Kiro"}"""))
            write(buildEventFrame("metadataEvent", """{"stopReason":"end_turn","tokenUsage":{"inputTokens":5,"outputTokens":3}}"""))
        }.toByteArray()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/generateAssistantResponse") { ex ->
            ex.responseHeaders.add("Content-Type", "application/vnd.amazon.eventstream")
            ex.sendResponseHeaders(200, frameBytes.size.toLong())
            ex.responseBody.use { it.write(frameBytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val provider = KiroProvider(runtimeUrlOverride = { "http://127.0.0.1:$port" })
            val account = ProviderAccount(
                providerId = KiroProvider.ID,
                uid = "test:apikey",
                nickname = "Test",
                secret = "ksk_test_key_123456",
            )
            val call = provider.openChat(
                account,
                """{"model":"auto","stream":false,"messages":[{"role":"user","content":"hi"}]}""",
            )
            assertEquals(200, call.status)
            assertNotNull(call.aggregated)
            val json = JsonParser.parseString(call.aggregated!!).asJsonObject
            val content = json.getAsJsonArray("choices")[0].asJsonObject
                .getAsJsonObject("message").get("content").asString
            assertEquals("Hi from Kiro", content)

            assertEquals(ErrorKind.SESSION_DEAD, provider.classify(401, "unauthorized").kind)
            assertEquals(ErrorKind.SOFT_RATE, provider.classify(429, "throttlingException").kind)
            assertEquals(ErrorKind.CLIENT, provider.classify(400, "MODEL_CONTEXT_WINDOW_EXCEEDED").kind)
            assertEquals(ErrorKind.CLIENT, provider.classify(400, "invalid request").kind)
        } finally {
            server.stop(0)
        }
    }

    private fun buildEventFrame(eventType: String, jsonPayload: String): ByteArray {
        val headers = ByteArrayOutputStream().apply {
            writeStringHeader(":message-type", "event")
            writeStringHeader(":event-type", eventType)
            writeStringHeader(":content-type", "application/json")
        }.toByteArray()
        val payload = jsonPayload.toByteArray(StandardCharsets.UTF_8)
        val totalLen = 12 + headers.size + payload.size + 4
        val bb = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(totalLen)
        bb.putInt(headers.size)
        bb.putInt(0) // prelude crc (解码器不校验)
        bb.put(headers)
        bb.put(payload)
        bb.putInt(0) // message crc
        return bb.array()
    }

    private fun ByteArrayOutputStream.writeStringHeader(name: String, value: String) {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        val valBytes = value.toByteArray(StandardCharsets.UTF_8)
        write(nameBytes.size)
        write(nameBytes)
        write(7) // string type
        write((valBytes.size ushr 8) and 0xFF)
        write(valBytes.size and 0xFF)
        write(valBytes)
    }
}
