package com.openmp.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class OmpServerService : Service() {
    @Volatile private var hbRun = false
    @Volatile private var manualStop = false
    @Volatile private var announceRun = false
    private var announceThread: Thread? = null
    private var hbThread: Thread? = null
    companion object {
        const val CHANNEL_ID = "omp_channel"
        const val ACTION_START = "com.openmp.app.START"
        const val ACTION_STOP = "com.openmp.app.STOP"
        const val ACTION_RESTART = "com.openmp.app.RESTART"
        const val ACTION_FRPC_START = "com.openmp.app.FRPC_START"
        const val ACTION_FRPC_STOP = "com.openmp.app.FRPC_STOP"
        const val ACTION_FTP_TOGGLE = "com.openmp.app.FTP_TOGGLE"
        const val ACTION_MCP_APPLY = "com.openmp.app.MCP_APPLY"
        const val ACTION_SYNC_ASSETS = "com.openmp.app.SYNC_ASSETS"
        /** APK 内置服务器资源的版本；改动 assets/server 后需 +1。 */
        const val ASSET_VER = "245"
    }

    private var serverProc: Process? = null
    private var frpcProc: Process? = null
    private var frpcOn = false
    private var ftpServer: FtpServer? = null
    private var mcpServer: McpServer? = null
    private var mcpPort = 0
    private var mcpToken = ""
    private var serverLogOut: File? = null
    private var stateFile: File? = null
    private var frpcStateFile: File? = null
    private var lastNotifyAt = 0L

    override fun onCreate() {
        super.onCreate()
        val ch = NotificationChannel(CHANNEL_ID, "OMP Server", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        frpcStateFile = File(getExternalFilesDir(null), "frpc_state.txt")
        loadFrpcState()
        // 服务创建时自动启动 FTP / MCP（若设置页开关开着）；独立于 omp-server 是否运行
        Thread { startFtpServer() }.start()
        Thread { applyMcpConfig(null) }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServer()
                log("Stopped by user.")
                // MCP / FTP 独立于 omp-server：只要它们还开着，就保持前台服务运行
                val keep = mcpPrefs().getBoolean("mcp_enabled", false) || ftpServer != null || frpcOn
                if (!keep) scheduleIdleStop()
                else if (mcpServer?.running == true) {
                    try { startForeground(1, buildNotification("MCP: http://${localIp()}:$mcpPort/mcp")) } catch (e: Exception) {}
                }
                return START_STICKY
            }
            ACTION_RESTART -> { stopServer(); thread { startServer() }; return START_STICKY }
            ACTION_FRPC_START -> { startForeground(1, buildNotification("FRP starting...")); thread { startFrpc() }; return START_STICKY }
            ACTION_FRPC_STOP -> { stopFrpc(); log("FRP stopped by user."); return START_STICKY }
            ACTION_FTP_TOGGLE -> { thread { startFtpServer() }; return START_STICKY }
            ACTION_MCP_APPLY -> { thread { applyMcpConfig(intent) }; return START_STICKY }
            ACTION_SYNC_ASSETS -> { thread { syncAssetsOnly() }; return START_STICKY }
            else -> {
                if (serverProc?.isAlive == true) { log("Server already running."); return START_STICKY }
                startForeground(1, buildNotification("Starting..."))
                thread { startServer() }
                return START_STICKY
            }
        }
    }

    private fun buildNotification(text: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OMP Server")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .build()

    private fun thread(block: () -> Unit) = Thread(block).start()

    private fun startServer() {
        manualStop = false
        try {
            val dir = File(filesDir, "server").apply { mkdirs() }
            File(dir, "plugins").mkdirs()
            File(dir, "scriptfiles").mkdirs()
            stateFile = File(filesDir, "state.txt")
            log("=== session ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} ===")
            log("Data dir : ${dir.absolutePath}")

            // 每次启动都执行增量释放：
            //  - components / pawncc：逐文件比对，缺失才写（见 ensureRequiredAssets）
            //  - gamemodes / filterscripts / npcmodes / frpc 等目录：目录已存在则整棵跳过
            //  - config.json 等文件：文件已存在则跳过
            // 任何情况下都不覆盖用户已有文件（官方 include 例外，见 ensureRequiredAssets）。
            copyIfAbsent("server", dir)
            log("assets checked (incremental): existing files kept")
            ensureRequiredAssets(dir)
            syncExternal(dir)
            mergeGamemodes(dir)

            val exe = File(dir, "omp-server")
            AppState.phase = "starting"
            AppState.running = true
            writeState("1")
            serverLogOut = File(getExternalFilesDir(null), "server_log.txt")
            try { if (serverLogOut!!.exists()) serverLogOut!!.delete() } catch (e: Exception) {}
            log("server log -> " + serverLogOut!!.absolutePath + " (cleared on restart)")
            log("Launching omp-server...")
            val ok = launch(exe, dir)
            if (!ok) {
                AppState.lastError = "exec failed (see log)"
                log("LAUNCH FAILED.")
                writeState("0")
                notifyLog("Launch failed - see log")
                return
            }
            AppState.running = true
            Thread.sleep(800)
            startFtpServer()
            // FRP 随服务器启动（默认开）：在后台线程拉起，不阻塞服务器启动流程
            if (getSharedPreferences("omp", Context.MODE_PRIVATE).getBoolean("frp_auto_start", true)) {
                if (frpcRunning()) {
                    frpcOn = true
                    writeFrpcState()
                    log("FRP autostart: already running")
                } else {
                    log("FRP autostart: starting")
                    thread { startFrpc() }
                }
            }
            AppState.startMillis = System.currentTimeMillis()
            AppState.port = readPort(File(dir, "config.json"))
            AppState.gamemode = readGamemode(dir)
            AppState.phase = "starting"
            writeState("1")
            log("Server running. Port=${AppState.port} Gamemode=${AppState.gamemode}")
            startListAnnounce(dir)
            hbRun = true
            hbThread = Thread {
                var i = 0
                try {
                    while (hbRun) {
                        AppState.lastBeat = System.currentTimeMillis()
                        if (i < 4) AppState.phase = "starting" else AppState.phase = "running"
                        i++
                        writeState(if (AppState.running) "1" else "0")
                        Thread.sleep(2000)
                    }
                } catch (e: InterruptedException) {}
            }.apply { isDaemon = true; start() }
            readStream(serverProc!!.inputStream)
            val rc = serverProc!!.waitFor()
            stopListAnnounce()
            hbRun = false
            AppState.running = false
            AppState.phase = "stopped"
            writeState("0")
            log("Server exited, code=$rc")
            exportLogToExternal(dir)
            notifyLog("Server exited ($rc)")
            // 崩溃/意外退出自动重启（区分人为手动停止）
            try {
                val autoRestart = getSharedPreferences("omp", Context.MODE_PRIVATE).getBoolean("auto_restart", false)
                if (!manualStop && autoRestart) {
                    log("Unexpected exit detected - auto restarting in 1s")
                    notifyLog("Auto restarting...")
                    Thread.sleep(1000)
                    thread { startServer() }
                    return
                }
            } catch (e: Exception) { log("auto-restart check: $e") }
        } catch (e: Exception) {
            AppState.lastError = e.toString()
            log("FAILED: $e")
            writeState("0")
            notifyLog("Failed: $e")
        }
    }

    private fun launch(exe: File, dir: File): Boolean {
        log("DIAG android=${android.os.Build.VERSION.RELEASE} sdk=${android.os.Build.VERSION.SDK_INT}")
        val p = exe.absolutePath
        log("DIAG exists=${exe.exists()} size=${exe.length()} canExec=${exe.canExecute()}")

        // 0) nativeLibraryDir (extractNativeLibs): the only system-sanctioned executable spot
        try {
            val libDir = File(applicationInfo.nativeLibraryDir)
            if (libDir.isDirectory) {
                log("DIAG nativeLibraryDir: " + libDir.absolutePath)
                log("DIAG " + sh("ls -lZ " + libDir.absolutePath))
                val serverBin = File(libDir, "libompserver.so")
                if (serverBin.isFile) {
                    log("DIAG try native lib exec: ${serverBin.absolutePath} canExec=${serverBin.canExecute()}")
                    if (tryExec(serverBin.absolutePath, dir)) return true
                } else {
                    log("DIAG libompserver.so missing in " + libDir.absolutePath)
                }
            } else {
                log("DIAG nativeLibraryDir missing: " + applicationInfo.nativeLibraryDir)
            }
        } catch (e: Exception) { log("DIAG libdir: ${e.message}") }

        if (tryExec(p, dir)) return true

        sh("chmod 755 '$p'")
        log("DIAG after chmod canExec=${exe.canExecute()}")
        if (tryExec(p, dir)) return true

        val ls = sh("ls -lZ '$p'")
        log("DIAG ls -lZ: $ls")
        if (tryExec(p, dir)) return true

        // sh -c exec: capture exit code to distinguish real exec vs shell error
        try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", "exec '$p' 2>&1")
            pb.directory(dir)
            applyRuntimeLibPath(pb, dir)
            serverProc = pb.start()
            val proc = serverProc!!
            // sh-exec 分支无法用 redirectOutput（要先读输出判断是否立刻退出），
            // 这里起一个 tee 线程：既写 server_log.txt，又保留前 2 秒输出用于诊断。
            val seen = StringBuilder()
            val tee = Thread {
                try {
                    val reader = BufferedReader(InputStreamReader(proc.inputStream))
                    val writer = serverLogOut?.let { java.io.PrintWriter(java.io.FileWriter(it, true), true) }
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (seen.length < 200000) seen.append(line).append('\n')
                        writer?.println(line)
                    }
                    writer?.flush()
                } catch (e: Exception) {}
            }
            tee.isDaemon = true
            tee.start()
            log("DIAG sh-exec process started, waiting 2s...")
            val exited = proc.waitFor(2, TimeUnit.SECONDS)
            if (!exited || proc.isAlive) {
                log("DIAG sh-exec appears alive (real exec) -> keep as server process")
                return true
            }
            val code = proc.exitValue()
            try { Thread.sleep(150) } catch (e: InterruptedException) {}
            val out = seen.toString()
            log("DIAG sh-exec exited code=$code out='${out.trim()}'")
            serverProc = null
        } catch (e: IOException) {
            log("DIAG sh-exec threw: ${e.message}")
        }

        // extra candidate dirs
        for (cand in listOf(codeCacheDir, File(filesDir, "app_webview"))) {
            var ok = false
            try {
                cand.mkdirs()
                val c = File(cand, "omp-server")
                exe.copyTo(c, overwrite = true)
                c.setExecutable(true, false)
                log("DIAG try dir: ${c.absolutePath} canExec=${c.canExecute()}")
                ok = tryExec(c.absolutePath, dir)
                if (ok) { log("Running from ${c.absolutePath}"); return true }
            } catch (e: Exception) { log("DIAG cand ${cand.absolutePath}: ${e.message}") }
        }

        File(cacheDir, "omp-server").let { c ->
            try {
                exe.copyTo(c, overwrite = true)
                c.setExecutable(true, false)
                log("DIAG retry from cache: $c canExec=${c.canExecute()}")
                if (tryExec(c.absolutePath, dir)) { log("Running from cache dir"); return true }
            } catch (e: IOException) { log("DIAG cache copy: ${e.message}") }
        }
        return false
    }

    private fun tryExec(path: String, dir: File): Boolean {
        return try {
            val pb = ProcessBuilder(path)
            pb.directory(dir)
            pb.redirectErrorStream(true)
            applyRuntimeLibPath(pb, dir)
            serverLogOut?.let { pb.redirectOutput(it) }
            serverProc = pb.start()
            log("Launched: $path")
            true
        } catch (e: IOException) {
            log("DIAG exec('$path') -> ${e.message}")
            false
        }
    }

    private fun sh(cmd: String): String = try {
        val proc = Runtime.getRuntime().exec(arrayOf("/system/bin/sh", "-c", cmd))
        val s = readAll(proc.inputStream)
        proc.waitFor(5, TimeUnit.SECONDS)
        s.trim()
    } catch (e: Exception) { "sh-err:$e" }

    private fun readAll(input: InputStream): String {
        val r = BufferedReader(InputStreamReader(input))
        val sb = StringBuilder()
        var line: String?
        while (true) { line = r.readLine() ?: break; sb.append(line).append('\n') }
        return sb.toString()
    }

    /** 启动 FTP 服务器（独立于 omp-server；由设置页开关控制，开→自动启动）。 */
    private fun startFtpServer() {
        try {
            val dir = File(filesDir, "server").apply { mkdirs() }
            val prefs = getSharedPreferences("omp", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("ftp_enabled", true)) { log("FTP disabled by settings"); stopFtpServer(); return }
            if (ftpServer?.running == true) { log("FTP already running"); return }
            val ftpPort = prefs.getInt("ftp_port", 2122)
            var started = false
            for (attempt in 0..4) {
                try {
                    val trial = if (attempt == 0) ftpPort else ftpPort + attempt
                    val ftpUser = prefs.getString("ftp_user", "").orEmpty()
                    val ftpPass = prefs.getString("ftp_pass", "").orEmpty()
                    val fs = FtpServer(dir, trial, ftpUser, ftpPass)
                    // FTP 命令日志（诊断 MT 等客户端握手/登录问题）
                    val ftpLogFile = File(getExternalFilesDir(null), "ftp_log.txt")
                    fs.logSink = { s ->
                        try { ftpLogFile.appendText("[" + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "] $s\n") } catch (e: Exception) {}
                    }
                    try { ftpLogFile.writeText("") } catch (e: Exception) {}
                    fs.start()
                    ftpServer = fs
                    log("FTP server listening on :" + trial + " (root " + dir.absolutePath + ", user='" + ftpUser + "')")
                    started = true
                    break
                } catch (e: Exception) { log("FTP start :" + (ftpPort + attempt) + " failed: " + e.message) }
            }
            if (!started) log("FTP could not bind any port")
        } catch (e: Exception) { log("FTP start error: " + e.message) }
    }

    /** 停止 FTP 服务器。 */
    private fun stopFtpServer() {
        ftpServer?.let { try { it.stop() } catch (e: Exception) {} }
        ftpServer = null
        log("FTP stopped")
    }

    private fun stopServer() {
        manualStop = true
        stopListAnnounce()
        // FTP 独立于服务器：停止服务器时保留 FTP（只要设置页开关开着）
        AppState.running = false
        serverProc?.let { proc ->            proc.destroy()
            try { proc.waitFor(3000, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}
            if (proc.isAlive) proc.destroyForcibly()
        }
        serverProc = null
        writeState("0")
    }

    // ---------- open.mp 公共服务器列表公告 ----------
    // open.mp 原生 announce 请求会把“发出公告请求的来源 IP + 端口”回查；经过 FRP/NAT 时
    // 来源 IP 不是公网映射 IP，会出现 406 socket read timed out。
    // 官方 Web API 的 POST /servers/ 可以直接提交 公网 IP:端口，由列表服务器主动回查该地址，
    // 因此配置了 network.public_addr 时由 App 定时提交，而不是依赖原生 announce 的来源 IP。
    private fun startListAnnounce(dir: File) {
        stopListAnnounce()
        try {
            val cfgFile = File(dir, "config.json")
            if (!cfgFile.exists()) return
            val j = JSONObject(cfgFile.readText())
            if (!j.optBoolean("announce", false)) return
            val net = j.optJSONObject("network")
            val publicAddr = net?.optString("public_addr", "")?.trim().orEmpty()
            if (publicAddr.isEmpty()) return
            val port = net?.optInt("port", AppState.port)?.takeIf { it > 0 } ?: AppState.port
            val address = if (publicAddr.contains(':') && !publicAddr.startsWith("[")) "[$publicAddr]:$port" else "$publicAddr:$port"
            announceRun = true
            announceThread = Thread {
                var lastResult = ""
                var first = true
                try {
                    while (announceRun && serverProc?.isAlive == true) {
                        if (first) { first = false; Thread.sleep(5000) } else Thread.sleep(60000)
                        if (!announceRun || serverProc?.isAlive != true) break
                        try {
                            val res = postOpenMpServer(address)
                            if (res != lastResult) {
                                log("[ListAnnounce] $address -> $res")
                                lastResult = res
                            }
                        } catch (e: Exception) {
                            val r = "error: ${e.message}"
                            if (r != lastResult) {
                                log("[ListAnnounce] $address -> $r")
                                lastResult = r
                            }
                        }
                    }
                } catch (e: InterruptedException) {}
            }.apply { isDaemon = true; start() }
            log("[ListAnnounce] enabled: $address (API POST every 60s)")
        } catch (e: Exception) {
            log("[ListAnnounce] init failed: ${e.message}")
        }
    }

    private fun stopListAnnounce() {
        announceRun = false
        announceThread?.interrupt()
        announceThread = null
    }

    private fun postOpenMpServer(address: String): String {
        val conn = (URL("https://api.open.mp/servers/").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "omp-server-android")
        }
        try {
            val body = JSONObject().put("ip", address).toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = try { stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
            return if (code in 200..299) "HTTP $code active=${text.contains("\"active\":true")}" else "HTTP $code ${text.replace('\n', ' ').take(180)}"
        } finally {
            conn.disconnect()
        }
    }

    private fun readStream(input: InputStream) {
        thread {
            try {
                BufferedReader(InputStreamReader(input)).useLines { lines ->
                    lines.forEach { log(it) }
                }
            } catch (e: IOException) {}
        }
    }

    // ---------- FRP (frpc 内网穿透) ----------
    private fun frpcDir(): File = File(filesDir, "server").apply { mkdirs() }.let { File(it, "frpc") }

    private fun frpcConfig(): File = File(frpcDir(), "frpc.toml")

    private fun startFrpc() {
        manualStop = false
        try {
            if (frpcRunning()) { frpcOn = true; writeFrpcState(); log("FRP already running."); return }
            val cfg = frpcConfig()
            val dir = frpcDir()
            log("=== FRP start ===")
            log("cfg : ${cfg.absolutePath} exists=${cfg.exists()}")
            if (!cfg.exists()) {
                try { copyAssets("server/frpc/frpc.toml", frpcDir()) } catch (e: Exception) { log("FRP cfg restore: ${e.message}") }
            }
            if (!cfg.exists()) { log("FRP: frpc.toml missing."); return }

            // 从 nativeLibraryDir 找 libfrpc.so（系统认可的可执行位置，与 omp-server 一致）
            val exe = File(applicationInfo.nativeLibraryDir, "libfrpc.so")
            if (!exe.exists()) {
                log("FRP: libfrpc.so missing in " + applicationInfo.nativeLibraryDir)
                return
            }
            log("frpc: ${exe.absolutePath} size=${exe.length()}")
            val pb = ProcessBuilder(exe.absolutePath, "-c", cfg.absolutePath)
            pb.directory(dir)
            pb.redirectErrorStream(true)
            val out = File(getExternalFilesDir(null), "frpc_log.txt")
            try { if (out.exists()) out.delete() } catch (e: Exception) {}
            pb.redirectOutput(out)
            frpcProc = pb.start()
            // 等 2 秒判断是否真正起来（frpc 若配置错误会立即退出）
            val exited = frpcProc!!.waitFor(2, TimeUnit.SECONDS)
            if (exited && !frpcProc!!.isAlive) {
                val code = frpcProc!!.exitValue()
                val err = try { out.readText().take(2000) } catch (e: Exception) { "" }
                log("FRP exited code=$code\n$err")
                frpcProc = null
                frpcOn = false
                writeFrpcState()
                notifyLog("FRP failed (code $code) - see frpc_log")
                return
            }
            frpcOn = true
            writeFrpcState()
            log("FRP running (pid via pidof)")
            notifyLog("FRP running")
            // 读日志流（frpc 持续输出）
            readStream(FileInputStream(out))
            frpcProc!!.waitFor()
            frpcOn = false
            writeFrpcState()
            log("FRP exited")
            notifyLog("FRP exited")
        } catch (e: Exception) {
            frpcOn = false
            writeFrpcState()
            log("FRP FAILED: $e")
            notifyLog("FRP failed: $e")
        }
    }

    private fun stopFrpc() {
        try { frpcProc?.let { proc -> proc.destroy(); try { proc.waitFor(2000, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {}; if (proc.isAlive) proc.destroyForcibly() } } catch (e: Exception) {}
        frpcProc = null
        frpcOn = false
        writeFrpcState()
        log("FRP stopped")
    }

    private fun frpcRunning(): Boolean {
        // 进程名是 libfrpc.so（从 nativeLibraryDir 执行），pidof frpc 匹配不到，
        // 因此直接扫 /proc/*/cmdline 判断。
        if (frpcProc?.isAlive == true) return true
        return try {
            File("/proc").listFiles()?.any { d ->
                val name = d.name
                if (name.isEmpty() || name[0] !in '0'..'9') return@any false
                try { File(d, "cmdline").readBytes().toString(Charsets.UTF_8).contains("libfrpc.so") } catch (e: Exception) { false }
            } ?: false
        } catch (e: Exception) { false }
    }

    private fun writeFrpcState() {
        val text = "running=${if (frpcOn) "1" else "0"}\n"
        frpcStateFile?.let { f -> try { f.writeText(text) } catch (e: Exception) {} }
        try { val ext = getExternalFilesDir(null)?.let { File(it, "frpc_state.txt") }; ext?.writeText(text) } catch (e: Exception) {}
    }

    private fun loadFrpcState() {
        val ext = getExternalFilesDir(null)?.let { File(it, "frpc_state.txt") }
        if (ext != null && ext.exists()) {
            try {
                val m = HashMap<String, String>()
                ext.readLines().forEach { l -> val i = l.indexOf('='); if (i > 0) m[l.substring(0, i)] = l.substring(i + 1) }
                frpcOn = m["running"] == "1"
            } catch (e: Exception) {}
        }
    }

    @Synchronized
    private fun log(s: String) {
        AppState.append(s)
        android.util.Log.d("omp-service", s)
        val now = System.currentTimeMillis()
        if (now - lastNotifyAt > 1500) {  // throttle notifications
            lastNotifyAt = now
            notifyLog("Running...")
        }
    }

    private fun notifyLog(text: String) {
        getSystemService(NotificationManager::class.java).notify(1, buildNotification(text))
    }

    private fun copyAssets(path: String, targetDir: File) {
        val am = assets
        val entries = am.list(path) ?: return
        for (e in entries) {
            val out = File(targetDir, e)
            val child = "$path/$e"
            try {
                am.open(child).use { input -> FileOutputStream(out).use { os ->
                    val buf = ByteArray(65536)
                    while (true) { val n = input.read(buf); if (n <= 0) break; os.write(buf, 0, n) }
                } }
            } catch (e: IOException) {
                log("Extracting dir: $child")
                if (!out.mkdirs()) log("mkdir failed: $out (maybe exists)")
                copyAssets(child, out)
            }
        }
    }

    /**
     * 只补缺失的资源：对比 assets 的子目录与目标，仅把目标里【不存在】的文件补上。
     * 已存在的文件一律保留（不覆盖），从而避免覆盖用户修改过的 config.json 等文件。
     */
    private fun copyMissing(path: String, targetDir: File) {
        val am = assets
        val entries = am.list(path) ?: return
        for (e in entries) {
            val out = File(targetDir, e)
            val child = "$path/$e"
            if (out.exists()) {
                if (out.isDirectory) copyMissing(child, out)
                continue // 文件已存在 → 保留用户版本，不覆盖
            }
            try {
                am.open(child).use { input -> FileOutputStream(out).use { os ->
                    val buf = ByteArray(65536)
                    while (true) { val n = input.read(buf); if (n <= 0) break; os.write(buf, 0, n) }
                } }
            } catch (e: IOException) {
                if (!out.mkdirs()) log("mkdir failed: $out (maybe exists)")
                copyMissing(child, out)
            }
        }
    }

    /**
     * 顶层增量释放：对 assets 指定目录下的每个条目
     *  - 文件：目标已存在 → 跳过；不存在 → 写出
     *  - 目录：目标目录已存在 → 整棵跳过（不进入、不补缺）；不存在 → 整棵释放
     * 用于 gamemodes / filterscripts / npcmodes / frpc 等“按目录存在性”判断的资源。
     */
    private fun copyIfAbsent(path: String, targetDir: File) {
        val entries = assets.list(path) ?: return
        for (e in entries) {
            val out = File(targetDir, e)
            val child = "$path/$e"
            if (out.exists()) continue
            try {
                assets.open(child).use { input -> FileOutputStream(out).use { os ->
                    val buf = ByteArray(65536)
                    while (true) { val n = input.read(buf); if (n <= 0) break; os.write(buf, 0, n) }
                } }
            } catch (e: IOException) {
                if (!out.mkdirs() && !out.isDirectory) { log("mkdir failed: $out"); continue }
                copyAssets(child, out)
            }
        }
    }

    /**
     * 每次启动时确保运行必需的资源齐全：components（组件库）与 pawncc（编译器）。
     * 只对比 assets 里同名资源是否缺失，缺失则补上；其它目录（config、gamemodes 等）不检查、不覆盖。
     */
    private fun ensureRequiredAssets(dir: File) {
        syncOfficialComponents(dir)
        copyMissing("server/pawncc", File(dir, "pawncc"))
        // 官方 include 必须随内核版本覆盖：open.mp 升级会新增/删除原生函数，
        // 旧头文件会让脚本编译出与内核不匹配的调用。只覆盖 APK 自带的官方 .inc，
        // 用户或资源包装的额外头文件（YSI、插件 .inc）不受影响。
        val incCount = syncOfficialIncludes(dir)
        // 运行时库必须用 APK 内置版本覆盖：旧版本曾把它拷进 plugins/，
        // 那些副本未做 DT_AARCH64_BTI_PLT 修补，会让 bionic 打印 unused DT entry。
        copyAlways("server/libs", File(dir, "libs"))
        materializeRuntimeLibs(dir)
        listOf("libc++_shared.so", "libcpprest.so", "libcpprest.so.2.10").forEach { n ->
            try { File(File(dir, "plugins"), n).delete() } catch (e: Exception) {}
        }
        // 只有确实写入了 include 才记录版本号，避免复制失败后不再重试。
        if (incCount > 0) {
            try { File(dir, ".asset_ver").writeText(ASSET_VER) } catch (e: Exception) {}
        }
        log("ensured required assets (components/pawncc/libs, includes=$incCount)")
    }

    /**
     * 仅刷新官方 include 与资源版本号（App 启动时调用）。
     * 服务器可能仍在运行，因此不动 components/libs 等已加载的二进制。
     */
    private fun syncAssetsOnly() {
        try {
            val dir = File(filesDir, "server").apply { mkdirs() }
            val n = syncOfficialIncludes(dir)
            // 只有确实写入成功才记录版本号，避免复制失败后误以为已是最新。
            if (n > 0) {
                try { File(dir, ".asset_ver").writeText(ASSET_VER) } catch (e: Exception) {}
            }
            log("official includes refreshed: $n files (v$ASSET_VER)")
        } catch (e: Exception) {
            log("syncAssetsOnly: ${e.message}")
        }
    }

    /** 覆盖式同步 APK 内置的官方 Pawn include，返回写入的文件数。 */
    private fun syncOfficialIncludes(dir: File): Int = try {
        overwriteDir("server/pawncc/include", File(dir, "pawncc/include"))
    } catch (e: Exception) {
        log("syncOfficialIncludes: ${e.message}")
        0
    }

    /** 递归强制覆盖：assets 里每个文件都写到目标同名位置（目录按需创建）。 */
    private fun overwriteDir(path: String, target: File): Int {
        val am = assets
        val entries = am.list(path) ?: return 0
        if (!target.isDirectory && !target.mkdirs() && !target.isDirectory) return 0
        var written = 0
        for (e in entries) {
            val child = "$path/$e"
            val out = File(target, e)
            // 注意：AssetManager.list() 对文件路径返回空数组而不是 null，
            // 必须用 isNotEmpty() 判断目录，否则文件会被当成目录递归而全部跳过。
            if (am.list(child)?.isNotEmpty() == true) {
                written += overwriteDir(child, out)
                continue
            }
            try {
                am.open(child).use { input -> FileOutputStream(out).use { os ->
                    val buf = ByteArray(65536)
                    while (true) { val n = input.read(buf); if (n <= 0) break; os.write(buf, 0, n) }
                } }
                written++
            } catch (ex: Exception) {
                log("overwrite $child: ${ex.message}")
            }
        }
        return written
    }

    /**
     * 把只随 APK 提供一份的运行时库物化到 server/libs：
     *  - libcpprest.so.2.10：旧版 requests.so 的 DT_NEEDED 指向该名字，
     *    以 libcpprest.so 为源建硬链接（失败则复制），避免 APK 内重复存 9.8MB。
     *  - libc++_shared.so：APK 只放在 lib/（nativeLibraryDir），
     *    这里链接/复制到 server/libs，供 omp-server 与插件 dlopen。
     */
    private fun materializeRuntimeLibs(dir: File) {
        try {
            val libs = File(dir, "libs").apply { mkdirs() }
            val cpprest = File(libs, "libcpprest.so")
            if (cpprest.exists()) {
                linkOrCopy(cpprest, File(libs, "libcpprest.so.2.10"))
            }
            val cxxSrc = File(applicationInfo.nativeLibraryDir, "libc++_shared.so")
            if (cxxSrc.exists()) {
                linkOrCopy(cxxSrc, File(libs, "libc++_shared.so"))
            }
        } catch (e: Exception) {
            log("materializeRuntimeLibs failed: ${e.message}")
        }
    }

    /** 同一分区优先硬链接（几乎零成本），跨分区/权限不足时退回复制。 */
    private fun linkOrCopy(src: File, dst: File) {
        try { dst.delete() } catch (e: Exception) {}
        try {
            Files.createLink(dst.toPath(), src.toPath())
            return
        } catch (e: Exception) {}
        try {
            src.inputStream().use { input ->
                dst.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            log("linkOrCopy ${dst.name} failed: ${e.message}")
        }
    }

    /**
     * 官方组件同步：APK 内的 components.manifest 列出本次构建的官方组件（文件名 + sha256）。
     * 清单里的组件一律用 assets 覆盖旧文件（随 App 升级同步上游修复），
     * 清单之外的文件（用户自己放进去的组件/插件）保持不动。
     * 旧包没有 manifest 时退回“只补缺失”的旧行为。
     */
    private fun syncOfficialComponents(dir: File) {
        val compDir = File(dir, "components")
        val lines = try {
            assets.open("server/components.manifest").bufferedReader().use { it.readLines() }
        } catch (e: Exception) { emptyList() }
        if (lines.isEmpty()) {
            copyMissing("server/components", compDir)
            return
        }
        compDir.mkdirs()
        var synced = 0
        var failed = 0
        for (line in lines) {
            val name = line.trim().substringBefore(' ')
            if (name.isEmpty() || !name.endsWith(".so")) continue
            try {
                assets.open("server/components/$name").use { input ->
                    FileOutputStream(File(compDir, name)).use { os ->
                        val buf = ByteArray(65536)
                        while (true) { val n = input.read(buf); if (n <= 0) break; os.write(buf, 0, n) }
                    }
                }
                synced++
            } catch (e: Exception) { failed++ }
        }
        log("official components synced: $synced" + if (failed > 0) ", failed: $failed" else "")
    }

    /** 用 assets 里的同名文件强制覆盖目标目录（升级 APK 后同步修复过的库）。 */
    private fun copyAlways(assetDir: String, target: File) {
        try {
            val names = assets.list(assetDir) ?: return
            if (names.isEmpty()) return
            target.mkdirs()
            for (name in names) {
                val out = File(target, name)
                try {
                    assets.open("$assetDir/$name").use { input -> FileOutputStream(out).use { os ->
                        val buf = ByteArray(65536)
                        while (true) { val n = input.read(buf); if (n <= 0) break; os.write(buf, 0, n) }
                    } }
                } catch (e: Exception) { log("copyAlways $name: ${e.message}") }
            }
        } catch (e: Exception) { log("copyAlways $assetDir: ${e.message}") }
    }

    private fun hasStoragePerm(): Boolean =
        checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun externalDir(): File? = try {
        val base = Environment.getExternalStorageDirectory()
        val d = File(base, "openmp-server")
        if (!d.exists()) d.mkdirs()
        d
    } catch (e: Exception) { null }

    /** Mirror server content (config/gamemodes/filterscripts/logs) to public /sdcard/openmp-server
     *  so MT manager / FTP can edit them directly; import edits back on every start. */
    private fun syncExternal(dir: File) {
        try {
            val ext = externalDir() ?: return
            if (!hasStoragePerm()) {
                log("External sync skipped: WRITE_EXTERNAL_STORAGE not granted. Path: " + ext.absolutePath)
                return
            }
            File(ext, "gamemodes").mkdirs()
            File(ext, "filterscripts").mkdirs()
            File(dir, "gamemodes").mkdirs()
            File(dir, "filterscripts").mkdirs()
            // 1) export defaults (inner -> outer) only when outer file missing
            File(dir, "config.json").let { if (it.exists() && !File(ext, "config.json").exists()) it.copyTo(File(ext, "config.json")) }
            File(dir, "gamemodes").listFiles()?.forEach { f -> if (f.isFile) { val t = File(File(ext, "gamemodes"), f.name); if (!t.exists()) f.copyTo(t) } }
            File(dir, "filterscripts").listFiles()?.forEach { f -> if (f.isFile) { val t = File(File(ext, "filterscripts"), f.name); if (!t.exists()) f.copyTo(t) } }
            // 2) import edits (outer -> inner, overwrite)
            File(ext, "config.json").let { if (it.exists()) it.copyTo(File(dir, "config.json"), overwrite = true) }
            File(ext, "gamemodes").listFiles()?.forEach { f -> if (f.isFile && f.name.endsWith(".amx")) f.copyTo(File(File(dir, "gamemodes"), f.name), overwrite = true) }
            File(ext, "filterscripts").listFiles()?.forEach { f -> if (f.isFile && f.name.endsWith(".amx")) f.copyTo(File(File(dir, "filterscripts"), f.name), overwrite = true) }
            log("External sync OK: " + ext.absolutePath)
        } catch (e: Exception) { log("syncExternal: " + e) }
    }

    private fun exportLogToExternal(dir: File) {
        try {
            val ext = externalDir() ?: return
            if (!hasStoragePerm()) return
            File(dir, "server_log.txt").let { if (it.exists()) it.copyTo(File(ext, "server_log.txt"), overwrite = true) }
        } catch (e: Exception) {}
    }

    private fun mergeGamemodes(dir: File) {
        try {
            val ext = getExternalFilesDir("gamemodes") ?: return
            if (!ext.exists()) return
            val gm = File(dir, "gamemodes").apply { mkdirs() }
            var n = 0
            ext.listFiles()?.forEach { f -> if (f.isFile) { f.copyTo(File(gm, f.name), overwrite = true); n++ } }
            log("Gamemodes merged: $n file(s)")
        } catch (e: Exception) { log("mergeGamemodes: $e") }
    }

    private fun readGamemode(dir: File): String {
        return try {
            val j = org.json.JSONObject(File(dir, "config.json").readText())
            val pawn = j.optJSONObject("pawn")
            val ms = pawn?.optJSONArray("main_scripts") ?: return ""
            (0 until ms.length()).joinToString(", ") { ms.optString(it) }
        } catch (e: Exception) { "" }
    }

    private fun readPort(cfg: File): Int {
        if (!cfg.exists()) return 7777
        return try {
            val txt = cfg.readText()
            val m = Regex("\"port\"\\s*:\\s*(\\d+)").find(txt)
            m?.groupValues?.get(1)?.toInt() ?: 7777
        } catch (e: Exception) { 7777 }
    }

    private fun writeState(running: String) {
        val text = "running=$running\nphase=${AppState.phase}\nport=${AppState.port}\nstart=${AppState.startMillis}\nlastbeat=${AppState.lastBeat}\ngamemode=${AppState.gamemode}\nerror=${AppState.lastError.replace("\n", " | ")}\n"
        stateFile?.let { f ->
            try { f.writeText(text) } catch (e: IOException) {}
        }
        try {
            val ext = getExternalFilesDir(null)?.let { File(it, "state.txt") }
            ext?.writeText(text)
        } catch (e: IOException) {}
    }

    // ---------- MCP（Model Context Protocol） ----------

    private fun mcpPrefs() = getSharedPreferences("omp", Context.MODE_PRIVATE)

    @Synchronized
    private fun applyMcpConfig(intent: Intent?) {
        val prefs = mcpPrefs()
        // 把 UI 传来的设置同步落到本进程的 prefs，服务下次重建时也能拿到
        if (intent != null && intent.hasExtra("mcp_enabled")) {
            prefs.edit()
                .putBoolean("mcp_enabled", intent.getBooleanExtra("mcp_enabled", false))
                .putInt("mcp_port", intent.getIntExtra("mcp_port", 8765))
                .putString("mcp_token", intent.getStringExtra("mcp_token").orEmpty())
                .commit()
        }
        // 跨进程：UI 进程与 :server 进程各有 SharedPreferences 缓存，
        // 因此开关状态优先从 Intent extras 取，保证点击后立即生效。
        val enabled = if (intent?.hasExtra("mcp_enabled") == true)
            intent.getBooleanExtra("mcp_enabled", false)
        else prefs.getBoolean("mcp_enabled", false)
        if (!enabled) {
            try { mcpServer?.stop() } catch (e: Exception) {}
            mcpServer = null
            mcpPort = 0
            mcpToken = ""
            log("MCP disabled")
            if (serverProc?.isAlive != true) {
                try { stopForeground(true) } catch (e: Exception) {}
                scheduleIdleStop()
            }
            return
        }
        var token = if (intent?.hasExtra("mcp_token") == true)
            intent.getStringExtra("mcp_token").orEmpty()
        else prefs.getString("mcp_token", "").orEmpty()
        if (token.isEmpty()) {
            token = McpServer.generateToken()
            prefs.edit().putString("mcp_token", token).apply()
        }
        val port = if (intent?.hasExtra("mcp_port") == true)
            intent.getIntExtra("mcp_port", 8765)
        else prefs.getInt("mcp_port", 8765)
        // 已在监听同一端口与密钥：无需重启
        if (mcpServer?.running == true && port == mcpPort && token == mcpToken) return
        try { mcpServer?.stop() } catch (e: Exception) {}
        mcpServer = null
        val srv = McpServer(port, token, McpTools(mcpHost), ::log)
        try {
            srv.start()
            cancelIdleStop()
            mcpServer = srv
            mcpPort = port
            mcpToken = token
            val ip = localIp()
            try {
                startForeground(1, buildNotification("MCP: http://${ip.ifEmpty { "127.0.0.1" }}:$port/mcp"))
            } catch (e: Exception) {}
            log("MCP ready: http://$ip:$port/mcp")
        } catch (e: Exception) {
            log("MCP start failed on port $port: $e")
            notifyLog("MCP failed: $e")
        }
    }

    // 服务空闲时延迟停止：避免 onCreate 里的 MCP 初始化线程抢先 stopSelf()，
    // 把刚通过 startService 发来的 FRP/MCP 启动命令所在的进程一起杀掉。
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleStop = Runnable {
        val mcpOn = mcpServer?.running == true
        if (serverProc?.isAlive != true && !mcpOn && ftpServer == null && !frpcOn) {
            try { stopForeground(true) } catch (e: Exception) {}
            stopSelf()
        }
    }
    private fun scheduleIdleStop(delayMs: Long = 4000) {
        idleHandler.removeCallbacks(idleStop)
        idleHandler.postDelayed(idleStop, delayMs)
    }
    private fun cancelIdleStop() = idleHandler.removeCallbacks(idleStop)

    /**
     * 让 omp-server 能 dlopen 插件依赖的运行时库：libc++_shared.so / libcpprest.so。
     * 这些库不在 components/（会被当成组件扫描），而是放在 server/libs/，
     * 通过 LD_LIBRARY_PATH 加入动态链接器搜索路径。
     */
    private fun applyRuntimeLibPath(pb: ProcessBuilder, serverDir: File) {
        try {
            val libs = File(serverDir, "libs").absolutePath
            val plugins = File(serverDir, "plugins").absolutePath
            val old = pb.environment()["LD_LIBRARY_PATH"]
            // libs/ 优先（App 管理的库版本），plugins/ 兼容旧布局
            val base = "$libs:$plugins:${applicationInfo.nativeLibraryDir}"
            pb.environment()["LD_LIBRARY_PATH"] = if (old.isNullOrEmpty()) base else "$base:$old"
        } catch (e: Exception) { log("set LD_LIBRARY_PATH failed: ${e.message}") }
        applyCaCertEnv(pb, serverDir)
    }

    /**
     * Android 没有 OpenSSL 默认查找的 /etc/ssl/certs 或 ca-certificates.crt，
     * 静态链接 OpenSSL 的 omp-server 因此校验 HTTPS 证书失败（SSL server verification failed）。
     * 这里把系统 CA 目录通过 SSL_CERT_DIR 暴露给 OpenSSL，并合并成 PEM bundle 供 SSL_CERT_FILE 使用。
     */
    private fun applyCaCertEnv(pb: ProcessBuilder, serverDir: File) {
        try {
            val caDirs = listOf(
                File("/system/etc/security/cacerts"),
                File("/apex/com.android.conscrypt/cacerts")
            ).filter { it.isDirectory }
            if (caDirs.isNotEmpty()) {
                pb.environment()["SSL_CERT_DIR"] = caDirs.joinToString(":") { it.absolutePath }
            }
            val bundle = ensureCaBundle(serverDir, caDirs)
            if (bundle != null) pb.environment()["SSL_CERT_FILE"] = bundle.absolutePath
        } catch (e: Exception) { log("set SSL CA env failed: ${e.message}") }
    }

    private fun ensureCaBundle(serverDir: File, caDirs: List<File>): File? {
        if (caDirs.isEmpty()) return null
        return try {
            val outDir = File(serverDir, "certs").apply { mkdirs() }
            val out = File(outDir, "ca-bundle.pem")
            val fresh = out.isFile && out.length() > 0 &&
                (System.currentTimeMillis() - out.lastModified() < 7L * 24 * 3600 * 1000)
            if (fresh) return out
            val seen = HashSet<String>()
            val sb = StringBuilder()
            for (d in caDirs) {
                val files = d.listFiles()?.sortedBy { it.name } ?: continue
                for (f in files) {
                    if (!f.isFile || !seen.add(f.name)) continue
                    val text = try { f.readText(Charsets.UTF_8) } catch (e: Exception) { continue }
                    if (!text.contains("BEGIN CERTIFICATE")) continue
                    sb.append(text.trim())
                    sb.append('\n')
                }
            }
            if (sb.isEmpty()) return null
            val tmp = File(outDir, "ca-bundle.pem.tmp")
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(out)) {
                out.writeText(sb.toString(), Charsets.UTF_8)
                tmp.delete()
            }
            log("SSL CA bundle ready: ${out.absolutePath} (${out.length()} bytes)")
            out
        } catch (e: Exception) {
            log("build SSL CA bundle failed: ${e.message}")
            null
        }
    }

    private fun localIp(): String {
        try {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { ni ->
                if (!ni.isUp || ni.isLoopback) return@forEach
                ni.inetAddresses?.toList()?.forEach { addr ->
                    val a = addr as? java.net.Inet4Address ?: return@forEach
                    if (!a.isLoopbackAddress) return a.hostAddress ?: ""
                }
            }
        } catch (e: Exception) {}
        return ""
    }

    /** MCP 工具依赖的宿主能力：状态查询、服务器/FRP 控制、pawncc 编译。 */
    private val mcpHost: McpHost = object : McpHost {
        override val serverDir: File
            get() = File(filesDir, "server").apply { mkdirs() }
        override val serverLogFile: File
            get() {
                // 正常情况下服务把 stdout 写到 server_log.txt；
                // 若该文件缺失（旧启动路径/被清理），回退到 open.mp 自己写的 server/log.txt。
                val ext = File(getExternalFilesDir(null), "server_log.txt")
                return if (ext.exists() && ext.length() > 0) ext else File(serverDir, "log.txt")
            }
        override val nativeLibDir: String
            get() = applicationInfo.nativeLibraryDir

        override fun statusJson(): JSONObject {
            val running = AppState.running && (serverProc?.isAlive == true)
            val uptime = if (running && AppState.startMillis > 0)
                (System.currentTimeMillis() - AppState.startMillis) / 1000 else 0
            return JSONObject()
                .put("running", running)
                .put("phase", AppState.phase)
                .put("port", AppState.port)
                .put("gamemode", AppState.gamemode)
                .put("uptimeSeconds", uptime)
                .put("lastError", AppState.lastError)
                .put("serverDir", serverDir.absolutePath)
                .put("logFile", serverLogFile.absolutePath)
        }

        override fun serverControl(action: String): JSONObject {
            val alive = serverProc?.isAlive == true
            when (action) {
                "start" -> {
                    if (alive) return JSONObject().put("ok", true).put("message", "Server is already running.")
                    try { startForeground(1, buildNotification("Starting...")) } catch (e: Exception) {}
                    thread { startServer() }
                    return JSONObject().put("ok", true).put("message", "Starting server...")
                }
                "stop" -> {
                    if (!alive) return JSONObject().put("ok", true).put("message", "Server is not running.")
                    stopServer()
                    return JSONObject().put("ok", true).put("message", "Server stopped.")
                }
                "restart" -> {
                    stopServer()
                    try { startForeground(1, buildNotification("Restarting...")) } catch (e: Exception) {}
                    thread { startServer() }
                    return JSONObject().put("ok", true).put("message", "Restarting server...")
                }
            }
            return JSONObject().put("ok", false).put("message", "unknown action: $action")
        }

        override fun frpStatusJson(): JSONObject {
            val logTail = try {
                val f = File(getExternalFilesDir(null), "frpc_log.txt")
                if (f.exists()) f.readLines().takeLast(30) else emptyList()
            } catch (e: Exception) { emptyList() }
            return JSONObject()
                .put("running", frpcRunning())
                .put("state", frpcOn)
                .put("config", File(frpcDir(), "frpc.toml").absolutePath)
                .put("recentLog", JSONArray(logTail))
        }

        override fun frpControl(enabled: Boolean): JSONObject {
            if (enabled) {
                if (frpcRunning()) return JSONObject().put("ok", true).put("running", true).put("message", "FRP tunnel already running.")
                val t = Thread { startFrpc() }
                t.start()
                try { t.join(6000) } catch (e: Exception) {}
                val ok = frpcRunning()
                val tail = try {
                    val f = File(getExternalFilesDir(null), "frpc_log.txt")
                    if (f.exists()) f.readLines().takeLast(8) else emptyList<String>()
                } catch (e: Exception) { emptyList<String>() }
                return JSONObject()
                    .put("ok", ok)
                    .put("running", ok)
                    .put("message", if (ok) "FRP tunnel started."
                        else "FRP failed to start. Check frpc/frpc.toml (serverAddr/serverPort/auth.token) and the log below.")
                    .put("log", JSONArray(tail))
            }
            stopFrpc()
            return JSONObject().put("ok", true).put("running", false).put("message", "FRP tunnel stopped.")
        }

        override fun compilePawn(relPath: String, extraArgs: List<String>): JSONObject {
            val base = serverDir.canonicalFile
            val src = File(base, relPath).canonicalFile
            if (src != base && !src.path.startsWith(base.path + File.separator)) {
                throw ToolError("Script path escapes the server sandbox: $relPath")
            }
            if (!src.isFile) throw ToolError("Script not found: $relPath")
            val pawncc = File(nativeLibDir, "libpawncc.so")
            if (!pawncc.exists()) throw ToolError("pawncc missing: ${pawncc.absolutePath}")
            val include = File(base, "pawncc/include")
            val out = File(src.parentFile, src.nameWithoutExtension + ".amx")
            val sb = StringBuilder()
            var code = -1
            try {
                val cmd = ArrayList<String>()
                cmd.add(pawncc.absolutePath)
                cmd.add("-i" + include.absolutePath)
                cmd.add("-o" + out.absolutePath)
                if (extraArgs.isEmpty()) cmd.add("-d3") else cmd.addAll(extraArgs)
                cmd.add(src.absolutePath)
                val pb = ProcessBuilder(cmd)
                pb.directory(base)
                pb.environment()["LD_LIBRARY_PATH"] = nativeLibDir
                pb.redirectErrorStream(true)
                val proc = pb.start()
                val reader = Thread {
                    try {
                        proc.inputStream.bufferedReader().forEachLine { sb.append(it).append('\n') }
                    } catch (e: Exception) {}
                }
                reader.start()
                if (!proc.waitFor(120, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    throw ToolError("pawncc timed out after 120s")
                }
                reader.join(2000)
                code = proc.exitValue()
            } catch (e: ToolError) {
                throw e
            } catch (e: Exception) {
                sb.append("exec failed: ").append(e).append('\n')
            }
            val ok = code == 0 && out.exists()
            return JSONObject()
                .put("ok", ok)
                .put("exitCode", code)
                .put("output", sb.toString())
                .put("amx", if (out.exists()) out.name else "")
                .put("amxSize", if (out.exists()) out.length() else 0)
        }

        override fun log(line: String) {
            this@OmpServerService.log("[mcp] $line")
        }
    }

    override fun onDestroy() { hbRun = false; stopServer(); try { mcpServer?.stop() } catch (e: Exception) {}; mcpServer = null; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}

object AppState {
    var running = false
    var port = 7777
    var startMillis = 0L
    var lastError = ""
    var phase = "stopped"
    var lastBeat = 0L
    var gamemode = ""
    private val buf = StringBuilder()

    @Synchronized
    fun append(s: String) {
        if (buf.length > 80000) buf.delete(0, 20000)
        if (buf.isNotEmpty() && buf.last() != '\n') buf.append('\n')
        buf.append(s).append('\n')
    }

    @Synchronized
    fun text(): String = buf.toString()

    @Synchronized
    fun clear() { buf.setLength(0) }
}
