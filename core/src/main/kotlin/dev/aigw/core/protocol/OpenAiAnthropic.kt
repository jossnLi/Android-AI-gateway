package dev.aigw.core.protocol

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.SSE_DONE
import dev.aigw.core.util.arrayOrNull
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.intOrNull
import dev.aigw.core.util.longOrNull
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull

/**
 * OpenAI Chat Completions ⇄ Anthropic Messages 的双向转换（本文件是「OpenAI 进、Anthropic 出」那一半）。
 *
 * 为什么需要：网关对外只讲 OpenAI Chat，而 OpenCode Zen 的 Claude 系列（以及部分 Qwen）只挂
 * `POST /messages`。`protocol/AnthropicMessages.kt` 是反方向（客户端讲 Anthropic、上游是 OpenAI），
 * 两者不能混用——请求形状与流事件方向完全相反。
 *
 * 边界与 `AnthropicMessages` 一致：只搬运协议形状，不做语义推断。映射不出来的字段直接丢弃，
 * 拿不准的不编默认值。
 */
object OpenAiAnthropic {

    /** Anthropic API 版本头；Messages 端点必带，缺了会被直接拒。 */
    const val VERSION = "2023-06-01"

    /** 客户端没带 max_tokens 时的兜底：Anthropic 要求必填，不能省略。 */
    const val DEFAULT_MAX_TOKENS = 8192

    /** 把 OpenAI 请求体翻成 Anthropic `/messages` 请求体（始终按流式请求，非流式由 provider 聚合）。 */
    fun toAnthropicRequest(openAiBody: String, model: String): String {
        val src = runCatching { JsonParser.parseString(openAiBody).asJsonObject }.getOrNull() ?: JsonObject()
        val out = JsonObject()
        out.addProperty("model", model)
        out.addProperty(
            "max_tokens",
            src.intOrNull("max_tokens") ?: src.intOrNull("max_completion_tokens") ?: DEFAULT_MAX_TOKENS,
        )
        out.addProperty("stream", true)

        val system = StringBuilder()
        val messages = JsonArray()
        src.arrayOrNull("messages")?.forEach { element ->
            val message = element.asObjectOrNull() ?: return@forEach
            when (message.stringOrNull("role")?.lowercase()) {
                // Anthropic 只有顶层 system 一个位置；会话中途出现的 system 指令也并进去，
                // 丢掉会比「并进系统提示」更离谱
                "system", "developer" -> textOf(message.get("content"))?.takeIf { it.isNotBlank() }?.let {
                    if (system.isEmpty()) system.append(it) else system.append("\n\n").append(it)
                }

                "assistant" -> push(messages, "assistant", assistantBlocks(message))
                // 工具结果是 user 消息里的 tool_result 块，不是独立角色
                "tool", "function" -> push(messages, "user", toolResultBlocks(message))
                else -> push(messages, "user", userBlocks(message))
            }
        }
        if (system.isNotEmpty()) out.addProperty("system", system.toString())
        out.add("messages", messages)

        val toolChoice = src.get("tool_choice")
        // Anthropic 没有 tool_choice=none：真按 none 处理就得连 tools 一起不发，
        // 否则模型仍会被工具清单吸引
        val toolsDisabled = toolChoice?.takeIf { it.isJsonPrimitive }?.asString == "none"
        if (!toolsDisabled) {
            convertTools(src.arrayOrNull("tools"))?.let { tools ->
                out.add("tools", tools)
                toolChoiceOf(toolChoice)?.let { out.add("tool_choice", it) }
            }
        }

        src.get("temperature")?.takeIf { it.isJsonPrimitive }?.let { out.add("temperature", it) }
        src.get("top_p")?.takeIf { it.isJsonPrimitive }?.let { out.add("top_p", it) }
        stopSequencesOf(src.get("stop"))?.let { out.add("stop_sequences", it) }
        return out.toString()
    }

    // ------------------------------------------------------------------ 请求侧内部

    /** 同角色相邻消息合并成一条：Anthropic 要求 user/assistant 交替。 */
    private fun push(messages: JsonArray, role: String, blocks: JsonArray) {
        if (blocks.size() == 0) return
        val last = messages.lastOrNull()?.asObjectOrNull()
        if (last != null && last.stringOrNull("role") == role) {
            val content = last.arrayOrNull("content") ?: JsonArray().also { last.add("content", it) }
            for (block in blocks) content.add(block)
            return
        }
        messages.add(JsonObject().apply {
            addProperty("role", role)
            add("content", blocks)
        })
    }

    private fun textBlock(text: String): JsonObject = JsonObject().apply {
        addProperty("type", "text")
        addProperty("text", text)
    }

    private fun userBlocks(message: JsonObject): JsonArray {
        val blocks = JsonArray()
        val content = message.get("content")
        when {
            content == null || content.isJsonNull -> Unit
            content.isJsonPrimitive -> blocks.add(textBlock(content.asString))
            content.isJsonArray -> for (element in content.asJsonArray) {
                val part = element.asObjectOrNull() ?: continue
                when (part.stringOrNull("type")) {
                    "text", "input_text" -> part.stringOrNull("text")?.let { blocks.add(textBlock(it)) }
                    "image_url", "input_image" -> imageUrlOf(part)?.let { url -> imageBlock(url)?.let { blocks.add(it) } }
                }
            }
        }
        return blocks
    }

    private fun assistantBlocks(message: JsonObject): JsonArray {
        val blocks = JsonArray()
        textOf(message.get("content"))?.takeIf { it.isNotBlank() }?.let { blocks.add(textBlock(it)) }
        message.arrayOrNull("tool_calls")?.forEach { element ->
            val call = element.asObjectOrNull() ?: return@forEach
            val fn = call.objOrNull("function") ?: return@forEach
            blocks.add(JsonObject().apply {
                addProperty("type", "tool_use")
                addProperty("id", call.stringOrNull("id").orEmpty().ifEmpty { "toolu_" + System.nanoTime() })
                addProperty("name", fn.stringOrNull("name").orEmpty())
                add("input", parseJsonObject(fn.stringOrNull("arguments")))
            })
        }
        return blocks
    }

    private fun toolResultBlocks(message: JsonObject): JsonArray {
        val blocks = JsonArray()
        val callId = message.stringOrNull("tool_call_id") ?: message.stringOrNull("name").orEmpty()
        blocks.add(JsonObject().apply {
            addProperty("type", "tool_result")
            addProperty("tool_use_id", callId)
            addProperty("content", textOf(message.get("content")) ?: "")
        })
        return blocks
    }

    private fun convertTools(tools: JsonArray?): JsonArray? {
        if (tools == null) return null
        val converted = JsonArray()
        for (element in tools) {
            val fn = element.asObjectOrNull()?.objOrNull("function") ?: continue
            val name = fn.stringOrNull("name").orEmpty()
            if (name.isEmpty()) continue
            converted.add(JsonObject().apply {
                addProperty("name", name)
                fn.stringOrNull("description")?.let { addProperty("description", it) }
                val schema = fn.objOrNull("parameters") ?: JsonObject().apply { addProperty("type", "object") }
                add("input_schema", schema)
            })
        }
        return converted.takeIf { it.size() > 0 }
    }

    private fun toolChoiceOf(element: JsonElement?): JsonObject? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonPrimitive) {
            return when (element.asString) {
                "required" -> JsonObject().apply { addProperty("type", "any") }
                // auto 是 Anthropic 的默认行为，不必显式下发
                else -> null
            }
        }
        val obj = element.asObjectOrNull() ?: return null
        val name = obj.objOrNull("function")?.stringOrNull("name")
            ?: obj.stringOrNull("name")
            ?: return null
        if (name.isEmpty()) return null
        return JsonObject().apply {
            addProperty("type", "tool")
            addProperty("name", name)
        }
    }

    private fun stopSequencesOf(element: JsonElement?): JsonArray? {
        if (element == null || element.isJsonNull) return null
        val array = when {
            element.isJsonPrimitive -> JsonArray().apply { add(element.asString) }
            element.isJsonArray -> element.asJsonArray
            else -> return null
        }
        if (array.size() == 0) return null
        return array
    }

    /** OpenAI 的 `image_url` 可能是对象、字符串或 data URL；统一取出可用地址。 */
    private fun imageUrlOf(part: JsonObject): String? {
        val element = part.get("image_url") ?: part.get("input_image") ?: part.get("url")
        return when {
            element == null || element.isJsonNull -> null
            element.isJsonPrimitive -> element.asString
            element.isJsonObject -> element.asJsonObject.stringOrNull("url")
            else -> null
        }
    }

    /** data URL 拆成 base64 source；http(s) 链接走 url source；其余（本地文件路径等）丢弃。 */
    private fun imageBlock(url: String): JsonObject? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            if (comma <= 5) return null
            val mediaType = trimmed.substring(5, comma).substringBefore(';').ifEmpty { "image/png" }
            val data = trimmed.substring(comma + 1)
            if (data.isEmpty()) return null
            return JsonObject().apply {
                addProperty("type", "image")
                add("source", JsonObject().apply {
                    addProperty("type", "base64")
                    addProperty("media_type", mediaType)
                    addProperty("data", data)
                })
            }
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return null
        return JsonObject().apply {
            addProperty("type", "image")
            add("source", JsonObject().apply {
                addProperty("type", "url")
                addProperty("url", trimmed)
            })
        }
    }

    /** 文本内容可能是字符串，也可能是 `[{type:text,text}]`；拼成一段。 */
    private fun textOf(element: JsonElement?): String? {
        if (element == null || element.isJsonNull) return null
        if (element.isJsonPrimitive) return element.asString
        if (!element.isJsonArray) return null
        val builder = StringBuilder()
        for (part in element.asJsonArray) {
            val obj = part.asObjectOrNull() ?: continue
            val type = obj.stringOrNull("type") ?: continue
            if (type == "text" || type == "input_text" || type == "output_text") {
                obj.stringOrNull("text")?.let { builder.append(it) }
            }
        }
        return builder.toString()
    }

    /** 工具参数是 JSON 字符串；解析不出对象时按空对象（Anthropic 不接受字符串形式的 input）。 */
    private fun parseJsonObject(raw: String?): JsonObject {
        if (raw.isNullOrBlank()) return JsonObject()
        return runCatching { JsonParser.parseString(raw).asJsonObject }.getOrDefault(JsonObject())
    }

    // ------------------------------------------------------------------ 响应侧

    /**
     * Anthropic SSE → OpenAI chat.completion.chunk 逐行翻译。
     *
     * 事件以 `data:` JSON 里的 `type` 为准（Anthropic 的 `event:` 行与它一致，但代理可能只透传一种）。
     * 结束帧只在 `message_stop` 或流真正读完时补一次：`message_delta` 自带 stop_reason 与 usage，
     * 提前发结束块会让严格客户端丢掉紧随其后的帧。
     */
    class SseTranslator(
        private val completionId: String,
        private val model: String,
        private val createdSeconds: Long = System.currentTimeMillis() / 1000,
    ) {
        private var finished = false
        private var sawToolCall = false
        private var stopReason = "stop"
        private var usage: JsonObject? = null
        private val toolIndexByBlock = HashMap<Int, Int>()
        private var nextToolIndex = 0

        fun translate(line: String): List<String> {
            if (!line.startsWith("data:")) return emptyList()
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return emptyList()
            val event = runCatching { JsonParser.parseString(payload).asJsonObject }.getOrNull()
                ?: return emptyList()
            return when (event.stringOrNull("type").orEmpty()) {
                "message_start" -> onMessageStart(event)
                "content_block_start" -> onBlockStart(event)
                "content_block_delta" -> onBlockDelta(event)
                "message_delta" -> onMessageDelta(event)
                "message_stop" -> closeStream()
                "error" -> onError(event)
                else -> emptyList()
            }
        }

        /** 上游没发 `message_stop`（被截断）也要让客户端收到结束块与 [SSE_DONE]。 */
        fun onFinish(): List<String> = closeStream()

        private fun onMessageStart(event: JsonObject): List<String> {
            usage = usageOf(event.objOrNull("message")?.objOrNull("usage"))
            return listOf(chunk(JsonObject().apply { addProperty("role", "assistant") }))
        }

        private fun onBlockStart(event: JsonObject): List<String> {
            val block = event.objOrNull("content_block") ?: return emptyList()
            if (block.stringOrNull("type") != "tool_use") return emptyList()
            val blockIndex = event.intOrNull("index") ?: 0
            val toolIndex = nextToolIndex++
            toolIndexByBlock[blockIndex] = toolIndex
            sawToolCall = true
            val delta = JsonObject().apply {
                add("tool_calls", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("index", toolIndex)
                        addProperty("id", block.stringOrNull("id").orEmpty())
                        addProperty("type", "function")
                        add("function", JsonObject().apply {
                            addProperty("name", block.stringOrNull("name").orEmpty())
                            addProperty("arguments", "")
                        })
                    })
                })
            }
            return listOf(chunk(delta))
        }

        private fun onBlockDelta(event: JsonObject): List<String> {
            val delta = event.objOrNull("delta") ?: return emptyList()
            return when (delta.stringOrNull("type")) {
                "text_delta" -> delta.stringOrNull("text")?.takeIf { it.isNotEmpty() }
                    ?.let { listOf(chunk(JsonObject().apply { addProperty("content", it) })) }
                    .orEmpty()

                "thinking_delta" -> delta.stringOrNull("thinking")?.takeIf { it.isNotEmpty() }
                    ?.let { listOf(chunk(JsonObject().apply { addProperty("reasoning_content", it) })) }
                    .orEmpty()

                "input_json_delta" -> {
                    val blockIndex = event.intOrNull("index") ?: 0
                    val toolIndex = toolIndexByBlock[blockIndex]
                    val partial = delta.stringOrNull("partial_json").orEmpty()
                    if (toolIndex == null) {
                        emptyList()
                    } else {
                        listOf(chunk(toolArgumentsDelta(toolIndex, partial)))
                    }
                }

                else -> emptyList()
            }
        }

        private fun onMessageDelta(event: JsonObject): List<String> {
            event.objOrNull("delta")?.stringOrNull("stop_reason")?.takeIf { it.isNotBlank() }?.let {
                stopReason = mapStopReason(it)
            }
            // message_delta 的 usage 只带累计 output_tokens，input_tokens 在 message_start 里；
            // 直接覆盖会把 prompt 计数清零，必须合并
            event.objOrNull("usage")?.let { incoming ->
                usageOf(incoming, usage?.longOrNull("prompt_tokens") ?: 0L)?.let { usage = it }
            }
            return emptyList()
        }

        private fun closeStream(): List<String> {
            if (finished) return emptyList()
            finished = true
            val reason = if (sawToolCall && stopReason == "stop") "tool_calls" else stopReason
            return listOf(chunk(JsonObject(), reason, usage), SSE_DONE)
        }

        private fun onError(event: JsonObject): List<String> {
            if (finished) return emptyList()
            finished = true
            val message = event.objOrNull("error")?.stringOrNull("message")
                ?: event.stringOrNull("message")
                ?: "上游流内报错"
            val error = JsonObject().apply {
                add("error", JsonObject().apply {
                    addProperty("message", message)
                    addProperty("type", "upstream_error")
                })
            }
            return listOf("data: $error\n\n", SSE_DONE)
        }

        private fun mapStopReason(raw: String): String = when (raw) {
            "max_tokens" -> "length"
            "tool_use" -> "tool_calls"
            "refusal" -> "content_filter"
            else -> "stop"
        }

        private fun toolArgumentsDelta(index: Int, arguments: String): JsonObject = JsonObject().apply {
            add("tool_calls", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("index", index)
                    add("function", JsonObject().apply { addProperty("arguments", arguments) })
                })
            })
        }

        private fun usageOf(element: JsonObject?, fallbackPrompt: Long = 0L): JsonObject? {
            if (element == null) return null
            val prompt = element.longOrNull("input_tokens") ?: fallbackPrompt
            val completion = element.longOrNull("output_tokens") ?: 0L
            if (prompt == 0L && completion == 0L) return null
            return JsonObject().apply {
                addProperty("prompt_tokens", prompt)
                addProperty("completion_tokens", completion)
                addProperty("total_tokens", prompt + completion)
            }
        }

        private fun chunk(delta: JsonObject, finishReason: String? = null, usage: JsonObject? = null): String {
            val root = JsonObject().apply {
                addProperty("id", completionId)
                addProperty("object", "chat.completion.chunk")
                addProperty("created", createdSeconds)
                addProperty("model", model)
                add("choices", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("index", 0)
                        add("delta", delta)
                        if (finishReason != null) {
                            addProperty("finish_reason", finishReason)
                        } else {
                            add("finish_reason", JsonNull.INSTANCE)
                        }
                    })
                })
            }
            usage?.let { root.add("usage", it) }
            return "data: $root\n\n"
        }
    }
}
