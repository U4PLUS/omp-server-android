package com.openmp.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * 资源市场数据层：从附加组件仓库 GitHub Release 的 `packages` tag 拉取 catalog.json，
 * 下载统一格式的 zip（服务器目录结构：components/、plugins/、pawncc/include/），
 * 校验 sha256 后按目录结构落地到 server/。
 *
 * 所有耗时操作都在 [pool] 上执行；进度与结果回调由调用方 post 回主线程。
 */
object Resources {

    const val REPO = "U4PLUS/omp-server-android-addons"
    const val TAG = "packages"

    // 加速镜像（按实测速度排序），最后再试直连。
    private val MIRRORS = listOf("https://gh-proxy.org/", "https://ghfast.top/")

    /** GitHub 直链（catalog 与资源包都从这里取）。 */
    private fun releaseUrl(path: String): String =
        "https://github.com/$REPO/releases/download/$TAG/$path"

    /** 先走加速镜像（按顺序），最后直连；末尾时间戳绕过镜像缓存。 */
    private fun sources(path: String): List<String> {
        val bust = "?t=" + System.currentTimeMillis()
        val out = ArrayList<String>(MIRRORS.size + 1)
        for (m in MIRRORS + "") out.add(m + releaseUrl(path) + bust)
        return out
    }

    /** 直接对完整 URL 套镜像（catalog 里已给出 url 时使用）。 */
    private fun sourcesForUrl(url: String): List<String> {
        val bust = (if (url.contains("?")) "&" else "?") + "t=" + System.currentTimeMillis()
        val out = ArrayList<String>(MIRRORS.size + 1)
        for (m in MIRRORS) out.add(m + url + bust)
        out.add(url + bust)
        return out
    }

    val pool = Executors.newFixedThreadPool(2)

    // ---------------------------------------------------------------- 数据模型

    data class Pkg(
        val id: String,
        val name: String,
        val version: String,
        val kind: String,            // component | plugin | library
        val abi: String,
        val binary: String,          // library 时为空
        val installTo: String,       // components | plugins | pawncc/include
        val includes: List<String>,  // 随包分发的 Pawn 头文件
        val files: List<String>,     // zip 内的服务器相对路径（library 为目录）
        val url: String,             // catalog 提供的完整下载链接
        val file: String,            // Release 资产名（url 为空时回退）
        val size: Long,
        val sha256: String,
        val binarySha256: String,
        val description: String,
        val nameEn: String,          // 可选：英文名称（缺省回退 name）
        val descriptionEn: String,   // 可选：英文介绍（缺省回退 description）
        val author: String,
        val license: String,
        val homepage: String,
        val requires: List<String>,
        val coreVersion: String
    ) {
        val isComponent: Boolean get() = kind == "component"
        val isPlugin: Boolean get() = kind == "plugin"
        val isLibrary: Boolean get() = kind == "library"

        /** 展示名/介绍：英文界面优先用 catalog 的 *_en 字段，缺失回退原文。 */
        val displayName: String get() = if (L.lang == "en" && nameEn.isNotEmpty()) nameEn else name
        val displayDescription: String
            get() = if (L.lang == "en" && descriptionEn.isNotEmpty()) descriptionEn else description

        /** 组件/插件的默认落盘路径。 */
        val binaryPath: String get() = "$installTo/$binary"

        /** zip 内应包含的全部文件；老索引没有 files 时按约定推导。 */
        val expectedFiles: List<String>
            get() = if (files.isNotEmpty()) files else
                (if (binary.isEmpty()) emptyList() else listOf(binaryPath)) +
                    includes.map { "pawncc/include/$it" }
    }

    data class Catalog(val packages: List<Pkg>, val commit: String, val coreVersion: String)

    /** 安装状态：version 为 null 表示磁盘上有文件但没有版本记录（如随 APK 预装）。 */
    data class Installed(val version: String?, val files: List<String>) {
        val known: Boolean get() = version != null
    }

    // ---------------------------------------------------------------- 目录

    private fun markerDir(serverDir: File) = File(serverDir, ".omp-packages")

    fun componentsDir(serverDir: File) = File(serverDir, "components")
    fun pluginsDir(serverDir: File) = File(serverDir, "plugins")
    fun includeDir(serverDir: File) = File(serverDir, "pawncc/include")

    fun targetFile(serverDir: File, rel: String): File = File(serverDir, rel)

    // ---------------------------------------------------------------- 安装状态

    private fun markerFile(serverDir: File, p: Pkg) = File(markerDir(serverDir), p.id + ".json")

    /**
     * 检测是否已安装：
     * 1) 有 `.omp-packages/<id>.json` 记录且二进制在磁盘上 → 已安装（版本已知）；
     * 2) 无记录但按约定的组件/插件路径能找到二进制 → 已安装（版本未知，多为随 APK 预装）。
     */
    fun installed(serverDir: File, p: Pkg): Installed? {
        val mf = markerFile(serverDir, p)
        if (mf.isFile) {
            try {
                val o = JSONObject(mf.readText())
                val ver = o.optString("version", "").ifEmpty { null }
                val arr = o.optJSONArray("files")
                val files = ArrayList<String>()
                if (arr != null) for (i in 0 until arr.length()) files.add(arr.optString(i))
                val list = files.ifEmpty { p.expectedFiles }
                if (present(serverDir, p)) return Installed(ver, list)
            } catch (e: Exception) {
                android.util.Log.d("OMP", "read marker ${p.id} failed: ${e.message}")
            }
        }
        // 回退：磁盘上已有产物（随包预装 / 旧版本安装），视为已安装
        if (present(serverDir, p)) {
            val found = p.expectedFiles.filter { File(serverDir, it).exists() }
            return Installed(null, found.ifEmpty { p.expectedFiles })
        }
        return null
    }

    /** 判断产物是否在磁盘上：库看文件或目录，组件/插件看二进制。 */
    private fun present(serverDir: File, p: Pkg): Boolean =
        if (p.isLibrary) p.expectedFiles.any { File(serverDir, it).exists() }
        else p.binary.isNotEmpty() && File(serverDir, p.binaryPath).isFile

    /** 有版本记录且与索引不一致时才算有更新；版本未知时不提示更新。 */
    fun hasUpdate(serverDir: File, p: Pkg): Boolean {
        val ins = installed(serverDir, p) ?: return false
        val v = ins.version ?: return false
        return v != p.version
    }

    // ---------------------------------------------------------------- 索引

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "res_catalog.json")

    /** 拉取索引；网络失败时回退到上次缓存。返回 (目录, 是否来自缓存)。 */
    fun fetchCatalog(ctx: Context): Pair<Catalog?, Boolean> {
        for (src in sources("catalog.json")) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(src).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 20000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "omp-android-resources")
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode != 200) continue
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val cat = parseCatalog(text) ?: continue
                try { cacheFile(ctx).writeText(text) } catch (e: Exception) {}
                return cat to false
            } catch (e: Exception) {
                android.util.Log.d("OMP", "catalog fetch failed: $src ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
        return try {
            val f = cacheFile(ctx)
            if (f.isFile) parseCatalog(f.readText()) to true else null to false
        } catch (e: Exception) {
            null to false
        }
    }

    private fun parseCatalog(text: String): Catalog? = try {
        val o = JSONObject(text)
        val arr = o.optJSONArray("packages") ?: return null
        val list = ArrayList<Pkg>(arr.length())
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val bin = e.optString("binary", "")
            val kind = e.optString("kind", "component")
            if (bin.isEmpty() && kind != "library") continue
            val req = ArrayList<String>()
            e.optJSONArray("requires")?.let { ra ->
                for (j in 0 until ra.length()) req.add(ra.optString(j))
            }
            val files = ArrayList<String>()
            e.optJSONArray("files")?.let { fa ->
                for (j in 0 until fa.length()) files.add(fa.optString(j))
            }
            val file = e.optString("file", "").ifEmpty { File(e.optString("path", "")).name }
            val incs = ArrayList<String>()
            e.optJSONArray("includes")?.let { ia ->
                for (j in 0 until ia.length()) {
                    val n = File(ia.optString(j)).name
                    if (n.isNotEmpty()) incs.add(n)
                }
            }
            if (incs.isEmpty()) {
                e.optString("include", "").ifEmpty { null }?.let { incs.add(File(it).name) }
            }
            list.add(
                Pkg(
                    id = e.optString("id", bin),
                    name = e.optString("name", e.optString("id", bin)),
                    version = e.optString("version", "?"),
                    kind = kind,
                    abi = e.optString("abi", ""),
                    binary = if (bin.isEmpty()) "" else File(bin).name,
                    installTo = e.optString("installTo", if (kind == "library") "pawncc/include" else "components"),
                    includes = incs,
                    files = files.filter { it.isNotEmpty() },
                    url = e.optString("url", ""),
                    file = file,
                    size = e.optLong("size", 0L),
                    sha256 = e.optString("sha256", ""),
                    binarySha256 = e.optString("binarySha256", ""),
                    description = e.optString("description", ""),
                    nameEn = e.optString("name_en", ""),
                    descriptionEn = e.optString("description_en", ""),
                    author = e.optString("author", ""),
                    license = e.optString("license", ""),
                    homepage = e.optString("homepage", ""),
                    requires = req,
                    coreVersion = e.optString("coreVersion", "")
                )
            )
        }
        Catalog(list, o.optString("commit", ""), o.optString("coreVersion", ""))
    } catch (e: Exception) {
        android.util.Log.d("OMP", "catalog parse failed: ${e.message}")
        null
    }

    // ---------------------------------------------------------------- 下载 + 安装

    sealed class Result {
        data class Ok(val message: String) : Result()
        data class Err(val message: String) : Result()
    }

    fun downloadAndInstall(
        ctx: Context,
        serverDir: File,
        p: Pkg,
        onProgress: (Int) -> Unit
    ): Result {
        val zip = File(ctx.cacheDir, "pkg_${p.id}_${p.version}.zip")
        try {
            onProgress(0)
            if (!download(p, zip, onProgress)) {
                return Result.Err(L.t("res_err_download"))
            }
            if (p.sha256.isNotEmpty()) {
                val got = sha256(zip)
                if (!got.equals(p.sha256, true)) {
                    zip.delete()
                    return Result.Err(L.t("res_err_hash"))
                }
            }
            onProgress(100)
            val files = installZip(serverDir, p, zip)
            writeMarker(serverDir, p, files)
            if (!p.isComponent) registerLegacyPlugin(serverDir, p)
            return Result.Ok(L.t("res_ok_install").replace("%s", p.name))
        } catch (e: Exception) {
            return Result.Err((e.message ?: e.javaClass.simpleName))
        } finally {
            try { zip.delete() } catch (e: Exception) {}
        }
    }

    private fun download(p: Pkg, out: File, onProgress: (Int) -> Unit): Boolean {
        val urls = if (p.url.isNotEmpty()) sourcesForUrl(p.url) else sources(p.file)
        for (src in urls) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(src).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "omp-android-resources")
                }
                if (conn.responseCode != 200) continue
                val total = conn.contentLengthLong
                var done = 0L
                var last = -1
                FileOutputStream(out).use { fos ->
                    conn.inputStream.use { ins ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != last) { last = pct; onProgress(pct) }
                            }
                        }
                    }
                }
                if (out.length() > 0) return true
            } catch (e: Exception) {
                android.util.Log.d("OMP", "pkg download failed: $src ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
        return false
    }

    /**
     * 解包并落地。zip 内是服务器目录结构：
     *   components/<bin>.so、plugins/<bin>.so、pawncc/include/<name>.inc
     * 同时兼容老的扁平格式（只有二进制/头文件，按 catalog 的 installTo 推导）。
     * 返回实际写入的相对路径列表。
     */
    private fun installZip(serverDir: File, p: Pkg, zip: File): List<String> {
        val written = ArrayList<String>()
        var wroteBinary = false
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (e.isDirectory) { zis.closeEntry(); continue }
                val raw = e.name.replace('\\', '/').trimStart('/')
                val mapped = resolveEntryPath(raw, p)
                if (mapped == null) { zis.closeEntry(); continue }
                val rel = mapped
                val f = File(serverDir, rel)
                // 防目录穿越
                if (!f.canonicalPath.startsWith(serverDir.canonicalPath + File.separator)) {
                    zis.closeEntry()
                    continue
                }
                f.parentFile?.mkdirs()
                FileOutputStream(f).use { zis.copyTo(it) }
                try { f.setReadable(true, false) } catch (ex: Exception) {}
                written.add(rel)
                if (f.name.endsWith(".so", true)) wroteBinary = true
                zis.closeEntry()
            }
        }
        if (p.isLibrary) {
            if (!written.any { it.endsWith(".inc", true) }) {
                throw IllegalStateException(L.t("res_err_nofiles"))
            }
        } else if (!wroteBinary) {
            throw IllegalStateException(L.t("res_err_nobinary"))
        }
        return written
    }

    /** 把 zip 条目映射为服务器相对路径；返回 null 表示忽略该条目。 */
    private fun resolveEntryPath(raw: String, p: Pkg): String? {
        val name = File(raw).name
        if (name.isEmpty()) return null
        if (name.equals("manifest.json", true)) return null
        // 已带目录结构：只允许 components/、plugins/、pawncc/ 三个根
        val root = raw.substringBefore('/', "")
        if (root == "components" || root == "plugins" || root == "pawncc") {
            return if (name.endsWith(".so", true) || name.endsWith(".inc", true)) raw else null
        }
        // 扁平格式：按 catalog 推导落点
        return when {
            name.endsWith(".so", true) -> p.binaryPath
            name.endsWith(".inc", true) -> "pawncc/include/$name"
            else -> null
        }
    }

    private fun writeMarker(serverDir: File, p: Pkg, files: List<String>) {
        try {
            markerDir(serverDir).mkdirs()
            val o = JSONObject()
            o.put("id", p.id)
            o.put("version", p.version)
            o.put("installedAt", System.currentTimeMillis())
            val arr = JSONArray()
            for (f in files) arr.put(f)
            o.put("files", arr)
            markerFile(serverDir, p).writeText(o.toString(2))
        } catch (e: Exception) {
            android.util.Log.d("OMP", "write marker ${p.id} failed: ${e.message}")
        }
    }

    /** 传统插件需要写进 config.json 的 pawn.legacy_plugins（值为去掉 .so 的文件名）。 */
    private fun registerLegacyPlugin(serverDir: File, p: Pkg) {
        val cfg = File(serverDir, "config.json")
        if (!cfg.isFile) return
        try {
            val o = JSONObject(cfg.readText())
            val pawn = o.optJSONObject("pawn") ?: JSONObject().also { o.put("pawn", it) }
            val arr = pawn.optJSONArray("legacy_plugins") ?: JSONArray().also { pawn.put("legacy_plugins", it) }
            val key = p.binary.removeSuffix(".so")
            var found = false
            for (i in 0 until arr.length()) if (arr.optString(i) == key) { found = true; break }
            if (!found) arr.put(key)
            cfg.writeText(o.toString(2))
        } catch (e: Exception) {
            android.util.Log.d("OMP", "register legacy plugin failed: ${e.message}")
        }
    }

    private fun unregisterLegacyPlugin(serverDir: File, p: Pkg) {
        val cfg = File(serverDir, "config.json")
        if (!cfg.isFile) return
        try {
            val o = JSONObject(cfg.readText())
            val pawn = o.optJSONObject("pawn") ?: return
            val arr = pawn.optJSONArray("legacy_plugins") ?: return
            val key = p.binary.removeSuffix(".so")
            val keep = JSONArray()
            for (i in 0 until arr.length()) {
                val v = arr.optString(i)
                if (v != key) keep.put(v)
            }
            pawn.put("legacy_plugins", keep)
            cfg.writeText(o.toString(2))
        } catch (e: Exception) {
            android.util.Log.d("OMP", "unregister legacy plugin failed: ${e.message}")
        }
    }

    /** 卸载：按安装记录删文件（含 .inc），插件同时从 config.json 移除。 */
    fun uninstall(ctx: Context, serverDir: File, p: Pkg): Result {
        return try {
            val ins = installed(serverDir, p)
                ?: return Result.Err(L.t("res_err_notinstalled"))
            val files = LinkedHashSet<String>().apply {
                addAll(ins.files)
                addAll(p.expectedFiles)
            }
            var removed = 0
            // 只允许删具体产物；顶层目录（pawncc/include 等）绝不整目录删
            val protectedDirs = setOf(
                "components", "plugins", "pawncc", "pawncc/include", "libs",
                "filterscripts", "gamemodes", "scriptfiles", "npcmodes"
            )
            for (raw in files) {
                val rel = raw.replace('\\', '/').trim('/')
                if (rel.isEmpty() || rel in protectedDirs) continue
                val f = File(serverDir, rel)
                if (!f.canonicalPath.startsWith(serverDir.canonicalPath + File.separator)) continue
                if (f.isDirectory) {
                    if (f.deleteRecursively()) removed++
                } else if (f.isFile && f.delete()) {
                    removed++
                }
            }
            if (!p.isComponent) unregisterLegacyPlugin(serverDir, p)
            try { markerFile(serverDir, p).delete() } catch (e: Exception) {}
            if (removed > 0) Result.Ok(L.t("res_ok_uninstall").replace("%s", p.name))
            else Result.Err(L.t("res_err_notinstalled"))
        } catch (e: Exception) {
            Result.Err(e.message ?: e.javaClass.simpleName)
        }
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val sb = StringBuilder()
        for (b in md.digest()) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    fun humanSize(n: Long): String = when {
        n <= 0 -> "—"
        n >= 1024 * 1024 -> String.format("%.1f MB", n / 1024.0 / 1024.0)
        n >= 1024 -> String.format("%.0f KB", n / 1024.0)
        else -> "$n B"
    }
}
