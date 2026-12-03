package com.openmp.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

/** version.json 的内容（由 CI 在每次构建时生成并随 Release 上传）。 */
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val size: Long,
    val notes: String
)

/**
 * 版本检查：读取 GitHub Release 里的 version.json，按 versionCode 比较；
 * 有新版则弹窗，确认后下载 APK、校验 sha256，再交给系统安装器。
 */
object UpdateChecker {
    private const val PREFS = "omp_prefs"
    private const val KEY_LAST_CHECK = "update_last_check"
    private const val MIRROR = "https://ghfast.top/"
    private const val REPO = "U4PLUS/omp-server-android"

    // 优先正式 Release（/releases/latest），没有正式版时回退到持续更新的预发布。
    private val SOURCES = arrayOf(
        MIRROR + "https://github.com/" + REPO + "/releases/latest/download/version.json",
        MIRROR + "https://github.com/" + REPO + "/releases/download/pre-release/version.json"
    )

    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun currentVersionName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    fun currentVersionCode(ctx: Context): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    } catch (e: Exception) {
        0L
    }

    /** 启动时静默检查：24 小时内只查一次。 */
    fun autoCheck(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - last < 24L * 3600_000L) return
        check(activity, false)
    }

    fun check(activity: Activity, manual: Boolean) {
        if (manual) toast(activity, L.t("update_checking"))
        pool.execute {
            val info = fetch()
            main.post {
                try {
                    activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                } catch (e: Exception) {
                }
                if (info == null) {
                    if (manual) toast(activity, L.t("update_fail"))
                    return@post
                }
                if (info.versionCode <= currentVersionCode(activity)) {
                    if (manual) toast(activity, L.t("update_none") + " (" + info.versionName + ")")
                    return@post
                }
                showUpdateDialog(activity, info)
            }
        }
    }

    private fun fetch(): UpdateInfo? {
        for (src in SOURCES) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(src).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 15000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "omp-android-updater")
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode != 200) continue
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val o = JSONObject(text)
                val code = o.optLong("versionCode", 0L)
                val url = o.optString("apkUrl", "")
                if (code <= 0L || url.isEmpty()) continue
                return UpdateInfo(
                    code,
                    o.optString("versionName", ""),
                    url,
                    o.optString("sha256", ""),
                    o.optLong("apkSize", 0L),
                    o.optString("notes", "")
                )
            } catch (e: Exception) {
                android.util.Log.d("OMP", "update fetch failed: $src ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    private fun showUpdateDialog(activity: Activity, info: UpdateInfo) {
        val sizeText = if (info.size > 0)
            String.format(Locale.US, "%.1f MB", info.size / 1048576.0) else ""
        val msg = buildString {
            append(L.t("update_current")).append(": ").append(currentVersionName(activity))
            append("\n").append(L.t("update_latest")).append(": ").append(info.versionName)
            if (sizeText.isNotEmpty()) append("  (").append(sizeText).append(")")
            if (info.notes.isNotBlank()) append("\n\n").append(info.notes)
        }
        AlertDialog.Builder(activity)
            .setTitle(L.t("update_new"))
            .setMessage(msg)
            .setPositiveButton(L.t("update_now")) { _, _ -> download(activity, info) }
            .setNegativeButton(L.t("update_later"), null)
            .show()
    }

    private fun download(activity: Activity, info: UpdateInfo) {
        val dlg = AlertDialog.Builder(activity)
            .setTitle(L.t("update_downloading"))
            .setMessage("0%")
            .setCancelable(false)
            .create()
        dlg.show()
        pool.execute {
            var conn: HttpURLConnection? = null
            try {
                var url = info.apkUrl
                if (url.startsWith("https://github.com/")) url = MIRROR + url
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "omp-android-updater")
                }
                val total = conn.contentLengthLong
                val out = File(activity.cacheDir, "update.apk")
                FileOutputStream(out).use { fos ->
                    conn.inputStream.use { ins ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    main.post { dlg.setMessage("$pct%") }
                                }
                            }
                        }
                    }
                }
                main.post { dlg.setMessage(L.t("update_verifying")) }
                val sha = sha256(out)
                if (info.sha256.isNotEmpty() && !sha.equals(info.sha256, true)) {
                    out.delete()
                    main.post {
                        dlg.dismiss()
                        toast(activity, L.t("update_bad_hash"))
                    }
                    return@execute
                }
                main.post {
                    dlg.dismiss()
                    ApkInstaller.install(activity, out)
                }
            } catch (e: Exception) {
                main.post {
                    dlg.dismiss()
                    toast(activity, L.t("update_fail") + ": " + e.message)
                }
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun sha256(f: File): String {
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

    private fun toast(a: Activity, msg: String) {
        try {
            Toast.makeText(a, msg, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
        }
    }
}

/** 用 PackageInstaller 安装已下载的 APK（无需 FileProvider）。 */
object ApkInstaller {
    fun install(ctx: Context, apk: File) {
        try {
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(ctx.packageName)
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(ctx, InstallResultReceiver::class.java)
                    .putExtra("session", sessionId)
                var flags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
                val pi = PendingIntent.getBroadcast(ctx, sessionId, intent, flags)
                session.commit(pi.intentSender)
            }
        } catch (e: Exception) {
            Toast.makeText(ctx, L.t("update_install_fail") + ": " + e.message, Toast.LENGTH_LONG).show()
        }
    }
}

/** 接收 PackageInstaller 的回调；需要用户确认时转去系统安装界面。 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirm)
                    } catch (e: Exception) {
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                Toast.makeText(context, L.t("update_installed"), Toast.LENGTH_SHORT).show()
            }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                Toast.makeText(context, L.t("update_install_fail") + ": " + msg, Toast.LENGTH_LONG).show()
            }
        }
    }
}
