package dev.aigw.core.provider.today

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.CreditInfo
import dev.aigw.core.provider.CreditUnit
import dev.aigw.core.provider.QuotaPack
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToLong

/** Today AI 协议纯函数工具集。 */
object TodayPure {

    private val GSON = Gson()
    private val ANSWER_PART_TYPES = setOf("turn", "text", "markdown")
    private val JWT_REGEX = Regex("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$")
    private val OPTION_ID_REGEX = Regex("^(mode|model|custom)\\.[a-zA-Z0-9._-]+$")

    data class MessageText(val answer: String, val thinking: String)
    data class TextDelta(val text: String, val total: String)
    data class ImageAttachment(val mimeType: String, val base64: String)

    /** 去掉 optionId 分组前缀：model.glm-5.4 → glm-5.4。 */
    fun slugOfOption(optionId: String): String {
        val s = optionId.trim()
        if (s.isEmpty()) return ""
        val dot = s.indexOf('.')
        return if (dot > 0) s.substring(dot + 1) else s
    }

    /** 基于种子生成确定性 web_uuid 设备标识。 */
    fun deviceIdFor(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        val h = digest.joinToString("") { "%02x".format(it) }
        val uuid = "${h.substring(0, 8)}-${h.substring(8, 12)}-4${h.substring(13, 16)}-a${h.substring(17, 20)}-${h.substring(20, 32)}"
        return "web_$uuid"
    }

    /** 解析 JWT 的 exp（毫秒）。 */
    fun jwtExpiryMs(token: String): Long? {
        val bits = token.trim().split('.')
        if (bits.size < 2) return null
        return runCatching {
            val padded = bits[1].replace('-', '+').replace('_', '/')
            val decoded = String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
            val exp = JsonParser.parseString(decoded).asJsonObject.get("exp")
            if (exp != null && exp.isJsonPrimitive) exp.asLong * 1000L else null
        }.getOrNull()
    }

    fun isJwt(raw: String): Boolean = JWT_REGEX.matches(raw.trim())

    /** 规范化粘贴的 Cookie 字符串（支持 Cookie: 前缀、多行、__Secure-better-auth.session_token）。 */
    fun normalizeCookieInput(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        s = s.replace(Regex("^\\s*cookie\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("[\\r\\n]+"), "; ")
        return s.split(';')
            .map { it.trim() }
            .filter { it.contains('=') }
            .joinToString("; ")
    }

    /** Set-Cookie 列表合并为 Cookie 请求头。 */
    fun cookieFromSetCookies(list: List<String>): String {
        val jar = LinkedHashMap<String, String>()
        for (raw in list) {
            val first = raw.substringBefore(';')
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            val value = first.substring(eq + 1).trim()
            if (name.isEmpty() || name.equals("max-age", ignoreCase = true)) continue
            if (value.isEmpty() || value == "deleted") {
                jar.remove(name)
            } else {
                jar[name] = value
            }
        }
        return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun normalizePhone(raw: String, ccode: String = "86"): String {
        val s = raw.trim().replace(Regex("[\\s-]"), "")
        if (s.isEmpty()) return ""
        if (s.startsWith("+")) return if (Regex("^\\+\\d{6,15}$").matches(s)) s else ""
        val cleanCode = ccode.trim().filter(Char::isDigit)
        if (cleanCode.isNotEmpty() && !s.startsWith(cleanCode)) {
            val combined = "+$cleanCode$s"
            if (Regex("^\\+\\d{6,15}$").matches(combined)) return combined
        }
        if (Regex("^1[3-9]\\d{9}$").matches(s)) return "+86$s"
        if (Regex("^86\\d{11}$").matches(s)) return "+$s"
        return if (Regex("^\\d{6,15}$").matches(s)) "+$s" else ""
    }

    fun normalizeEmail(raw: String): String {
        val s = raw.trim().lowercase()
        return if (Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(s)) s else ""
    }

    private fun contentToText(content: JsonElement?): String {
        if (content == null || content.isJsonNull) return ""
        if (content.isJsonPrimitive) return content.asString
        if (!content.isJsonArray) return ""
        val sb = StringBuilder()
        for (piece in content.asJsonArray) {
            if (piece.isJsonPrimitive) {
                sb.append(piece.asString)
            } else if (piece.isJsonObject) {
                val obj = piece.asJsonObject
                if (obj.str("type") == "text") sb.append(obj.str("text"))
            }
        }
        return sb.toString()
    }

    fun systemPromptFromMessages(messages: JsonArray): String {
        val parts = ArrayList<String>()
        for (el in messages) {
            if (!el.isJsonObject) continue
            val m = el.asJsonObject
            val role = m.str("role")
            if (role != "system" && role != "developer") continue
            val t = contentToText(m.get("content")).trim()
            if (t.isNotEmpty()) parts.add(t)
        }
        return parts.joinToString("\n\n").trim()
    }

    fun promptFromMessages(
        messages: JsonArray,
        maxBytes: Int = TodayConstants.PROMPT_MAX_BYTES,
        includeSystem: Boolean = false,
    ): String {
        var picked = ""
        for (i in messages.size() - 1 downTo 0) {
            val el = messages[i]
            if (!el.isJsonObject) continue
            val m = el.asJsonObject
            if (m.str("role") != "user") continue
            val t = contentToText(m.get("content")).trim()
            if (t.isNotEmpty()) {
                picked = t
                break
            }
        }
        if (picked.isEmpty()) {
            val flat = ArrayList<String>()
            for (el in messages) {
                if (!el.isJsonObject) continue
                val m = el.asJsonObject
                val role = m.str("role").ifEmpty { "user" }
                val t = contentToText(m.get("content")).trim()
                if (t.isNotEmpty()) flat.add("$role: $t")
            }
            picked = flat.joinToString("\n\n").trim()
        } else if (includeSystem) {
            val sys = systemPromptFromMessages(messages)
            if (sys.isNotEmpty()) picked = "$sys\n\n$picked"
        }
        return truncateByEscapedBytes(picked, maxBytes)
    }

    /** 仅提取 `data:image/...;base64` 附件（杜绝 SSRF）。 */
    fun attachmentsOfLastUser(messages: JsonArray, max: Int = 4): List<ImageAttachment> {
        var content: JsonElement? = null
        for (i in messages.size() - 1 downTo 0) {
            val el = messages[i]
            if (el.isJsonObject && el.asJsonObject.str("role") == "user") {
                content = el.asJsonObject.get("content")
                break
            }
        }
        if (content == null || !content.isJsonArray) return emptyList()
        val out = ArrayList<ImageAttachment>()
        for (piece in content.asJsonArray) {
            if (out.size >= max) break
            if (!piece.isJsonObject) continue
            val obj = piece.asJsonObject
            if (obj.str("type") != "image_url") continue
            val imgUrlEl = obj.get("image_url") ?: continue
            val url = when {
                imgUrlEl.isJsonPrimitive -> imgUrlEl.asString
                imgUrlEl.isJsonObject -> imgUrlEl.asJsonObject.str("url")
                else -> ""
            }
            if (!url.startsWith("data:")) continue
            val comma = url.indexOf(',')
            if (comma < 0) continue
            val header = url.substring(5, comma)
            if (!header.contains("base64")) continue
            val mimeType = header.substringBefore(';').trim().lowercase()
            if (!mimeType.startsWith("image/")) continue
            out.add(ImageAttachment(mimeType, url.substring(comma + 1)))
        }
        return out
    }

    fun extensionOf(mimeType: String): String {
        val m = mimeType.lowercase()
        return when {
            m.contains("png") -> "png"
            m.contains("jpeg") || m.contains("jpg") -> "jpg"
            m.contains("webp") -> "webp"
            m.contains("gif") -> "gif"
            else -> "png"
        }
    }

    fun escapedBytes(text: String): Int {
        var n = 0
        var i = 0
        while (i < text.length) {
            val c = text[i].code
            when {
                c < 0x20 -> n += if (c == 0x0a || c == 0x09) 2 else 6
                c == 0x22 || c == 0x5c -> n += 2
                c < 0x80 -> n += 1
                c < 0x800 -> n += 2
                c in 0xd800..0xdbff -> {
                    val next = if (i + 1 < text.length) text[i + 1].code else 0
                    if (next in 0xdc00..0xdfff) {
                        n += 4
                        i++
                    } else {
                        n += 6
                    }
                }
                c in 0xdc00..0xdfff -> n += 6
                else -> n += 3
            }
            i++
        }
        return n
    }

    fun truncateByEscapedBytes(text: String, maxBytes: Int): String {
        val limit = if (maxBytes > 0) maxBytes else TodayConstants.PROMPT_MAX_BYTES
        if (escapedBytes(text) <= limit) return text
        val reserve = min(200, floor(limit * 0.2).toInt())
        val headBudget = floor((limit - reserve) * 0.6).toInt()
        val tailBudget = limit - reserve - headBudget
        val headEnd = cutForward(text, headBudget)
        val tailStart = cutBackward(text, tailBudget)
        val omitted = text.length - (headEnd + (text.length - tailStart))
        if (omitted <= 0) return text
        return "${text.substring(0, headEnd)}\n\n…（上下文过长，中间 $omitted 字符已省略）…\n\n${text.substring(tailStart)}"
    }

    private fun cutForward(s: String, budget: Int): Int {
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val c = s[i].code
            var step = 1
            val w = when {
                c in 0xd800..0xdbff && i + 1 < s.length && s[i + 1].code in 0xdc00..0xdfff -> {
                    step = 2
                    4
                }
                c < 0x20 -> if (c == 0x0a || c == 0x09) 2 else 6
                c == 0x22 || c == 0x5c -> 2
                c < 0x80 -> 1
                c < 0x800 -> 2
                c < 0xdc00 || c >= 0xe000 -> 3
                else -> 6
            }
            if (bytes + w > budget) break
            bytes += w
            i += step
        }
        return i
    }

    private fun cutBackward(s: String, budget: Int): Int {
        var bytes = 0
        var i = s.length
        while (i > 0) {
            var start = i - 1
            if (s[start].code in 0xdc00..0xdfff && start > 0 && s[start - 1].code in 0xd800..0xdbff) {
                start--
            }
            val cp = s.codePointAt(start)
            val w = when {
                cp < 0x20 -> if (cp == 0x0a || cp == 0x09) 2 else 6
                cp == 0x22 || cp == 0x5c -> 2
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> if (cp >= 0xd800) 6 else 3
                else -> 4
            }
            if (bytes + w > budget) break
            bytes += w
            i = start
        }
        return i
    }

    fun bodyForPrompt(prompt: String, files: List<JsonObject> = emptyList()): JsonObject {
        val parts = JsonArray()
        for (file in files) {
            parts.add(
                JsonObject().apply {
                    addProperty("id", UUID.randomUUID().toString())
                    addProperty("type", "file")
                    add("file", file)
                },
            )
        }
        parts.add(
            JsonObject().apply {
                addProperty("id", UUID.randomUUID().toString())
                addProperty("type", "text")
                addProperty("text", prompt)
            },
        )
        return JsonObject().apply { add("parts", parts) }
    }

    fun textOfMessage(message: JsonObject?): MessageText {
        if (message == null) return MessageText("", "")
        val parts = message.getAsJsonObject("body")?.getAsJsonArray("parts") ?: return MessageText("", "")
        val answer = StringBuilder()
        val thinking = StringBuilder()
        for (el in parts) {
            if (!el.isJsonObject) continue
            val part = el.asJsonObject
            val content = part.getAsJsonObject("content") ?: continue
            val chunk = textOfField(content.get("text"))
            if (chunk.isEmpty()) continue
            if (content.str("presentation") == "thinking") {
                thinking.append(chunk)
            } else if (part.str("messageType") in ANSWER_PART_TYPES) {
                answer.append(chunk)
            }
        }
        return MessageText(answer.toString(), thinking.toString())
    }

    private fun textOfField(el: JsonElement?): String {
        if (el == null || el.isJsonNull) return ""
        if (el.isJsonPrimitive) return el.asString
        if (!el.isJsonArray) return ""
        val sb = StringBuilder()
        for (item in el.asJsonArray) {
            if (item.isJsonPrimitive) sb.append(item.asString)
        }
        return sb.toString()
    }

    fun deltaOf(previous: String, next: String): TextDelta {
        if (next.length >= previous.length && next.startsWith(previous)) {
            return TextDelta(next.substring(previous.length), next)
        }
        if (next.length > previous.length) {
            return TextDelta(next.substring(previous.length), next)
        }
        return TextDelta("", previous)
    }

    fun isReplyTo(message: JsonObject?, clientMessageId: String): Boolean {
        if (message == null || clientMessageId.isEmpty()) return false
        if (message.str("role") != "assistant") return false
        if (message.str("originClientMessageId") == clientMessageId) return true
        val many = message.getAsJsonArray("originClientMessageIds") ?: return false
        return many.any { it.isJsonPrimitive && it.asString == clientMessageId }
    }

    fun isMessageDone(message: JsonObject?): Boolean {
        if (message == null) return false
        if (message.bool("isFinal")) return true
        val state = message.str("state")
        return state == "completed" || state == "interrupted"
    }

    fun isMessageFailed(message: JsonObject?): Boolean {
        val state = message?.str("state")?.lowercase().orEmpty()
        return state == "failed" || state == "error"
    }

    fun messageFailureReason(message: JsonObject?): String {
        if (message == null) return "Today 服务端返回失败状态"
        val err = message.get("error")
        val detail = when {
            err != null && err.isJsonPrimitive -> err.asString
            err != null && err.isJsonObject -> err.asJsonObject.str("message")
            else -> message.str("failureReason")
        }.trim()
        return detail.ifEmpty { "Today 服务端返回失败状态" }
    }

    /** 解析 v2 /v1/model-services/catalog + selection + custom-models/configs。 */
    fun optionsFromModelServices(
        catalogPayload: JsonObject?,
        selectionPayload: JsonObject? = null,
        customConfigs: List<JsonObject> = emptyList(),
    ): TodayCatalogResult? {
        val catalog = catalogPayload?.unwrapData() ?: return null
        val selData = selectionPayload?.unwrapData()
        var selected = selData?.getAsJsonObject("selection")?.str("optionId").orEmpty()

        val options = ArrayList<TodayModelOption>()
        val seenIds = HashSet<String>()
        val seenOptionIds = HashSet<String>()

        val officialItems = catalog.getAsJsonObject("official")?.getAsJsonArray("items")
        if (officialItems != null) {
            for (el in officialItems) {
                if (!el.isJsonObject) continue
                val item = el.asJsonObject
                val optionId = item.str("optionId").ifEmpty { item.str("id") }
                if (optionId.isEmpty() || !seenOptionIds.add(optionId)) continue
                val id = slugOfOption(optionId)
                if (id.isEmpty() || !seenIds.add(id)) continue

                val title = item.str("name").ifEmpty {
                    item.getAsJsonObject("display")?.str("title").orEmpty()
                }
                val tags = item.getAsJsonArray("tags")?.mapNotNull { t ->
                    t.takeIf { it.isJsonObject }?.asJsonObject?.str("text")?.takeIf { it.isNotEmpty() }
                }.orEmpty()
                val subtitle = tags.joinToString(" · ")
                val name = when {
                    title.isNotEmpty() && subtitle.isNotEmpty() -> "$title（$subtitle）"
                    title.isNotEmpty() -> title
                    else -> id
                }
                options.add(
                    TodayModelOption(
                        id = id,
                        optionId = optionId,
                        providerId = "",
                        source = "model-services",
                        name = name,
                        disabled = item.bool("disabled"),
                    ),
                )
            }
        }

        for (cfg in customConfigs) {
            val provObj = cfg.getAsJsonObject("provider")
            val providerId = provObj?.str("providerId").orEmpty()
            val providerName = provObj?.str("name").orEmpty()
            val models = cfg.getAsJsonArray("models") ?: continue
            for (el in models) {
                if (!el.isJsonObject) continue
                val m = el.asJsonObject
                val optionId = m.str("optionId")
                if (optionId.isEmpty() || !seenOptionIds.add(optionId)) continue
                val modelId = m.str("modelId")
                var id = modelId.ifEmpty { slugOfOption(optionId) }
                if (id.isEmpty()) continue
                if (!seenIds.add(id)) {
                    id = slugOfOption(optionId)
                    if (id.isEmpty() || !seenIds.add(id)) continue
                }
                val title = m.str("name").ifEmpty { modelId.ifEmpty { id } }
                if (m.bool("isSelected") && selected.isEmpty()) selected = optionId
                val name = if (providerName.isNotEmpty()) "$title（$providerName）" else title
                options.add(
                    TodayModelOption(
                        id = id,
                        optionId = optionId,
                        providerId = providerId,
                        source = "model-services",
                        name = name,
                        disabled = false,
                    ),
                )
            }
        }

        if (options.isEmpty()) return null
        if (selected.isEmpty()) {
            selected = options.firstOrNull { !it.disabled }?.optionId.orEmpty()
        }
        return TodayCatalogResult("model-services", selected, options)
    }

    /** 回退解析 v1 /v1/pricing/status 的 modelOptions。 */
    fun optionsFromStatus(payload: JsonObject?): TodayCatalogResult? {
        val data = payload?.unwrapData() ?: return null
        val opts = data.getAsJsonObject("status")?.getAsJsonObject("modelOptions")
            ?: data.getAsJsonObject("modelOptions")
            ?: return null
        val selected = opts.str("selectedOptionId")
        val options = ArrayList<TodayModelOption>()
        val rawOpts = opts.getAsJsonArray("options")
        if (rawOpts != null) {
            for (el in rawOpts) {
                if (!el.isJsonObject) continue
                val o = el.asJsonObject
                val optionId = o.str("id")
                val id = slugOfOption(optionId)
                if (optionId.isEmpty() || id.isEmpty()) continue
                val display = o.getAsJsonObject("display")
                val title = display?.str("title").orEmpty()
                val subtitle = display?.str("subtitle").orEmpty()
                val name = when {
                    title.isNotEmpty() && subtitle.isNotEmpty() -> "$title（$subtitle）"
                    title.isNotEmpty() -> title
                    else -> id
                }
                options.add(
                    TodayModelOption(
                        id = id,
                        optionId = optionId,
                        source = "pricing",
                        name = name,
                        disabled = o.bool("disabled"),
                    ),
                )
            }
        }
        if (options.isEmpty() && selected.isNotEmpty()) {
            val id = slugOfOption(selected)
            if (id.isNotEmpty()) {
                val title = opts.getAsJsonObject("display")?.str("title").orEmpty()
                val name = if (title.isNotEmpty() && !title.equals("model", ignoreCase = true)) {
                    "$title ($id)"
                } else {
                    id
                }
                options.add(TodayModelOption(id = id, optionId = selected, source = "pricing", name = name))
            }
        }
        if (options.isEmpty()) return null
        return TodayCatalogResult("pricing", selected, options)
    }

    fun isExplicitOptionId(raw: String): Boolean = OPTION_ID_REGEX.matches(raw.trim())

    fun quotaPacksFromPricingStatus(status: JsonObject?): List<QuotaPack> {
        if (status == null) return emptyList()
        val usage = status.getAsJsonObject("usage") ?: return emptyList()
        val packs = ArrayList<QuotaPack>()
        val progress = usage.doubleOrNull("progress")
        if (progress != null) {
            val used = progress.coerceIn(0.0, 100.0).roundToLong()
            val title = usage.str("title").ifEmpty { "总用量" }
            val planTitle = status.getAsJsonObject("display")?.str("title")
                ?.ifEmpty { status.str("plan") }.orEmpty()
            packs.add(
                QuotaPack(
                    name = title,
                    group = planTitle,
                    limit = 100L,
                    used = used,
                    remain = (100L - used).coerceAtLeast(0L),
                ),
            )
        }
        val items = usage.getAsJsonObject("breakdown")?.getAsJsonArray("items")
            ?: usage.getAsJsonArray("items")
        if (items != null) {
            for (el in items) {
                if (!el.isJsonObject) continue
                val item = el.asJsonObject
                val usedPct = item.doubleOrNull("usedPercent") ?: continue
                val used = usedPct.coerceIn(0.0, 100.0).roundToLong()
                val name = item.getAsJsonObject("display")?.str("title")
                    ?.ifEmpty { item.str("key") }.orEmpty().ifEmpty { "额度" }
                packs.add(
                    QuotaPack(
                        name = name,
                        limit = 100L,
                        used = used,
                        remain = (100L - used).coerceAtLeast(0L),
                    ),
                )
            }
        }
        return packs
    }

    fun creditInfoFromPricingStatus(status: JsonObject?): CreditInfo? {
        if (status == null) return null
        val usage = status.getAsJsonObject("usage") ?: return null
        val progress = usage.doubleOrNull("progress") ?: usage.doubleOrNull("usedPercent") ?: return null
        val used = progress.coerceIn(0.0, 100.0).roundToLong()
        val remain = (100L - used).coerceAtLeast(0L)
        return CreditInfo(
            balance = remain,
            known = true,
            detail = "已用 $used%",
            unit = CreditUnit.PERCENT,
        )
    }

    fun chunkFrame(
        id: String,
        model: String,
        created: Long,
        textDelta: String? = null,
        reasoningDelta: String? = null,
        role: String? = null,
        finishReason: String? = null,
    ): String {
        val delta = JsonObject()
        if (role != null) delta.addProperty("role", role)
        if (textDelta != null) delta.addProperty("content", textDelta)
        if (reasoningDelta != null) delta.addProperty("reasoning_content", reasoningDelta)
        val choice = JsonObject().apply {
            addProperty("index", 0)
            add("delta", delta)
            if (finishReason != null) addProperty("finish_reason", finishReason)
            else add("finish_reason", com.google.gson.JsonNull.INSTANCE)
        }
        val frame = JsonObject().apply {
            addProperty("id", id)
            addProperty("object", "chat.completion.chunk")
            addProperty("created", created)
            addProperty("model", model)
            add("choices", JsonArray().apply { add(choice) })
        }
        return "data: ${GSON.toJson(frame)}\n\n"
    }

    fun completionFrame(
        id: String,
        model: String,
        created: Long,
        text: String,
        reasoning: String = "",
        promptText: String = "",
    ): String {
        val message = JsonObject().apply {
            addProperty("role", "assistant")
            addProperty("content", text)
            if (reasoning.isNotEmpty()) addProperty("reasoning_content", reasoning)
        }
        val choice = JsonObject().apply {
            addProperty("index", 0)
            add("message", message)
            addProperty("finish_reason", "stop")
        }
        val promptTokens = estimateTokens(promptText)
        val completionTokens = estimateTokens(text + reasoning)
        val usage = JsonObject().apply {
            addProperty("prompt_tokens", promptTokens)
            addProperty("completion_tokens", completionTokens)
            addProperty("total_tokens", promptTokens + completionTokens)
        }
        val frame = JsonObject().apply {
            addProperty("id", id)
            addProperty("object", "chat.completion")
            addProperty("created", created)
            addProperty("model", model)
            add("choices", JsonArray().apply { add(choice) })
            add("usage", usage)
        }
        return GSON.toJson(frame)
    }

    fun estimateTokens(text: String): Int {
        var cjk = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp > 0x2e80) cjk++
            i += Character.charCount(cp)
        }
        val rest = text.length - cjk
        return ceil(cjk / 1.6 + rest / 4.0).toInt()
    }

    internal fun JsonObject.unwrapData(): JsonObject =
        get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: this

    internal fun JsonObject.str(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

    internal fun JsonObject.bool(key: String): Boolean =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true

    internal fun JsonObject.doubleOrNull(key: String): Double? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
}
