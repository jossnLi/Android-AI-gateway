package dev.aigw.core.provider.today

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.today.TodayPure.str
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 轻量级纯 Java RFC 6455 WebSocket 客户端（不依赖 java.net.http，兼容 Android API 26+）。
 *
 * 仅用于连接 Today AI 实时推送通道：握手 `device.hello` → `cloud.hello_ack`，
 * 发送心跳 `device.heartbeat` 与接收确认 `client.received`，并将服务端 JSON 帧交给外层泵处理。
 */
internal class TodayWebSocket private constructor(
    private val socket: Socket,
    private val input: BufferedInputStream,
    private val output: OutputStream,
) : AutoCloseable {

    private val gson = Gson()
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)
    private val rng = SecureRandom()

    fun sendFrame(payload: JsonObject): Boolean {
        if (closed.get()) return false
        if (!payload.has("id")) payload.addProperty("id", UUID.randomUUID().toString())
        if (!payload.has("timestamp")) payload.addProperty("timestamp", Instant.now().toString())
        val bytes = gson.toJson(payload).toByteArray(Charsets.UTF_8)
        return writeWsFrame(opcode = 0x1, data = bytes)
    }

    fun readTextFrame(timeoutMs: Int): String? {
        socket.soTimeout = timeoutMs
        val fragmented = ByteArrayOutputStream()
        var readingFragments = false
        while (!closed.get()) {
            val b0 = input.read()
            if (b0 < 0) return null
            val b1 = input.read()
            if (b1 < 0) return null
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                len = ((readByte() shl 8) or readByte()).toLong()
            } else if (len == 127L) {
                len = 0L
                for (i in 0 until 8) len = (len shl 8) or readByte().toLong()
            }
            val maskKey = if (masked) ByteArray(4) { readByte().toByte() } else null
            val payload = readExact(len.toInt())
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                }
            }
            when (opcode) {
                0x8 -> {
                    close()
                    return null
                }
                0x9 -> writeWsFrame(opcode = 0xA, data = payload) // Ping → Pong
                0xA -> Unit // Pong
                0x1 -> {
                    if (fin) return String(payload, Charsets.UTF_8)
                    fragmented.reset()
                    fragmented.write(payload)
                    readingFragments = true
                }
                0x0 -> {
                    if (readingFragments) {
                        fragmented.write(payload)
                        if (fin) return String(fragmented.toByteArray(), Charsets.UTF_8)
                    }
                }
            }
        }
        return null
    }

    private fun readByte(): Int {
        val v = input.read()
        if (v < 0) throw EOFException("WebSocket EOF")
        return v
    }

    private fun readExact(len: Int): ByteArray {
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val r = input.read(buf, off, len - off)
            if (r < 0) throw EOFException("WebSocket EOF")
            off += r
        }
        return buf
    }

    private fun writeWsFrame(opcode: Int, data: ByteArray): Boolean = synchronized(writeLock) {
        if (closed.get()) return false
        return runCatching {
            val out = ByteArrayOutputStream(data.size + 14)
            out.write(0x80 or (opcode and 0x0F))
            val len = data.size
            when {
                len <= 125 -> out.write(0x80 or len)
                len <= 65535 -> {
                    out.write(0x80 or 126)
                    out.write((len ushr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
                else -> {
                    out.write(0x80 or 127)
                    val l = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((l ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            val mask = ByteArray(4)
            rng.nextBytes(mask)
            out.write(mask)
            val masked = ByteArray(len)
            for (i in data.indices) {
                masked[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
            out.write(masked)
            output.write(out.toByteArray())
            output.flush()
            true
        }.getOrDefault(false)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { writeWsFrame(opcode = 0x8, data = ByteArray(0)) }
        runCatching { socket.close() }
    }

    companion object {
        fun connect(wsUrl: String, deviceId: String, timeoutMs: Int): Pair<TodayWebSocket, Long> {
            val uri = URI(wsUrl)
            val isSecure = uri.scheme.equals("wss", ignoreCase = true)
            val host = uri.host
            val port = if (uri.port > 0) uri.port else if (isSecure) 443 else 80
            val rawSocket = Socket()
            rawSocket.connect(InetSocketAddress(host, port), timeoutMs)
            val socket: Socket = if (isSecure) {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (factory.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                    startHandshake()
                }
            } else {
                rawSocket
            }
            socket.soTimeout = timeoutMs

            val keyBytes = ByteArray(16)
            SecureRandom().nextBytes(keyBytes)
            val wsKey = Base64.getEncoder().encodeToString(keyBytes)
            val path = buildString {
                append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/ws")
                if (!uri.rawQuery.isNullOrEmpty()) append("?").append(uri.rawQuery)
            }
            val hostHeader = if ((isSecure && port == 443) || (!isSecure && port == 80)) host else "$host:$port"
            val req = buildString {
                append("GET $path HTTP/1.1\r\n")
                append("Host: $hostHeader\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: $wsKey\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("User-Agent: ${TodayConstants.USER_AGENT}\r\n")
                append("\r\n")
            }
            val output = socket.getOutputStream()
            output.write(req.toByteArray(Charsets.US_ASCII))
            output.flush()

            val input = BufferedInputStream(socket.getInputStream())
            val statusLine = readHttpLine(input)
            if (!statusLine.contains("101")) {
                socket.close()
                throw TodayApiException("WebSocket 握手失败：$statusLine")
            }
            while (true) {
                val line = readHttpLine(input)
                if (line.isEmpty()) break
            }

            val ws = TodayWebSocket(socket, input, output)
            val hello = JsonObject().apply {
                addProperty("type", "device.hello")
                addProperty("deviceId", deviceId)
                add("tools", com.google.gson.JsonArray())
                addProperty("messageProtocolVersion", "canonical-v1")
            }
            if (!ws.sendFrame(hello)) {
                ws.close()
                throw TodayApiException("发送 device.hello 失败")
            }
            val ackRaw = ws.readTextFrame(timeoutMs) ?: run {
                ws.close()
                throw TodayApiException("握手期间连接被关闭")
            }
            val ack = JsonParser.parseString(ackRaw).asJsonObject
            val ackType = ack.str("type")
            if (ackType == "cloud.resume_failed") {
                ws.close()
                throw TodayApiException("服务端拒绝了续连")
            }
            if (ackType != "cloud.hello_ack") {
                ws.close()
                throw TodayApiException("握手失败：收到 $ackType")
            }
            val hbMs = ack.get("heartbeatIntervalMs")?.takeIf { it.isJsonPrimitive }?.asLong ?: 30_000L
            return ws to hbMs.coerceIn(1_000L, 60_000L)
        }

        fun resolveWsUrl(apiBase: String, overrideUrl: String, ticket: String): String {
            val base = if (overrideUrl.startsWith("ws://", ignoreCase = true) ||
                overrideUrl.startsWith("wss://", ignoreCase = true)
            ) {
                overrideUrl
            } else {
                apiBase.replaceFirst(Regex("^http", RegexOption.IGNORE_CASE), "ws")
            }
            val uri = URI(base)
            val scheme = when (uri.scheme?.lowercase()) {
                "https", "wss" -> "wss"
                else -> "ws"
            }
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val path = uri.rawPath?.takeIf { it.isNotEmpty() && it != "/" } ?: "/ws"
            val sep = if (uri.rawQuery.isNullOrEmpty()) "?" else "?${uri.rawQuery}&"
            return "$scheme://${uri.host}$portPart$path${sep}ticket=${java.net.URLEncoder.encode(ticket, "UTF-8")}"
        }

        private fun readHttpLine(input: InputStream): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0 || b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
            }
            return String(out.toByteArray(), Charsets.US_ASCII)
        }
    }
}
