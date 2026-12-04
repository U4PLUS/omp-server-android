package com.openmp.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 极简 MCP 服务端：HTTP/1.1 + JSON-RPC 2.0，零第三方依赖。
 *
 * - POST /mcp      Streamable HTTP（JSON 或单事件 SSE 应答）
 * - GET  /sse      旧版 HTTP+SSE 传输
 * - POST /messages?sessionId=…   SSE 会话回传
 * - GET  /health   免鉴权连通性探测
 */
class McpServer(
    private val port: Int,
    private val token: String,
    private val tools: McpTools,
    private val log: (String) -> Unit
) {
    @Volatile var running = false
        private set

    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(6)
    private val sseSessions = ConcurrentHashMap<String, PrintWriter>()
    private val rng = SecureRandom()

    private data class Bucket(var fails: Int = 0, var blockedUntil: Long = 0L)
    private val buckets = ConcurrentHashMap<String, Bucket>()

    private data class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: ByteArray,
        val remote: String
    )

    fun start() {
        if (running) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress("0.0.0.0", port))
        serverSocket = ss
        running = true
        log("MCP listening on 0.0.0.0:$port (auth: bearer token)")
        Thread({ acceptLoop(ss) }, "mcp-accept").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (e: Exception) {}
        serverSocket = null
        for (w in sseSessions.values) { try { w.close() } catch (e: Exception) {} }
        sseSessions.clear()
        pool.shutdownNow()
        log("MCP stopped")
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val socket = try { ss.accept() } catch (e: Exception) { if (running) log("MCP accept: $e"); break }
            try {
                pool.execute { handle(socket) }
            } catch (e: Exception) { try { socket.close() } catch (ignored: Exception) {} }
        }
    }

    // ---------------------------------------------------------------- 请求处理

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 30000
            val input = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream())
            val req = readRequest(input)?.copy(remote = socket.inetAddress?.hostAddress ?: "?")
                ?: return respond(out, 400, "Bad Request", "text/plain", "bad request\n".toByteArray())
            val ip = req.remote
            val path = req.path

            if (path == "/health") {
                val body = JSONObject()
                    .put("ok", true)
                    .put("time", System.currentTimeMillis())
                    .toString()
                return respond(out, 200, "OK", "application/json", body.toByteArray())
            }

            // 鉴权（/health 之外全部需要）
            if (blocked(ip)) {
                log("MCP 429 $ip $path (rate limited)")
                return respond(out, 429, "Too Many Requests", "application/json",
                    """{"error":"too many failed auth attempts, retry later"}""".toByteArray(),
                    mapOf("Retry-After" to "300"))
            }
            if (!authorized(req.headers)) {
                noteFail(ip)
                log("MCP 401 $ip $path (bad token)")
                return respond(out, 401, "Unauthorized", "application/json",
                    """{"error":"unauthorized"}""".toByteArray(),
                    mapOf("WWW-Authenticate" to "Bearer"))
            }
            noteOk(ip)

            // MCP 协议版本头：只在客户端显式发送时校验，缺省放行（很多客户端 initialize 之后才带）
            val pv = req.headers["mcp-protocol-version"]?.trim()
            if (!pv.isNullOrEmpty() && pv !in McpProtocol.SUPPORTED_PROTOCOLS) {
                return respond(out, 400, "Bad Request", "application/json",
                    """{"error":"unsupported MCP-Protocol-Version: $pv"}""".toByteArray())
            }

            // 该服务面向局域网非浏览器客户端；浏览器会带 Origin，一律拒绝（防 DNS rebinding）
            if (req.headers.containsKey("origin")) {
                return respond(out, 403, "Forbidden", "application/json",
                    """{"error":"browser origins are not allowed"}""".toByteArray())
            }

            when {
                path == "/mcp" && req.method == "POST" -> handleMcpPost(out, req)
                path == "/mcp" && req.method == "GET" -> respond(out, 405, "Method Not Allowed",
                    "application/json", """{"error":"use POST /mcp"}""".toByteArray(),
                    mapOf("Allow" to "POST"))
                path == "/sse" && req.method == "GET" -> handleSse(out, socket, input, ip)
                path == "/messages" && req.method == "POST" -> handleSseMessage(out, req, ip)
                else -> respond(out, 404, "Not Found", "application/json",
                    """{"error":"not found"}""".toByteArray())
            }
        } catch (e: SocketTimeoutException) {
            log("MCP timeout from ${socket.inetAddress?.hostAddress}")
        } catch (e: Exception) {
            log("MCP error: $e")
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }

    private fun handleMcpPost(out: OutputStream, req: Request) {
        // Streamable HTTP 只接受 JSON 请求体；先按规范校验媒体类型
        val ct = req.headers["content-type"].orEmpty()
        if (!ct.startsWith("application/json", ignoreCase = true)) {
            return respond(out, 415, "Unsupported Media Type", "application/json",
                """{"error":"Content-Type must be application/json"}""".toByteArray())
        }
        val accept = req.headers["accept"]
        if (accept != null && !accept.contains("application/json") &&
            !accept.contains("text/event-stream") && !accept.contains("*/*")) {
            return respond(out, 406, "Not Acceptable", "application/json",
                """{"error":"Accept must include application/json or text/event-stream"}""".toByteArray())
        }
        if (req.body.isEmpty()) {
            return respond(out, 400, "Bad Request", "application/json",
                """{"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"empty body"}}""".toByteArray())
        }
        val parsed = parseJson(req.body, out) ?: return
        val responses = JSONArray()
        if (parsed is JSONArray) {
            for (i in 0 until parsed.length()) {
                val item = parsed.optJSONObject(i)
                if (item == null) {
                    responses.put(McpProtocol.parseError("invalid batch element"))
                } else {
                    McpProtocol.handle(item, tools)?.let { responses.put(it) }
                }
            }
            if (responses.length() == 0) return respond(out, 202, "Accepted", "application/json", ByteArray(0))
            val body = responses.toString()
            if (wantsSse(req)) return respondEvent(out, body)
            return respond(out, 200, "OK", "application/json", body.toByteArray())
        }

        val obj = parsed as JSONObject
        val result = McpProtocol.handle(obj, tools)
            ?: return respond(out, 202, "Accepted", "application/json", ByteArray(0))
        val body = result.toString()
        if (wantsSse(req)) return respondEvent(out, body)
        respond(out, 200, "OK", "application/json", body.toByteArray())
    }

    private fun parseJson(body: ByteArray, out: OutputStream): Any? {
        val text = String(body, Charsets.UTF_8).trim()
        if (text.isEmpty()) {
            respond(out, 400, "Bad Request", "application/json",
                """{"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"empty body"}}""".toByteArray())
            return null
        }
        return try {
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
        } catch (e: Exception) {
            respond(out, 400, "Bad Request", "application/json",
                McpProtocol.parseError("parse error: ${e.message}").toString().toByteArray())
            null
        }
    }

    private fun handleSse(out: OutputStream, socket: Socket, input: InputStream, ip: String) {
        val id = randomId()
        val writer = PrintWriter(out.writer(Charsets.UTF_8), false)
        sseSessions[id] = writer
        log("MCP SSE session $id from $ip")
        val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\n" +
            "Connection: keep-alive\r\n\r\n" +
            "event: endpoint\ndata: /messages?sessionId=$id\n\n"
        writer.write(head)
        writer.flush()
        socket.soTimeout = 15000
        try {
            while (running && sseSessions.containsKey(id)) {
                try {
                    val b = input.read()
                    if (b < 0) break
                } catch (e: SocketTimeoutException) {
                    writer.write(": ping\n\n")
                    writer.flush()
                    if (writer.checkError()) break
                }
            }
        } catch (e: Exception) {
            // 客户端断开
        } finally {
            sseSessions.remove(id)
            try { writer.close() } catch (e: Exception) {}
            log("MCP SSE session $id closed")
        }
    }

    private fun handleSseMessage(out: OutputStream, req: Request, ip: String) {
        val sid = req.query["sessionId"].orEmpty()
        val writer = sseSessions[sid]
        if (writer == null) {
            return respond(out, 404, "Not Found", "application/json",
                """{"error":"unknown sessionId"}""".toByteArray())
        }
        if (req.body.isEmpty()) {
            return respond(out, 400, "Bad Request", "application/json",
                """{"error":"empty body"}""".toByteArray())
        }
        val parsed = parseJson(req.body, out) ?: return
        if (parsed !is JSONObject) {
            return respond(out, 400, "Bad Request", "application/json",
                """{"error":"batch not supported on /messages"}""".toByteArray())
        }
        val result = McpProtocol.handle(parsed, tools)
        if (result != null) {
            synchronized(writer) {
                writer.write("event: message\ndata: $result\n\n")
                writer.flush()
            }
        }
        respond(out, 202, "Accepted", "application/json", ByteArray(0))
    }

    // ---------------------------------------------------------------- HTTP 基础

    private fun readRequest(input: InputStream): Request? {
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.trim().split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val rawPath = parts[1]
        val qIdx = rawPath.indexOf('?')
        val path = if (qIdx >= 0) rawPath.substring(0, qIdx) else rawPath
        val query = HashMap<String, String>()
        if (qIdx >= 0) {
            for (kv in rawPath.substring(qIdx + 1).split("&")) {
                if (kv.isEmpty()) continue
                val eq = kv.indexOf('=')
                if (eq >= 0) query[kv.substring(0, eq)] = urlDecode(kv.substring(eq + 1)) else query[kv] = ""
            }
        }
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val c = line.indexOf(':')
            if (c > 0) headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
            if (headers.size > 100) return null
        }
        val len = headers["content-length"]?.toLongOrNull() ?: 0L
        val maxBody = 32L * 1024 * 1024
        if (len < 0 || len > maxBody) return null
        val body = ByteArray(len.toInt())
        var off = 0
        while (off < body.size) {
            val n = input.read(body, off, body.size - off)
            if (n < 0) break
            off += n
        }
        return Request(method, path, query, headers, body, "?")
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return null
    }

    private fun respond(out: OutputStream, code: Int, reason: String, type: String, body: ByteArray,
                        extra: Map<String, String> = emptyMap()) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(type).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray())
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun respondEvent(out: OutputStream, json: String) {
        val body = "event: message\ndata: $json\n\n".toByteArray()
        val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    private fun wantsSse(req: Request): Boolean {
        val accept = req.headers["accept"] ?: return false
        return accept.contains("text/event-stream") && !accept.contains("application/json")
    }

    private fun urlDecode(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (e: Exception) { s }

    private fun randomId(): String {
        val b = ByteArray(16)
        rng.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    // ---------------------------------------------------------------- 鉴权与限速

    private fun authorized(headers: Map<String, String>): Boolean {
        if (token.isEmpty()) return false
        val auth = headers["authorization"].orEmpty()
        val provided = when {
            auth.startsWith("Bearer ", ignoreCase = true) -> auth.substring(7).trim()
            else -> headers["x-api-key"].orEmpty().trim()
        }
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(provided.toByteArray(), token.toByteArray())
    }

    private fun blocked(ip: String): Boolean {
        val b = buckets[ip] ?: return false
        if (b.blockedUntil == 0L) return false
        if (System.currentTimeMillis() < b.blockedUntil) return true
        b.blockedUntil = 0L
        b.fails = 0
        return false
    }

    private fun noteFail(ip: String) {
        val b = buckets.computeIfAbsent(ip) { Bucket() }
        synchronized(b) {
            b.fails += 1
            if (b.fails >= 5) {
                b.blockedUntil = System.currentTimeMillis() + 5 * 60 * 1000
                b.fails = 0
                log("MCP blocked $ip for 5 minutes (5 failed auth attempts)")
            }
        }
    }

    private fun noteOk(ip: String) {
        buckets.remove(ip)
    }

    companion object {
        /** 32 字节强随机 token（URL-safe base64，无填充）。 */
        fun generateToken(): String {
            val b = ByteArray(32)
            SecureRandom().nextBytes(b)
            return android.util.Base64.encodeToString(
                b,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
            )
        }
    }
}
