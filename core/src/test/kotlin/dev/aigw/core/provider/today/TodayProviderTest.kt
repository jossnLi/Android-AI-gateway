package dev.aigw.core.provider.today

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TodayProviderTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val requests = CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setup() {
        requests.clear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        baseUrl = "http://127.0.0.1:$port"

        server.createContext("/api/auth/phone-number/send-otp") { ex ->
            requests.add("POST /api/auth/phone-number/send-otp")
            respondJson(ex, 200, """{"ok":true}""")
        }
        server.createContext("/api/auth/phone-number/verify") { ex ->
            requests.add("POST /api/auth/phone-number/verify")
            ex.responseHeaders.add("Set-Cookie", "better-auth.session_token=sess_cn_123; Path=/; HttpOnly")
            respondJson(ex, 200, """{"ok":true}""")
        }
        server.createContext("/api/auth/email-otp/send-verification-otp") { ex ->
            requests.add("POST /api/auth/email-otp/send-verification-otp")
            respondJson(ex, 200, """{"ok":true}""")
        }
        server.createContext("/api/auth/sign-in/email-otp") { ex ->
            requests.add("POST /api/auth/sign-in/email-otp")
            ex.responseHeaders.add("Set-Cookie", "__Secure-better-auth.session_token=sess_gl_456; Path=/")
            respondJson(ex, 200, """{"ok":true}""")
        }
        server.createContext("/api/token") { ex ->
            requests.add("POST /api/token")
            respondJson(ex, 200, """{"token":"jwt_mock_token","expiresAt":"2099-01-01T00:00:00Z"}""")
        }
        server.createContext("/v1/users/me/protocol-capabilities") { ex ->
            respondJson(ex, 200, """{"data":{"mainConversationId":"conv_main_1"}}""")
        }
        server.createContext("/v1/users/me") { ex ->
            respondJson(ex, 200, """{"data":{"id":"u_1001","email":"tester@today.ai","name":"Tester"}}""")
        }
        server.createContext("/registry/devices") { ex ->
            respondJson(ex, 200, """{"device":{"id":"dev_reg_1"},"created":true}""")
        }
        server.createContext("/v1/model-services/catalog") { ex ->
            respondJson(
                ex,
                200,
                """{"data":{"official":{"items":[{"optionId":"model.glm-5.4","name":"GLM 5.4","disabled":false}]}}}""",
            )
        }
        server.createContext("/v1/model-services/selection") { ex ->
            requests.add("${ex.requestMethod} /v1/model-services/selection")
            if (ex.requestMethod == "PUT") {
                respondJson(ex, 200, """{"ok":true}""")
            } else {
                respondJson(ex, 200, """{"data":{"selection":{"optionId":"model.glm-5.4"}}}""")
            }
        }
        server.createContext("/v1/model-services/custom-models/configs") { ex ->
            respondJson(ex, 200, """{"data":{"items":[],"paging":{"hasMore":false}}}""")
        }
        server.createContext("/ws-ticket") { ex ->
            respondJson(ex, 503, """{"message":"ws disabled in test"}""")
        }
        var lastClientMsgId = ""
        server.createContext("/v1/messages") { ex ->
            val body = ex.requestBody.bufferedReader().readText()
            lastClientMsgId = JsonParser.parseString(body).asJsonObject.get("clientMessageId").asString
            requests.add("POST /v1/messages")
            respondJson(ex, 200, """{"data":{"canonicalMessage":{"id":"m_user_1","conversationId":"conv_main_1"}}}""")
        }
        server.createContext("/v1/conversations/messages") { ex ->
            requests.add("GET /v1/conversations/messages")
            val payload = """
                {
                  "data": {
                    "items": [
                      {
                        "id": "m_ast_1",
                        "role": "assistant",
                        "originClientMessageId": "$lastClientMsgId",
                        "isFinal": true,
                        "state": "completed",
                        "body": {
                          "parts": [
                            {"messageType": "turn", "content": {"presentation": "thinking", "text": "想一想"}},
                            {"messageType": "markdown", "content": {"text": "你好，我是 Today！"}}
                          ]
                        }
                      }
                    ],
                    "paging": {"hasMore": false}
                  }
                }
            """.trimIndent()
            respondJson(ex, 200, payload)
        }
        server.start()
    }

    @AfterTest
    fun teardown() {
        server.stop(0)
    }

    private fun testSite(region: String?): TodaySite = TodaySite(
        key = if (region == TodayConstants.REGION_GLOBAL) TodayConstants.REGION_GLOBAL else TodayConstants.REGION_CN,
        displayName = "Test Today",
        host = "todayai.cn",
        apiBase = baseUrl,
        webBase = baseUrl,
        authBase = baseUrl,
        audience = baseUrl,
        tokenUrls = listOf("$baseUrl/api/token"),
        acceptLanguage = "zh-CN",
        timezone = "Asia/Shanghai",
        hosts = listOf("127.0.0.1"),
    )

    @Test
    fun `手机与邮箱验证码登录及区域识别正常`() {
        val provider = TodayProvider(siteFor = ::testSite)

        val phoneMsgId = provider.sendSmsCode("13800138000", "86")
        assertEquals("+8613800138000", phoneMsgId)
        val cnAccount = provider.loginBySmsCode("13800138000", "123456", phoneMsgId, "86")
        assertEquals("cn", provider.regionOf(cnAccount))

        val emailMsgId = provider.sendSmsCode("user@example.com", "email")
        assertEquals("user@example.com", emailMsgId)
        val glAccount = provider.loginBySmsCode("user@example.com", "654321", emailMsgId, "email")
        assertEquals("global", provider.regionOf(glAccount))
    }

    @Test
    fun `Cookie导入_目录拉取与非流式对话端到端闭环`() {
        val provider = TodayProvider(siteFor = ::testSite)
        val account = provider.importCredentials("cn:better-auth.session_token=sess_cn_123")
        assertNotNull(account)
        assertEquals("cn", provider.regionOf(account))

        val catalog = provider.listModels(account)
        assertEquals(1, catalog.models.size)
        assertEquals("glm-5.4", catalog.models[0].id)

        val call = provider.openChat(
            account,
            """{"model":"today-cn/glm-5.4","stream":false,"messages":[{"role":"user","content":"hi"}]}""",
        )
        assertEquals(200, call.status)
        val respJson = JsonParser.parseString(call.aggregated!!).asJsonObject
        val msg = respJson.getAsJsonArray("choices")[0].asJsonObject.getAsJsonObject("message")
        assertEquals("你好，我是 Today！", msg.get("content").asString)
        assertEquals("想一想", msg.get("reasoning_content").asString)
        assertTrue(requests.contains("PUT /v1/model-services/selection"))
    }

    @Test
    fun `流式对话正确输出SSE思考与正文帧`() {
        val provider = TodayProvider(siteFor = ::testSite)
        val account = provider.importCredentials("better-auth.session_token=sess_cn_123")!!

        val call = provider.openChat(
            account,
            """{"model":"glm-5.4","stream":true,"messages":[{"role":"user","content":"hi"}]}""",
        )
        assertEquals(200, call.status)
        val sseText = call.stream!!.bufferedReader().readText()
        assertTrue(sseText.contains("\"reasoning_content\":\"想一想\""))
        assertTrue(sseText.contains("\"content\":\"你好，我是 Today！\""))
        assertTrue(sseText.contains("data: [DONE]"))
    }

    private fun respondJson(ex: com.sun.net.httpserver.HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
