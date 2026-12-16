package dev.aigw.core.provider.today

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TodayPureTest {

    @Test
    fun `slugOfOption 去掉分组前缀`() {
        assertEquals("glm-5.4", TodayPure.slugOfOption("model.glm-5.4"))
        assertEquals("gpt-6-luna", TodayPure.slugOfOption("mode.gpt-6-luna"))
        assertEquals("plain", TodayPure.slugOfOption("plain"))
    }

    @Test
    fun `normalizeCookieInput 规范化多行和Cookie前缀`() {
        val raw = "Cookie: better-auth.session_token=abc123\r\nfoo=bar;"
        assertEquals("better-auth.session_token=abc123; foo=bar", TodayPure.normalizeCookieInput(raw))
    }

    @Test
    fun `normalizePhone 与 normalizeEmail 正确处理格式`() {
        assertEquals("+8613800138000", TodayPure.normalizePhone("13800138000", "86"))
        assertEquals("+14155552671", TodayPure.normalizePhone("+1 415-555-2671", "86"))
        assertEquals("", TodayPure.normalizePhone("abc", "86"))
        assertEquals("user@example.com", TodayPure.normalizeEmail("  User@Example.COM "))
        assertEquals("", TodayPure.normalizeEmail("not-an-email"))
    }

    @Test
    fun `optionsFromModelServices 正确解析官方与自定义模型`() {
        val catalog = JsonParser.parseString(
            """
            {
              "official": {
                "items": [
                  {
                    "optionId": "model.glm-5.4",
                    "name": "GLM 5.4",
                    "tags": [{"text": "旗舰"}],
                    "disabled": false
                  },
                  {
                    "optionId": "model.disabled-x",
                    "name": "Disabled",
                    "disabled": true
                  }
                ]
              }
            }
            """.trimIndent(),
        ).asJsonObject
        val selection = JsonParser.parseString("""{"selection":{"optionId":"model.glm-5.4"}}""").asJsonObject
        val custom = listOf(
            JsonParser.parseString(
                """
                {
                  "provider": {"providerId": "p1", "name": "自建"},
                  "models": [{"optionId": "custom.my-model", "modelId": "my-model", "name": "MyModel"}]
                }
                """.trimIndent(),
            ).asJsonObject,
        )

        val result = TodayPure.optionsFromModelServices(catalog, selection, custom)
        assertNotNull(result)
        assertEquals("model.glm-5.4", result.selected)
        assertEquals(3, result.options.size)
        assertEquals("glm-5.4", result.options[0].id)
        assertEquals("GLM 5.4（旗舰）", result.options[0].name)
        assertTrue(result.options[1].disabled)
        assertEquals("my-model", result.options[2].id)
        assertEquals("p1", result.options[2].providerId)
    }

    @Test
    fun `textOfMessage 分离思考过程与回答正文`() {
        val msg = JsonParser.parseString(
            """
            {
              "body": {
                "parts": [
                  {"messageType": "turn", "content": {"presentation": "thinking", "text": "先思考"}},
                  {"messageType": "markdown", "content": {"text": ["你好", "世界"]}}
                ]
              }
            }
            """.trimIndent(),
        ).asJsonObject

        val parsed = TodayPure.textOfMessage(msg)
        assertEquals("先思考", parsed.thinking)
        assertEquals("你好世界", parsed.answer)
    }

    @Test
    fun `TodayCredential 显式JSON序列化包含完整字段名且往返无损`() {
        val cred = TodayCredential(
            site = "cn",
            access = "jwt_abc",
            refresh = "better-auth.session_token=xyz",
            expires = 1_800_000_000_000L,
            uid = "u_1",
            accountId = "13800138000",
            deviceId = "web_123",
            mainConversationId = "conv_1",
        )
        val json = cred.toJson()
        assertTrue(json.contains("\"access\":\"jwt_abc\""))
        assertTrue(json.contains("\"refresh\":\"better-auth.session_token=xyz\""))
        val restored = TodayCredential.fromProviderAccount(cred.toProviderAccount())
        assertEquals(cred, restored)
    }
}
