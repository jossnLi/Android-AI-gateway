package dev.aigw.core.gateway

import com.google.gson.JsonParser
import dev.aigw.core.InMemoryKeyValueStore
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GatewayBillingEndpointTest {

    @Test
    fun `dashboard billing subscription 与 usage 接口返回标准 OpenAI 字段`() {
        val engine = GatewayEngine(InMemoryKeyValueStore())
        val server = GatewayHttpServer(engine, "127.0.0.1", 0).apply { start(0, true) }
        val port = server.listeningPort
        try {
            val subConn = URL("http://127.0.0.1:$port/v1/dashboard/billing/subscription")
                .openConnection() as HttpURLConnection
            assertEquals(200, subConn.responseCode)
            val subJson = JsonParser.parseString(subConn.inputStream.bufferedReader().readText()).asJsonObject
            assertEquals("billing_subscription", subJson.get("object").asString)
            assertTrue(subJson.has("hard_limit_usd"))
            assertTrue(subJson.has("soft_limit_usd"))
            assertTrue(subJson.has("total_credits"))
            subConn.disconnect()

            val usageConn = URL("http://127.0.0.1:$port/v1/dashboard/billing/usage")
                .openConnection() as HttpURLConnection
            assertEquals(200, usageConn.responseCode)
            val usageJson = JsonParser.parseString(usageConn.inputStream.bufferedReader().readText()).asJsonObject
            assertEquals("list", usageJson.get("object").asString)
            assertTrue(usageJson.has("total_usage"))
            assertTrue(usageJson.has("daily_costs"))
            assertTrue(usageJson.has("total_tokens"))
            assertTrue(usageJson.has("total_cost_usd"))
            usageConn.disconnect()
        } finally {
            server.stop()
        }
    }
}
