package dev.aigw.core.provider.opencodezen

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.util.arrayOrNull
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.boolOrNull
import dev.aigw.core.util.longOrNull
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull

/**
 * OpenCode Zen（`opencode.ai/zen`）对外的协议段。
 *
 * 与普通 OpenAI 兼容中转站最大的不同：Zen 的模型目录里**每个模型各带一段可用协议**
 * （`api.chat-completions` / `api.messages` / `api.responses` / `api.generate-content`），
 * 同一个 Key 打不同模型要走不同协议，不能按站点统一。
 */
enum class ZenProtocol(val wire: String, val supported: Boolean) {
    /** OpenAI Chat Completions，网关可原样透传。 */
    CHAT_COMPLETIONS("chat-completions", true),

    /** Anthropic Messages（Claude 系列、部分 Qwen），由 `OpenAiAnthropic` 双向翻译。 */
    MESSAGES("messages", true),

    /** OpenAI Responses（GPT / Grok / Muse），由 `OpenAiResponses` 双向翻译。 */
    RESPONSES("responses", true),

    /**
     * Google 原生 `generate-content`（Gemini 系列）。
     *
     * 网关目前没有这条链路的可用翻译（现有 `OpenAiGemini` 得到的结束帧依赖 Antigravity 的
     * envelope，直接套到 Zen 上会在流尾判不出结束），所以**只登记、不承接**：
     * 目录里照实标出协议，请求时明确报「不支持」，不静默改道到别的协议去撞 404。
     */
    GEMINI("generate-content", false);

    companion object {
        fun of(wire: String?): ZenProtocol? = entries.firstOrNull { it.wire == wire }

        /** 选路优先级：按网关能承接、语义最贴近 OpenAI Chat 的顺序排。 */
        val ORDER = listOf(CHAT_COMPLETIONS, MESSAGES, RESPONSES, GEMINI)

        /** 支持的协议清单，供报错文案使用。 */
        val SUPPORTED_WIRES: String = entries.filter { it.supported }.joinToString(" / ") { it.wire }
    }
}

/**
 * Zen 目录里的一个模型。
 *
 * [protocol] 为 null 表示该条目只有判定/交互类协议（`systemone` / `interactions`），
 * 根本不是对话模型；[ZenProtocol.GEMINI] 表示是对话模型但网关接不了。
 */
data class ZenModel(
    val id: String,
    val name: String,
    val protocol: ZenProtocol?,
    /** 该协议在目录里给出的绝对地址；空串表示目录没给，由 provider 走默认地址。 */
    val baseUrl: String,
    val contextWindow: Long,
    /** 目录里出现的全部协议名，报错与界面展示用。 */
    val apis: List<String>,
    val supportsTools: Boolean,
    val inputModalities: List<String>,
)

/**
 * `GET https://opencode.ai/zen/v1/models` 的解析。
 *
 * 目录本身不需要 Key（公开可读），所以「还没添加账号也能看到有哪些模型」这件事天然成立；
 * 只在真正发起对话时才要求 Key。
 */
object ZenCatalog {

    fun parse(raw: String): List<ZenModel> {
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptyList()
        val data = root.arrayOrNull("data") ?: return emptyList()
        val models = ArrayList<ZenModel>()
        for (element in data) {
            val obj = element.asObjectOrNull() ?: continue
            val id = obj.stringOrNull("id")?.trim().orEmpty()
            if (id.isEmpty()) continue
            // `type: "decision"`（Jev / SystemOne）是判定模型，不产出对话内容
            val type = obj.stringOrNull("type").orEmpty()
            if (type.isNotEmpty() && type != "chat") continue

            val api = obj.objOrNull("api") ?: JsonObject()
            val apis = api.keySet().toList()
            val protocol = pickProtocol(obj.stringOrNull("recommended_api"), apis) ?: continue

            models += ZenModel(
                id = id,
                name = obj.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: id,
                protocol = protocol,
                baseUrl = api.objOrNull(protocol.wire)?.stringOrNull("base_url").orEmpty(),
                contextWindow = obj.objOrNull("limit")?.longOrNull("context") ?: 0L,
                apis = apis,
                supportsTools = obj.objOrNull("capabilities")?.objOrNull("tools")?.boolOrNull("supported") == true,
                inputModalities = obj.objOrNull("modalities")?.arrayOrNull("input")
                    ?.mapNotNull { part -> part.takeIf { it.isJsonPrimitive }?.asString }
                    .orEmpty(),
            )
        }
        return models
    }

    /**
     * 选协议：优先用目录推荐的（`recommended_api`）。
     *
     * 推荐项网关接不了、但它同时还有能承接的协议时，**退让到可承接的那个**——
     * 宁可走兼容协议把模型跑起来，也不要因为「推荐项恰好是接不了的那个」就把模型判死。
     * 一条能承接的都没有时保留原始协议，好让调用方报出「只提供 X 协议」而不是含糊的 404。
     *
     * 返回 null = 这个模型一个网关认识的对话协议都没有（判定模型 / 纯 interactions）。
     */
    private fun pickProtocol(recommended: String?, apis: List<String>): ZenProtocol? {
        val available = ZenProtocol.ORDER.filter { it.wire in apis }
        if (available.isEmpty()) return null
        val preferred = ZenProtocol.of(recommended)
        if (preferred != null && preferred.supported && preferred in available) return preferred
        return available.firstOrNull { it.supported } ?: available.first()
    }
}
