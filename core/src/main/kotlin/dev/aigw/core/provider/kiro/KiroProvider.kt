package dev.aigw.core.provider.kiro

import com.google.gson.JsonParser
import dev.aigw.core.provider.AggregatedChatCall
import dev.aigw.core.provider.AuthKind
import dev.aigw.core.provider.ChatCall
import dev.aigw.core.provider.CreditInfo
import dev.aigw.core.provider.ErrorKind
import dev.aigw.core.provider.FailedChatCall
import dev.aigw.core.provider.LoopbackOAuthSupport
import dev.aigw.core.provider.OpenAiSseAggregator
import dev.aigw.core.provider.Provider
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.provider.ProviderCapability
import dev.aigw.core.provider.ProviderHooks
import dev.aigw.core.provider.ProviderModel
import dev.aigw.core.provider.ProviderModelCatalogView
import dev.aigw.core.provider.QuotaPack
import dev.aigw.core.provider.StreamingChatCall
import dev.aigw.core.provider.UpstreamError
import dev.aigw.core.provider.isStreamingBody
import dev.aigw.core.provider.queryParam
import dev.aigw.core.provider.requestedModelOf
import dev.aigw.core.util.HttpSupport
import dev.aigw.core.util.arrayOrNull
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.boolOrNull
import dev.aigw.core.util.longOrNull
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * AWS Kiro（`kiro.dev`）供应商实现。
 *
 * 参考 `magpie-community/plugins/packages/kiro/index.mjs`：
 * - 登录：AWS Builder ID（OAuth PKCE 本地回调 `http://127.0.0.1:3128/oauth/callback`），
 *   并支持粘贴 `ksk_...` API Key 或 `kiro-auth-token.json` 凭证导入。
 * - 对话：`POST https://runtime.{region}.kiro.dev/generateAssistantResponse`，
 *   将 OpenAI 请求转为 Kiro `conversationState`，并将返回的 `application/vnd.amazon.eventstream`
 *   二进制事件流实时转换为标准 OpenAI SSE。
 */
class KiroProvider(
    private val hooks: ProviderHooks = ProviderHooks(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val runtimeUrlOverride: ((String) -> String)? = null,
    private val machineId: String = DEFAULT_MACHINE_ID,
) : Provider, LoopbackOAuthSupport {

    override val id: String = ID
    override val displayName: String = "Kiro"
    override val authKind: AuthKind = AuthKind.OAUTH_LOOPBACK
    override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.CREDIT_REFRESH)

    override val callbackPort: Int = KiroAuth.CALLBACK_PORT
    override val callbackPath: String = KiroAuth.CALLBACK_PATH

    private val pendingAuths = ConcurrentHashMap<String, KiroAuth.PendingOAuth>()
    private val nativeSpecs = ConcurrentHashMap<String, KiroConverter.NativeThinkingSpec>()

    @Volatile
    private var cachedModels: List<ProviderModel>? = null

    @Volatile
    private var cachedAtMillis: Long = 0L

    // ------------------------------------------------------------------ 登录与导入

    override fun buildAuthUrl(): String {
        val (url, pending) = KiroAuth.startBuilderIdOAuth()
        pendingAuths[pending.state] = pending
        return url
    }

    override fun exchangeCode(code: String): ProviderAccount {
        val pending = pendingAuths.values.lastOrNull()
            ?: throw IllegalStateException("没有进行中的 Kiro 登录会话，请重新点击登录")
        return finishOAuth(pending, code)
    }

    override fun completeCallback(callbackUrl: String): ProviderAccount {
        val error = queryParam(callbackUrl, "error")
        if (!error.isNullOrBlank()) {
            val desc = queryParam(callbackUrl, "error_description").orEmpty()
            throw IllegalStateException(desc.ifEmpty { error })
        }
        val state = queryParam(callbackUrl, "state")
            ?: throw IllegalStateException("回调缺少 state 参数")
        val pending = pendingAuths.remove(state)
            ?: throw IllegalStateException("登录状态已过期或无效，请重新登录")
        val code = queryParam(callbackUrl, "code")
            ?: throw IllegalStateException("回调缺少 code 参数")
        return finishOAuth(pending, code)
    }

    private fun finishOAuth(pending: KiroAuth.PendingOAuth, code: String): ProviderAccount {
        pendingAuths.remove(pending.state)
        var cred = KiroAuth.exchangeBuilderIdCode(pending, code, nowMillis())
        val usage = runCatching { KiroAuth.fetchUsageLimits(cred) }.getOrNull()
        val email = usage?.objOrNull("userInfo")?.stringOrNull("email").orEmpty()
        cred = cred.copy(email = email)
        val uid = (email.ifEmpty { KiroAuth.sha256Hex(cred.refreshToken.ifEmpty { cred.accessToken }).take(8) }) + ":builderid"
        val nickname = if (email.isNotBlank()) "$email (Builder ID)" else "Kiro (Builder ID)"
        return ProviderAccount(
            providerId = ID,
            uid = uid,
            nickname = nickname,
            secret = cred.toSecretJson(),
        )
    }

    override fun importCredentials(raw: String): ProviderAccount? =
        KiroAuth.importAccount(raw, nowMillis())

    override fun refreshAccount(account: ProviderAccount, skewSeconds: Long): ProviderAccount? {
        val cred = KiroAuth.parseCredential(account) ?: return null
        if (cred.isFresh(skewSeconds, nowMillis())) return null
        val refreshed = KiroAuth.refreshCredential(cred, nowMillis())
        return account.copy(secret = refreshed.toSecretJson())
    }

    // ------------------------------------------------------------------ 模型与额度

    override fun listModels(account: ProviderAccount?): ProviderModelCatalogView {
        val rawCred = account?.let { KiroAuth.parseCredential(it) }
            ?: return ProviderModelCatalogView(emptyList(), fromFallback = false, error = "")
        val cached = cachedModels
        if (cached != null && nowMillis() - cachedAtMillis < MODEL_CACHE_TTL_MS) {
            return ProviderModelCatalogView(cached, fromFallback = false, error = "")
        }
        return try {
            val cred = ensureFreshAndProfile(rawCred)
            val models = fetchModels(cred)
            if (models.isEmpty()) {
                ProviderModelCatalogView(emptyList(), fromFallback = false, error = "Kiro 返回空模型列表")
            } else {
                cachedModels = models
                cachedAtMillis = nowMillis()
                ProviderModelCatalogView(models, fromFallback = false, error = "")
            }
        } catch (e: Exception) {
            hooks.onLog("Kiro 拉取模型目录失败：${e.message ?: "未知错误"}")
            val fallback = cachedModels
            if (!fallback.isNullOrEmpty()) {
                ProviderModelCatalogView(fallback, fromFallback = true, error = e.message ?: "拉取模型失败")
            } else {
                ProviderModelCatalogView(emptyList(), fromFallback = false, error = e.message ?: "拉取模型失败")
            }
        }
    }

    override fun invalidateModelCache() {
        cachedModels = null
        cachedAtMillis = 0L
    }

    override fun resolveModel(requested: String): String {
        val trimmed = requested.trim()
        return if (trimmed.isEmpty()) DEFAULT_MODEL else trimmed
    }

    override fun hosts(): List<String> = listOf("kiro.dev", "amazonaws.com")

    override fun creditInfo(account: ProviderAccount): CreditInfo? {
        val rawCred = KiroAuth.parseCredential(account) ?: return null
        return runCatching {
            val cred = ensureFreshAndProfile(rawCred)
            val usage = KiroAuth.fetchUsageLimits(cred)
            KiroAuth.summarizeCredits(usage, nowMillis()).first
        }.getOrNull()
    }

    override fun creditPacks(account: ProviderAccount): List<QuotaPack> {
        val rawCred = KiroAuth.parseCredential(account) ?: return emptyList()
        return runCatching {
            val cred = ensureFreshAndProfile(rawCred)
            val usage = KiroAuth.fetchUsageLimits(cred)
            KiroAuth.summarizeCredits(usage, nowMillis()).second
        }.getOrDefault(emptyList())
    }

    // ------------------------------------------------------------------ 对话

    override fun openChat(account: ProviderAccount, openAiBody: String): ChatCall {
        val initialCred = KiroAuth.parseCredential(account)
            ?: return FailedChatCall(401, "Kiro 凭证无法解析")
        val streaming = isStreamingBody(openAiBody)
        val model = resolveModel(requestedModelOf(openAiBody))

        var cred = try {
            ensureFreshAndProfile(initialCred)
        } catch (e: Exception) {
            return FailedChatCall(401, e.message ?: "Kiro 凭证刷新失败")
        }

        val converted = KiroConverter.convert(
            openAiBody = openAiBody,
            resolvedModel = model,
            profileArn = if (cred.isApiKey) "" else cred.profileArn,
            nativeSpec = nativeSpecs[model],
        )

        var conn = try {
            openRuntimeConnection(cred, converted.body, attempt = 1)
        } catch (e: Exception) {
            return FailedChatCall(0, e.message ?: "连接 Kiro 失败")
        }

        var status = try {
            conn.responseCode
        } catch (e: Exception) {
            conn.disconnect()
            return FailedChatCall(0, e.message ?: "读取 Kiro 响应失败")
        }

        if ((status == 401 || status == 403) && !cred.isApiKey && cred.refreshToken.isNotBlank()) {
            conn.disconnect()
            val refreshed = runCatching { KiroAuth.refreshCredential(cred, nowMillis()) }.getOrNull()
            if (refreshed != null) {
                cred = refreshed
                conn = try {
                    openRuntimeConnection(cred, converted.body, attempt = 2)
                } catch (e: Exception) {
                    return FailedChatCall(0, e.message ?: "重连 Kiro 失败")
                }
                status = try {
                    conn.responseCode
                } catch (e: Exception) {
                    conn.disconnect()
                    return FailedChatCall(0, e.message ?: "读取 Kiro 响应失败")
                }
            }
        }

        if (status !in 200..299) {
            val errorText = HttpSupport.readBody(conn)
            conn.disconnect()
            return FailedChatCall(status, errorText)
        }

        val sseStream = KiroSseInputStream(
            upstream = conn.inputStream,
            model = model,
            toolNameRestore = converted.toolNameRestore,
            parseThinkTags = converted.thinkingEnabled,
            onCloseUpstream = { conn.disconnect() },
            createdSeconds = nowMillis() / 1000L,
        )

        if (streaming) {
            return StreamingChatCall(status = 200, stream = sseStream, onClose = { sseStream.close() })
        }
        val aggregated = try {
            sseStream.use { OpenAiSseAggregator.aggregate(it, model) }
        } catch (e: Exception) {
            return FailedChatCall(502, e.message ?: "Kiro 流聚合失败")
        }
        return AggregatedChatCall(200, aggregated)
    }

    override fun classify(status: Int, body: String): UpstreamError {
        val lower = body.lowercase(Locale.US)
        if (status == 401 || (status == 403 && !lower.contains("quota") && !lower.contains("limit"))) {
            return UpstreamError(ErrorKind.SESSION_DEAD, body, status.toLong())
        }
        if (lower.contains("model_context_window_exceeded") ||
            lower.contains("input is too long") ||
            lower.contains("context length") ||
            lower.contains("too long")
        ) {
            return UpstreamError(ErrorKind.CLIENT, body, 400L)
        }
        if (status == 429 ||
            lower.contains("throttl") ||
            lower.contains("rate_limit") ||
            lower.contains("rate exceeded")
        ) {
            return UpstreamError(ErrorKind.SOFT_RATE, body, 429L)
        }
        if (lower.contains("monthly_request_count") ||
            lower.contains("usage_limit") ||
            lower.contains("quota") ||
            lower.contains("insufficient") ||
            lower.contains("credit")
        ) {
            return UpstreamError(ErrorKind.QUOTA, body, 429L)
        }
        if (status in 400..499) {
            return UpstreamError(ErrorKind.CLIENT, body, status.toLong())
        }
        if (status >= 500) {
            return UpstreamError(ErrorKind.SERVER, body, status.toLong())
        }
        return UpstreamError(ErrorKind.NETWORK, body, status.toLong())
    }

    // ------------------------------------------------------------------ 内部辅助

    private fun ensureFreshAndProfile(cred: KiroAuth.KiroCredential): KiroAuth.KiroCredential {
        val fresh = if (!cred.isFresh(120L, nowMillis()) && cred.refreshToken.isNotBlank()) {
            KiroAuth.refreshCredential(cred, nowMillis())
        } else {
            cred
        }
        return KiroAuth.resolveProfileArn(fresh)
    }

    private fun fetchModels(cred: KiroAuth.KiroCredential): List<ProviderModel> {
        val apiRegion = if (cred.isApiKey) {
            cred.region
        } else {
            KiroAuth.apiRegionOf(cred.profileArn, cred.region)
        }
        val resp = if (cred.isApiKey) {
            KiroAuth.controlCall(
                region = apiRegion,
                credential = cred,
                target = "KiroControlPlaneBearerService.ListAvailableModels",
                body = """{"origin":"KIRO_CLI"}""",
                query = mapOf("origin" to "KIRO_CLI"),
            )
        } else {
            KiroAuth.managementCall(
                region = apiRegion,
                credential = cred,
                method = "List-Available-Models",
                query = mapOf("origin" to "KIRO_CLI", "profileArn" to cred.profileArn),
                body = null,
            )
        }
        val defaultId = resp.objOrNull("defaultModel")?.stringOrNull("modelId").orEmpty()
        val arr = resp.arrayOrNull("models") ?: return emptyList()
        val list = mutableListOf<ProviderModel>()
        for (el in arr) {
            val m = el.asObjectOrNull() ?: continue
            val modelId = m.stringOrNull("modelId")?.trim().orEmpty()
            if (modelId.isEmpty()) continue
            val displayName = m.stringOrNull("modelName")?.takeIf { it.isNotBlank() && it != modelId }
                ?: if (modelId == "auto") "Auto" else modelId
            val limits = m.objOrNull("tokenLimits")
            val contextWindow = limits?.longOrNull("maxInputTokens") ?: 0L
            parseNativeSpec(m.objOrNull("additionalModelRequestFieldsSchema"))?.let {
                nativeSpecs[modelId] = it
            }
            val model = ProviderModel(
                id = modelId,
                name = displayName,
                contextWindow = contextWindow,
            )
            if (modelId == defaultId) list.add(0, model) else list += model
        }
        return list
    }

    private fun parseNativeSpec(schema: com.google.gson.JsonObject?): KiroConverter.NativeThinkingSpec? {
        val props = schema?.objOrNull("properties") ?: return null
        val types = props.objOrNull("thinking")?.objOrNull("properties")
            ?.objOrNull("type")?.arrayOrNull("enum")
        val adaptive = types?.any { it.takeIf { p -> p.isJsonPrimitive }?.asString == "adaptive" } == true
        for (path in listOf("output_config", "reasoning")) {
            val levelsArr = props.objOrNull(path)?.objOrNull("properties")
                ?.objOrNull("effort")?.arrayOrNull("enum") ?: continue
            val levels = levelsArr.mapNotNull { it.takeIf { p -> p.isJsonPrimitive }?.asString }
            if (levels.isNotEmpty() && (adaptive || path == "reasoning")) {
                return KiroConverter.NativeThinkingSpec(path, levels, adaptive)
            }
        }
        return null
    }

    private fun openRuntimeConnection(
        cred: KiroAuth.KiroCredential,
        body: String,
        attempt: Int,
    ): HttpURLConnection {
        val apiRegion = if (cred.isApiKey) {
            cred.region
        } else {
            KiroAuth.apiRegionOf(cred.profileArn, cred.region)
        }
        val base = runtimeUrlOverride?.invoke(apiRegion) ?: KiroAuth.runtimeBase(apiRegion)
        val url = "$base/generateAssistantResponse"
        val ideApp = "KiroIDE-1.4.121-$machineId-KAS/0.66.89 acp-client/kiro-ide"
        return HttpSupport.openWithHeaders(
            url = url,
            method = "POST",
            connectTimeoutMs = 20_000,
            readTimeoutMs = 120_000,
            body = body,
        ) { conn ->
            conn.setRequestProperty("Authorization", "Bearer ${cred.accessToken}")
            val tokenType = cred.tokenTypeHeader()
            if (tokenType.isNotEmpty()) conn.setRequestProperty("tokentype", tokenType)
            conn.setRequestProperty("amz-sdk-invocation-id", UUID.randomUUID().toString())
            conn.setRequestProperty("amz-sdk-request", "attempt=$attempt; max=3")
            conn.setRequestProperty("x-amz-user-agent", "aws-sdk-js/1.0.0 $ideApp")
            conn.setRequestProperty("User-Agent", "aws-sdk-js/1.0.0 ua/2.1 api/kiroruntime#1.0.0 m/N $ideApp")
            conn.setRequestProperty("x-amzn-kiro-client-attribution", "kiro-ide")
            conn.setRequestProperty("x-amzn-kiro-attempt", "$attempt;max=3")
            conn.setRequestProperty("x-amzn-codewhisperer-optout", "true")
            conn.setRequestProperty("x-amzn-kiro-agent-mode", "vibe")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/vnd.amazon.eventstream")
        }
    }

    companion object {
        const val ID = "kiro"
        const val DEFAULT_MODEL = "auto"
        private const val MODEL_CACHE_TTL_MS = 10 * 60 * 1000L
        private val DEFAULT_MACHINE_ID = KiroAuth.sha256Hex("android-ai-gateway:kiro")
    }
}
