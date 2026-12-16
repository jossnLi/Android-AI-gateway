package dev.aigw.core.provider.today

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.AggregatedChatCall
import dev.aigw.core.provider.AuthKind
import dev.aigw.core.provider.ChatCall
import dev.aigw.core.provider.CreditInfo
import dev.aigw.core.provider.ErrorKind
import dev.aigw.core.provider.FailedChatCall
import dev.aigw.core.provider.Provider
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.provider.ProviderCapability
import dev.aigw.core.provider.ProviderHooks
import dev.aigw.core.provider.ProviderModel
import dev.aigw.core.provider.ProviderModelCatalogView
import dev.aigw.core.provider.QuotaPack
import dev.aigw.core.provider.RegionAwareSupport
import dev.aigw.core.provider.SmsLoginSupport
import dev.aigw.core.provider.StreamFailureChatCall
import dev.aigw.core.provider.StreamingChatCall
import dev.aigw.core.provider.UpstreamError
import dev.aigw.core.provider.isStreamingBody
import dev.aigw.core.provider.requestedModelOf
import dev.aigw.core.provider.today.TodayPure.bool
import dev.aigw.core.provider.today.TodayPure.str
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Today AI 供应商（国内站 `todayai.cn` + 国际站 `today.ai`）。
 *
 * 参考 `HQ-YYK/magpie-plugin-today` 实现：
 * - 鉴权：Better-Auth Cookie（`better-auth.session_token`）换取 Bearer JWT 并自动续期；
 *   支持国内站手机号验证码、国际站邮箱验证码及粘贴 Cookie/Bearer 导入。
 * - 目录：优先 v2 `/v1/model-services/catalog` + `/selection` + 自定义模型，失败回退 v1 `/v1/pricing/status`。
 * - 对话：`PUT` 切档 + `POST /v1/messages`，优先通过 WebSocket `event.push` 实时收流，不可用时自动回退 HTTP 轮询。
 */
class TodayProvider internal constructor(
    private val hooks: ProviderHooks = ProviderHooks(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val siteFor: (String?) -> TodaySite = { TodayConstants.siteOf(it) },
    private val http: TodayHttp = TodayHttp(nowMillis),
) : Provider, RegionAwareSupport, SmsLoginSupport {

    override val id: String = ID
    override val displayName: String = "Today AI"
    override val authKind: AuthKind = AuthKind.SMS_CODE
    override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.CREDIT_REFRESH)

    private data class CachedCatalog(val result: TodayCatalogResult, val stale: Boolean = false)
    private data class RuntimeAuth(
        val site: TodaySite,
        val token: String,
        val deviceId: String,
        val mainConversationId: String,
        val accountKey: String,
    )

    private val catalogCache = ConcurrentHashMap<String, CachedCatalog>()
    private val registeredDevices = ConcurrentHashMap<String, String>()
    private val activeModeByAccount = ConcurrentHashMap<String, String>()
    private val accountLocks = ConcurrentHashMap<String, Any>()

    override fun hosts(): List<String> = TodayConstants.SITE_CN.hosts + TodayConstants.SITE_GLOBAL.hosts

    override fun hosts(region: String?): List<String> = siteFor(region).hosts

    override fun regions(): List<String> = listOf(TodayConstants.REGION_CN, TodayConstants.REGION_GLOBAL)

    override fun regionOf(account: ProviderAccount): String? {
        val cred = TodayCredential.fromProviderAccount(account)
        if (cred != null) return cred.site
        return when {
            account.uid.startsWith("${TodayConstants.REGION_GLOBAL}:") -> TodayConstants.REGION_GLOBAL
            account.uid.startsWith("${TodayConstants.REGION_CN}:") -> TodayConstants.REGION_CN
            else -> null
        }
    }

    // ── 模型目录 ────────────────────────────────────────────────────────

    override fun listModels(account: ProviderAccount?): ProviderModelCatalogView {
        val cred = account?.let { TodayCredential.fromProviderAccount(it) }
            ?: return ProviderModelCatalogView(emptyList(), fromFallback = false, error = "")
        val site = siteFor(cred.site)
        val cacheKey = "${site.key}\n${cred.uid.ifEmpty { account.uid }}"
        val cached = catalogCache[cacheKey]
        if (cached != null && !cached.stale && nowMillis() - cached.result.fetchedAtMs < TodayConstants.CATALOG_TTL_MS) {
            return toCatalogView(cached.result, fromFallback = false, error = "")
        }

        return try {
            val auth = resolveRuntimeAuth(cred, site)
            val result = loadAccountCatalog(auth).copy(fetchedAtMs = nowMillis())
            catalogCache[cacheKey] = CachedCatalog(result, stale = false)
            toCatalogView(result, fromFallback = false, error = "")
        } catch (e: Exception) {
            if (cached != null) {
                toCatalogView(cached.result, fromFallback = true, error = e.message ?: "刷新模型目录失败")
            } else {
                ProviderModelCatalogView(emptyList(), fromFallback = false, error = e.message ?: "拉取模型失败")
            }
        }
    }

    override fun invalidateModelCache() {
        for ((k, v) in catalogCache) {
            catalogCache[k] = v.copy(stale = true)
        }
    }

    override fun resolveModel(requested: String): String {
        val trimmed = requested.trim()
        val slash = trimmed.indexOf('/')
        return if (slash > 0) trimmed.substring(slash + 1).trim() else trimmed
    }

    private fun toCatalogView(
        result: TodayCatalogResult,
        fromFallback: Boolean,
        error: String,
    ): ProviderModelCatalogView {
        val models = result.options
            .filter { !it.disabled }
            .map { opt ->
                ProviderModel(
                    id = opt.id,
                    name = opt.name,
                    contextWindow = 200_000,
                )
            }
        return ProviderModelCatalogView(models, fromFallback = fromFallback, error = error)
    }

    private fun loadAccountCatalog(auth: RuntimeAuth): TodayCatalogResult {
        try {
            val catalog = http.fetchModelServicesCatalog(auth.site, auth.token, auth.deviceId)
            val selection = runCatching {
                http.fetchModelServicesSelection(auth.site, auth.token, auth.deviceId)
            }.getOrNull()
            val custom = runCatching {
                http.fetchCustomModelConfigs(auth.site, auth.token, auth.deviceId)
            }.getOrDefault(emptyList())
            val parsed = TodayPure.optionsFromModelServices(catalog, selection, custom)
            if (parsed != null && parsed.options.isNotEmpty()) return parsed
        } catch (e: TodayApiException) {
            if (e.status == 401 || e.status == 403) throw e
        }
        val status = http.fetchPricingStatus(auth.site, auth.token, auth.deviceId)
        val wrapped = JsonObject().apply { add("status", status) }
        return TodayPure.optionsFromStatus(wrapped)
            ?: throw TodayApiException("Today 模型目录为空")
    }

    // ── 登录与凭证管理 ──────────────────────────────────────────────────

    override fun sendSmsCode(phone: String, ccode: String): String {
        val trimmed = phone.trim()
        if (ccode.equals("email", ignoreCase = true) || trimmed.contains('@')) {
            val email = TodayPure.normalizeEmail(trimmed)
            require(email.isNotEmpty()) { "邮箱格式不对" }
            http.sendEmailOtp(siteFor(TodayConstants.REGION_GLOBAL), email)
            return email
        }
        val normalized = TodayPure.normalizePhone(trimmed, ccode)
        require(normalized.isNotEmpty()) { "手机号格式不对（请填 11 位手机号或带国家码的 +… 号码）" }
        http.sendPhoneOtp(siteFor(TodayConstants.REGION_CN), normalized)
        return normalized
    }

    override fun loginBySmsCode(phone: String, code: String, msgid: String, ccode: String): ProviderAccount {
        val trimmed = phone.trim()
        val isEmail = ccode.equals("email", ignoreCase = true) || trimmed.contains('@')
        val site = siteFor(if (isEmail) TodayConstants.REGION_GLOBAL else TodayConstants.REGION_CN)
        val target = msgid.trim().ifEmpty {
            if (isEmail) TodayPure.normalizeEmail(trimmed) else TodayPure.normalizePhone(trimmed, ccode)
        }
        require(target.isNotEmpty()) { if (isEmail) "邮箱格式不对" else "手机号格式不对" }
        val cookie = if (isEmail) {
            http.verifyEmailOtp(site, target, code)
        } else {
            http.verifyPhoneOtp(site, target, code)
        }
        return resolveCredentialToAccount(cookie, site)
    }

    override fun importCredentials(raw: String): ProviderAccount? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            val parsed = runCatching { JsonParser.parseString(trimmed).asJsonObject }.getOrNull()
                ?: throw IllegalArgumentException("JSON 凭证格式无效")
            val siteKey = parsed.str("site").ifEmpty { TodayConstants.REGION_CN }
            val site = siteFor(siteKey)
            val credInput = parsed.str("cookie").ifEmpty {
                parsed.str("refresh").ifEmpty { parsed.str("access").ifEmpty { parsed.str("token") } }
            }
            if (credInput.isEmpty()) throw IllegalArgumentException("JSON 凭证中缺少 cookie 或 token")
            return resolveCredentialToAccount(credInput, site)
        }

        val explicitSite = when {
            trimmed.startsWith("global:", ignoreCase = true) -> TodayConstants.REGION_GLOBAL to trimmed.substring(7).trim()
            trimmed.startsWith("cn:", ignoreCase = true) -> TodayConstants.REGION_CN to trimmed.substring(3).trim()
            else -> null
        }
        if (explicitSite != null) {
            return resolveCredentialToAccount(explicitSite.second, siteFor(explicitSite.first))
        }

        return try {
            resolveCredentialToAccount(trimmed, siteFor(TodayConstants.REGION_CN))
        } catch (cnErr: TodayApiException) {
            if (cnErr.status != 401 && cnErr.status != 403) throw cnErr
            resolveCredentialToAccount(trimmed, siteFor(TodayConstants.REGION_GLOBAL))
        }
    }

    private fun resolveCredentialToAccount(rawInput: String, site: TodaySite): ProviderAccount {
        val trimmed = rawInput.trim()
        val isToken = TodayPure.isJwt(trimmed) && !trimmed.contains('=')
        val cookie: String
        val token: String
        val expiresMs: Long
        if (!isToken) {
            cookie = TodayPure.normalizeCookieInput(trimmed)
            if (cookie.isEmpty()) throw TodayApiException("无效的 Cookie 或 Bearer token")
            val exchanged = http.exchangeToken(site, cookie)
            token = exchanged.token
            expiresMs = exchanged.expiresMs
        } else {
            cookie = ""
            token = trimmed
            expiresMs = TodayPure.jwtExpiryMs(token) ?: (nowMillis() + 3_600_000L)
        }

        val tempDeviceId = TodayPure.deviceIdFor(token.takeLast(24))
        val me = http.fetchMe(site, token, tempDeviceId)
        val seed = "${site.key}:${me.id.ifEmpty { token.takeLast(24) }}"
        val deviceId = TodayPure.deviceIdFor(seed)
        val mainConv = runCatching { http.fetchMainConversationId(site, token, deviceId) }.getOrDefault("")
        val accountId = me.email.ifEmpty { me.name.ifEmpty { me.id.take(8) } }
        val cred = TodayCredential(
            site = site.key,
            access = token,
            refresh = cookie,
            expires = expiresMs,
            uid = me.id.ifEmpty { accountId },
            accountId = accountId,
            deviceId = deviceId,
            mainConversationId = mainConv,
        )
        return cred.toProviderAccount()
    }

    override fun refreshAccount(account: ProviderAccount, skewSeconds: Long): ProviderAccount? {
        val cred = TodayCredential.fromProviderAccount(account) ?: return null
        if (cred.refresh.isEmpty()) return null
        val now = nowMillis()
        if (cred.expires - now > skewSeconds * 1000L && cred.expires - now > TodayConstants.TOKEN_EXPIRY_BUFFER_MS) {
            return null
        }
        val site = siteFor(cred.site)
        val exchanged = http.exchangeToken(site, cred.refresh)
        val updated = cred.copy(access = exchanged.token, expires = exchanged.expiresMs)
        return updated.toProviderAccount(account.nickname)
    }

    // ── 额度 ────────────────────────────────────────────────────────────

    override fun creditInfo(account: ProviderAccount): CreditInfo? {
        val cred = TodayCredential.fromProviderAccount(account) ?: return null
        val site = siteFor(cred.site)
        val auth = resolveRuntimeAuth(cred, site)
        val status = http.fetchPricingStatus(site, auth.token, auth.deviceId)
        return TodayPure.creditInfoFromPricingStatus(status)
    }

    override fun creditPacks(account: ProviderAccount): List<QuotaPack> {
        val cred = TodayCredential.fromProviderAccount(account) ?: return emptyList()
        val site = siteFor(cred.site)
        val auth = resolveRuntimeAuth(cred, site)
        val status = http.fetchPricingStatus(site, auth.token, auth.deviceId)
        return TodayPure.quotaPacksFromPricingStatus(status)
    }

    // ── 对话 ────────────────────────────────────────────────────────────

    override fun openChat(account: ProviderAccount, openAiBody: String): ChatCall {
        val cred = TodayCredential.fromProviderAccount(account)
            ?: return FailedChatCall(401, "Today 账号凭证无效")
        val reqObj = runCatching { JsonParser.parseString(openAiBody).asJsonObject }.getOrNull()
            ?: return FailedChatCall(400, "请求体不是合法 JSON")
        val messages = reqObj.getAsJsonArray("messages")
        if (messages == null || messages.size() == 0) {
            return FailedChatCall(400, "messages 为空")
        }

        val site = siteFor(cred.site)
        val requestedModel = resolveModel(requestedModelOf(openAiBody)).ifEmpty { "today" }
        val wantStream = isStreamingBody(openAiBody)

        return try {
            executeOpenChat(cred, site, account, requestedModel, messages, wantStream)
        } catch (e: TodayApiException) {
            if ((e.status == 401 || e.status == 403) && cred.refresh.isNotEmpty()) {
                val refreshed = runCatching {
                    val exchanged = http.exchangeToken(site, cred.refresh)
                    val updatedCred = cred.copy(access = exchanged.token, expires = exchanged.expiresMs)
                    hooks.onAccountUpdated?.invoke(updatedCred.toProviderAccount(account.nickname))
                    updatedCred
                }.getOrNull()
                if (refreshed != null) {
                    return runCatching {
                        executeOpenChat(refreshed, site, account, requestedModel, messages, wantStream)
                    }.getOrElse { retryErr ->
                        val status = (retryErr as? TodayApiException)?.status?.takeIf { it > 0 } ?: 502
                        FailedChatCall(status, retryErr.message ?: "Today 请求失败")
                    }
                }
            }
            val status = if (e.status > 0) e.status else 502
            FailedChatCall(status, e.message ?: "Today 请求失败")
        } catch (e: Exception) {
            FailedChatCall(502, e.message ?: "Today 请求失败")
        }
    }

    private fun executeOpenChat(
        cred: TodayCredential,
        site: TodaySite,
        account: ProviderAccount,
        requestedModel: String,
        messages: JsonArray,
        wantStream: Boolean,
    ): ChatCall {
        val auth = resolveRuntimeAuth(cred, site)
        val option = resolveOptionEntry(auth, requestedModel)
        val prompt = TodayPure.promptFromMessages(messages, includeSystem = true)
        val files = uploadAttachments(auth, messages)
        if (prompt.isEmpty() && files.isEmpty()) {
            return FailedChatCall(400, "没有可用的用户消息内容")
        }

        val body = TodayPure.bodyForPrompt(prompt, files)
        val clientMessageId = UUID.randomUUID().toString()

        return if (wantStream) {
            openStreamingChat(auth, requestedModel, option, clientMessageId, body)
        } else {
            executeAggregatedChat(auth, requestedModel, option, clientMessageId, body, prompt)
        }
    }

    private fun openStreamingChat(
        auth: RuntimeAuth,
        model: String,
        option: TodayModelOption?,
        clientMessageId: String,
        body: JsonObject,
    ): ChatCall {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut, 64 * 1024)
        val closed = AtomicBoolean(false)
        val chatId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(24)}"
        val created = nowMillis() / 1000L

        val worker = thread(name = "today-stream-${clientMessageId.take(8)}", isDaemon = true) {
            var ws: TodayWebSocket? = null
            var hbThread: Thread? = null
            try {
                ws = runCatching {
                    val ticket = http.fetchWsTicket(auth.site, auth.token, auth.deviceId)
                    val wsUrl = TodayWebSocket.resolveWsUrl(auth.site.apiBase, ticket.webSocketUrl, ticket.ticket)
                    TodayWebSocket.connect(wsUrl, auth.deviceId, TodayConstants.WS_SETUP_TIMEOUT_MS.toInt())
                }.getOrNull()?.let { (socket, hbMs) ->
                    hbThread = startHeartbeatThread(socket, auth.deviceId, hbMs, closed)
                    socket
                }

                val targetConvId = dispatchAppend(auth, option, clientMessageId, body)
                pipeOut.write(
                    TodayPure.chunkFrame(chatId, model, created, role = "assistant").toByteArray(Charsets.UTF_8),
                )
                pipeOut.flush()

                var answer = ""
                var thinking = ""
                val writeDelta = { newAnswer: String, newThinking: String ->
                    if (newThinking.length > thinking.length) {
                        val d = newThinking.substring(thinking.length)
                        thinking = newThinking
                        pipeOut.write(
                            TodayPure.chunkFrame(chatId, model, created, reasoningDelta = d).toByteArray(Charsets.UTF_8),
                        )
                        pipeOut.flush()
                    }
                    val step = TodayPure.deltaOf(answer, newAnswer)
                    if (step.text.isNotEmpty()) {
                        answer = step.total
                        pipeOut.write(
                            TodayPure.chunkFrame(chatId, model, created, textDelta = step.text).toByteArray(Charsets.UTF_8),
                        )
                        pipeOut.flush()
                    }
                }

                val completedByWs = if (ws != null) {
                    pumpWebSocket(ws, clientMessageId, closed, writeDelta)
                } else {
                    false
                }
                if (!completedByWs && !closed.get()) {
                    pollUntilDone(auth, targetConvId, clientMessageId, closed, writeDelta)
                }
                if (!closed.get()) {
                    pipeOut.write(
                        TodayPure.chunkFrame(chatId, model, created, finishReason = "stop").toByteArray(Charsets.UTF_8),
                    )
                    pipeOut.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                    pipeOut.flush()
                }
            } catch (e: Exception) {
                if (!closed.get()) {
                    val errJson = JsonObject().apply {
                        add(
                            "error",
                            JsonObject().apply {
                                addProperty("message", e.message ?: "Today 流式接收失败")
                                addProperty("type", "upstream_error")
                            },
                        )
                    }
                    runCatching {
                        pipeOut.write("data: $errJson\n\n".toByteArray(Charsets.UTF_8))
                        pipeOut.flush()
                    }
                }
            } finally {
                closed.set(true)
                hbThread?.interrupt()
                runCatching { ws?.close() }
                runCatching { pipeOut.close() }
            }
        }

        return StreamingChatCall(200, pipeIn) {
            closed.set(true)
            worker.interrupt()
        }
    }

    private fun executeAggregatedChat(
        auth: RuntimeAuth,
        model: String,
        option: TodayModelOption?,
        clientMessageId: String,
        body: JsonObject,
        promptText: String,
    ): ChatCall {
        val closed = AtomicBoolean(false)
        var ws: TodayWebSocket? = null
        var hbThread: Thread? = null
        try {
            ws = runCatching {
                val ticket = http.fetchWsTicket(auth.site, auth.token, auth.deviceId)
                val wsUrl = TodayWebSocket.resolveWsUrl(auth.site.apiBase, ticket.webSocketUrl, ticket.ticket)
                TodayWebSocket.connect(wsUrl, auth.deviceId, TodayConstants.WS_SETUP_TIMEOUT_MS.toInt())
            }.getOrNull()?.let { (socket, hbMs) ->
                hbThread = startHeartbeatThread(socket, auth.deviceId, hbMs, closed)
                socket
            }

            val targetConvId = dispatchAppend(auth, option, clientMessageId, body)
            var answer = ""
            var thinking = ""
            val collectDelta = { newAnswer: String, newThinking: String ->
                if (newThinking.length > thinking.length) thinking = newThinking
                if (newAnswer.length > answer.length) answer = newAnswer
            }

            val completedByWs = if (ws != null) {
                pumpWebSocket(ws, clientMessageId, closed, collectDelta)
            } else {
                false
            }
            if (!completedByWs) {
                pollUntilDone(auth, targetConvId, clientMessageId, closed, collectDelta)
            }

            val chatId = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(24)}"
            val json = TodayPure.completionFrame(
                id = chatId,
                model = model,
                created = nowMillis() / 1000L,
                text = answer,
                reasoning = thinking,
                promptText = promptText,
            )
            return AggregatedChatCall(200, json)
        } catch (e: TodayApiException) {
            return FailedChatCall(if (e.status > 0) e.status else 502, e.message ?: "Today 请求失败")
        } catch (e: Exception) {
            return StreamFailureChatCall(502, UpstreamError(ErrorKind.SERVER, e.message ?: "Today 失败", 502L))
        } finally {
            closed.set(true)
            hbThread?.interrupt()
            runCatching { ws?.close() }
        }
    }

    private fun dispatchAppend(
        auth: RuntimeAuth,
        option: TodayModelOption?,
        clientMessageId: String,
        body: JsonObject,
    ): String {
        val lock = accountLocks.computeIfAbsent(auth.accountKey) { Any() }
        return synchronized(lock) {
            if (option != null) {
                val active = activeModeByAccount[auth.accountKey]
                if (active != option.optionId) {
                    http.selectModelOption(
                        site = auth.site,
                        token = auth.token,
                        deviceId = auth.deviceId,
                        optionId = option.optionId,
                        providerId = option.providerId,
                        source = option.source,
                    )
                    activeModeByAccount[auth.accountKey] = option.optionId
                }
            }
            val msg = http.appendMessage(
                site = auth.site,
                token = auth.token,
                deviceId = auth.deviceId,
                clientMessageId = clientMessageId,
                body = body,
                isMainChat = auth.mainConversationId.isEmpty(),
                conversationId = auth.mainConversationId.takeIf { it.isNotEmpty() },
            )
            msg?.str("conversationId")?.ifEmpty { auth.mainConversationId } ?: auth.mainConversationId
        }
    }

    private fun pumpWebSocket(
        ws: TodayWebSocket,
        clientMessageId: String,
        closed: AtomicBoolean,
        onSnapshot: (String, String) -> Unit,
    ): Boolean {
        var lastEventAt = nowMillis()
        var latestAnswer = ""
        var latestThinking = ""
        while (!closed.get()) {
            if (nowMillis() - lastEventAt > TodayConstants.IDLE_TIMEOUT_MS) return false
            val raw = runCatching { ws.readTextFrame(5_000) }.getOrNull()
            if (raw == null) {
                // 超时或断连：超时则继续等直到 IDLE_TIMEOUT_MS，断连则交由轮询兜底
                if (nowMillis() - lastEventAt > TodayConstants.IDLE_TIMEOUT_MS) return false
                return false
            }
            val frame = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: continue
            lastEventAt = nowMillis()
            val frameType = frame.str("type")
            if (frameType == "cloud.resume_failed") return false
            if (frameType != "event.push") continue

            ackFrame(ws, frame)
            val payload = frame.getAsJsonObject("payload") ?: continue
            val event = payload.str("event")
            val data = payload.getAsJsonObject("data") ?: payload

            when {
                event == "chat.message_ready.v2" || event == "chat.message_updated.v2" -> {
                    val message = data.getAsJsonObject("message") ?: normalizeLegacyMessage(data) ?: continue
                    if (!TodayPure.isReplyTo(message, clientMessageId)) continue
                    if (TodayPure.isMessageFailed(message)) {
                        throw TodayApiException(TodayPure.messageFailureReason(message))
                    }
                    val txt = TodayPure.textOfMessage(message)
                    if (txt.answer.length > latestAnswer.length) latestAnswer = txt.answer
                    if (txt.thinking.length > latestThinking.length) latestThinking = txt.thinking
                    onSnapshot(latestAnswer, latestThinking)
                    if (TodayPure.isMessageDone(message)) return true
                }
                event == "chat.presentation.updated.v1" -> {
                    val current = data.getAsJsonObject("working")?.getAsJsonObject("current") ?: continue
                    val wrapped = JsonObject().apply {
                        addProperty("role", "assistant")
                        add("body", JsonObject().apply { add("parts", JsonArray().apply { add(current) }) })
                    }
                    val txt = TodayPure.textOfMessage(wrapped)
                    if (txt.thinking.length > latestThinking.length) {
                        latestThinking = txt.thinking
                        onSnapshot(latestAnswer, latestThinking)
                    }
                    if (current.str("state") == "completed" && latestAnswer.isNotEmpty()) return true
                }
                event == "chat.run_failed.v2" -> {
                    val err = data.str("error").ifEmpty { data.str("failureType") }.ifEmpty { "Today 服务端报告 run 失败" }
                    throw TodayApiException(err)
                }
                event == "chat.run_completed.v2" -> {
                    if (latestAnswer.isNotEmpty()) return true
                }
                event == "error" -> {
                    throw TodayApiException(data.str("message").ifEmpty { "服务端 error 帧" })
                }
            }
        }
        return false
    }

    private fun pollUntilDone(
        auth: RuntimeAuth,
        conversationId: String,
        clientMessageId: String,
        closed: AtomicBoolean,
        onSnapshot: (String, String) -> Unit,
    ) {
        if (conversationId.isEmpty()) throw TodayApiException("没有 conversationId，无法轮询")
        var cursor: String? = null
        var lastProgressAt = nowMillis()
        var latestAnswer = ""
        var latestThinking = ""
        while (!closed.get()) {
            if (nowMillis() - lastProgressAt > TodayConstants.IDLE_TIMEOUT_MS) {
                throw TodayApiException("等待 Today 回复超时")
            }
            val page = http.fetchHistory(auth.site, auth.token, auth.deviceId, conversationId, cursor)
            for (msg in page.items) {
                if (!TodayPure.isReplyTo(msg, clientMessageId)) continue
                if (TodayPure.isMessageFailed(msg)) {
                    throw TodayApiException(TodayPure.messageFailureReason(msg))
                }
                val txt = TodayPure.textOfMessage(msg)
                if (txt.answer.length > latestAnswer.length || txt.thinking.length > latestThinking.length) {
                    if (txt.answer.length > latestAnswer.length) latestAnswer = txt.answer
                    if (txt.thinking.length > latestThinking.length) latestThinking = txt.thinking
                    onSnapshot(latestAnswer, latestThinking)
                    lastProgressAt = nowMillis()
                }
                if (TodayPure.isMessageDone(msg)) return
            }
            if (page.nextCursor != null) cursor = page.nextCursor
            Thread.sleep(TodayConstants.POLL_INTERVAL_MS)
        }
    }

    private fun startHeartbeatThread(
        ws: TodayWebSocket,
        deviceId: String,
        intervalMs: Long,
        closed: AtomicBoolean,
    ): Thread = thread(name = "today-ws-hb", isDaemon = true) {
        while (!closed.get()) {
            try {
                Thread.sleep(intervalMs)
            } catch (_: InterruptedException) {
                break
            }
            if (closed.get()) break
            ws.sendFrame(
                JsonObject().apply {
                    addProperty("type", "device.heartbeat")
                    addProperty("deviceId", deviceId)
                },
            )
        }
    }

    private fun ackFrame(ws: TodayWebSocket, frame: JsonObject) {
        val frameId = frame.str("id")
        val ts = frame.str("timestamp")
        if (frameId.isEmpty() || ts.isEmpty()) return
        val payload = frame.getAsJsonObject("payload")
        val ack = JsonObject().apply {
            addProperty("type", "client.received")
            addProperty("originId", frameId)
            addProperty("originType", payload?.str("event").orEmpty().ifEmpty { frame.str("type") })
            frame.get("seq")?.takeIf { it.isJsonPrimitive }?.let { add("originSeq", it) }
            addProperty("originTimestamp", ts)
        }
        ws.sendFrame(ack)
    }

    private fun normalizeLegacyMessage(data: JsonObject): JsonObject? {
        val parts = data.getAsJsonArray("messages") ?: return null
        return JsonObject().apply {
            addProperty("id", data.str("id"))
            addProperty("conversationId", data.str("threadId"))
            addProperty("role", data.str("role"))
            addProperty("state", if (data.bool("isFinal")) "completed" else data.str("state").ifEmpty { "in_progress" })
            addProperty("isFinal", data.bool("isFinal"))
            addProperty("originClientMessageId", data.str("originClientMessageId"))
            data.get("originClientMessageIds")?.let { add("originClientMessageIds", it) }
            add("body", JsonObject().apply { add("parts", parts) })
        }
    }

    private fun uploadAttachments(auth: RuntimeAuth, messages: JsonArray): List<JsonObject> {
        val attachments = TodayPure.attachmentsOfLastUser(messages)
        if (attachments.isEmpty()) return emptyList()
        val uploaded = ArrayList<JsonObject>(attachments.size)
        for ((index, att) in attachments.withIndex()) {
            val bytes = runCatching { Base64.getDecoder().decode(att.base64) }.getOrNull() ?: continue
            val ext = TodayPure.extensionOf(att.mimeType)
            uploaded.add(
                http.uploadFile(
                    site = auth.site,
                    token = auth.token,
                    deviceId = auth.deviceId,
                    data = bytes,
                    filename = "image-$index.$ext",
                    mimeType = att.mimeType,
                ),
            )
        }
        return uploaded
    }

    private fun resolveOptionEntry(auth: RuntimeAuth, requestedModel: String): TodayModelOption? {
        val bare = resolveModel(requestedModel).lowercase()
        val cacheKey = "${auth.site.key}\n${auth.accountKey}"
        var catalog = catalogCache[cacheKey]?.result
        if (catalog == null) {
            catalog = runCatching { loadAccountCatalog(auth).copy(fetchedAtMs = nowMillis()) }
                .onSuccess { catalogCache[cacheKey] = CachedCatalog(it, stale = false) }
                .getOrNull()
        }
        if (catalog != null) {
            catalog.options.firstOrNull {
                it.id.equals(bare, ignoreCase = true) || it.optionId.equals(bare, ignoreCase = true)
            }?.let { return it }
            if ((bare == "default" || bare == "balanced" || bare == "today") && catalog.selected.isNotEmpty()) {
                return catalog.options.firstOrNull { it.optionId == catalog.selected }
            }
        }
        if (TodayPure.isExplicitOptionId(requestedModel)) {
            return TodayModelOption(id = requestedModel, optionId = requestedModel)
        }
        return null
    }

    private fun resolveRuntimeAuth(cred: TodayCredential, site: TodaySite): RuntimeAuth {
        var token = cred.access
        val now = nowMillis()
        if (token.isEmpty() || (cred.expires > 0 && cred.expires - now <= TodayConstants.TOKEN_EXPIRY_BUFFER_MS)) {
            if (cred.refresh.isNotEmpty()) {
                val exchanged = http.exchangeToken(site, cred.refresh)
                token = exchanged.token
            } else if (token.isEmpty()) {
                throw TodayApiException("Today 登录已过期，请重新登录", status = 401)
            }
        }
        val acctKey = cred.uid.ifEmpty { cred.accountId.ifEmpty { "default" } }
        val machineId = cred.deviceId.ifEmpty { TodayPure.deviceIdFor("${site.key}:$acctKey") }
        val regKey = "${site.key}\n$acctKey\n$machineId"
        val deviceId = registeredDevices[regKey] ?: run {
            val id = runCatching { http.registerDevice(site, token, machineId) }.getOrDefault(machineId)
            registeredDevices[regKey] = id
            id
        }
        val mainConv = cred.mainConversationId.ifEmpty {
            runCatching { http.fetchMainConversationId(site, token, deviceId) }.getOrDefault("")
        }
        return RuntimeAuth(site, token, deviceId, mainConv, acctKey)
    }

    // ── 错误分类 ────────────────────────────────────────────────────────

    override fun classify(status: Int, body: String): UpstreamError {
        val kind = when (status) {
            401, 403 -> ErrorKind.SESSION_DEAD
            429 -> ErrorKind.SOFT_RATE
            404 -> ErrorKind.NOT_FOUND
            400, 422 -> ErrorKind.CLIENT
            in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.NETWORK
        }
        return UpstreamError(kind, body.take(300), status.toLong())
    }

    companion object {
        const val ID = TodayConstants.PROVIDER_ID
    }
}
