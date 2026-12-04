package com.openmp.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 工具参数/执行错误：返回给模型时带可操作提示。 */
class ToolError(message: String) : Exception(message)

/** MCP 工具需要的宿主能力，由 OmpServerService 实现。 */
interface McpHost {
    val serverDir: File
    val serverLogFile: File
    val nativeLibDir: String
    fun statusJson(): JSONObject
    fun serverControl(action: String): JSONObject
    fun frpStatusJson(): JSONObject
    fun frpControl(enabled: Boolean): JSONObject
    fun compilePawn(relPath: String, extraArgs: List<String>): JSONObject
    fun log(line: String)
}

/**
 * MCP 工具实现。所有文件操作限制在 serverDir 内（canonical path 校验），
 * 破坏性工具必须显式传 confirm=true。
 */
class McpTools(private val host: McpHost) {

    private data class Tool(
        val name: String,
        val description: String,
        val schema: JSONObject,
        val dangerous: Boolean = false,
        val run: (JSONObject) -> String
    )

    private val defs = LinkedHashMap<String, Tool>()

    init {
        registerReadTools()
        registerWriteTools()
    }

    // ---------------------------------------------------------------- 工具表

    private fun tool(name: String, desc: String, schema: JSONObject, dangerous: Boolean = false,
                     run: (JSONObject) -> String) {
        defs[name] = Tool(name, desc, schema, dangerous, run)
    }

    fun exists(name: String): Boolean = defs.containsKey(name)

    fun list(): JSONArray {
        val arr = JSONArray()
        for (t in defs.values) {
            arr.put(JSONObject()
                .put("name", t.name)
                .put("description", t.description)
                .put("inputSchema", t.schema))
        }
        return arr
    }

    fun call(name: String, args: JSONObject): String {
        val t = defs[name] ?: throw ToolError(
            "Unknown tool \"$name\". Call tools/list to see available tools: ${defs.keys.joinToString(", ")}")
        if (t.dangerous && !args.optBoolean("confirm", false)) {
            throw ToolError(
                "Refused: \"$name\" is destructive and requires \"confirm\": true in arguments. " +
                    "Ask the user for permission, then retry with confirm=true.")
        }
        return t.run(args)
    }

    // ---------------------------------------------------------------- 只读工具

    private fun registerReadTools() {
        tool("server_status",
            "Return the open.mp server state: running flag, phase, port, gamemode, uptime seconds and last error. " +
                "Call this first before any control or config operation.",
            schema(emptyMap())) { host.statusJson().toString(2) }

        tool("logs_tail",
            "Read the tail of the server console log (server_log.txt). " +
                "Supports line count, substring grep and level filter (error/warn/info).",
            schema(mapOf(
                "lines" to prop("integer", "How many trailing lines to return. Default 200, max 2000."),
                "grep" to prop("string", "Only keep lines containing this substring (case-insensitive)."),
                "level" to prop("string", "Filter by level keyword: error, warn or info.")
            ))) { a ->
            val n = a.optInt("lines", 200).coerceIn(1, 2000)
            val file = host.serverLogFile
            if (!file.exists()) throw ToolError("Server log not found yet: ${file.name}. Start the server first.")
            var lines = tailLines(file, 50000)
            val grep = a.optString("grep", "").trim()
            if (grep.isNotEmpty()) {
                val g = grep.lowercase()
                lines = lines.filter { it.lowercase().contains(g) }
            }
            val level = a.optString("level", "").trim().lowercase()
            if (level.isNotEmpty()) {
                val keys = when (level) {
                    "error", "err", "e" -> listOf("error", "fail", "fatal", "exception")
                    "warn", "warning", "w" -> listOf("warn")
                    "info", "i" -> listOf("info")
                    else -> listOf(level)
                }
                lines = lines.filter { ln -> keys.any { ln.lowercase().contains(it) } }
            }
            val out = lines.takeLast(n)
            JSONObject()
                .put("file", file.name)
                .put("matched", lines.size)
                .put("returned", out.size)
                .put("lines", JSONArray(out))
                .toString(2)
        }

        tool("fs_list",
            "List a directory inside the server directory. Paths are relative to the server root.",
            schema(mapOf(
                "path" to prop("string", "Directory relative to server root. Default \".\"."),
                "offset" to prop("integer", "Skip this many entries. Default 0."),
                "limit" to prop("integer", "Max entries to return. Default 200, max 1000.")
            ))) { a ->
            val dir = resolve(a.optString("path", "."))
            if (!dir.exists()) throw ToolError("Directory not found: ${rel(dir)}")
            if (!dir.isDirectory) throw ToolError("Not a directory: ${rel(dir)} (use fs_read for files)")
            val all = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
            val offset = a.optInt("offset", 0).coerceAtLeast(0)
            val limit = a.optInt("limit", 200).coerceIn(1, 1000)
            val slice = all.drop(offset).take(limit)
            val entries = JSONArray()
            for (f in slice) {
                entries.put(JSONObject()
                    .put("name", f.name)
                    .put("path", rel(f))
                    .put("type", if (f.isDirectory) "dir" else "file")
                    .put("size", if (f.isDirectory) 0L else f.length())
                    .put("modified", f.lastModified()))
            }
            JSONObject()
                .put("path", rel(dir))
                .put("total", all.size)
                .put("offset", offset)
                .put("returned", slice.size)
                .put("entries", entries)
                .toString(2)
        }

        tool("fs_read",
            "Read a text file inside the server directory. Returns numbered lines; " +
                "use offset/limit to page through large files. Binary files are rejected.",
            schema(mapOf(
                "path" to prop("string", "File path relative to server root."),
                "offset" to prop("integer", "Zero-based line offset. Default 0."),
                "limit" to prop("integer", "Max lines to return. Default 500, max 5000.")
            ), listOf("path"))) { a ->
            val f = resolve(a.optString("path", ""))
            if (!f.exists()) throw ToolError("File not found: ${rel(f)}")
            if (!f.isFile) throw ToolError("Not a file: ${rel(f)} (use fs_list)")
            val maxBytes = 16L * 1024 * 1024
            if (f.length() > maxBytes) throw ToolError(
                "File is too large (${f.length()} bytes, limit $maxBytes). Use logs_tail for logs.")
            val bytes = f.readBytes()
            if (isBinary(bytes)) throw ToolError("Binary file, refusing to read as text: ${rel(f)}")
            val text = String(bytes, Charsets.UTF_8)
            val all = if (text.isEmpty()) emptyList() else text.split("\n")
            val offset = a.optInt("offset", 0).coerceIn(0, maxOf(0, all.size))
            val limit = a.optInt("limit", 500).coerceIn(1, 5000)
            val slice = all.drop(offset).take(limit)
            val numbered = JSONArray()
            slice.forEachIndexed { i, line -> numbered.put("${offset + i + 1}: $line") }
            JSONObject()
                .put("path", rel(f))
                .put("totalLines", all.size)
                .put("offset", offset)
                .put("returned", slice.size)
                .put("truncated", offset + slice.size < all.size)
                .put("lines", numbered)
                .toString(2)
        }

        tool("fs_download",
            "Read any file inside the server root as base64 chunks (including binaries such as .amx). " +
                "Use offset/nextOffset to page through large files.",
            schema(mapOf(
                "path" to prop("string", "File path relative to server root."),
                "offset" to prop("integer", "Byte offset. Default 0."),
                "length" to prop("integer", "Bytes to read. Default 524288, max 1048576.")
            ), listOf("path"))) { a ->
            val f = resolve(a.optString("path", ""))
            if (!f.exists()) throw ToolError("File not found: ${rel(f)}")
            if (!f.isFile) throw ToolError("Not a file: ${rel(f)} (use fs_list)")
            val total = f.length()
            val offset = a.optLong("offset", 0L).coerceIn(0L, total)
            val want = a.optInt("length", 524288).coerceIn(1, 1048576).toLong()
            val n = minOf(want, total - offset).toInt()
            val buf = ByteArray(n)
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(offset)
                raf.readFully(buf, 0, n)
            }
            JSONObject()
                .put("path", rel(f))
                .put("size", total)
                .put("offset", offset)
                .put("length", n)
                .put("nextOffset", offset + n)
                .put("done", offset + n >= total)
                .put("base64", Base64.encodeToString(buf, Base64.NO_WRAP))
                .toString(2)
        }

        tool("fs_stat",
            "Stat a file or directory inside the server root: existence, type, size, mtime, " +
                "and ELF architecture for .so files.",
            schema(mapOf("path" to prop("string", "Path relative to server root.")), listOf("path"))) { a ->
            val f = resolve(a.optString("path", ""))
            val o = JSONObject().put("path", rel(f)).put("exists", f.exists())
            if (f.exists()) {
                o.put("type", if (f.isDirectory) "dir" else "file")
                o.put("size", f.length())
                o.put("modified", f.lastModified())
                if (f.isFile && f.name.endsWith(".so")) o.put("arch", elfArch(f))
            }
            o.toString(2)
        }

        tool("fs_search",
            "Search files by name (substring, case-insensitive) under the server root.",
            schema(mapOf(
                "query" to prop("string", "Substring to look for in file names."),
                "path" to prop("string", "Directory to search under. Default \".\"."),
                "limit" to prop("integer", "Max matches. Default 50, max 500.")
            ), listOf("query"))) { a ->
            val q = a.optString("query", "").trim()
            if (q.isEmpty()) throw ToolError("query is required, e.g. {\"query\":\".pwn\"}")
            val root = resolve(a.optString("path", "."))
            if (!root.isDirectory) throw ToolError("Not a directory: ${rel(root)}")
            val limit = a.optInt("limit", 50).coerceIn(1, 500)
            val needle = q.lowercase()
            val hits = ArrayList<File>()
            root.walkTopDown().maxDepth(12).forEach { f ->
                if (hits.size < limit && f != root && f.name.lowercase().contains(needle)) hits.add(f)
            }
            val arr = JSONArray()
            hits.forEach { f ->
                arr.put(JSONObject()
                    .put("path", rel(f))
                    .put("type", if (f.isDirectory) "dir" else "file")
                    .put("size", if (f.isDirectory) 0L else f.length()))
            }
            JSONObject().put("query", q).put("returned", hits.size).put("matches", arr).toString(2)
        }

        tool("plugins_list",
            "List installed plugins: `components/` (open.mp component plugins) and `plugins/` (legacy SA-MP plugins). " +
                "Shows size and ELF architecture (arm64 expected).",
            schema(emptyMap())) {
            val out = JSONObject()
            var total = 0
            for (type in listOf("components" to "component", "plugins" to "legacy")) {
                val dir = File(host.serverDir, type.first)
                val arr = JSONArray()
                val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() } ?: emptyList()
                for (f in files) {
                    val o = JSONObject().put("name", f.name).put("size", f.length())
                    if (f.name.endsWith(".so")) o.put("arch", elfArch(f))
                    arr.put(o)
                }
                out.put(type.second, JSONObject()
                    .put("dir", type.first + "/")
                    .put("count", files.size)
                    .put("files", arr))
                total += files.size
            }
            out.put("total", total).toString(2)
        }

        tool("config_get",
            "Read config.json (or another text config) from the server root.",
            schema(mapOf(
                "path" to prop("string", "Config file relative to server root. Default \"config.json\".")
            ))) { a ->
            val f = resolve(a.optString("path", "config.json"))
            if (!f.isFile) throw ToolError("Config not found: ${rel(f)}")
            val text = f.readText()
            JSONObject()
                .put("path", rel(f))
                .put("bytes", f.length())
                .put("content", text)
                .toString(2)
        }

        tool("frp_status",
            "Return FRP tunnel state (running flag, config path, recent frpc log tail).",
            schema(emptyMap())) { host.frpStatusJson().toString(2) }
    }

    // ---------------------------------------------------------------- 写入/控制工具

    private fun registerWriteTools() {
        tool("server_start",
            "Start the open.mp server process. Destructive: requires confirm=true.",
            schema(mapOf("confirm" to confirmProp()), listOf("confirm")), dangerous = true) {
                host.serverControl("start").toString(2)
            }

        tool("server_stop",
            "Stop the open.mp server process. Destructive: requires confirm=true.",
            schema(mapOf("confirm" to confirmProp()), listOf("confirm")), dangerous = true) {
                host.serverControl("stop").toString(2)
            }

        tool("server_restart",
            "Restart the open.mp server process. Destructive: requires confirm=true.",
            schema(mapOf("confirm" to confirmProp()), listOf("confirm")), dangerous = true) {
                host.serverControl("restart").toString(2)
            }

        tool("fs_write",
            "Write a UTF-8 text file inside the server root, creating parent directories as needed. " +
                "Destructive: requires confirm=true.",
            schema(mapOf(
                "path" to prop("string", "File path relative to server root."),
                "content" to prop("string", "Full file content."),
                "confirm" to confirmProp()
            ), listOf("path", "content", "confirm")), dangerous = true) { a ->
            val f = resolve(a.optString("path", ""))
            if (f.isDirectory) throw ToolError("Path is a directory: ${rel(f)}")
            val content = a.optString("content", "")
            f.parentFile?.mkdirs()
            f.writeText(content)
            JSONObject().put("path", rel(f)).put("bytes", f.length()).put("ok", true).toString(2)
        }

        tool("fs_upload",
            "Write a binary file from base64 chunks inside the server root. " +
                "offset=0 creates/truncates the file; later chunks continue at the returned nextOffset. " +
                "Destructive: requires confirm=true.",
            schema(mapOf(
                "path" to prop("string", "File path relative to server root."),
                "content" to prop("string", "Base64-encoded chunk."),
                "offset" to prop("integer", "Byte offset to write at. 0 creates/truncates. Default 0."),
                "confirm" to confirmProp()
            ), listOf("path", "content", "confirm")), dangerous = true) { a ->
            val f = resolve(a.optString("path", ""))
            if (f.isDirectory) throw ToolError("Path is a directory: ${rel(f)}")
            val bytes = try {
                Base64.decode(a.optString("content", ""), Base64.DEFAULT)
            } catch (e: Exception) {
                throw ToolError("Invalid base64 content: ${e.message}")
            }
            f.parentFile?.mkdirs()
            val offset = a.optLong("offset", 0L)
            if (offset < 0) throw ToolError("offset must be >= 0")
            RandomAccessFile(f, "rw").use { raf ->
                if (offset == 0L) raf.setLength(0)
                raf.seek(offset)
                raf.write(bytes)
            }
            JSONObject().put("path", rel(f))
                .put("bytesWritten", bytes.size)
                .put("size", f.length())
                .put("nextOffset", offset + bytes.size)
                .toString(2)
        }

        tool("fs_delete",
            "Delete a file or directory (directory requires recursive=true) inside the server root. " +
                "Destructive: requires confirm=true.",
            schema(mapOf(
                "path" to prop("string", "Path relative to server root."),
                "recursive" to prop("boolean", "Delete a directory and its contents. Default false."),
                "confirm" to confirmProp()
            ), listOf("path", "confirm")), dangerous = true) { a ->
            val f = resolve(a.optString("path", ""))
            if (f == host.serverDir.canonicalFile) throw ToolError("Refusing to delete the server root.")
            if (!f.exists()) throw ToolError("Not found: ${rel(f)}")
            if (f.isDirectory) {
                val children = f.listFiles()
                if (children != null && children.isNotEmpty() && !a.optBoolean("recursive", false)) {
                    throw ToolError("Directory is not empty: ${rel(f)}. Pass recursive=true to delete it with its contents.")
                }
                if (!f.deleteRecursively()) throw ToolError("Delete failed: ${rel(f)}")
            } else {
                if (!f.delete()) throw ToolError("Delete failed: ${rel(f)}")
            }
            JSONObject().put("path", rel(f)).put("deleted", true).toString(2)
        }

        tool("fs_move",
            "Move or rename a file/directory inside the server root. Destructive: requires confirm=true.",
            schema(mapOf(
                "from" to prop("string", "Source path relative to server root."),
                "to" to prop("string", "Destination path relative to server root."),
                "confirm" to confirmProp()
            ), listOf("from", "to", "confirm")), dangerous = true) { a ->
            val src = resolve(a.optString("from", ""))
            val dst = resolve(a.optString("to", ""))
            if (!src.exists()) throw ToolError("Source not found: ${rel(src)}")
            if (dst.exists()) throw ToolError("Destination already exists: ${rel(dst)}")
            dst.parentFile?.mkdirs()
            if (!src.renameTo(dst)) throw ToolError("Move failed: ${rel(src)} -> ${rel(dst)}")
            JSONObject().put("from", rel(src)).put("to", rel(dst)).put("ok", true).toString(2)
        }

        tool("fs_mkdir",
            "Create a directory (including parents) inside the server root. Requires confirm=true.",
            schema(mapOf(
                "path" to prop("string", "Directory path relative to server root."),
                "confirm" to confirmProp()
            ), listOf("path", "confirm")), dangerous = true) { a ->
            val d = resolve(a.optString("path", ""))
            if (!d.exists() && !d.mkdirs()) throw ToolError("mkdir failed: ${rel(d)}")
            JSONObject().put("path", rel(d)).put("ok", true).toString(2)
        }

        tool("pawn_compile",
            "Compile a .pwn script with pawncc. Returns compiler output and the produced .amx size. " +
                "Requires confirm=true.",
            schema(mapOf(
                "path" to prop("string", "Script path relative to server root, e.g. gamemodes/test.pwn."),
                "args" to prop("array", "Extra pawncc arguments, e.g. [\"-d3\"]."),
                "confirm" to confirmProp()
            ), listOf("path", "confirm")), dangerous = true) { a ->
            val extra = ArrayList<String>()
            val arr = a.optJSONArray("args")
            if (arr != null) for (i in 0 until arr.length()) extra.add(arr.optString(i))
            host.compilePawn(a.optString("path", ""), extra).toString(2)
        }

        tool("config_set",
            "Validate and write config.json (backs up the previous file first). Requires confirm=true.",
            schema(mapOf(
                "json" to prop("string", "Complete new JSON content as a string."),
                "path" to prop("string", "Config path relative to server root. Default \"config.json\"."),
                "confirm" to confirmProp()
            ), listOf("json", "confirm")), dangerous = true) { a ->
            val f = resolve(a.optString("path", "config.json"))
            val body = a.optString("json", "")
            if (body.trim().isEmpty()) throw ToolError("json is empty")
            try {
                if (body.trimStart().startsWith("[")) JSONArray(body) else JSONObject(body)
            } catch (e: Exception) {
                throw ToolError("Invalid JSON: ${e.message}. Fix the content and retry.")
            }
            val backup = backup(f)
            f.writeText(body)
            JSONObject().put("path", rel(f)).put("bytes", f.length())
                .put("backup", backup?.let { rel(it) } ?: "")
                .put("note", "Restart the server to apply config changes.")
                .toString(2)
        }

        tool("config_restore",
            "Restore config.json from a backup created by config_set (latest if omitted). " +
                "Backs up the current file first. Requires confirm=true.",
            schema(mapOf(
                "backup" to prop("string", "Backup file name relative to server root. Default: latest config.json backup."),
                "confirm" to confirmProp()
            ), listOf("confirm")), dangerous = true) { a ->
            val target = resolve("config.json")
            val backups = listBackups(target)
            if (backups.isEmpty()) throw ToolError("No config backups found (config.json.bak.*).")
            val chosen = if (a.has("backup") && a.optString("backup").isNotBlank()) {
                val b = resolve(a.optString("backup"))
                if (!b.isFile) throw ToolError("Backup not found: ${rel(b)}")
                b
            } else backups.last()
            val pre = if (target.exists()) backup(target) else null
            chosen.copyTo(target, overwrite = true)
            JSONObject().put("restoredFrom", rel(chosen))
                .put("previousBackup", pre?.let { rel(it) } ?: "")
                .put("note", "Restart the server to apply config changes.")
                .toString(2)
        }

        tool("frp_control",
            "Start or stop the FRP tunnel (frpc). Requires confirm=true.",
            schema(mapOf(
                "enabled" to prop("boolean", "true to start, false to stop."),
                "confirm" to confirmProp()
            ), listOf("enabled", "confirm")), dangerous = true) { a ->
            host.frpControl(a.optBoolean("enabled", false)).toString(2)
        }
    }

    // ---------------------------------------------------------------- 辅助

    private fun rel(f: File): String {
        val base = host.serverDir.canonicalFile
        val p = try { f.canonicalFile } catch (e: Exception) { f.absoluteFile }
        return if (p == base) "." else p.relativeTo(base).path.replace(File.separatorChar, '/')
    }

    /** 把任意相对路径解析到 serverDir 内；越界（含 ../ 与符号链接逃逸）直接拒绝。 */
    private fun resolve(path: String): File {
        val base = host.serverDir.canonicalFile
        if (path.contains('\u0000')) throw ToolError("Invalid path")
        if (path.isBlank()) return base
        val f = File(base, path).canonicalFile
        if (f != base && !f.path.startsWith(base.path + File.separator)) {
            throw ToolError(
                "Path escapes the server sandbox: \"$path\". Paths must stay inside the server directory, e.g. \"config.json\".")
        }
        return f
    }

    private fun confirmProp(): JSONObject =
        prop("boolean", "Must be true to execute this destructive operation.")

    private fun schema(props: Map<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
        val p = JSONObject()
        for ((k, v) in props) p.put(k, v)
        val s = JSONObject().put("type", "object").put("properties", p)
        if (required.isNotEmpty()) s.put("required", JSONArray(required))
        return s
    }

    private fun prop(type: String, desc: String): JSONObject =
        JSONObject().put("type", type).put("description", desc)

    private fun isBinary(bytes: ByteArray): Boolean {
        val n = minOf(bytes.size, 8192)
        for (i in 0 until n) if (bytes[i].toInt() == 0) return true
        return false
    }

    private fun elfArch(f: File): String {
        return try {
            val head = ByteArray(20)
            f.inputStream().use { it.read(head) }
            if (head.size < 20 || head[0] != 0x7f.toByte() || head[1] != 'E'.code.toByte()) return "not-elf"
            when ((head[18].toInt() and 0xff) or ((head[19].toInt() and 0xff) shl 8)) {
                0xB7 -> "arm64"
                0x28 -> "arm32"
                0x3E -> "x86_64"
                0x03 -> "x86"
                else -> "unknown"
            }
        } catch (e: Exception) { "error" }
    }

    /** 从文件尾部读取，避免把超大日志整个读进内存。 */
    private fun tailLines(f: File, maxLines: Int): List<String> {
        val maxBytes = 1024 * 1024
        RandomAccessFile(f, "r").use { raf ->
            val len = raf.length()
            val start = maxOf(0L, len - maxBytes)
            raf.seek(start)
            val buf = ByteArray((len - start).toInt())
            raf.readFully(buf)
            val text = String(buf, Charsets.UTF_8)
            val lines = text.split("\n")
            val trimmed = if (start > 0 && lines.isNotEmpty()) lines.drop(1) else lines
            return trimmed.takeLast(maxLines)
        }
    }

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun backup(f: File): File? {
        if (!f.isFile) return null
        val bak = File(f.parentFile, "${f.name}.bak.${stamp()}")
        f.copyTo(bak, overwrite = true)
        // 只保留最近 5 份
        val all = listBackups(f)
        all.dropLast(5).forEach { try { it.delete() } catch (e: Exception) {} }
        return bak
    }

    private fun listBackups(f: File): List<File> =
        f.parentFile?.listFiles { _, name -> name.startsWith(f.name + ".bak.") }
            ?.sortedBy { it.name } ?: emptyList()

    /** 供状态工具复用的常量时间比较（防止 token 猜测的时序侧信道）。 */
    fun safeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
