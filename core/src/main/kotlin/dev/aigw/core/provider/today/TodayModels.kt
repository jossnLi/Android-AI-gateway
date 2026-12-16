package dev.aigw.core.provider.today

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.ProviderAccount

/** Today AI 站点配置（国内站 todayai.cn 与国际站 today.ai）。 */
data class TodaySite(
    val key: String,
    val displayName: String,
    val host: String,
    val apiBase: String,
    val webBase: String,
    val authBase: String,
    val audience: String,
    val tokenUrls: List<String>,
    val acceptLanguage: String,
    val timezone: String,
    val hosts: List<String>,
)

object TodayConstants {
    const val PROVIDER_ID = "today"
    const val REGION_CN = "cn"
    const val REGION_GLOBAL = "global"

    const val APP_VERSION = "2.0.0"
    const val CLIENT_PLATFORM = "web"
    const val USER_AGENT = "TodayDesktop/1.24.0 (web)"

    const val CLIENT_CAPABILITIES =
        "chat.automation_card.v1,chat.brief_card.v1,chat.browser.v1,chat.connector_automation_card.v1," +
            "chat.connector_auth_card.v1,chat.follow_up_recommendations.v1,chat.qa_single_select.immediate.v1," +
            "chat.qa_cardflow_single.v1,chat.message_reactions.unicode.v1,connectors.account_management.v1," +
            "pricing.cn_usage_locked_recovery.v1"

    const val MODEL_SERVICES_CAPABILITIES = "$CLIENT_CAPABILITIES,pricing.model_options.v2"

    const val PROMPT_MAX_BYTES = 1_000_000
    const val REFRESH_LEAD_MS = 5 * 60_000L
    const val TOKEN_EXPIRY_BUFFER_MS = 120_000L
    const val CATALOG_TTL_MS = 10 * 60_000L

    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 30_000
    const val WS_SETUP_TIMEOUT_MS = 8_000L
    const val IDLE_TIMEOUT_MS = 90_000L
    const val POLL_INTERVAL_MS = 700L
    const val POLL_PAGE_LIMIT = 50

    val SITE_CN = TodaySite(
        key = REGION_CN,
        displayName = "Today AI 国内站",
        host = "todayai.cn",
        apiBase = "https://api.todayai.cn",
        webBase = "https://todayai.cn",
        authBase = "https://auth.todayai.cn",
        audience = "https://api.todayai.cn",
        tokenUrls = listOf("https://todayai.cn/api/token", "https://auth.todayai.cn/api/token"),
        acceptLanguage = "zh-CN,zh;q=0.9,en;q=0.8",
        timezone = "Asia/Shanghai",
        hosts = listOf("todayai.cn"),
    )

    val SITE_GLOBAL = TodaySite(
        key = REGION_GLOBAL,
        displayName = "Today AI 国际站",
        host = "today.ai",
        apiBase = "https://api.today.ai",
        webBase = "https://today.ai",
        authBase = "https://auth.today.ai",
        audience = "https://api.today.ai",
        tokenUrls = listOf("https://auth.today.ai/api/token", "https://today.ai/api/token"),
        acceptLanguage = "en-US,en;q=0.9",
        timezone = "UTC",
        hosts = listOf("today.ai"),
    )

    fun siteOf(region: String?): TodaySite =
        if (region?.trim()?.lowercase() == REGION_GLOBAL) SITE_GLOBAL else SITE_CN
}

/** 存入 [ProviderAccount.secret] 的 Today 凭证结构。 */
data class TodayCredential(
    val site: String = TodayConstants.REGION_CN,
    val access: String = "",
    val refresh: String = "",
    val expires: Long = 0L,
    val uid: String = "",
    val accountId: String = "",
    val deviceId: String = "",
    val mainConversationId: String = "",
) {
    fun toJson(): String = JsonObject().apply {
        addProperty("site", site)
        addProperty("access", access)
        addProperty("refresh", refresh)
        addProperty("expires", expires)
        addProperty("uid", uid)
        addProperty("accountId", accountId)
        addProperty("deviceId", deviceId)
        addProperty("mainConversationId", mainConversationId)
    }.toString()

    fun toProviderAccount(existingNickname: String? = null): ProviderAccount {
        val cleanUid = uid.ifBlank { accountId.ifBlank { "today-$site" } }
        val cleanNickname = existingNickname?.takeIf { it.isNotBlank() }
            ?: accountId.ifBlank { cleanUid }
        return ProviderAccount(
            providerId = TodayConstants.PROVIDER_ID,
            uid = "$site:$cleanUid",
            nickname = cleanNickname,
            secret = toJson(),
        )
    }

    companion object {
        fun fromProviderAccount(account: ProviderAccount): TodayCredential? {
            val raw = account.secret.trim()
            if (raw.isEmpty()) return null
            return runCatching {
                val obj = JsonParser.parseString(raw).asJsonObject
                parseObject(obj, account.uid)
            }.getOrNull()
        }

        private fun parseObject(obj: JsonObject, fallbackUid: String): TodayCredential {
            val site = obj.str("site").ifBlank {
                if (fallbackUid.startsWith("${TodayConstants.REGION_GLOBAL}:")) {
                    TodayConstants.REGION_GLOBAL
                } else {
                    TodayConstants.REGION_CN
                }
            }
            return TodayCredential(
                site = site,
                access = obj.str("access").ifBlank { obj.str("accessToken") },
                refresh = obj.str("refresh").ifBlank { obj.str("cookie") },
                expires = obj.get("expires")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L,
                uid = obj.str("uid"),
                accountId = obj.str("accountId"),
                deviceId = obj.str("deviceId"),
                mainConversationId = obj.str("mainConversationId"),
            )
        }

        private fun JsonObject.str(key: String): String =
            get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
    }
}

data class TodayModelOption(
    val id: String,
    val optionId: String,
    val providerId: String = "",
    val source: String = "model-services",
    val name: String = id,
    val disabled: Boolean = false,
)

data class TodayCatalogResult(
    val source: String,
    val selected: String,
    val options: List<TodayModelOption>,
    val fetchedAtMs: Long = 0L,
)

class TodayApiException(
    message: String,
    val status: Int = 0,
    val code: String = "",
    val retryAfter: String = "",
) : RuntimeException(message)
