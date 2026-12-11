package dev.aigw.core.provider.kiro

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.SSE_DONE
import dev.aigw.core.util.longOrNull
import dev.aigw.core.util.newCompletionId
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * AWS EventStream（`application/vnd.amazon.eventstream`）到 OpenAI SSE 的流式转换器。
 *
 * 帧结构：
 * - `[0..4)`: `totalLength` (uint32 big-endian)
 * - `[4..8)`: `headersLength` (uint32 big-endian)
 * - `[8..12)`: `preludeCrc`
 * - `[12..12+headersLength)`: headers（`nameLen(1B) + name + type(1B) + value`）
 * - `[12+headersLength..totalLength-4)`: payload（JSON）
 * - `[totalLength-4..totalLength)`: `messageCrc`
 */
internal class KiroSseInputStream(
    private val upstream: InputStream,
    private val model: String,
    private val toolNameRestore: Map<String, String> = emptyMap(),
    private val parseThinkTags: Boolean = false,
    private val onCloseUpstream: () -> Unit = {},
    private val createdSeconds: Long = System.currentTimeMillis() / 1000L,
) : InputStream() {

    private val completionId = newCompletionId()
    private val buffer = ArrayDeque<Byte>()
    private val thinkParser = ThinkTagParser()
    private val toolIndices = LinkedHashMap<String, Int>()
    private var roleSent = false
    private var currentToolId = ""
    private var sawToolUse = false
    private var stopReason = ""
    private var inputTokens = 0L
    private var outputTokens = 0L
    private var outputCharCount = 0
    private var finished = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (buffer.isEmpty()) {
            if (finished) return -1
            pumpNextFrame()
        }
        var count = 0
        while (count < len && buffer.isNotEmpty()) {
            b[off + count] = buffer.removeFirst()
            count++
        }
        return count
    }

    override fun close() {
        finished = true
        runCatching { upstream.close() }
        onCloseUpstream()
    }

    private fun pumpNextFrame() {
        val prelude = ByteArray(12)
        val firstRead = readExactlyOrEof(upstream, prelude)
        if (firstRead == 0) {
            flushTailAndFinish()
            return
        }
        if (firstRead < 12) {
            throw IOException("Kiro 事件流意外截断")
        }
        val bb = ByteBuffer.wrap(prelude).order(ByteOrder.BIG_ENDIAN)
        val totalLen = bb.getInt(0)
        val headersLen = bb.getInt(4)
        if (totalLen < 16 || totalLen > MAX_FRAME_BYTES || headersLen < 0 || headersLen > totalLen - 16) {
            throw IOException("Kiro 事件流帧头非法: total=$totalLen headers=$headersLen")
        }
        val body = ByteArray(totalLen - 12)
        val bodyRead = readExactlyOrEof(upstream, body)
        if (bodyRead < body.size) {
            throw IOException("Kiro 事件流帧体不完整")
        }
        val headers = parseFrameHeaders(body, 0, headersLen)
        val payloadLen = body.size - headersLen - 4
        val payloadStr = if (payloadLen > 0) {
            String(body, headersLen, payloadLen, StandardCharsets.UTF_8)
        } else {
            ""
        }
        handleFrame(headers, payloadStr)
    }

    private fun handleFrame(headers: Map<String, String>, payloadStr: String) {
        val msgType = headers[":message-type"].orEmpty()
        if (msgType == "exception" || msgType == "error") {
            val code = headers[":exception-type"] ?: headers[":error-code"] ?: "error"
            throw IOException(extractStreamError(code, payloadStr))
        }
        val eventType = headers[":event-type"].orEmpty()
        if (eventType in STREAM_ERROR_TYPES) {
            throw IOException(extractStreamError(eventType, payloadStr))
        }
        if (payloadStr.isBlank()) return
        val payload = runCatching { JsonParser.parseString(payloadStr).asJsonObject }.getOrNull() ?: return

        when (eventType) {
            "assistantResponseEvent" -> {
                val text = payload.stringOrNull("content").orEmpty()
                if (text.isNotEmpty()) {
                    outputCharCount += text.length
                    if (parseThinkTags) {
                        for (part in thinkParser.feed(text)) {
                            if (part.isThinking) emitReasoningDelta(part.text)
                            else emitContentDelta(part.text)
                        }
                    } else {
                        emitContentDelta(text)
                    }
                }
            }
            "reasoningContentEvent" -> {
                val text = payload.stringOrNull("text").orEmpty()
                if (text.isNotEmpty()) {
                    outputCharCount += text.length
                    emitReasoningDelta(text)
                }
            }
            "toolUseEvent" -> {
                if (parseThinkTags) {
                    for (part in thinkParser.end()) {
                        if (part.isThinking) emitReasoningDelta(part.text)
                        else emitContentDelta(part.text)
                    }
                }
                val id = payload.stringOrNull("toolUseId").orEmpty()
                val rawName = payload.stringOrNull("name").orEmpty()
                val restoredName = if (rawName.isNotEmpty()) toolNameRestore[rawName] ?: rawName else ""
                val isNew = id.isNotEmpty() && id != currentToolId
                if (isNew) {
                    currentToolId = id
                    sawToolUse = true
                }
                val activeId = currentToolId.ifEmpty { "call_${toolIndices.size}" }
                val idx = toolIndices.getOrPut(activeId) { toolIndices.size }
                val argsChunk = when (val inputEl = payload.get("input")) {
                    null -> ""
                    else -> when {
                        inputEl.isJsonNull -> ""
                        inputEl.isJsonPrimitive && inputEl.asJsonPrimitive.isString -> inputEl.asString
                        else -> inputEl.toString().let { if (it == "{}") "" else it }
                    }
                }
                outputCharCount += argsChunk.length
                if (isNew || argsChunk.isNotEmpty()) {
                    emitToolCallDelta(
                        index = idx,
                        id = if (isNew) activeId else null,
                        name = if (isNew) restoredName else null,
                        argumentsDelta = argsChunk,
                    )
                }
            }
            "metadataEvent", "messageMetadataEvent" -> {
                payload.stringOrNull("stopReason")?.let { stopReason = it }
                val tu = payload.objOrNull("tokenUsage")
                if (tu != null) {
                    inputTokens += tu.longOrNull("uncachedInputTokens") ?: tu.longOrNull("inputTokens") ?: 0L
                    outputTokens += tu.longOrNull("outputTokens") ?: 0L
                }
            }
        }
    }

    private fun flushTailAndFinish() {
        if (parseThinkTags) {
            for (part in thinkParser.end()) {
                if (part.isThinking) emitReasoningDelta(part.text)
                else emitContentDelta(part.text)
            }
        }
        val finalReason = when {
            sawToolUse -> "tool_calls"
            stopReason.equals("max_tokens", ignoreCase = true) ||
                stopReason.equals("model_context_window_exceeded", ignoreCase = true) -> "length"
            stopReason.equals("content_filtered", ignoreCase = true) -> "content_filter"
            else -> "stop"
        }
        val estimatedOutput = if (outputTokens > 0L) outputTokens else ((outputCharCount + 3) / 4).toLong()
        val finishChunk = baseChunk().apply {
            add(
                "choices",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("index", 0)
                            add("delta", JsonObject())
                            addProperty("finish_reason", finalReason)
                        },
                    )
                },
            )
            add(
                "usage",
                JsonObject().apply {
                    addProperty("prompt_tokens", inputTokens)
                    addProperty("completion_tokens", estimatedOutput)
                    addProperty("total_tokens", inputTokens + estimatedOutput)
                },
            )
        }
        enqueueSseData(finishChunk.toString())
        enqueueBytes("$SSE_DONE\n\n".toByteArray(StandardCharsets.UTF_8))
        finished = true
    }

    private fun ensureRoleChunk() {
        if (roleSent) return
        roleSent = true
        val chunk = baseChunk().apply {
            add(
                "choices",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("index", 0)
                            add("delta", JsonObject().apply { addProperty("role", "assistant") })
                            add("finish_reason", com.google.gson.JsonNull.INSTANCE)
                        },
                    )
                },
            )
        }
        enqueueSseData(chunk.toString())
    }

    private fun emitContentDelta(text: String) {
        ensureRoleChunk()
        emitDelta(JsonObject().apply { addProperty("content", text) })
    }

    private fun emitReasoningDelta(text: String) {
        ensureRoleChunk()
        emitDelta(JsonObject().apply { addProperty("reasoning_content", text) })
    }

    private fun emitToolCallDelta(index: Int, id: String?, name: String?, argumentsDelta: String) {
        ensureRoleChunk()
        val fn = JsonObject().apply {
            if (!name.isNullOrEmpty()) addProperty("name", name)
            addProperty("arguments", argumentsDelta)
        }
        val tc = JsonObject().apply {
            addProperty("index", index)
            if (!id.isNullOrEmpty()) {
                addProperty("id", id)
                addProperty("type", "function")
            }
            add("function", fn)
        }
        emitDelta(JsonObject().apply { add("tool_calls", JsonArray().apply { add(tc) }) })
    }

    private fun emitDelta(delta: JsonObject) {
        val chunk = baseChunk().apply {
            add(
                "choices",
                JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("index", 0)
                            add("delta", delta)
                            add("finish_reason", com.google.gson.JsonNull.INSTANCE)
                        },
                    )
                },
            )
        }
        enqueueSseData(chunk.toString())
    }

    private fun baseChunk(): JsonObject = JsonObject().apply {
        addProperty("id", completionId)
        addProperty("object", "chat.completion.chunk")
        addProperty("created", createdSeconds)
        addProperty("model", model)
    }

    private fun enqueueSseData(json: String) {
        enqueueBytes("data: $json\n\n".toByteArray(StandardCharsets.UTF_8))
    }

    private fun enqueueBytes(bytes: ByteArray) {
        for (byte in bytes) buffer.addLast(byte)
    }

    companion object {
        private const val MAX_FRAME_BYTES = 16 shl 20
        private val STREAM_ERROR_TYPES = setOf(
            "error",
            "throttlingError",
            "validationError",
            "serviceUnavailableError",
            "internalServerException",
        )

        internal fun parseFrameHeaders(bytes: ByteArray, offset: Int, length: Int): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            var i = offset
            val end = offset + length
            while (i < end) {
                val nameLen = bytes[i].toInt() and 0xFF
                if (i + 2 + nameLen > end) break
                val name = String(bytes, i + 1, nameLen, StandardCharsets.UTF_8)
                val type = bytes[i + 1 + nameLen].toInt() and 0xFF
                i += 2 + nameLen
                when (type) {
                    0, 1 -> Unit
                    2 -> i += 1
                    3 -> i += 2
                    4 -> i += 4
                    5, 8 -> i += 8
                    9 -> i += 16
                    6, 7 -> {
                        if (i + 2 > end) break
                        val valLen = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                        if (i + 2 + valLen > end) break
                        if (type == 7) {
                            out[name] = String(bytes, i + 2, valLen, StandardCharsets.UTF_8)
                        }
                        i += 2 + valLen
                    }
                    else -> break
                }
            }
            return out
        }

        private fun extractStreamError(code: String, payloadStr: String): String {
            val obj = runCatching { JsonParser.parseString(payloadStr).asJsonObject }.getOrNull()
            val msg = obj?.stringOrNull("message") ?: obj?.stringOrNull("Message") ?: payloadStr.trim()
            val reason = obj?.stringOrNull("reason").orEmpty()
            val suffix = if (reason.isNotEmpty()) " ($reason)" else ""
            return if (code.isNotEmpty()) "$code: $msg$suffix" else "$msg$suffix"
        }

        private fun readExactlyOrEof(input: InputStream, target: ByteArray): Int {
            var total = 0
            while (total < target.size) {
                val n = input.read(target, total, target.size - total)
                if (n < 0) return total
                total += n
            }
            return total
        }
    }
}

/** 拆分正文开头的 `<thinking>...</thinking>` 标签，避免跨分片截断。 */
internal class ThinkTagParser {
    data class Piece(val isThinking: Boolean, val text: String)

    private var state = 0 // 0=未知 1=thinking 2=text
    private val buf = StringBuilder()
    private var emittedAny = false

    fun feed(chunk: String): List<Piece> {
        buf.append(chunk)
        val out = mutableListOf<Piece>()
        while (true) {
            when (state) {
                0 -> {
                    val trimmed = buf.toString().trimStart(' ', '\t', '\r', '\n')
                    if (trimmed.startsWith(OPEN_TAG)) {
                        buf.clear()
                        buf.append(trimmed.substring(OPEN_TAG.length))
                        state = 1
                        continue
                    }
                    if (trimmed.length < OPEN_TAG.length && OPEN_TAG.startsWith(trimmed)) {
                        return out
                    }
                    state = 2
                }
                1 -> {
                    if (!emittedAny) {
                        val stripped = buf.toString().trimStart('\r', '\n')
                        buf.clear()
                        buf.append(stripped)
                        if (buf.isEmpty()) return out
                    }
                    val closeIdx = buf.indexOf(CLOSE_TAG)
                    if (closeIdx >= 0) {
                        if (closeIdx > 0) {
                            out += Piece(true, buf.substring(0, closeIdx))
                            emittedAny = true
                        }
                        val rest = buf.substring(closeIdx + CLOSE_TAG.length).trimStart('\r', '\n')
                        buf.clear()
                        buf.append(rest)
                        state = 2
                        continue
                    }
                    val hold = partialSuffix(buf.toString(), CLOSE_TAG)
                    val safeLen = buf.length - hold
                    if (safeLen > 0) {
                        out += Piece(true, buf.substring(0, safeLen))
                        buf.delete(0, safeLen)
                        emittedAny = true
                    }
                    return out
                }
                else -> {
                    if (buf.isNotEmpty()) {
                        out += Piece(false, buf.toString())
                        buf.clear()
                    }
                    return out
                }
            }
        }
    }

    fun end(): List<Piece> {
        if (buf.isEmpty()) return emptyList()
        val piece = Piece(state == 1, buf.toString())
        buf.clear()
        if (state == 0) state = 2
        return listOf(piece)
    }

    companion object {
        private const val OPEN_TAG = "<thinking>"
        private const val CLOSE_TAG = "</thinking>"

        private fun partialSuffix(text: String, tag: String): Int {
            val max = minOf(tag.length - 1, text.length)
            for (n in max downTo 1) {
                if (text.endsWith(tag.substring(0, n))) return n
            }
            return 0
        }
    }
}
