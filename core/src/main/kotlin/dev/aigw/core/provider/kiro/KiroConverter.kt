package dev.aigw.core.provider.kiro

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.util.arrayOrNull
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.longOrNull
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * 将 OpenAI `/v1/chat/completions` 请求体转换为 Kiro `/generateAssistantResponse` 载荷。
 */
internal object KiroConverter {

    private const val PROCEED_TEXT = "Please proceed with the task."
    private const val NO_RESULT_TEXT = "Tool use was interrupted and did not produce a result."
    private const val SYSTEM_ACK = "I will follow these instructions."
    private const val RESULT_LIMIT = 250_000
    private val VALID_TOOL_ID = Regex("^[a-zA-Z0-9_.:-]{1,64}$")
    private val VALID_TOOL_NAME = Regex("^[a-zA-Z0-9_-]{1,64}$")
    private val THINK_BUDGETS = mapOf(
        "low" to 10_000,
        "medium" to 20_000,
        "high" to 30_000,
        "xhigh" to 50_000,
        "max" to 50_000,
    )

    data class ConvertedRequest(
        val body: String,
        val model: String,
        val toolNameRestore: Map<String, String>,
        val thinkingEnabled: Boolean,
    )

    data class NativeThinkingSpec(
        val path: String,
        val levels: List<String>,
        val adaptive: Boolean,
    )

    fun convert(
        openAiBody: String,
        resolvedModel: String,
        profileArn: String,
        nativeSpec: NativeThinkingSpec? = null,
    ): ConvertedRequest {
        val req = runCatching { JsonParser.parseString(openAiBody).asJsonObject }.getOrNull() ?: JsonObject()
        val messages = req.arrayOrNull("messages") ?: JsonArray()
        val toolNameRestore = LinkedHashMap<String, String>()

        val systemParts = mutableListOf<String>()
        val entries = mutableListOf<JsonObject>()

        for (el in messages) {
            val msg = el.asObjectOrNull() ?: continue
            val role = msg.stringOrNull("role")?.lowercase(Locale.US).orEmpty()
            when (role) {
                "system", "developer" -> {
                    val text = extractText(msg.get("content"))
                    if (text.isNotBlank()) systemParts += text
                }
                "assistant" -> {
                    val contentText = extractText(msg.get("content"))
                    val toolUses = extractAssistantToolUses(msg, toolNameRestore)
                    if (contentText.isBlank() && toolUses.isEmpty()) continue
                    val prev = entries.lastOrNull()?.objOrNull("assistantResponseMessage")
                    if (prev != null) {
                        prev.addProperty("content", joinNonEmpty(prev.stringOrNull("content").orEmpty(), contentText))
                        if (toolUses.isNotEmpty()) {
                            val arr = prev.arrayOrNull("toolUses") ?: JsonArray().also { prev.add("toolUses", it) }
                            toolUses.forEach { arr.add(it) }
                        }
                    } else {
                        val assistantObj = JsonObject().apply {
                            addProperty("content", contentText)
                            if (toolUses.isNotEmpty()) {
                                add("toolUses", JsonArray().apply { toolUses.forEach { add(it) } })
                            }
                        }
                        entries += JsonObject().apply { add("assistantResponseMessage", assistantObj) }
                    }
                }
                "tool" -> {
                    val toolCallId = safeToolId(msg.stringOrNull("tool_call_id").orEmpty())
                    var resultText = extractText(msg.get("content"))
                    if (resultText.length > RESULT_LIMIT) {
                        resultText = resultText.substring(0, RESULT_LIMIT) + "\n… (cut)"
                    }
                    if (resultText.isBlank()) resultText = "(no output)"
                    val resultObj = JsonObject().apply {
                        addProperty("toolUseId", toolCallId)
                        addProperty("status", "success")
                        add("content", JsonArray().apply {
                            add(JsonObject().apply { addProperty("text", resultText) })
                        })
                    }
                    appendUserTurn(entries, resolvedModel, "", emptyList(), listOf(resultObj))
                }
                else -> {
                    val images = mutableListOf<JsonObject>()
                    val text = extractUserTextAndImages(msg.get("content"), images)
                    appendUserTurn(entries, resolvedModel, text, images, emptyList())
                }
            }
        }

        // 确保对话以 userInputMessage 开头
        while (entries.isNotEmpty()) {
            val u = entries.first().objOrNull("userInputMessage")
            if (u != null) {
                val hasContent = !u.stringOrNull("content").isNullOrBlank()
                val hasImages = (u.arrayOrNull("images")?.size() ?: 0) > 0
                if (!hasContent && !hasImages && u.has("userInputMessageContext")) {
                    entries.removeAt(0)
                    continue
                }
                u.remove("userInputMessageContext")
                break
            }
            entries.removeAt(0)
        }
        if (entries.lastOrNull()?.has("userInputMessage") != true) {
            entries += JsonObject().apply {
                add("userInputMessage", newUserMessage(resolvedModel, PROCEED_TEXT))
            }
        }

        // 对齐每个 userInputMessage 与前一条 assistantResponseMessage 的 toolUses / toolResults
        for (i in entries.indices) {
            val u = entries[i].objOrNull("userInputMessage") ?: continue
            val prevCalls = if (i > 0) {
                entries[i - 1].objOrNull("assistantResponseMessage")?.arrayOrNull("toolUses")
            } else {
                null
            }
            val callIds = prevCalls?.mapNotNull { it.asObjectOrNull()?.stringOrNull("toolUseId") }.orEmpty()
            val rawResults = u.objOrNull("userInputMessageContext")?.arrayOrNull("toolResults")
            val answered = HashSet<String>()
            val kept = JsonArray()
            if (rawResults != null) {
                for (rEl in rawResults) {
                    val r = rEl.asObjectOrNull() ?: continue
                    val id = r.stringOrNull("toolUseId").orEmpty()
                    if (id in callIds && answered.add(id)) {
                        kept.add(r)
                    }
                }
            }
            for (id in callIds) {
                if (answered.add(id)) {
                    kept.add(JsonObject().apply {
                        addProperty("toolUseId", id)
                        addProperty("status", "error")
                        add("content", JsonArray().apply {
                            add(JsonObject().apply { addProperty("text", NO_RESULT_TEXT) })
                        })
                    })
                }
            }
            u.remove("userInputMessageContext")
            if (kept.size() > 0) {
                u.add("userInputMessageContext", JsonObject().apply { add("toolResults", kept) })
            }
            if (u.stringOrNull("content").isNullOrBlank() && !u.has("userInputMessageContext")) {
                u.addProperty("content", PROCEED_TEXT)
            }
        }

        // 仅保留最后一条带图片的用户消息，其余删除 images 字段
        val latestImageIdx = entries.indexOfLast {
            (it.objOrNull("userInputMessage")?.arrayOrNull("images")?.size() ?: 0) > 0
        }
        for (i in entries.indices) {
            val u = entries[i].objOrNull("userInputMessage") ?: continue
            if (i != latestImageIdx || (u.arrayOrNull("images")?.size() ?: 0) == 0) {
                u.remove("images")
            }
        }

        // 思考 / reasoning_effort 处理
        val effort = req.stringOrNull("reasoning_effort")?.lowercase(Locale.US)?.trim().orEmpty()
        val thinkingBudget = THINK_BUDGETS[effort]
            ?: req.objOrNull("thinking")?.let { t ->
                if (t.stringOrNull("type") == "enabled") t.longOrNull("budget_tokens")?.toInt() ?: 20_000 else null
            }
        val nativeFields = buildNativeFields(effort, thinkingBudget, nativeSpec)
        val thinkingEnabled = thinkingBudget != null || nativeFields != null

        var systemPrompt = systemParts.joinToString("\n\n").trim()
        if (thinkingBudget != null && nativeFields == null) {
            val tag = "<thinking_mode>enabled</thinking_mode><max_thinking_length>$thinkingBudget</max_thinking_length>"
            systemPrompt = if (systemPrompt.isNotEmpty()) "$tag\n$systemPrompt" else tag
        }
        if (systemPrompt.isNotEmpty()) {
            val headUser = newUserMessage(resolvedModel, systemPrompt)
            val headAck = JsonObject().apply { addProperty("content", SYSTEM_ACK) }
            entries.add(0, JsonObject().apply { add("assistantResponseMessage", headAck) })
            entries.add(0, JsonObject().apply { add("userInputMessage", headUser) })
        }

        // 工具定义挂载到最后一条 currentMessage
        val currentUser = entries.last().objOrNull("userInputMessage")!!
        val toolsArr = buildToolsArray(req, entries, toolNameRestore)
        if (toolsArr.size() > 0) {
            val ctx = currentUser.objOrNull("userInputMessageContext")
                ?: JsonObject().also { currentUser.add("userInputMessageContext", it) }
            ctx.add("tools", toolsArr)
        }

        val state = JsonObject().apply {
            addProperty("chatTriggerType", "MANUAL")
            addProperty("agentTaskType", "vibe")
            addProperty("conversationId", UUID.randomUUID().toString())
            add("currentMessage", JsonObject().apply { add("userInputMessage", currentUser) })
            if (entries.size > 1) {
                val history = JsonArray()
                for (i in 0 until entries.size - 1) history.add(entries[i])
                add("history", history)
            }
        }

        val out = JsonObject().apply {
            add("conversationState", state)
            if (profileArn.isNotBlank()) addProperty("profileArn", profileArn)
            if (nativeFields != null) add("additionalModelRequestFields", nativeFields)
        }

        return ConvertedRequest(
            body = out.toString(),
            model = resolvedModel,
            toolNameRestore = toolNameRestore,
            thinkingEnabled = thinkingEnabled,
        )
    }

    private fun buildNativeFields(
        effort: String,
        thinkingBudget: Int?,
        spec: NativeThinkingSpec?,
    ): JsonObject? {
        if (spec == null || spec.levels.isEmpty()) return null
        val targetEffort = when {
            effort in spec.levels -> effort
            effort == "xhigh" && "max" in spec.levels -> "max"
            thinkingBudget != null -> spec.levels.lastOrNull() ?: return null
            else -> return null
        }
        return JsonObject().apply {
            if (spec.adaptive) {
                add("thinking", JsonObject().apply { addProperty("type", "adaptive") })
            }
            add(spec.path, JsonObject().apply { addProperty("effort", targetEffort) })
        }
    }

    private fun buildToolsArray(
        req: JsonObject,
        entries: List<JsonObject>,
        toolNameRestore: MutableMap<String, String>,
    ): JsonArray {
        val tools = JsonArray()
        val offered = HashSet<String>()
        val reqTools = req.arrayOrNull("tools")
        if (reqTools != null) {
            for (tEl in reqTools) {
                val t = tEl.asObjectOrNull() ?: continue
                val fn = t.objOrNull("function") ?: t
                val rawName = fn.stringOrNull("name")?.trim().orEmpty()
                if (rawName.isEmpty()) continue
                val safe = safeToolName(rawName, toolNameRestore)
                if (!offered.add(safe)) continue
                val desc = fn.stringOrNull("description")?.ifBlank { rawName } ?: rawName
                val params = fn.objOrNull("parameters") ?: fn.objOrNull("input_schema") ?: defaultSchema()
                tools.add(
                    JsonObject().apply {
                        add(
                            "toolSpecification",
                            JsonObject().apply {
                                addProperty("name", safe)
                                addProperty("description", desc)
                                add("inputSchema", JsonObject().apply { add("json", params) })
                            },
                        )
                    },
                )
            }
        }
        // 补齐历史消息中出现但当前请求未声明的工具
        for (entry in entries) {
            val uses = entry.objOrNull("assistantResponseMessage")?.arrayOrNull("toolUses") ?: continue
            for (uEl in uses) {
                val name = uEl.asObjectOrNull()?.stringOrNull("name").orEmpty()
                if (name.isNotEmpty() && offered.add(name)) {
                    tools.add(
                        JsonObject().apply {
                            add(
                                "toolSpecification",
                                JsonObject().apply {
                                    addProperty("name", name)
                                    addProperty("description", "Tool")
                                    add("inputSchema", JsonObject().apply { add("json", defaultSchema()) })
                                },
                            )
                        },
                    )
                }
            }
        }
        return tools
    }

    private fun defaultSchema(): JsonObject = JsonObject().apply {
        addProperty("type", "object")
        add("properties", JsonObject())
    }

    private fun appendUserTurn(
        entries: MutableList<JsonObject>,
        model: String,
        text: String,
        images: List<JsonObject>,
        results: List<JsonObject>,
    ) {
        val prev = entries.lastOrNull()?.objOrNull("userInputMessage")
        if (prev != null) {
            prev.addProperty("content", joinNonEmpty(prev.stringOrNull("content").orEmpty(), text))
            if (images.isNotEmpty()) {
                val arr = prev.arrayOrNull("images") ?: JsonArray().also { prev.add("images", it) }
                images.forEach { arr.add(it) }
            }
            if (results.isNotEmpty()) {
                val ctx = prev.objOrNull("userInputMessageContext")
                    ?: JsonObject().also { prev.add("userInputMessageContext", it) }
                val arr = ctx.arrayOrNull("toolResults") ?: JsonArray().also { ctx.add("toolResults", it) }
                results.forEach { arr.add(it) }
            }
            return
        }
        val u = newUserMessage(model, text)
        if (images.isNotEmpty()) {
            u.add("images", JsonArray().apply { images.forEach { add(it) } })
        }
        if (results.isNotEmpty()) {
            u.add("userInputMessageContext", JsonObject().apply {
                add("toolResults", JsonArray().apply { results.forEach { add(it) } })
            })
        }
        entries += JsonObject().apply { add("userInputMessage", u) }
    }

    private fun newUserMessage(model: String, content: String): JsonObject = JsonObject().apply {
        addProperty("content", content)
        addProperty("modelId", model)
        addProperty("origin", "AI_EDITOR")
    }

    private fun extractAssistantToolUses(
        msg: JsonObject,
        toolNameRestore: MutableMap<String, String>,
    ): List<JsonObject> {
        val toolCalls = msg.arrayOrNull("tool_calls") ?: return emptyList()
        val out = mutableListOf<JsonObject>()
        for (tcEl in toolCalls) {
            val tc = tcEl.asObjectOrNull() ?: continue
            val fn = tc.objOrNull("function") ?: continue
            val rawName = fn.stringOrNull("name").orEmpty()
            if (rawName.isEmpty()) continue
            val safeName = safeToolName(rawName, toolNameRestore)
            val id = safeToolId(tc.stringOrNull("id").orEmpty())
            val argsStr = fn.stringOrNull("arguments").orEmpty()
            val inputObj = runCatching {
                if (argsStr.isBlank()) JsonObject() else JsonParser.parseString(argsStr).asJsonObject
            }.getOrElse { JsonObject() }
            out += JsonObject().apply {
                addProperty("name", safeName)
                addProperty("toolUseId", id)
                add("input", inputObj)
            }
        }
        return out
    }

    private fun extractText(el: JsonElement?): String {
        if (el == null || el.isJsonNull) return ""
        if (el.isJsonPrimitive) return el.asString
        if (!el.isJsonArray) return ""
        val parts = mutableListOf<String>()
        for (item in el.asJsonArray) {
            val obj = item.asObjectOrNull() ?: continue
            val type = obj.stringOrNull("type").orEmpty()
            if (type == "text" || type == "input_text") {
                val text = obj.stringOrNull("text").orEmpty()
                if (text.isNotEmpty()) parts += text
            }
        }
        return parts.joinToString("\n\n")
    }

    private fun extractUserTextAndImages(el: JsonElement?, imagesOut: MutableList<JsonObject>): String {
        if (el == null || el.isJsonNull) return ""
        if (el.isJsonPrimitive) return el.asString
        if (!el.isJsonArray) return ""
        val parts = mutableListOf<String>()
        for (item in el.asJsonArray) {
            val obj = item.asObjectOrNull() ?: continue
            when (obj.stringOrNull("type")) {
                "text", "input_text" -> {
                    val text = obj.stringOrNull("text").orEmpty()
                    if (text.isNotEmpty()) parts += text
                }
                "image_url" -> {
                    val url = obj.objOrNull("image_url")?.stringOrNull("url")
                        ?: obj.stringOrNull("image_url").orEmpty()
                    parseDataImage(url)?.let { imagesOut += it }
                }
            }
        }
        return parts.joinToString("\n\n")
    }

    private fun parseDataImage(url: String): JsonObject? {
        if (!url.startsWith("data:image/")) return null
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val header = url.substring("data:image/".length, comma)
        val rawFormat = header.substringBefore(';').lowercase(Locale.US)
        val format = when (rawFormat) {
            "jpg", "jpeg" -> "jpeg"
            "png", "gif", "webp" -> rawFormat
            else -> return null
        }
        val b64 = url.substring(comma + 1).trim()
        if (b64.isEmpty()) return null
        return JsonObject().apply {
            addProperty("format", format)
            add("source", JsonObject().apply { addProperty("bytes", b64) })
        }
    }

    private fun safeToolId(id: String): String {
        if (VALID_TOOL_ID.matches(id)) return id
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(StandardCharsets.UTF_8))
        return "t_" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest).take(32)
    }

    private fun safeToolName(name: String, restoreMap: MutableMap<String, String>): String {
        if (VALID_TOOL_NAME.matches(name)) return name
        val hash = KiroAuth.sha256Hex(name).take(12)
        val sanitized = name.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .take(64 - 1 - hash.length) + "_" + hash
        restoreMap[sanitized] = name
        return sanitized
    }

    private fun joinNonEmpty(a: String, b: String): String = when {
        a.isBlank() -> b
        b.isBlank() -> a
        else -> "$a\n\n$b"
    }
}
