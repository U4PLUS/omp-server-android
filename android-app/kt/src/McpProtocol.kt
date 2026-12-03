package com.openmp.app

import org.json.JSONArray
import org.json.JSONObject

/** JSON-RPC 2.0 错误码。 */
object RpcError {
    const val PARSE = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL = -32603
}

/**
 * MCP（Model Context Protocol）JSON-RPC 2.0 分发层。
 * 只实现 tools 能力；initialize / ping / tools/list / tools/call，
 * resources 与 prompts 返回空列表以兼容客户端探测。
 */
object McpProtocol {
    const val SERVER_NAME = "omp-mcp"
    const val SERVER_VERSION = "1.0.0"
    private const val FALLBACK_PROTOCOL = "2025-06-18"

    /** initialize 返回的 instructions：让任意标准客户端无需额外文档即可正确使用。 */
    private val INSTRUCTIONS = """
This server manages an open.mp (SA-MP compatible) game server running inside an Android app.

Guidelines:
- Call `server_status` first to learn whether the server is running, its port, gamemode and last error.
- `server_start` / `server_stop` / `server_restart` are destructive and require "confirm": true.
- File tools are sandboxed to the server directory; paths are relative to it (e.g. "config.json", "gamemodes/test.pwn").
- `fs_write`, `fs_upload` (base64 chunks), `fs_delete`, `fs_move`, `fs_mkdir`, `config_set`, `config_restore`, `pawn_compile` and `frp_control` also require "confirm": true.
- `logs_tail` reads the server console log; use `grep` / `level` to narrow results.
- `fs_read` returns at most `limit` lines (default 500); use `offset` to page through large files.
- `config_set` automatically backs up config.json before writing; `config_restore` reverts to a backup.
- `plugins_list` shows both `components/` (open.mp components) and `plugins/` (legacy SA-MP plugins) with ELF architecture.
- open.mp rules: native components (sscanf, sampvoice, streamer, ...) go in `components/`; classic SA-MP plugins built with samp-plugin-sdk (mapandreas, requests, **filemanager**) go in `plugins/` and must also be listed in config.json `pawn.legacy_plugins`; runtime libraries (libcpprest.so, libc++_shared.so) belong in `libs/` (already on LD_LIBRARY_PATH), never in `components/`. Placing a SA-MP plugin in components/ fails with "it is a SA-MP plugin, put it in plugins/ folder."
- `config_get` returns {path,bytes,content}; when writing with `config_set`, pass the raw JSON text in the `json` argument (not the whole config_get object).
- After changing config.json, plugins or components, tell the user a server restart is required to apply changes.
""".trimIndent()

    fun handle(req: JSONObject, tools: McpTools): JSONObject? {
        val id: Any? = if (req.has("id")) req.opt("id") else null
        val isNotification = !req.has("id")
        val method = req.optString("method", "")
        if (method.isEmpty()) {
            return if (isNotification) null
            else fail(id, RpcError.INVALID_REQUEST, "missing method")
        }
        return try {
            when (method) {
                "initialize" -> ok(id, initializeResult(req.optJSONObject("params")))
                "ping" -> ok(id, JSONObject())
                "tools/list" -> ok(id, JSONObject().put("tools", tools.list()))
                "tools/call" -> ok(id, callTool(req.optJSONObject("params") ?: JSONObject(), tools))
                "resources/list" -> ok(id, JSONObject().put("resources", JSONArray()))
                "prompts/list" -> ok(id, JSONObject().put("prompts", JSONArray()))
                "notifications/initialized", "notifications/cancelled" -> null
                else -> if (isNotification) null
                else fail(id, RpcError.METHOD_NOT_FOUND, "unknown method: $method")
            }
        } catch (t: Throwable) {
            if (isNotification) null
            else fail(id, RpcError.INTERNAL, t.message ?: t.toString())
        }
    }

    private fun initializeResult(params: JSONObject?): JSONObject {
        val requested = params?.optString("protocolVersion", "")?.trim().orEmpty()
        val version = requested.ifEmpty { FALLBACK_PROTOCOL }
        val caps = JSONObject()
            .put("tools", JSONObject().put("listChanged", false))
            .put("resources", JSONObject().put("subscribe", false).put("listChanged", false))
        return JSONObject()
            .put("protocolVersion", version)
            .put("capabilities", caps)
            .put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", SERVER_VERSION))
            .put("instructions", INSTRUCTIONS)
    }

    private fun callTool(params: JSONObject, tools: McpTools): JSONObject {
        val name = params.optString("name", "")
        if (name.isEmpty()) throw IllegalArgumentException("tools/call requires params.name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        val text = try {
            tools.call(name, args)
        } catch (e: ToolError) {
            return JSONObject()
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", e.message ?: "tool error")))
                .put("isError", true)
        }
        return JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .put("isError", false)
    }

    private fun ok(id: Any?, result: JSONObject): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result)

    private fun fail(id: Any?, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message))

    fun parseError(message: String): JSONObject =
        fail(null, RpcError.PARSE, message)
}
