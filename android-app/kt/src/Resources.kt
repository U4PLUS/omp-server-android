package com.openmp.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/**
 * 资源市场数据层：从 GitHub Release 的 `packages` tag 拉取 catalog.json，
 * 下载统一格式的 zip（manifest.json + 二进制 + 可选 .inc），校验 sha256 后安装到
 * server/components、server/plugins、server/pawncc/include。
 *
 * 所有耗时操作都在 [pool] 上执行；进度与结果回调由调用方 post 回主线程。
 */
object Resources {

    const val REPO = "U4PLUS/omp-server-android"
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

    val pool = Executors.newFixedThreadPool(2)

    // ---------------------------------------------------------------- 数据模型

    data class Pkg(
        val id: String,
        val name: String,
        val version: String,
        val kind: String,          // component | plugin
        val abi: String,
        val binary: String,
        val installTo: String,     // components | plugins
        val include: String?,      // 可选 Pawn 头文件
        val file: String,          // Release 资产名（下载用，如 mysql-1.1.0.zip）
        val path: String,          // catalog 里的相对路径 components/xxx.zip（仅展示）
        val size: Long,
        val sha256: String,
        val binarySha256: String,
        val description: String,
        val author: String,
        val license: String,
        val homepage: String,
        val requires: List<String>,
        val coreVersion: String
    ) {
        val isComponent: Boolean get() = kind == "component"
    }

    data class Catalog(val packages: List<Pkg>, val commit: String, val coreVersion: String)

    // ---------------------------------------------------------------- 目录

    fun componentsDir(serverDir: File) = File(serverDir, "components").apply { mkdirs() }
    fun pluginsDir(serverDir: File) = File(serverDir, "plugins").apply { mkdirs() }
    fun includeDir(serverDir: File) = File(serverDir, "pawncc/include").apply { mkdirs() }

    fun installDir(serverDir: File, p: Pkg): File =
        if (p.isComponent) componentsDir(serverDir) else pluginsDir(serverDir)

    fun binaryFile(serverDir: File, p: Pkg): File =
        File(installDir(serverDir, p), File(p.binary).name)

    fun includeFile(serverDir: File, p: Pkg): File? =
        p.include?.let { File(includeDir(serverDir), File(it).name) }

    // ---------------------------------------------------------------- 安装状态

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("omp_pkgs", Context.MODE_PRIVATE)

    /** 已安装返回其版本号；未安装返回 null。二进制被外部删掉时按未安装处理。 */
    fun installedVersion(ctx: Context, serverDir: File, p: Pkg): String? {
        val v = prefs(ctx).getString("v_" + p.id, null) ?: return null
        if (!binaryFile(serverDir, p).isFile) return null
        return v
    }

    fun isInstalled(ctx: Context, serverDir: File, p: Pkg): Boolean =
        installedVersion(ctx, serverDir, p) != null

    fun hasUpdate(ctx: Context, serverDir: File, p: Pkg): Boolean {
        val v = installedVersion(ctx, serverDir, p) ?: return false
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
        // 离线：读缓存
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
            if (bin.isEmpty()) continue
            val req = ArrayList<String>()
            e.optJSONArray("requires")?.let { ra ->
                for (j in 0 until ra.length()) req.add(ra.optString(j))
            }
            list.add(
                Pkg(
                    id = e.optString("id", bin),
                    name = e.optString("name", e.optString("id", bin)),
                    version = e.optString("version", "?"),
                    kind = e.optString("kind", "component"),
                    abi = e.optString("abi", ""),
                    binary = File(bin).name,
                    installTo = e.optString("installTo", "components"),
                    include = e.optString("include", "").ifEmpty { null }?.let { File(it).name },
                    file = e.optString("file", "").ifEmpty { File(e.optString("path", "")).name },
                    path = e.optString("path", "components/" + e.optString("file", "")),
                    size = e.optLong("size", 0L),
                    sha256 = e.optString("sha256", ""),
                    binarySha256 = e.optString("binarySha256", ""),
                    description = e.optString("description", ""),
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

    /** 安装结果：成功时返回简短说明（含落地路径），失败返回错误文本。 */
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
            if (!download(p.file, zip, onProgress)) {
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
            installZip(ctx, serverDir, p, zip)
            return Result.Ok(L.t("res_ok_install").replace("%s", p.name))
        } catch (e: Exception) {
            return Result.Err((e.message ?: e.javaClass.simpleName))
        } finally {
            try { zip.delete() } catch (e: Exception) {}
        }
    }

    private fun download(path: String, out: File, onProgress: (Int) -> Unit): Boolean {
        for (src in sources(path)) {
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

    /** 解包并落地；zip 内为扁平结构（manifest.json / 二进制 / 可选 .inc）。 */
    private fun installZip(ctx: Context, serverDir: File, p: Pkg, zip: File) {
        var wroteBinary = false
        var wroteInclude = false
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                if (e.isDirectory) continue
                val name = File(e.name).name
                when {
                    name.equals("manifest.json", true) -> {
                        // 只做校验，不落盘
                        zis.readBytes()
                    }
                    name == p.binary || name.endsWith(".so") -> {
                        val f = binaryFile(serverDir, p)
                        f.parentFile?.mkdirs()
                        FileOutputStream(f).use { zis.copyTo(it) }
                        try { f.setReadable(true, false) } catch (ex: Exception) {}
                        wroteBinary = true
                    }
                    name.endsWith(".inc", true) -> {
                        val f = includeFile(serverDir, p) ?: File(includeDir(serverDir), name)
                        f.parentFile?.mkdirs()
                        FileOutputStream(f).use { zis.copyTo(it) }
                        wroteInclude = true
                    }
                    // 其它文件忽略
                }
                zis.closeEntry()
            }
        }
        if (!wroteBinary) throw IllegalStateException(L.t("res_err_nobinary"))
        if (!p.isComponent) registerLegacyPlugin(serverDir, p)
        if (wroteInclude) { /* include 已落盘 */ }
        prefs(ctx).edit().putString("v_" + p.id, p.version).apply()
    }

    /** 传统插件需要写进 config.json 的 pawn.legacy_plugins（值为去掉 .so 的文件名）。 */
    private fun registerLegacyPlugin(serverDir: File, p: Pkg) {
        val cfg = File(serverDir, "config.json")
        if (!cfg.isFile) return
        try {
            val o = JSONObject(cfg.readText())
            val pawn = o.optJSONObject("pawn") ?: JSONObject().also { o.put("pawn", it) }
            val arr = pawn.optJSONArray("legacy_plugins") ?: org.json.JSONArray().also { pawn.put("legacy_plugins", it) }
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
            val keep = org.json.JSONArray()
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

    /** 卸载：删二进制与 .inc；插件同时从 config.json 移除。 */
    fun uninstall(ctx: Context, serverDir: File, p: Pkg): Result {
        return try {
            val f = binaryFile(serverDir, p)
            val existed = f.isFile
            if (existed) f.delete()
            includeFile(serverDir, p)?.let { if (it.isFile) it.delete() }
            if (!p.isComponent) unregisterLegacyPlugin(serverDir, p)
            prefs(ctx).edit().remove("v_" + p.id).apply()
            if (existed) Result.Ok(L.t("res_ok_uninstall").replace("%s", p.name))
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
