package dev.aigw.core.provider.opencodezen

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.AggregatedChatCall
import dev.aigw.core.provider.AuthKind
import dev.aigw.core.provider.ChatCall
import dev.aigw.core.provider.ErrorKind
import dev.aigw.core.provider.FailedChatCall
import dev.aigw.core.provider.LineTransformStream
import dev.aigw.core.provider.OpenAiSseAggregator
import dev.aigw.core.provider.Provider
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.provider.ProviderHooks
import dev.aigw.core.provider.ProviderModel
import dev.aigw.core.provider.ProviderModelCatalogView
import dev.aigw.core.provider.StreamFailureChatCall
import dev.aigw.core.provider.StreamingChatCall
import dev.aigw.core.provider.UpstreamError
import dev.aigw.core.provider.isStreamingBody
import dev.aigw.core.provider.requestedModelOf
import dev.aigw.core.protocol.OpenAiAnthropic
import dev.aigw.core.provider.chatgpt.OpenAiResponses
import dev.aigw.core.util.HttpSupport
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.bodySnippet
import dev.aigw.core.util.newCompletionId
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull
import java.net.HttpURLConnection
import java.security.MessageDigest

/**
 * OpenCode Zen（`opencode.ai/zen`）供应商：用户自己的 Zen API Key。
 *
 * 与 `custom:<key>` 的区别是**一个 Key 后面挂的不是一种协议**：目录里每个模型各自声明走
 * chat-completions / messages / responses，provider 必须先读目录、再按模型选路线，
 * 否则 Claude 会打到 `/chat/completions` 拿到 404。
 *
 * 三条链路（全部封在本类内部，网关只看到 OpenAI 进 / OpenAI 出）：
 * - chat-completions：原样透传（与 `CustomProvider` 同一套空回复与协议校验）；
 * - messages：`OpenAiAnthropic` 双向翻译，上游恒定按流式请求，非流式由 provider 聚合；
 * - responses：`OpenAiResponses` 双向翻译（与 ChatGPT 订阅共用同一套协议转换）。
 *
 * Gemini 的 `generate-content` 只登记不承接（见 [ZenProtocol.GEMINI]），请求时明确报不支持。
 *
 * 参考 `magpie-community/plugins`（MIT）的 `zen-free` 包确认了目录与协议形状；
 * 但本实现**只使用用户自己的 API Key**，不带任何冒充 OpenCode 客户端的请求头，
 * 也不复用它的公共 `public` 凭据——那属于绕过 Zen 的「仅限 OpenCode 内使用」限制，
 * 与本项目「不绕过任何付费或权限校验」的声明相悖。
 */
class OpenCodeZenProvider(
    private val hooks: ProviderHooks = ProviderHooks(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** 端点改写钩子，仅供测试把目录里给的绝对地址换成本地服务器。 */
    private val endpointRewrite: (String) -> String = { it },
) : Provider {

    override val id: String = ID
    override val displayName: String = DISPLAY_NAME
    override val authKind: AuthKind = AuthKind.NONE

    // 目录缓存：最后一次成功结果 + 拉取时刻。刷新按钮只清时刻，成功结果留作失败兜底。
    @Volatile
    private var lastGood: List<ZenModel>? = null

    @Volatile
    private var fetchedAt: Long = 0L

    private val lock = Any()

    // ------------------------------------------------------------------ 模型目录

    override fun listModels(account: ProviderAccount?): ProviderModelCatalogView {
        val key = account?.let { parseKey(it) }
        if (key == null) {
            // 目录本身公开可读，但没配账号就不打这一次上游：模型页每轮刷新会对**每个**供应商
            // 调一次 listModels，没配的供应商不该贡献一次网络往返（其它供应商同样是「无账号即空」）
            return ProviderModelCatalogView(emptyList(), fromFallback = false, error = "")
        }
        val catalog = catalogOrNull(key)
            ?: return ProviderModelCatalogView(
                emptyList(),
                fromFallback = false,
                error = "拉取 OpenCode Zen 模型目录失败：接口暂时不可用，稍后重试",
            )
        val models = catalog.models
            .filter { it.protocol?.supported == true }
            .map { model ->
                ProviderModel(
                    id = model.id,
                    name = model.name,
                    contextWindow = model.contextWindow,
                    extra = buildMap {
                        put("api", model.protocol?.wire.orEmpty())
                        if (model.inputModalities.isNotEmpty()) {
                            put("input", model.inputModalities.joinToString(","))
                        }
                    },
                )
            }
        return ProviderModelCatalogView(
            models = models,
            fromFallback = catalog.stale,
            error = if (models.isEmpty()) "Zen 目录里没有网关可承接的对话模型" else "",
        )
    }

    override fun invalidateModelCache() {
        // 只让下一次必须重打上游；lastGood 保留，避免一次网络失败把列表清空
        fetchedAt = 0L
    }

    private data class Catalog(val models: List<ZenModel>, val stale: Boolean)

    /**
     * 取目录。[key] 为账号 Key；调用方已保证 key 非空（无账号时根本不会走到这里）。
     *
     * 失败时返回最后一次成功结果（stale=true），从未成功过则返回 null。
     */
    private fun catalogOrNull(key: String): Catalog? {
        val cached = lastGood
        if (cached != null && nowMillis() - fetchedAt < MODEL_CACHE_TTL_MS) return Catalog(cached, stale = false)
        synchronized(lock) {
            val current = lastGood
            if (current != null && nowMillis() - fetchedAt < MODEL_CACHE_TTL_MS) return Catalog(current, false)
            return try {
                val fetched = fetchCatalog(key)
                lastGood = fetched
                fetchedAt = nowMillis()
                Catalog(fetched, stale = false)
            } catch (e: Exception) {
                hooks.onLog("OpenCode Zen 拉取模型目录失败：${e.message ?: "未知错误"}")
                current?.let { Catalog(it, stale = true) }
            }
        }
    }

    private fun fetchCatalog(key: String): List<ZenModel> {
        val headers = buildMap {
            put("Accept", "application/json")
            put("Authorization", "Bearer $key")
        }
        val conn = HttpSupport.open(
            url = endpointRewrite(CATALOG_URL),
            method = "GET",
            headers = headers,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = CATALOG_READ_TIMEOUT_MS,
        )
        try {
            val status = conn.responseCode
            val text = if (status in 200..299) {
                HttpSupport.readLimited(conn.inputStream)
            } else {
                HttpSupport.readBody(conn)
            }
            if (status !in 200..299) {
                throw IllegalStateException("HTTP $status" + bodySnippet(text))
            }
            val models = ZenCatalog.parse(text)
            if (models.isEmpty()) throw IllegalStateException("目录里没有可用的对话模型")
            return models
        } finally {
            conn.disconnect()
        }
    }

    override fun resolveModel(requested: String): String {
        val trimmed = requested.trim()
        if (trimmed.isEmpty() || trimmed == "auto") {
            return lastGood?.firstOrNull()?.id ?: DEFAULT_MODEL
        }
        return trimmed
    }

    override fun hosts(): List<String> = listOf("opencode.ai")

    // ------------------------------------------------------------------ 对话

    override fun openChat(account: ProviderAccount, openAiBody: String): ChatCall {
        val key = parseKey(account) ?: return FailedChatCall(401, "OpenCode Zen API Key 无法解析")
        val model = requestedModelOf(openAiBody).trim().ifEmpty { resolveModel("") }
        val entry = catalogOrNull(key)?.models?.firstOrNull { it.id == model }

        if (entry != null) {
            val protocol = entry.protocol
            if (protocol == null || !protocol.supported) {
                return FailedChatCall(400, unsupportedMessage(model, entry.apis))
            }
            return dispatch(key, protocol, entry.baseUrl, model, openAiBody)
        }
        // 目录拉不到或模型不在目录里：按 chat-completions 打一次，让上游给出真实错误
        //（Zen 的绝大多数模型本来就走这个协议，猜错的代价只是一条 404）
        hooks.onLog("OpenCode Zen 目录里没有 $model，按 chat-completions 直连")
        return dispatch(key, ZenProtocol.CHAT_COMPLETIONS, "", model, openAiBody)
    }

    private fun dispatch(
        key: String,
        protocol: ZenProtocol,
        catalogBaseUrl: String,
        model: String,
        openAiBody: String,
    ): ChatCall = when (protocol) {
        ZenProtocol.CHAT_COMPLETIONS -> chatCompletions(
            key, catalogBaseUrl, model, openAiBody, isStreamingBody(openAiBody),
        )

        ZenProtocol.MESSAGES, ZenProtocol.RESPONSES -> translatedChat(
            key, protocol, catalogBaseUrl, model, openAiBody, isStreamingBody(openAiBody),
        )

        ZenProtocol.GEMINI -> FailedChatCall(
            400,
            "模型 $model 在 OpenCode Zen 只提供 ${ZenProtocol.GEMINI.wire} 协议，网关暂不支持",
        )
    }

    /**
     * chat-completions：与普通 OpenAI 兼容站一样直连。
     *
     * 空 body / 非 completion 的 200 一律按失败处理：当成成功会让客户端「输出完成却什么都没有」。
     */
    private fun chatCompletions(
        key: String,
        catalogBaseUrl: String,
        model: String,
        openAiBody: String,
        streaming: Boolean,
    ): ChatCall {
        val url = "${endpointBase(catalogBaseUrl)}/chat/completions"
        val body = withModel(openAiBody, model)
        val conn = try {
            open(url, key, body)
        } catch (e: Exception) {
            return FailedChatCall(0, e.message ?: "连接 OpenCode Zen 失败")
        }
        val status = try {
            conn.responseCode
        } catch (e: Exception) {
            conn.disconnect()
            return FailedChatCall(0, e.message ?: "连接 OpenCode Zen 失败")
        }
        if (status !in 200..299) {
            val error = HttpSupport.readBody(conn)
            conn.disconnect()
            return FailedChatCall(status, error)
        }

        val contentType = conn.contentType.orEmpty()
        if (contentType.contains("event-stream", ignoreCase = true)) {
            if (streaming) return StreamingChatCall(status, conn.inputStream) { conn.disconnect() }
            val aggregated = try {
                OpenAiSseAggregator.aggregate(conn.inputStream, model)
            } finally {
                conn.disconnect()
            }
            if (OpenAiSseAggregator.isEmptyCompletion(aggregated)) {
                return emptyFailure(status, contentType, aggregated)
            }
            return AggregatedChatCall(status, aggregated)
        }

        val text = runCatching { conn.inputStream.use { HttpSupport.readLimited(it) } }.getOrDefault("")
        conn.disconnect()
        if (text.isBlank()) return emptyFailure(status, contentType, text)
        if (!isChatCompletion(text)) {
            return StreamFailureChatCall(
                status,
                UpstreamError(
                    ErrorKind.CLIENT,
                    "上游响应不符合 OpenAI 协议（HTTP $status，Content-Type: ${contentType.ifEmpty { "—" }}）：" +
                        text.trim().take(200),
                ),
            )
        }
        if (streaming) {
            return StreamingChatCall(status, OpenAiSseAggregator.completionAsSse(text).byteInputStream(Charsets.UTF_8))
        }
        return AggregatedChatCall(status, text)
    }

    /**
     * messages / responses：上游恒定按流式请求，翻译成 OpenAI SSE 后再交给网关。
     *
     * 客户端要非流式时在这里聚合（与 ChatGPT 订阅同一套做法），不给上游发 `stream:false`。
     */
    private fun translatedChat(
        key: String,
        protocol: ZenProtocol,
        catalogBaseUrl: String,
        model: String,
        openAiBody: String,
        streaming: Boolean,
    ): ChatCall {
        val base = endpointBase(catalogBaseUrl)
        val path = if (protocol == ZenProtocol.MESSAGES) "/messages" else "/responses"
        val upstreamBody = if (protocol == ZenProtocol.MESSAGES) {
            OpenAiAnthropic.toAnthropicRequest(openAiBody, model)
        } else {
            OpenAiResponses.toResponsesRequest(withModel(openAiBody, model), model)
        }
        val conn = try {
            open("$base$path", key, upstreamBody) { conn ->
                if (protocol == ZenProtocol.MESSAGES) {
                    // Anthropic 端点两种鉴权头都带：Zen 是自家网关，Bearer 与 x-api-key 都认，
                    // 少带一个反而可能被下游的协议适配层拒掉
                    conn.setRequestProperty("x-api-key", key)
                    conn.setRequestProperty("anthropic-version", OpenAiAnthropic.VERSION)
                }
            }
        } catch (e: Exception) {
            return FailedChatCall(0, e.message ?: "连接 OpenCode Zen 失败")
        }
        val status = try {
            conn.responseCode
        } catch (e: Exception) {
            conn.disconnect()
            return FailedChatCall(0, e.message ?: "连接 OpenCode Zen 失败")
        }
        if (status !in 200..299) {
            val error = HttpSupport.readBody(conn)
            conn.disconnect()
            return FailedChatCall(status, error)
        }

        val contentType = conn.contentType.orEmpty()
        // 200 但回的是 JSON：要么是错误信封，要么上游没按 SSE 说话。两种都不能当空流吞掉，
        // 否则客户端只看到「流结束、零内容」
        if (contentType.isNotEmpty() && !contentType.contains("event-stream", ignoreCase = true)) {
            val body = HttpSupport.readBody(conn)
            conn.disconnect()
            val message = messageOf(body).ifEmpty {
                "上游未按 SSE 返回（HTTP $status，Content-Type: $contentType）：${body.trim().take(200)}"
            }
            return StreamFailureChatCall(status, UpstreamError(ErrorKind.CLIENT, message))
        }

        val translator = translatorFor(protocol, model)
        val translated = LineTransformStream(conn.inputStream, translator.translate, translator.onFinish)
        if (streaming) {
            return StreamingChatCall(status, translated) {
                runCatching { translated.close() }
                conn.disconnect()
            }
        }
        val aggregated = try {
            translated.use { OpenAiSseAggregator.aggregate(it, model) }
        } catch (e: Exception) {
            return FailedChatCall(502, e.message ?: "聚合 OpenCode Zen 响应失败")
        } finally {
            conn.disconnect()
        }
        if (OpenAiSseAggregator.isEmptyCompletion(aggregated)) {
            return StreamFailureChatCall(
                status,
                UpstreamError(ErrorKind.CLIENT, "上游返回了空回复（HTTP $status）：模型没有给出正文、思维链或工具调用"),
            )
        }
        return AggregatedChatCall(status, aggregated)
    }

    /** 两种翻译器的签名对齐：都是逐行进、逐行出。 */
    private class Translator(
        val translate: (String) -> List<String>,
        val onFinish: () -> List<String>,
    )

    private fun translatorFor(protocol: ZenProtocol, model: String): Translator =
        if (protocol == ZenProtocol.MESSAGES) {
            val anthropic = OpenAiAnthropic.SseTranslator(newCompletionId(), model)
            Translator(anthropic::translate, anthropic::onFinish)
        } else {
            val responses = OpenAiResponses.SseTranslator(newCompletionId(), model)
            Translator(responses::translate, responses::onFinish)
        }

    // ------------------------------------------------------------------ 错误与凭证

    override fun classify(status: Int, body: String): UpstreamError {
        val message = messageOf(body).ifEmpty { "OpenCode Zen 返回 HTTP $status" + bodySnippet(body) }
        val kind = when {
            status == 401 -> ErrorKind.SESSION_DEAD
            status == 402 -> ErrorKind.QUOTA
            // 403 在 Zen 常见于「工作区把这个模型禁用了」这类模型级策略，不是 Key 失效；
            // 按 SESSION_DEAD 处理会把还能用的 Key 直接硬禁用
            status == 403 -> ErrorKind.CLIENT
            status == 404 -> ErrorKind.NOT_FOUND
            status == 429 -> ErrorKind.SOFT_RATE
            status in 500..599 -> ErrorKind.SERVER
            else -> ErrorKind.CLIENT
        }
        return UpstreamError(kind, message)
    }

    override fun importCredentials(raw: String): ProviderAccount? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val key = if (trimmed.startsWith("{")) {
            extractKeyFromJson(trimmed)
        } else {
            trimmed
        } ?: return null
        if (key.length < MIN_KEY_LENGTH) return null
        return ProviderAccount(
            providerId = ID,
            uid = uidOf(key),
            nickname = "Zen ${key.takeLast(4)}",
            secret = JsonObject().apply { addProperty("apiKey", key) }.toString(),
        )
    }

    private fun extractKeyFromJson(raw: String): String? {
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
        for (field in listOf("apiKey", "api_key", "key", "token")) {
            obj.stringOrNull(field)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    /** 凭证既可存成 `{"apiKey":"…"}`（导入写入的形状），也容忍裸 Key（手工塞数据目录的老格式）。 */
    private fun parseKey(account: ProviderAccount): String? {
        val secret = account.secret.trim()
        if (secret.isEmpty()) return null
        if (!secret.startsWith("{")) return secret
        return extractKeyFromJson(secret)
    }

    private fun uidOf(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return KEY_PREFIX + digest.joinToString("") { "%02x".format(it) }.take(12)
    }

    // ------------------------------------------------------------------ 内部辅助

    /**
     * 协议段的实际根地址：优先用目录里给的 `base_url`，目录没给时退回 Zen 的公开网关
     * （`/zen/v1`，与官方文档列出的端点一致）。
     */
    private fun endpointBase(catalogBaseUrl: String): String {
        val raw = catalogBaseUrl.trim().takeIf { it.isNotEmpty() } ?: "$DEFAULT_ORIGIN/zen/v1"
        return endpointRewrite(raw.trimEnd('/'))
    }

    private fun open(
        url: String,
        key: String,
        body: String,
        extraHeaders: (HttpURLConnection) -> Unit = {},
    ): HttpURLConnection = HttpSupport.openWithHeaders(
        url = url,
        method = "POST",
        connectTimeoutMs = CONNECT_TIMEOUT_MS,
        readTimeoutMs = READ_TIMEOUT_MS,
        body = body,
    ) { conn ->
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "text/event-stream, application/json")
        if (key.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $key")
        extraHeaders(conn)
    }

    private fun withModel(body: String, model: String): String {
        val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return body
        obj.addProperty("model", model)
        return obj.toString()
    }

    private fun unsupportedMessage(model: String, apis: List<String>): String {
        val offered = apis.ifEmpty { listOf("未知协议") }.joinToString(" / ")
        return "模型 $model 在 OpenCode Zen 只提供 $offered 协议；网关目前支持 ${ZenProtocol.SUPPORTED_WIRES}，" +
            "请改用这些协议的模型（或在 Zen 里换一个模型）"
    }

    private fun emptyFailure(status: Int, contentType: String, raw: String): ChatCall = StreamFailureChatCall(
        status,
        UpstreamError(
            ErrorKind.CLIENT,
            "上游返回了空响应（HTTP $status，Content-Type: ${contentType.ifEmpty { "—" }}" +
                if (raw.isBlank()) "）" else "，片段：${raw.trim().take(120)}）",
        ),
    )

    private fun isChatCompletion(body: String): Boolean {
        val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return false
        return obj.get("choices")?.isJsonArray == true
    }

    private fun messageOf(body: String): String {
        if (body.isEmpty()) return ""
        val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return ""
        val error = obj.get("error")
        if (error != null) {
            if (error.isJsonPrimitive) return error.asString
            error.asObjectOrNull()?.stringOrNull("message")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        for (field in listOf("message", "detail", "msg")) {
            obj.stringOrNull(field)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    companion object {
        const val ID = "opencode-zen"
        const val DISPLAY_NAME = "OpenCode Zen"

        /** Zen 的公开网关根地址；目录、目录缺失时各协议的兜底地址都以它为准。 */
        const val DEFAULT_ORIGIN = "https://opencode.ai"

        const val CATALOG_URL = "$DEFAULT_ORIGIN/zen/v1/models"

        /** 目录不可用时的默认模型（Zen 的免费旗舰；目录正常时优先用目录首项）。 */
        const val DEFAULT_MODEL = "big-pickle"

        private const val KEY_PREFIX = "zen-"
        private const val MIN_KEY_LENGTH = 8
        private const val MODEL_CACHE_TTL_MS = 30 * 60 * 1000L
        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val READ_TIMEOUT_MS = 300_000
        private const val CATALOG_READ_TIMEOUT_MS = 20_000
    }
}
