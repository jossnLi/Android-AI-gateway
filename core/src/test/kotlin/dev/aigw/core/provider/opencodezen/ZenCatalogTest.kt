package dev.aigw.core.provider.opencodezen

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Zen 目录解析：一个模型一个协议，不能按站点统一。
 *
 * 样例照抄 `GET https://opencode.ai/zen/v1/models` 的真实字段（2026-12 抓取），
 * 只保留与本实现相关的键，避免用理想化的假数据把解析写成「只认一种形状」。
 */
class ZenCatalogTest {

    private val catalogJson = """
        {"object":"list","data":[
          {"id":"big-pickle","object":"model","name":"Big Pickle","type":"chat",
           "recommended_api":"chat-completions",
           "api":{"chat-completions":{"base_url":"https://opencode.ai/inference/openai/v1"}},
           "limit":{"context":200000,"input":160000,"output":32000},
           "capabilities":{"tools":{"supported":true},"reasoning":{"supported":true}},
           "modalities":{"input":["text"],"output":["text"]}},
          {"id":"claude-opus-5","name":"Claude Opus 5","type":"chat",
           "recommended_api":"messages",
           "api":{"messages":{"base_url":"https://opencode.ai/inference/anthropic/v1"}},
           "limit":{"context":1000000,"output":128000},
           "capabilities":{"tools":{"supported":true}},
           "modalities":{"input":["text","image/png","application/pdf"]}},
          {"id":"gpt-5.5","name":"GPT 5.5","type":"chat","recommended_api":"responses",
           "api":{"responses":{"base_url":"https://opencode.ai/inference/openai/v1"}},
           "limit":{"context":272000}},
          {"id":"gemini-3.5-flash","name":"Gemini 3.5 Flash","type":"chat","recommended_api":"interactions",
           "api":{"generate-content":{"base_url":"https://opencode.ai/inference/google/v1beta"},
                  "interactions":{"base_url":"https://opencode.ai/inference/google/v1beta"}},
           "limit":{"context":1048576}},
          {"id":"jev-1.13","name":"Jev 1.13","type":"decision","recommended_api":"systemone",
           "api":{"systemone":{"base_url":"https://opencode.ai/inference/systemone/v1"}},
           "limit":{"context":64000}}
        ]}
    """.trimIndent()

    private fun models(): Map<String, ZenModel> = ZenCatalog.parse(catalogJson).associateBy { it.id }

    @Test
    fun `按 recommended_api 选协议并解析 base_url 与上下文`() {
        val models = models()

        val pickle = models.getValue("big-pickle")
        assertEquals(ZenProtocol.CHAT_COMPLETIONS, pickle.protocol)
        assertEquals("https://opencode.ai/inference/openai/v1", pickle.baseUrl)
        assertEquals(200_000L, pickle.contextWindow)
        assertTrue(pickle.supportsTools)

        val claude = models.getValue("claude-opus-5")
        assertEquals(ZenProtocol.MESSAGES, claude.protocol)
        assertEquals("https://opencode.ai/inference/anthropic/v1", claude.baseUrl)
        assertTrue(claude.inputModalities.contains("image/png"))

        assertEquals(ZenProtocol.RESPONSES, models.getValue("gpt-5.5").protocol)
    }

    @Test
    fun `Gemini 只有 generate-content 时登记为不支持，而不是被悄悄改道`() {
        val gemini = models().getValue("gemini-3.5-flash")
        assertEquals(ZenProtocol.GEMINI, gemini.protocol)
        assertTrue(gemini.apis.contains("interactions"))
        assertEquals(false, gemini.protocol?.supported)
    }

    @Test
    fun `判定模型不进对话目录`() {
        assertTrue(models().keys.none { it == "jev-1.13" })
        assertEquals(4, models().size)
    }

    @Test
    fun `推荐的协议可用时优先尊重推荐`() {
        val raw = """
            {"data":[{"id":"qwen3.8-flash","type":"chat","recommended_api":"messages",
              "api":{"chat-completions":{"base_url":"https://opencode.ai/inference/openai/v1"},
                     "messages":{"base_url":"https://opencode.ai/inference/anthropic/v1"}}}]}
        """.trimIndent()
        val model = ZenCatalog.parse(raw).single()
        assertEquals(ZenProtocol.MESSAGES, model.protocol)
        assertEquals("https://opencode.ai/inference/anthropic/v1", model.baseUrl)
    }

    @Test
    fun `推荐项网关接不了但还有兼容协议时退让到可承接的那个`() {
        val raw = """
            {"data":[{"id":"gemini-3-flash","type":"chat","recommended_api":"generate-content",
              "api":{"generate-content":{"base_url":"https://opencode.ai/inference/google/v1beta"},
                     "chat-completions":{"base_url":"https://opencode.ai/inference/openai/v1"}}}]}
        """.trimIndent()
        val model = ZenCatalog.parse(raw).single()
        assertEquals(ZenProtocol.CHAT_COMPLETIONS, model.protocol)
        assertEquals("https://opencode.ai/inference/openai/v1", model.baseUrl)
    }

    @Test
    fun `不是合法 JSON 时返回空目录而不是抛异常`() {
        assertTrue(ZenCatalog.parse("<html>gateway timeout</html>").isEmpty())
        assertTrue(ZenCatalog.parse("{}").isEmpty())
    }
}
