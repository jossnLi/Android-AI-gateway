package dev.aigw.core.provider.today

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.today.TodayPure.str
import dev.aigw.core.provider.today.TodayPure.unwrapData
import dev.aigw.core.util.HttpSupport
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

/** Today AI 上游 HTTP 客户端（双端参数化：todayai.cn / today.ai）。 */
class TodayHttp(
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val gson = Gson()

    data class TokenResult(val token: String, val expiresMs: Long)
    data class MeResult(val id: String, val name: String, val email: String)
    data class WsTicketResult(val ticket: String, val webSocketUrl: String)
    data class HistoryPage(val items: List<JsonObject>, val nextCursor: String?)

    fun exchangeToken(site: TodaySite, cookie: String): TokenResult {
        val jar = cookie.trim()
        if (jar.isEmpty()) throw TodayApiException("没有会话 cookie")
        val body = gson.toJson(mapOf("audience" to site.audience, "expiresIn" to 3600))
        var lastError: TodayApiException? = null
        for (url in site.tokenUrls) {
            val headers = mapOf(
                "Accept" to "application/json",
                "Content-Type" to "application/json",
                "Accept-Language" to site.acceptLanguage,
                "Origin" to site.webBase,
                "Cookie" to jar,
            )
            val conn = try {
                HttpSupport.open(
                    url = url,
                    method = "POST",
                    headers = headers,
                    body = body,
                    connectTimeoutMs = TodayConstants.CONNECT_TIMEOUT_MS,
                    readTimeoutMs = TodayConstants.READ_TIMEOUT_MS,
                    allowCompression = true,
                )
            } catch (e: Exception) {
                lastError = TodayApiException("换取 token 失败：${e.message}")
                continue
            }
            try {
                val status = conn.responseCode
                val raw = HttpSupport.readBody(conn)
                val payload = parseJsonOrNull(raw)
                if (status == 401 || status == 403) {
                    lastError = TodayApiException("会话 cookie 已失效，请重新登录", status = status)
                    continue
                }
                if (status !in 200..299) {
                    lastError = envelopeError(payload, status, raw)
                    continue
                }
                val data = payload?.unwrapData()
                val token = payload?.str("token").orEmpty().ifEmpty { data?.str("token").orEmpty() }
                if (token.isEmpty()) {
                    lastError = TodayApiException("token 响应里没有 token")
                    continue
                }
                val expIso = payload?.str("expiresAt").orEmpty().ifEmpty { data?.str("expiresAt").orEmpty() }
                val expMs = parseIsoMillis(expIso) ?: TodayPure.jwtExpiryMs(token) ?: (nowMillis() + 3_600_000L)
                return TokenResult(token, expMs)
            } finally {
                conn.disconnect()
            }
        }
        throw lastError ?: TodayApiException("换取 token 失败")
    }

    fun sendPhoneOtp(site: TodaySite, phoneNumber: String) {
        val body = gson.toJson(mapOf("phoneNumber" to phoneNumber))
        postAuthJson("${site.authBase}/api/auth/phone-number/send-otp", site, body, "发验证码失败")
    }

    fun verifyPhoneOtp(site: TodaySite, phoneNumber: String, code: String): String {
        val body = gson.toJson(mapOf("phoneNumber" to phoneNumber, "code" to code.trim()))
        return postAuthForCookie("${site.authBase}/api/auth/phone-number/verify", site, body, "验证码没通过")
    }

    fun sendEmailOtp(site: TodaySite, email: String) {
        val body = gson.toJson(mapOf("email" to email, "type" to "sign-in"))
        postAuthJson("${site.authBase}/api/auth/email-otp/send-verification-otp", site, body, "发邮箱验证码失败")
    }

    fun verifyEmailOtp(site: TodaySite, email: String, otp: String): String {
        val body = gson.toJson(mapOf("email" to email, "otp" to otp.trim()))
        return postAuthForCookie("${site.authBase}/api/auth/sign-in/email-otp", site, body, "邮箱验证码没通过")
    }

    private fun postAuthJson(url: String, site: TodaySite, body: String, errorPrefix: String) {
        val headers = authHeaders(site)
        val conn = HttpSupport.open(
            url = url,
            method = "POST",
            headers = headers,
            body = body,
            connectTimeoutMs = TodayConstants.CONNECT_TIMEOUT_MS,
            readTimeoutMs = TodayConstants.READ_TIMEOUT_MS,
            allowCompression = true,
        )
        try {
            val status = conn.responseCode
            val raw = HttpSupport.readBody(conn)
            val payload = parseJsonOrNull(raw)
            if (status !in 200..299) {
                val err = envelopeError(payload, status, raw)
                throw TodayApiException("$errorPrefix：${err.message}", status = status, code = err.code)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun postAuthForCookie(url: String, site: TodaySite, body: String, errorPrefix: String): String {
        val headers = authHeaders(site)
        val conn = HttpSupport.open(
            url = url,
            method = "POST",
            headers = headers,
            body = body,
            connectTimeoutMs = TodayConstants.CONNECT_TIMEOUT_MS,
            readTimeoutMs = TodayConstants.READ_TIMEOUT_MS,
            allowCompression = true,
        )
        try {
            val status = conn.responseCode
            val raw = HttpSupport.readBody(conn)
            val payload = parseJsonOrNull(raw)
            if (status >= 400) {
                val err = envelopeError(payload, status, raw)
                throw TodayApiException("$errorPrefix：${err.message}", status = status, code = err.code)
            }
            val setCookies = conn.headerFields
                .filterKeys { it != null && it.equals("set-cookie", ignoreCase = true) }
                .values
                .flatten()
            var cookie = TodayPure.cookieFromSetCookies(setCookies)
            if (cookie.isEmpty() && payload != null) {
                val token = payload.str("token").ifEmpty { payload.unwrapData().str("token") }
                if (token.isNotEmpty()) cookie = "better-auth.session_token=$token"
            }
            if (cookie.isEmpty()) {
                throw TodayApiException("验证码通过了，但响应里没有会话 cookie", status = status)
            }
            return cookie
        } finally {
            conn.disconnect()
        }
    }

    fun fetchMe(site: TodaySite, token: String, deviceId: String): MeResult {
        val payload = requestJson("${site.apiBase}/v1/users/me", site, "GET", token, deviceId)
        val data = payload.unwrapData()
        val email = data.getAsJsonObject("account")?.str("email").orEmpty().ifEmpty { data.str("email") }
        val name = data.str("preferredName").ifEmpty { data.str("name") }
        return MeResult(id = data.str("id"), name = name, email = email)
    }

    fun fetchMainConversationId(site: TodaySite, token: String, deviceId: String): String {
        val payload = requestJson("${site.apiBase}/v1/users/me/protocol-capabilities", site, "GET", token, deviceId)
        val data = payload.unwrapData()
        val caps = data.getAsJsonObject("messageCapabilities") ?: data
        return caps.str("mainConversationId").ifEmpty { caps.str("conversationId") }
    }

    fun registerDevice(site: TodaySite, token: String, deviceId: String): String {
        val body = gson.toJson(
            mapOf(
                "name" to "Today Web",
                "clientPlatform" to TodayConstants.CLIENT_PLATFORM,
                "clientType" to "web-dashboard",
                "platform" to "Android",
                "version" to TodayConstants.APP_VERSION,
                "notificationEnabled" to false,
                "clientMachineId" to deviceId,
            ),
        )
        val payload = requestJson("${site.apiBase}/registry/devices", site, "POST", token, deviceId, body = body)
        val id = payload.getAsJsonObject("device")?.str("id").orEmpty()
            .ifEmpty { payload.unwrapData().getAsJsonObject("device")?.str("id").orEmpty() }
        if (id.isEmpty()) throw TodayApiException("设备注册响应里没有 device.id")
        return id
    }

    fun fetchModelServicesCatalog(site: TodaySite, token: String, deviceId: String): JsonObject? =
        requestJson(
            "${site.apiBase}/v1/model-services/catalog",
            site,
            "GET",
            token,
            deviceId,
            capabilities = TodayConstants.MODEL_SERVICES_CAPABILITIES,
        ).unwrapData()

    fun fetchModelServicesSelection(site: TodaySite, token: String, deviceId: String): JsonObject? =
        requestJson(
            "${site.apiBase}/v1/model-services/selection",
            site,
            "GET",
            token,
            deviceId,
            capabilities = TodayConstants.MODEL_SERVICES_CAPABILITIES,
        ).unwrapData()

    fun fetchCustomModelConfigs(site: TodaySite, token: String, deviceId: String): List<JsonObject> {
        val items = ArrayList<JsonObject>()
        val seen = HashSet<String>()
        var cursor: String? = null
        for (page in 0 until 5) {
            val query = buildString {
                append("limit=20")
                if (!cursor.isNullOrEmpty()) append("&cursor=").append(URLEncoder.encode(cursor, "UTF-8"))
            }
            val payload = requestJson(
                "${site.apiBase}/v1/model-services/custom-models/configs?$query",
                site,
                "GET",
                token,
                deviceId,
                capabilities = TodayConstants.MODEL_SERVICES_CAPABILITIES,
            ).unwrapData()
            payload.getAsJsonArray("items")?.forEach { if (it.isJsonObject) items.add(it.asJsonObject) }
            val paging = payload.getAsJsonObject("paging")
            val hasMore = paging?.get("hasMore")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
            val next = paging?.str("nextCursor").orEmpty()
            if (!hasMore || next.isEmpty() || !seen.add(next)) break
            cursor = next
        }
        return items
    }

    fun fetchPricingStatus(site: TodaySite, token: String, deviceId: String): JsonObject {
        val payload = requestJson("${site.apiBase}/v1/pricing/status", site, "GET", token, deviceId)
        val data = payload.unwrapData()
        return data.getAsJsonObject("status") ?: data
    }

    fun selectModelOption(
        site: TodaySite,
        token: String,
        deviceId: String,
        optionId: String,
        providerId: String = "",
        source: String = "model-services",
    ) {
        if (source == "pricing") {
            try {
                putModelOption(site, token, deviceId, optionId)
                return
            } catch (e: TodayApiException) {
                if (e.status !in setOf(400, 404, 405, 422, 501)) throw e
                putModelServiceSelection(site, token, deviceId, optionId, providerId)
                return
            }
        }
        try {
            putModelServiceSelection(site, token, deviceId, optionId, providerId)
        } catch (e: TodayApiException) {
            if (e.status !in setOf(404, 405, 501)) throw e
            putModelOption(site, token, deviceId, optionId)
        }
    }

    private fun putModelOption(site: TodaySite, token: String, deviceId: String, optionId: String) {
        val body = gson.toJson(mapOf("optionId" to optionId))
        requestJson("${site.apiBase}/v1/pricing/model-option", site, "PUT", token, deviceId, body = body)
    }

    private fun putModelServiceSelection(
        site: TodaySite,
        token: String,
        deviceId: String,
        optionId: String,
        providerId: String,
    ) {
        val map = LinkedHashMap<String, String>()
        map["optionId"] = optionId
        if (providerId.isNotEmpty()) map["providerId"] = providerId
        requestJson(
            "${site.apiBase}/v1/model-services/selection",
            site,
            "PUT",
            token,
            deviceId,
            body = gson.toJson(map),
            capabilities = TodayConstants.MODEL_SERVICES_CAPABILITIES,
        )
    }

    fun appendMessage(
        site: TodaySite,
        token: String,
        deviceId: String,
        clientMessageId: String,
        body: JsonObject,
        isMainChat: Boolean = true,
        conversationId: String? = null,
        taskId: String? = null,
        createTask: Boolean = false,
    ): JsonObject? {
        val req = JsonObject().apply {
            addProperty("clientMessageId", clientMessageId)
            add("body", body)
            when {
                createTask -> add(
                    "target",
                    JsonObject().apply {
                        addProperty("type", "new_task")
                        addProperty("surface", "task_panel")
                    },
                )
                isMainChat -> addProperty("isMainChat", true)
                else -> {
                    addProperty("isMainChat", false)
                    if (!conversationId.isNullOrEmpty()) addProperty("conversationId", conversationId)
                    if (!taskId.isNullOrEmpty()) addProperty("taskId", taskId)
                }
            }
        }
        val payload = requestJson(
            "${site.apiBase}/v1/messages",
            site,
            "POST",
            token,
            deviceId,
            body = gson.toJson(req),
        )
        return payload.unwrapData().getAsJsonObject("canonicalMessage")
            ?: payload.getAsJsonObject("canonicalMessage")
    }

    fun fetchHistory(
        site: TodaySite,
        token: String,
        deviceId: String,
        conversationId: String,
        after: String? = null,
        limit: Int = TodayConstants.POLL_PAGE_LIMIT,
    ): HistoryPage {
        val params = buildString {
            append("conversationId=").append(URLEncoder.encode(conversationId, "UTF-8"))
            if (!after.isNullOrEmpty()) append("&after=").append(URLEncoder.encode(after, "UTF-8"))
            append("&limit=").append(limit)
        }
        val payload = requestJson(
            "${site.apiBase}/v1/conversations/messages?$params",
            site,
            "GET",
            token,
            deviceId,
        )
        val data = payload.unwrapData()
        val arr = data.getAsJsonArray("items") ?: data.getAsJsonArray("messages")
        val items = arr?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
        val nextCursor = data.getAsJsonObject("paging")?.str("nextCursor")?.takeIf { it.isNotEmpty() }
        return HistoryPage(items, nextCursor)
    }

    fun fetchWsTicket(site: TodaySite, token: String, deviceId: String): WsTicketResult {
        val conn = HttpSupport.open(
            url = "${site.apiBase}/ws-ticket",
            method = "POST",
            headers = clientHeaders(site, token, deviceId, json = false),
            connectTimeoutMs = TodayConstants.CONNECT_TIMEOUT_MS,
            readTimeoutMs = TodayConstants.READ_TIMEOUT_MS,
            allowCompression = true,
        )
        try {
            val status = conn.responseCode
            val raw = HttpSupport.readBody(conn)
            val payload = parseJsonOrNull(raw)
            if (status !in 200..299) throw envelopeError(payload, status, raw)
            val ticket = payload?.str("ticket").orEmpty()
                .ifEmpty { payload?.unwrapData()?.str("ticket").orEmpty() }
            if (ticket.isEmpty()) throw TodayApiException("ws-ticket 响应里没有 ticket")
            val overrideUrl = conn.getHeaderField("x-websocket-url")?.trim().orEmpty()
            return WsTicketResult(ticket, overrideUrl)
        } finally {
            conn.disconnect()
        }
    }

    fun uploadFile(
        site: TodaySite,
        token: String,
        deviceId: String,
        data: ByteArray,
        filename: String,
        mimeType: String,
    ): JsonObject {
        val boundary = "----TodayBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val out = ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.UTF_8))

        writeAscii("--$boundary\r\n")
        writeAscii("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n")
        writeAscii("Content-Type: $mimeType\r\n\r\n")
        out.write(data)
        writeAscii("\r\n--$boundary\r\n")
        writeAscii("Content-Disposition: form-data; name=\"source\"\r\n\r\nchat\r\n")
        writeAscii("--$boundary\r\n")
        writeAscii("Content-Disposition: form-data; name=\"purpose\"\r\n\r\nchat_attachment\r\n")
        writeAscii("--$boundary--\r\n")
        val bodyBytes = out.toByteArray()

        val conn = (URL("${site.apiBase}/v1/files").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = TodayConstants.CONNECT_TIMEOUT_MS
            readTimeout = TodayConstants.READ_TIMEOUT_MS
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-App-Version", TodayConstants.APP_VERSION)
            setRequestProperty("X-Client-Platform", TodayConstants.CLIENT_PLATFORM)
            setRequestProperty("X-Device-Id", deviceId)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setFixedLengthStreamingMode(bodyBytes.size)
        }
        conn.outputStream.use { it.write(bodyBytes) }
        try {
            val status = conn.responseCode
            val raw = HttpSupport.readBody(conn)
            val payload = parseJsonOrNull(raw)
            if (status !in 200..299) throw envelopeError(payload, status, raw)
            val file = payload?.getAsJsonObject("file") ?: payload?.unwrapData()?.getAsJsonObject("file")
                ?: throw TodayApiException("上传响应里没有 file")
            val fileId = file.getAsJsonObject("fileRef")?.str("fileId").orEmpty()
            if (file.str("id").isEmpty() || fileId.isEmpty()) {
                throw TodayApiException("上传响应缺少 file.id 或 fileRef.fileId")
            }
            return JsonObject().apply {
                addProperty("id", file.str("id"))
                addProperty("url", file.str("url"))
                add(
                    "fileRef",
                    JsonObject().apply {
                        addProperty("fileId", fileId)
                        val ver = file.getAsJsonObject("fileRef")?.str("versionId").orEmpty()
                        if (ver.isNotEmpty()) addProperty("versionId", ver)
                    },
                )
                file.str("path").takeIf { it.isNotEmpty() }?.let { addProperty("path", it) }
                file.str("storagePath").takeIf { it.isNotEmpty() }?.let { addProperty("storagePath", it) }
                addProperty("downloadUrl", file.str("downloadUrl").ifEmpty { file.str("url") })
                addProperty("filename", file.str("filename").ifEmpty { filename })
                addProperty("mimeType", file.str("mimeType").ifEmpty { mimeType })
                addProperty("size", file.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: data.size.toLong())
                val t = file.str("type").ifEmpty { "image" }
                addProperty("type", if (t == "pdf") "file" else t)
                file.str("source").takeIf { it.isNotEmpty() }?.let { addProperty("source", it) }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun requestJson(
        url: String,
        site: TodaySite,
        method: String,
        token: String,
        deviceId: String,
        body: String? = null,
        capabilities: String = TodayConstants.CLIENT_CAPABILITIES,
    ): JsonObject {
        val conn = HttpSupport.open(
            url = url,
            method = method,
            headers = clientHeaders(site, token, deviceId, json = body != null, capabilities = capabilities),
            body = body,
            connectTimeoutMs = TodayConstants.CONNECT_TIMEOUT_MS,
            readTimeoutMs = TodayConstants.READ_TIMEOUT_MS,
            allowCompression = true,
        )
        try {
            val status = conn.responseCode
            val raw = HttpSupport.readBody(conn)
            val retryAfter = conn.getHeaderField("retry-after").orEmpty()
            val payload = parseJsonOrNull(raw)
            if (status !in 200..299) {
                throw envelopeError(payload, status, raw, retryAfter)
            }
            if (payload != null && payload.get("success")?.takeIf { it.isJsonPrimitive }?.asBoolean == false) {
                throw envelopeError(payload, status, raw, retryAfter)
            }
            return payload ?: JsonObject()
        } finally {
            conn.disconnect()
        }
    }

    private fun clientHeaders(
        site: TodaySite,
        token: String,
        deviceId: String,
        json: Boolean = false,
        capabilities: String = TodayConstants.CLIENT_CAPABILITIES,
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["Accept"] = "application/json"
        map["Accept-Language"] = site.acceptLanguage
        map["X-App-Version"] = TodayConstants.APP_VERSION
        map["X-Client-Capabilities"] = capabilities
        map["X-Client-Platform"] = TodayConstants.CLIENT_PLATFORM
        map["X-Device-Id"] = deviceId
        map["X-Timezone"] = site.timezone
        map["User-Agent"] = TodayConstants.USER_AGENT
        if (token.isNotEmpty()) map["Authorization"] = "Bearer $token"
        if (json) map["Content-Type"] = "application/json"
        return map
    }

    private fun authHeaders(site: TodaySite): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "Content-Type" to "application/json",
        "Origin" to site.webBase,
        "Referer" to "${site.webBase}/login",
        "User-Agent" to TodayConstants.USER_AGENT,
    )

    private fun parseJsonOrNull(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        return runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
    }

    private fun envelopeError(
        payload: JsonObject?,
        status: Int,
        raw: String,
        retryAfter: String = "",
    ): TodayApiException {
        val errObj = payload?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
        val code = payload?.str("code").orEmpty().ifEmpty { errObj?.str("code").orEmpty() }
        val msg = payload?.str("message").orEmpty()
            .ifEmpty { errObj?.str("message").orEmpty() }
            .ifEmpty { payload?.str("error").orEmpty() }
            .ifEmpty { raw.take(200).ifBlank { "HTTP $status" } }
        return TodayApiException(msg, status = status, code = code, retryAfter = retryAfter)
    }

    private fun parseIsoMillis(iso: String): Long? {
        if (iso.isEmpty()) return null
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
    }
}
