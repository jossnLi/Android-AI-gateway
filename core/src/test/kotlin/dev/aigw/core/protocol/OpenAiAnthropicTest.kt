package dev.aigw.core.protocol

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * OpenAI Chat ⇄ Anthropic Messages（出站方向）的转换。
 *
 * 这几条断言是 Zen 上 Claude 能跑起来的最低要求：system 独立、工具结果是 user 里的
 * tool_result 块、`tool_choice=required` 翻成 `any`、流事件能拼回工具参数。
 */
class OpenAiAnthropicTest {

    private val openAiBody = """
        {
          "model": "opencode-zen/claude-opus-5",
          "max_tokens": 2048,
          "temperature": 0.3,
          "stop": ["END"],
          "messages": [
            {"role":"system","content":"You are Zen."},
            {"role":"user","content":[
              {"type":"text","text":"describe"},
              {"type":"image_url","image_url":{"url":"data:image/png;base64,QUJD"}}
            ]},
            {"role":"assistant","content":"ok","tool_calls":[
              {"id":"call_1","type":"function","function":{"name":"look","arguments":"{\"x\":1}"}}
            ]},
            {"role":"tool","tool_call_id":"call_1","content":"result"},
            {"role":"user","content":"next"}
          ],
          "tools":[{"type":"function","function":{"name":"look","description":"Look up",
            "parameters":{"type":"object","properties":{"x":{"type":"number"}}}}}],
          "tool_choice":"required"
        }
    """.trimIndent()

    @Test
    fun `请求体转换 system 工具 图片与工具结果`() {
        val out = JsonParser.parseString(OpenAiAnthropic.toAnthropicRequest(openAiBody, "claude-opus-5"))
            .asJsonObject

        assertEquals("claude-opus-5", out.get("model").asString)
        assertEquals(2048, out.get("max_tokens").asInt)
        assertTrue(out.get("stream").asBoolean)
        // 会话模型名不会再带回网关前缀
        assertEquals("You are Zen.", out.get("system").asString)
        assertEquals(0.3, out.get("temperature").asDouble, 0.0001)
        assertEquals("END", out.getAsJsonArray("stop_sequences")[0].asString)

        val messages = out.getAsJsonArray("messages")
        assertEquals(3, messages.size())

        val first = messages[0].asJsonObject
        assertEquals("user", first.get("role").asString)
        val firstBlocks = first.getAsJsonArray("content")
        assertEquals("text", firstBlocks[0].asJsonObject.get("type").asString)
        assertEquals("describe", firstBlocks[0].asJsonObject.get("text").asString)
        val image = firstBlocks[1].asJsonObject
        assertEquals("image", image.get("type").asString)
        val source = image.getAsJsonObject("source")
        assertEquals("base64", source.get("type").asString)
        assertEquals("image/png", source.get("media_type").asString)
        assertEquals("QUJD", source.get("data").asString)

        val assistant = messages[1].asJsonObject
        assertEquals("assistant", assistant.get("role").asString)
        val assistantBlocks = assistant.getAsJsonArray("content")
        assertEquals("text", assistantBlocks[0].asJsonObject.get("type").asString)
        val toolUse = assistantBlocks[1].asJsonObject
        assertEquals("tool_use", toolUse.get("type").asString)
        assertEquals("call_1", toolUse.get("id").asString)
        assertEquals("look", toolUse.get("name").asString)
        assertEquals(1, toolUse.getAsJsonObject("input").get("x").asInt)

        // 工具结果与紧随其后的 user 文本合并成同一条 user 消息，tool_result 排在前面
        val last = messages[2].asJsonObject
        assertEquals("user", last.get("role").asString)
        val lastBlocks = last.getAsJsonArray("content")
        assertEquals("tool_result", lastBlocks[0].asJsonObject.get("type").asString)
        assertEquals("call_1", lastBlocks[0].asJsonObject.get("tool_use_id").asString)
        assertEquals("result", lastBlocks[0].asJsonObject.get("content").asString)
        assertEquals("next", lastBlocks[1].asJsonObject.get("text").asString)

        val tools = out.getAsJsonArray("tools")
        assertEquals("look", tools[0].asJsonObject.get("name").asString)
        assertEquals("object", tools[0].asJsonObject.getAsJsonObject("input_schema").get("type").asString)
        // Anthropic 没有 required，只有 any
        assertEquals("any", out.getAsJsonObject("tool_choice").get("type").asString)
    }

    @Test
    fun `tool_choice=none 时连工具清单一并省略`() {
        val body = """
            {"messages":[{"role":"user","content":"hi"}],
             "tools":[{"type":"function","function":{"name":"look","parameters":{"type":"object"}}}],
             "tool_choice":"none"}
        """.trimIndent()
        val out = JsonParser.parseString(
            OpenAiAnthropic.toAnthropicRequest(body, "claude-opus-5"),
        ).asJsonObject
        assertNull(out.get("tools"))
        assertNull(out.get("tool_choice"))
    }

    @Test
    fun `流式事件翻译成 OpenAI chunk 并在末尾补 DONE`() {
        val translator = OpenAiAnthropic.SseTranslator("chatcmpl-test", "claude-opus-5", 1_700_000_000L)
        val lines = listOf(
            """{"type":"message_start","message":{"usage":{"input_tokens":10,"output_tokens":1}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hel"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"lo"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_1","name":"look","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"x\":"}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"1}"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":15}}""",
            """{"type":"message_stop"}""",
        )
        val output = lines.map { "data: $it" }.flatMap { translator.translate(it) }.joinToString("")

        assertTrue(output.contains("\"content\":\"Hel\""))
        assertTrue(output.contains("\"content\":\"lo\""))
        assertTrue(output.contains("\"name\":\"look\""))
        assertTrue(output.contains("{\\\"x\\\":"))
        assertTrue(output.contains("\"arguments\":\"1}\""))
        assertTrue(output.contains("\"finish_reason\":\"tool_calls\""))
        assertTrue(output.contains("\"total_tokens\":25"))
        assertTrue(output.trimEnd().endsWith("data: [DONE]"))
        // message_stop 之后再收一次流尾不能重复发结束帧
        assertTrue(translator.onFinish().isEmpty())
    }

    @Test
    fun `流被截断时补结束帧而不是让客户端挂住`() {
        val translator = OpenAiAnthropic.SseTranslator("chatcmpl-cut", "claude-opus-5")
        translator.translate("""data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"partial"}}""")
        val tail = translator.onFinish().joinToString("")
        assertTrue(tail.contains("\"finish_reason\":\"stop\""))
        assertTrue(tail.contains("data: [DONE]"))
        // 幂等：网关可能既走 onFinish 又收到关闭
        assertTrue(translator.onFinish().isEmpty())
    }

    @Test
    fun `流内 error 事件转成 OpenAI error 帧并收尾`() {
        val translator = OpenAiAnthropic.SseTranslator("chatcmpl-err", "claude-opus-5")
        val output = translator.translate(
            """data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""",
        ).joinToString("")
        assertTrue(output.contains("\"message\":\"Overloaded\""))
        assertTrue(output.trimEnd().endsWith("data: [DONE]"))
    }
}
