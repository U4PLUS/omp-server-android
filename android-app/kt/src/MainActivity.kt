package com.openmp.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Material 3 风格主界面（纯 framework 实现，不依赖 AndroidX）：
 * - 动态浅色 / 深色色板
 * - 顶部 App Bar + 状态胶囊
 * - 底部导航（图标 + 药丸选中态）
 * - 圆角卡片、Filled / Tonal / Outlined 按钮、Chips、现代输入框
 */
class MainActivity : Activity() {
    companion object {
        @Volatile var darkOverride = "auto"
        private const val REQ_OPEN = 1001
        private const val REQ_SAVE = 1002
        private const val REQ_IMPORT_FRP = 1003
        @Volatile var userLang: String? = null

        private const val ACTION_START = "com.openmp.app.START"
        private const val ACTION_STOP = "com.openmp.app.STOP"
        private const val ACTION_RESTART = "com.openmp.app.RESTART"
        private const val ACTION_FRPC_START = "com.openmp.app.FRPC_START"
        private const val ACTION_FRPC_STOP = "com.openmp.app.FRPC_STOP"
    }

    // ---------- 设计令牌（由当前主题提供） ----------
    private var theme: AppTheme = AppTheme.M3_LIGHT
    private var palette: ThemePalette = Themes.palette(AppTheme.M3_LIGHT)
    private var backdrop: GlassBackdropDrawable? = null
    private val glassPanels = mutableListOf<GlassPane>()
    private var glassGl: GlassGlRenderer? = null
    private var glassBg: BitmapDrawable? = null

    /** API 33+ 且着色器编译成功才走逐卡片 AGSL；否则用 GLES 离屏烘焙。 */
    private fun useAgs(): Boolean = GlassShader.available() && GlassShader.probe()

    private fun isDark(): Boolean = theme.dark

    /** 旧代码里偶发的自定义色对，仍按明暗取；主题色请优先用下面的具名函数。 */
    private fun col(l: String, d: String): Int = Color.parseColor(if (isDark()) d else l)

    private fun bgC(): Int = palette.bg
    private fun surfaceC(): Int = palette.surface
    private fun containerC(): Int = palette.container
    private fun containerHighC(): Int = palette.containerHigh
    private fun textC(): Int = palette.text
    private fun dimC(): Int = palette.dim
    private fun accentC(): Int = palette.accent
    private fun onAccent(): Int = palette.onAccent
    private fun secondaryContainer(): Int = palette.secondaryContainer
    private fun onSecondaryContainer(): Int = palette.onSecondaryContainer
    private fun outlineC(): Int = palette.outline
    private fun outlineVariant(): Int = palette.outlineVariant
    private fun redC(): Int = palette.red
    private fun greenC(): Int = palette.green
    private fun amberC(): Int = palette.amber

    private fun statusColor(state: Int): Int = when (state) {
        0 -> redC()
        1 -> amberC()
        else -> greenC()
    }

    /** 状态卡：用边框颜色表达运行/启动/停止，并给背景叠一层很淡的状态色。 */
    private fun applyStatusCard(state: Int) {
        if (state == lastStatusState) return
        lastStatusState = state
        val c = statusColor(state)
        val base = containerHighC()
        val tint = blend(base, c, 0.10f)
        val border = Color.argb(230, Color.red(c), Color.green(c), Color.blue(c))
        val bg = statusCardRef?.background
        if (bg is GlassPane) bg.updateTint(tint, border)
        else statusCardRef?.background = rounded(tint, 24, 1.5f, border)
    }

    private fun blend(base: Int, over: Int, ratio: Float): Int {
        val r = (Color.red(base) * (1f - ratio) + Color.red(over) * ratio).toInt()
        val g = (Color.green(base) * (1f - ratio) + Color.green(over) * ratio).toInt()
        val b = (Color.blue(base) * (1f - ratio) + Color.blue(over) * ratio).toInt()
        return Color.argb(Color.alpha(base), r, g, b)
    }

    private val prefs get() = getSharedPreferences("omp", Context.MODE_PRIVATE)
    private lateinit var serverDir: File
    private lateinit var fileCurrentDir: File
    private lateinit var pendingUploadDir: File
    private lateinit var root: LinearLayout
    private lateinit var pageBox: LinearLayout
    private lateinit var navItems: MutableList<Triple<ImageView, TextView, LinearLayout>>
    private lateinit var topTitle: TextView
    private lateinit var topSubtitle: TextView
    private lateinit var topChip: LinearLayout
    private lateinit var topChipDot: View
    private lateinit var topChipText: TextView
    private var currentPage = 0
    private var stateText: TextView? = null
    private var portText: TextView? = null
    private var uptimeText: TextView? = null
    private var gmText: TextView? = null
    private var errText: TextView? = null
    private var statusCardRef: LinearLayout? = null
    private var lastStatusState = -1
    private var frpStatusText: TextView? = null
    private var pathText: TextView? = null
    private var fileListBox: LinearLayout? = null
    private var serverLogView: TextView? = null
    private var serverLogFile: File? = null
    private var serverLogScroll: ScrollView? = null
    private var mcpAddrText: TextView? = null
    private var mcpKeyText: TextView? = null
    private var mcpPortInput: EditText? = null
    private var mcpShowBtn: LinearLayout? = null
    private var mcpKeyVisible = false
    private val userScrolled = HashMap<TextView, Boolean>()
    private val lastLog = HashMap<TextView, String>()
    private var prevServerActive = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MainActivity.userLang != null) L.lang = MainActivity.userLang!! else L.init(resources.configuration.locale.language)
        darkOverride = prefs.getString("dark_mode", "auto") ?: "auto"
        theme = AppTheme.from(prefs.getString("app_theme", null))
            ?: AppTheme.legacy(this, darkOverride)
        palette = Themes.palette(theme)
        // App 启动：若服务器进程未在运行（心跳过期），清掉旧状态与旧日志；重启服务器后再重新产生
        try {
            val sf = File(filesDir, "state.txt")
            val serverAlive = sf.exists() && try {
                val m = HashMap<String, String>()
                sf.readLines().forEach { l -> val i = l.indexOf('='); if (i > 0) m[l.substring(0, i)] = l.substring(i + 1) }
                System.currentTimeMillis() - (m["lastbeat"]?.toLongOrNull() ?: 0L) < 10000
            } catch (e: Exception) { false }
            if (!serverAlive) {
                sf.delete()
                try { File(getExternalFilesDir(null), "state.txt").delete() } catch (e: Exception) {}
                try { File(getExternalFilesDir(null), "server_log.txt").delete() } catch (e: Exception) {}
            }
        } catch (e: Exception) {}
        try {
            window.statusBarColor = bgC()
            try {
                window.navigationBarColor = bgC()
                val dv = window.decorView
                val flags = dv.systemUiVisibility
                dv.systemUiVisibility = if (isDark()) {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                } else {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
            } catch (e: Exception) {}
            // 打开 APP 自动启动 FTP（若设置页开关开着）；独立于 omp-server 是否运行
            try {
                if (prefs.getBoolean("ftp_enabled", true)) send(OmpServerService.ACTION_FTP_TOGGLE)
            } catch (e: Exception) {}
            serverDir = File(filesDir, "server")
            fileCurrentDir = serverDir
            pendingUploadDir = serverDir
            serverLogFile = File(getExternalFilesDir(null), "server_log.txt")

            root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                if (palette.glass && useAgs()) {
                    val bd = GlassBackdropDrawable(palette)
                    backdrop = bd
                    background = bd
                } else {
                    setBackgroundColor(bgC())
                }
            }
            root.addView(buildTopBar())
            pageBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            root.addView(pageBox)
            root.addView(buildBottomNav())
            setContentView(root)
            if (palette.glass && !useAgs()) {
                glassGl = GlassGlRenderer.create()
                glassGl?.let {
                    it.setDensity(resources.displayMetrics.density)
                    root.post { startGlLoop() }
                }
            }
            showPage(0)
            UpdateChecker.autoCheck(this) { showUpdateSheet(it) }
            maybeShowDisclaimer()
        } catch (t: Throwable) {
            android.util.Log.e("omp-ui", "MAIN UI FAILED", t)
            throw t
        }
        tick()
    }

    /** API 33+：逐 View 着色器，约 16fps 重绘即可。 */
    private val glassTicker = object : Runnable {
        override fun run() {
            if (!palette.glass || !useAgs()) return
            root.invalidate()
            glassPanels.removeAll { !it.view.isAttachedToWindow }
            for (p in glassPanels) (p as? Drawable)?.invalidateSelf()
            handler.postDelayed(this, 60L)
        }
    }

    /** API 26–32：GLES 离屏烘焙，约 10fps，整帧合成后作为根布局背景。 */
    private val glTicker = object : Runnable {
        override fun run() {
            if (!palette.glass) return
            bakeGlassFrame()
            handler.postDelayed(this, 100L)
        }
    }

    private fun startGlLoop() {
        handler.removeCallbacks(glTicker)
        handler.post(glTicker)
    }

    private fun bakeGlassFrame() {
        val gl = glassGl ?: return
        if (root.width <= 0 || root.height <= 0) return
        glassPanels.removeAll { !it.view.isAttachedToWindow }
        val bmp = gl.render(root, glassPanels.toList(), palette, gl.timeSeconds()) ?: return
        val bd = glassBg
        if (bd == null) {
            glassBg = BitmapDrawable(resources, bmp).also { root.background = it }
        } else {
            bd.bitmap = bmp
            bd.invalidateSelf()
            root.invalidate()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!palette.glass) return
        handler.removeCallbacks(glassTicker)
        handler.removeCallbacks(glTicker)
        if (useAgs()) {
            handler.postDelayed(glassTicker, 60L)
        } else if (glassGl != null) {
            handler.postDelayed(glTicker, 100L)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(glassTicker)
        handler.removeCallbacks(glTicker)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(glassTicker)
        handler.removeCallbacks(glTicker)
        glassGl?.release()
        glassGl = null
    }

    // ---------- 顶部 App Bar ----------
    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(10))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topTitle = tv("open.mp", 24f, textC(), true)
        topSubtitle = tv("OMP Server · Android", 12f, dimC())
        col.addView(topTitle)
        col.addView(topSubtitle)
        bar.addView(col)

        topChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(14), dp(7))
            background = rippleBg(onSecondaryContainer(), rounded(secondaryContainer(), 999), rounded(Color.WHITE, 999))
            isClickable = true
            setOnClickListener { if (currentPage != 0) showPage(0) }
        }
        topChipDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) }
            background = rounded(dimC(), 999)
        }
        topChipText = tv("—", 12f, onSecondaryContainer(), true)
        topChip.addView(topChipDot)
        topChip.addView(topChipText)
        bar.addView(topChip)
        return bar
    }

    // ---------- 底部导航 ----------
    private fun buildBottomNav(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(containerC())
            setPadding(dp(6), dp(8), dp(6), dp(10))
            elevation = dp(3).toFloat()
        }
        navItems = mutableListOf()
        val items = listOf(
            Triple("ic_server", L.t("tab_server"), 0),
            Triple("ic_edit", L.t("tab_config"), 1),
            Triple("ic_folder", L.t("tab_files"), 2),
            Triple("ic_settings", L.t("tab_settings"), 3)
        )
        for ((iconName, label, idx) in items) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(58), 1f)
                isClickable = true
                setOnClickListener { showPage(idx) }
            }
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(58), dp(30))
                background = rounded(Color.TRANSPARENT, 999)
            }
            val iconView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(21), dp(21))
                setImageDrawable(loadIcon(iconName))
                setColorFilter(dimC(), PorterDuff.Mode.SRC_IN)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            pill.addView(iconView)
            val labelView = tv(label, 11f, dimC()).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            item.addView(pill)
            item.addView(labelView)
            bar.addView(item)
            navItems.add(Triple(iconView, labelView, pill))
        }
        return bar
    }

    private fun showPage(i: Int) {
        currentPage = i
        pageBox.removeAllViews()
        val titles = arrayOf(L.t("tab_server"), L.t("tab_config"), L.t("tab_files"), L.t("tab_settings"))
        topTitle.text = titles.getOrElse(i) { "" }
        val page: View = when (i) {
            0 -> buildServerPage()
            1 -> buildConfigPage()
            2 -> buildFilesPage()
            else -> buildSettingsPage()
        }
        pageBox.addView(page, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        // 页面切换：淡入 + 轻微上移，替代生硬的瞬间替换
        page.alpha = 0f
        page.translationY = dp(10).toFloat()
        page.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(200L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
        if (i == 0) scrollBottom(serverLogScroll)
        for ((j, item) in navItems.withIndex()) {
            val on = j == i
            item.third.background = rounded(if (on) secondaryContainer() else Color.TRANSPARENT, 999)
            item.first.setColorFilter(if (on) onSecondaryContainer() else dimC(), PorterDuff.Mode.SRC_IN)
            item.second.setTextColor(if (on) onSecondaryContainer() else dimC())
            item.second.typeface = if (on) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        }
    }

    // ---------- 服务器页 ----------
    private fun buildServerPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(6))
        }

        // 顶部状态区：左侧状态卡（1:1），右侧端口/时长上下两排
        val heroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = lp(marginBottom = 10)
        }
        val statusCard = card(containerHighC(), 24, 16).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                .apply { marginEnd = dp(8) }
        }
        statusCardRef = statusCard
        stateText = tv("--", 24f, textC(), true).apply {
            isSingleLine = true
            setAutoSizeTextTypeUniformWithConfiguration(16, 24, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        gmText = tv("", 12f, dimC()).apply {
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        statusCard.addView(stateText)
        statusCard.addView(gmText)
        errText = tv("", 11f, redC()).apply {
            setPadding(0, dp(6), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        statusCard.addView(errText)
        heroRow.addView(statusCard)

        val metricsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val (pc, pv) = statCard(L.t("state_port")); portText = pv
        val (uc, uv) = statCard(L.t("state_uptime")); uptimeText = uv
        pc.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(8) }
        uc.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        metricsCol.addView(pc)
        metricsCol.addView(uc)
        heroRow.addView(metricsCol)
        page.addView(heroRow)

        // 操作按钮
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(marginBottom = 10)
        }
        val start = actionButton(L.t("btn_start"), ButtonStyle.FILLED, "ic_play") { send(ACTION_START) }
        start.layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
        val stop = actionButton(L.t("btn_stop"), ButtonStyle.TONAL, "ic_stop") { send(ACTION_STOP) }
        stop.layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
        val restart = actionButton(L.t("btn_restart"), ButtonStyle.OUTLINED, "ic_restart") { send(ACTION_RESTART) }
        restart.layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        btns.addView(start); btns.addView(stop); btns.addView(restart)
        page.addView(btns)

        // FRP 卡片
        val frpCard = card(containerC(), 20, 14).apply { layoutParams = lp(marginBottom = 10) }
        val frpRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val frpIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
            setImageDrawable(loadIcon("ic_cloud"))
            setColorFilter(dimC(), PorterDuff.Mode.SRC_IN)
        }
        frpRow.addView(frpIcon)
        frpStatusText = tv(L.t("frp_title"), 13f, dimC(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        frpRow.addView(frpStatusText)
        frpRow.addView(actionButton(L.t("manage"), ButtonStyle.TEXT) { showFrpDialog() })
        frpCard.addView(frpRow)
        page.addView(frpCard)

        // 服务器日志卡
        val logCard = card(containerC(), 24, 0).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(8), dp(4))
        }
        logHeader.addView(tv(L.t("state_servelog"), 13f, textC(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        logHeader.addView(iconButton("ic_copy", dimC()) {
            copyText(serverLogView?.text?.toString() ?: "")
        })
        logCard.addView(logHeader)
        logCard.addView(divider())
        serverLogView = TextView(this).apply {
            setTextColor(textC())
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(16), dp(8), dp(16), dp(12))
            text = ""
        }
        val sls = ScrollView(this)
        sls.addView(serverLogView)
        sls.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        attachAutoFollow(sls, serverLogView!!)
        serverLogScroll = sls
        logCard.addView(sls)
        page.addView(logCard)
        return page
    }

    private fun statCard(label: String): Pair<LinearLayout, TextView> {
        val c = card(containerC(), 18, 12)
        c.addView(tv(label, 11f, dimC()).apply { letterSpacing = 0.06f })
        val v = tv("--", 18f, textC(), true).apply { setPadding(0, dp(4), 0, 0); isSingleLine = true }
        c.addView(v)
        return c to v
    }

    // ---------- 文件页 ----------
    private fun buildFilesPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(8), dp(4))
        }
        pathText = tv("/", 12f, accentC(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        bar.addView(pathText)
        bar.addView(iconButton("ic_refresh", accentC()) { listFiles() })
        page.addView(bar)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        val up = actionButton(L.t("btn_upload"), ButtonStyle.TONAL, "ic_upload") {
            pendingUploadDir = fileCurrentDir
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, REQ_OPEN)
        }
        up.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
        val parent = actionButton(L.t("btn_parent"), ButtonStyle.OUTLINED, "ic_parent") { goParent() }
        parent.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        actions.addView(up)
        actions.addView(parent)
        page.addView(actions)
        page.addView(divider())

        val scroll = ScrollView(this)
        fileListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(fileListBox)
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        page.addView(scroll)
        return page
    }

    private fun listFiles() {
        val box = fileListBox ?: return
        box.removeAllViews()
        pathText!!.text = fileCurrentDir.absolutePath.removePrefix(serverDir.absolutePath).let { if (it.isEmpty()) "/" else it }
        val files = fileCurrentDir.listFiles()?.sortedWith(compareBy(
            { if (it.isDirectory) if (it.isHidden) 0 else 1 else if (it.isHidden) 2 else 3 },
            { it.name.lowercase(Locale.US) }
        )) ?: emptyList()
        if (files.isEmpty()) {
            box.addView(tv(L.t("empty_files"), 13f, dimC()).apply { setPadding(dp(20), dp(20), dp(20), dp(8)) })
            return
        }
        for ((k, f) in files.withIndex()) {
            if (k > 0) box.addView(divider().apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(52) }
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setPadding(dp(16), dp(10), dp(6), dp(10))
                background = rippleBg(accentC(), rounded(Color.TRANSPARENT, 0))
                setOnClickListener {
                    if (f.isDirectory) { fileCurrentDir = f; listFiles() }
                    else if (f.name.endsWith(".json") || f.name.endsWith(".txt") || f.name.endsWith(".log") ||
                        f.name.endsWith(".cfg") || f.name.endsWith(".conf")) showFileEditor(f)
                }
            }
            val fi = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                setImageDrawable(loadIcon(if (f.isDirectory) "ic_folder" else "ic_file"))
                setColorFilter(if (f.isDirectory) accentC() else dimC(), PorterDuff.Mode.SRC_IN)
            }
            row.addView(fi)
            val txt = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) }
            }
            txt.addView(tv(f.name, 14f, textC()).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
            txt.addView(tv(if (f.isDirectory) L.t("dir_folder") else "${f.length()} B", 11f, dimC()))
            row.addView(txt)
            row.addView(iconButton("ic_more", dimC()) { showFileActions(f) })
            box.addView(row)
        }
    }

    private fun showFileActions(f: File) {
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        if (f.name.endsWith(".pwn") || f.name.endsWith(".pawn")) {
            items.add(L.t("act_compile"))
            actions.add { compilePawn(f) }
        }
        items.add(L.t("act_edit"))
        actions.add { showFileEditor(f) }
        items.add(L.t("act_download"))
        actions.add { downloadFile(f) }
        items.add(L.t("act_delete"))
        actions.add { deleteFile(f) }
        AlertDialog.Builder(this).setTitle(f.name).setItems(items.toTypedArray()) { _, i -> actions[i]() }.show()
    }

    private fun compilePawn(src: File) {
        val libDir = applicationInfo.nativeLibraryDir
        val pawncc = File(libDir, "libpawncc.so")
        val include = File(serverDir, "pawncc/include")
        val out = File(src.parentFile, src.nameWithoutExtension + ".amx")
        if (!pawncc.exists()) {
            AlertDialog.Builder(this).setTitle("pawncc").setMessage("pawncc missing: $pawncc").setPositiveButton("OK", null).show()
            return
        }
        Thread {
            val sb = StringBuilder()
            var code = -1
            try {
                val pb = ProcessBuilder(pawncc.absolutePath, "-i" + include.absolutePath, "-o" + out.absolutePath, "-d3", src.absolutePath)
                pb.environment()["LD_LIBRARY_PATH"] = libDir
                pb.redirectErrorStream(true)
                val proc = pb.start()
                proc.inputStream.bufferedReader().forEachLine { sb.append(it).append("\n") }
                code = proc.waitFor()
            } catch (t: Throwable) { sb.append("exec failed: ").append(t).append("\n") }
            val ok = code == 0 && out.exists()
            val msg = (if (ok) "→ " + out.name + " (" + out.length() + " B)\n" else "") + sb.toString()
            val finalMsg = msg
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(if (ok) "pawncc OK ✓" else "pawncc FAILED ($code)")
                    .setMessage(finalMsg)
                    .setNeutralButton(L.t("copy")) { _, _ ->
                        try {
                            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                .setPrimaryClip(android.content.ClipData.newPlainText("pawncc", finalMsg))
                            android.widget.Toast.makeText(this, L.t("copied"), android.widget.Toast.LENGTH_SHORT).show()
                        } catch (t: Throwable) {}
                    }
                    .setPositiveButton("OK", null)
                    .show()
            }
        }.start()
    }

    private fun showFileEditor(f: File) {
        // 编码处理：优先 UTF-8；含非法 UTF-8 序列（常见于 GBK/GB2312/ANSI 保存的文件）
        // 时自动按 GBK 转码显示，保存统一为 UTF-8（无 BOM）——中文不再乱码/损坏
        var detected = ""
        val text: String = try {
            val bytes = f.readBytes()
            val utf8 = String(bytes, Charsets.UTF_8)
            if (utf8.contains('\uFFFD')) {
                detected = L.t("edit_enc_detected")
                if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                    detected = L.t("edit_enc_bom") // BOM 也当作 UTF-8 处理，保存时自动去掉
                    String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
                } else {
                    String(bytes, Charset.forName("GBK"))
                }
            } else {
                utf8
            }
        } catch (t: Throwable) {
            detected = L.t("edit_enc_detected")
            String(f.readBytes(), Charset.forName("GBK"))
        }
        val input = EditText(this)
        input.setTextColor(textC())
        input.setTextSize(13f)
        input.typeface = Typeface.MONOSPACE
        input.setBackgroundColor(containerHighC())
        input.setText(text)
        input.setSelection(0)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            if (detected.isNotEmpty()) addView(tv(detected, 11f, accentC()))
        }
        val scroll = ScrollView(this)
        scroll.addView(box)
        val dlg = AlertDialog.Builder(this)
            .setTitle(L.t("edit_title") + f.name)
            .setView(scroll)
            .setPositiveButton(L.t("save")) { _, _ ->
                try {
                    f.writeText(input.text.toString())
                    listFiles()
                } catch (t: Throwable) {
                    AlertDialog.Builder(this).setMessage("write failed: $t").setPositiveButton("OK", null).show()
                }
            }
            .setNegativeButton(L.t("cancel"), null)
            .create()
        try { dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(containerC())) } catch (e: Exception) {}
        dlg.show()
    }

    private fun downloadFile(f: File) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_TITLE, f.name)
        }
        pendingDownload = f
        startActivityForResult(intent, REQ_SAVE)
    }
    private var pendingDownload: File? = null

    private fun deleteFile(f: File) {
        AlertDialog.Builder(this)
            .setMessage("${L.t("act_delete")} ${f.name}?")
            .setPositiveButton("OK") { _, _ -> if (f.isDirectory) f.deleteRecursively() else f.delete(); listFiles() }
            .setNegativeButton(L.t("cancel"), null)
            .show()
    }

    private fun goParent() {
        if (fileCurrentDir.absolutePath != serverDir.absolutePath) {
            fileCurrentDir = fileCurrentDir.parentFile ?: serverDir
            listFiles()
        }
    }

    private fun pullServerLog() { pullInto(serverLogView, serverLogFile) }

    private fun attachAutoFollow(sc: ScrollView, tv: TextView) {
        // 只有真实手势让视口离开底部时，才标记"用户上滑固定"；程序自动滚到底会清除该标记
        try {
            sc.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                val child = sc.getChildAt(0)
                val atBottom = child.height <= sc.height || child.height - scrollY - sc.height < 240
                userScrolled[tv] = !atBottom
            }
        } catch (e: Exception) {}
    }

    private fun scrollBottom(sc: ScrollView?) {
        if (sc == null) return
        try {
            sc.post { sc.post { sc.fullScroll(ScrollView.FOCUS_DOWN) } }
        } catch (e: Exception) {}
    }

    private fun pullInto(v: TextView?, f: File?) {
        val vv = v ?: return
        val ff = f ?: return
        // 选中/复制时完全暂停刷新，避免打断选取
        try {
            if (vv.selectionStart >= 0 && vv.selectionEnd > vv.selectionStart) return
        } catch (e: Exception) {}
        // 用户真手上滑离开底部 → 固定住不刷新；从未滚动或已在底部 → 每次刷新并自动滚到底（显示最新）
        if (userScrolled[vv] == true) return
        if (!ff.exists()) {
            // 服务器未运行时显示空日志（只在状态变化时更新一次，避免反复清空抖动）
            if (lastLog[vv] != "") { vv.text = ""; lastLog[vv] = "" }
            return
        }
        try {
            val raf = RandomAccessFile(ff, "r")
            val len = raf.length()
            val skip = if (len > 150000) len - 150000 else 0L
            raf.seek(skip)
            val buf = ByteArray((len - skip).toInt())
            raf.readFully(buf)
            raf.close()
            // 服务器日志固定按 GBK 解码（中文旧脚本输出），避免乱码
            val text = String(buf, Charset.forName("GBK"))
            // 内容无变化：不刷新、不滚动（消除上下拉扯）
            if (lastLog[vv] == text) return
            lastLog[vv] = text
            vv.text = text
            scrollBottom(vv.parent as? ScrollView)
        } catch (t: Throwable) { vv.text = "log read: $t" }
    }

    // ---------- 设置页 ----------
    // ---------- 配置页（config.json 快捷编辑） ----------

    private data class CfgEntry(val path: String, val kind: String, val edit: EditText?, val sw: Switch?)

    /** 文件列表型配置（gamemodes / filterscripts / plugins）：值来自目录扫描，点击添加/取消。 */
    private class CfgList(val path: String, val ext: String, val selected: MutableSet<String>)

    private val cfgEntries = mutableListOf<CfgEntry>()
    private val cfgLists = mutableListOf<CfgList>()
    private var cfgRoot: JSONObject? = null
    private var cfgBox: LinearLayout? = null

    /** 配置项注释：完整路径 -> (显示名, 说明)。未收录的键回退显示原始 key。 */
    private val cfgDocs: Map<String, Pair<String, String>> = mapOf(
        "announce" to ("公开服务器" to "是否把服务器公告到 open.mp 主列表"),
        "name" to ("服务器名称" to "显示在服务器列表和登录界面的名字"),
        "max_players" to ("最大玩家数" to "服务器允许同时在线的玩家上限"),
        "password" to ("服务器密码" to "留空表示无密码"),
        "language" to ("语言" to "默认语言"),
        "website" to ("网站" to "服务器网站地址"),
        "logo" to ("Logo 地址" to "服务器列表显示的图标 URL"),
        "banners" to ("横幅地址" to "多个地址用英文逗号分隔"),
        "discord.invite" to ("Discord 邀请" to "服务器 Discord 邀请链接"),
        "enable_query" to ("允许查询" to "允许服务器浏览器 / 查询工具获取信息"),
        "chat_input_filter" to ("聊天输入过滤" to "是否过滤聊天输入"),
        "max_bots" to ("最大机器人" to ""),
        "sleep" to ("主循环休眠 (ms)" to "数值越大 CPU 占用越低"),
        "use_dyn_ticks" to ("动态 Tick" to ""),
        "game" to ("游戏" to ""),
        "game.mode" to ("游戏模式" to "gamemode 名称，如 simpletdm"),
        "game.map" to ("地图" to ""),
        "game.time" to ("时间" to "0-23"),
        "game.weather" to ("天气" to "0-20"),
        "game.gravity" to ("重力" to ""),
        "game.chat_radius" to ("聊天范围" to ""),
        "game.nametag_draw_distance" to ("名牌绘制距离" to ""),
        "game.player_marker_draw_distance" to ("玩家标记距离" to ""),
        "network" to ("网络" to ""),
        "network.port" to ("服务器端口" to "游戏使用的 UDP/TCP 端口"),
        "network.bind" to ("绑定地址" to "留空表示监听所有网卡"),
        "network.public_addr" to ("公网地址" to "FRP 等场景可填"),
        "network.use_lan_mode" to ("局域网模式" to ""),
        "network.allow_037_clients" to ("允许 0.3.7 客户端" to ""),
        "network.mtu" to ("MTU" to "一般保持默认"),
        "network.stream_rate" to ("流速率" to ""),
        "network.stream_radius" to ("流半径" to ""),
        "network.player_timeout" to ("玩家超时" to ""),
        "pawn" to ("脚本" to ""),
        "pawn.main_scripts" to ("主脚本" to "自动检测 gamemodes/ 下的 .amx，保存为名称（不带后缀）"),
        "pawn.side_scripts" to ("附属脚本" to "自动检测 filterscripts/ 下的 .amx，保存为 filterscripts/名称"),
        "pawn.legacy_plugins" to ("传统插件" to "自动检测 plugins/ 下的 .so，保存为名称（不带后缀）"),
        "rcon" to ("远程控制台" to ""),
        "rcon.enable" to ("启用 RCON" to ""),
        "rcon.password" to ("RCON 密码" to "务必修改默认密码"),
        "logging" to ("日志" to ""),
        "logging.enable" to ("写日志文件" to ""),
        "logging.file" to ("日志文件名" to ""),
        "logging.use_timestamp" to ("日志带时间戳" to ""),
        "npc" to ("NPC" to ""),
        "artwork" to ("封面" to ""),
        "artwork.enable" to ("启用封面" to ""),
        "artwork.port" to ("封面端口" to ""),
        "discord" to ("Discord" to ""),
        "sampvoice" to ("SampVoice 语音" to "open.mp Android 扩展，非原版配置"),
        "sampvoice.port" to ("语音端口" to ""),
        "sampvoice.threads" to ("语音线程数" to ""),
        "sampvoice.updaterate" to ("语音更新率" to "")
    )

    private fun cfgDoc(path: String): Pair<String, String> {
        cfgDocs[path]?.let { return it }
        return path.substringAfterLast('.') to ""
    }

    /** 需要“目录扫描 + 点击添加”的列表型配置：path -> (子目录, 扩展名)。 */
    private fun listSpec(path: String): Pair<String, String>? = when (path) {
        "pawn.main_scripts" -> "gamemodes" to ".amx"
        "pawn.side_scripts" -> "filterscripts" to ".amx"
        "pawn.legacy_plugins" -> "plugins" to ".so"
        else -> null
    }

    /**
     * 配置里保存的规范值（均不带扩展名）：
     *  - gamemodes：文件名，如 simpletdm
     *  - filterscripts：相对路径，如 filterscripts/anim
     *  - plugins：文件名，如 mapandreas
     * open.mp 会自动补 .amx / .so，并按目录加载，所以后缀不需要写。
     */
    private fun canonicalListValue(dirName: String, raw: String): String {
        var v = raw.trim().replace('\\', '/')
        if (v.isEmpty()) return v
        if (v.endsWith(".amx", true)) v = v.dropLast(4)
        if (v.endsWith(".so", true)) v = v.dropLast(3)
        if (dirName == "filterscripts" && !v.contains('/')) v = "filterscripts/$v"
        return v
    }

    private fun buildConfigPage(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(card(containerC(), 24, 12).apply {
            layoutParams = lp(marginBottom = 12)
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(tv(L.t("tab_config"), 20f, textC(), true).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(iconButton("ic_refresh", dimC()) { renderConfig() })
            row.addView(actionButton(L.t("save"), ButtonStyle.FILLED, "ic_download") { saveConfig() })
            addView(row)
            addView(tv(L.t("cfg_desc"), 12f, dimC()).apply { setPadding(0, dp(8), 0, 0) })
        })

        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(box, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
        cfgBox = box
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        renderConfig()
        return root
    }

    private fun renderConfig() {
        val box = cfgBox ?: return
        box.removeAllViews()
        cfgEntries.clear()
        cfgLists.clear()
        cfgRoot = null

        val f = File(File(filesDir, "server"), "config.json")
        if (!f.isFile) {
            box.addView(tv(L.t("cfg_missing"), 14f, dimC()).apply {
                setPadding(dp(8), dp(16), dp(8), 0)
            })
            return
        }
        val obj = try {
            JSONObject(f.readText())
        } catch (e: Exception) {
            box.addView(tv(L.t("cfg_parse") + ": " + (e.message ?: ""), 14f, redC()).apply {
                setPadding(dp(8), dp(16), dp(8), 0)
            })
            return
        }
        cfgRoot = obj

        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            val (label, hint) = cfgDoc(k)
            box.addView(sectionCard(label) {
                if (hint.isNotEmpty()) addView(tv(hint, 12f, dimC()).apply { setPadding(0, 0, 0, dp(6)) })
                if (v is JSONObject) renderObject(v, k, this) else addField(v, k, this, "", "")
            })
        }
    }

    private fun renderObject(obj: JSONObject, prefix: String, parent: LinearLayout) {
        val keys = obj.keys()
        var first = true
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            val path = "$prefix.$k"
            val (label, hint) = cfgDoc(path)
            if (v is JSONObject) {
                if (!first) parent.addView(divider())
                parent.addView(tv(label, 15f, textC(), true).apply { setPadding(0, dp(12), 0, dp(2)) })
                if (hint.isNotEmpty()) parent.addView(tv(hint, 12f, dimC()))
                renderObject(v, path, parent)
            } else {
                if (!first) parent.addView(divider())
                addField(v, path, parent, label, hint)
            }
            first = false
        }
    }

    private fun addField(value: Any?, path: String, parent: LinearLayout, label: String, hint: String) {
        if (value is Boolean) {
            val sw = Switch(this)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(tv(label.ifEmpty { path }, 15f, textC()))
            if (hint.isNotEmpty()) col.addView(tv(hint, 12f, dimC()))
            sw.isChecked = value
            row.addView(col)
            row.addView(sw)
            parent.addView(row)
            cfgEntries += CfgEntry(path, "bool", null, sw)
            return
        }

        val spec = listSpec(path)
        if (spec != null && value is JSONArray) {
            addListField(value, path, parent, label, hint, spec.first, spec.second)
            return
        }

        parent.addView(tv(label.ifEmpty { path }, 15f, textC()).apply { setPadding(0, dp(8), 0, dp(2)) })
        if (hint.isNotEmpty()) parent.addView(tv(hint, 12f, dimC()).apply { setPadding(0, 0, 0, dp(4)) })

        val kind = when (value) {
            is Int -> "int"
            is Long -> "long"
            is Double, is Float -> "double"
            is JSONArray -> "array"
            else -> "string"
        }
        val text = if (value is JSONArray) {
            (0 until value.length()).joinToString(", ") { value.opt(it).toString() }
        } else {
            value?.toString() ?: ""
        }
        val edit = textField(text, if (kind == "array") "英文逗号分隔" else "")
        when (kind) {
            "int", "long" -> edit.inputType = InputType.TYPE_CLASS_NUMBER
            "double" -> edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        parent.addView(edit, lp(marginBottom = 4))
        cfgEntries += CfgEntry(path, kind, edit, null)
    }

    /** gamemodes / filterscripts / plugins 列表：扫描目录生成可选项，点击即添加/取消。 */
    private fun addListField(value: JSONArray, path: String, parent: LinearLayout, label: String, hint: String,
                             dirName: String, ext: String) {
        parent.addView(tv(label.ifEmpty { path }, 15f, textC()).apply { setPadding(0, dp(8), 0, dp(2)) })
        if (hint.isNotEmpty()) parent.addView(tv(hint, 12f, dimC()).apply { setPadding(0, 0, 0, dp(6)) })

        val current = (0 until value.length()).map { value.opt(it).toString() }
            .filter { it.isNotEmpty() }
            .map { canonicalListValue(dirName, it) }
        val selected = LinkedHashSet(current)
        cfgLists += CfgList(path, ext, selected)

        // 规范值 -> 实际文件名（空串表示目录里找不到）
        val detected = LinkedHashMap<String, String>()
        val dir = File(File(filesDir, "server"), dirName)
        dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (f.isFile && f.name.endsWith(ext, ignoreCase = true)) {
                detected[canonicalListValue(dirName, f.name)] = f.name
            }
        }
        // 配置里有、目录里没有的值也列出（标记缺失），避免保存时被悄悄丢掉
        current.forEach { v -> if (!detected.containsKey(v)) detected[v] = "" }

        if (detected.isEmpty()) {
            parent.addView(tv(L.t("cfg_none_detected") + " ($dirName/)", 12f, dimC()).apply {
                setPadding(dp(4), dp(6), 0, dp(4))
            })
            return
        }

        for ((stored, fileName) in detected) {
            val isDetected = fileName.isNotEmpty()
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11))
                layoutParams = lp(marginBottom = 6)
                background = rounded(if (stored in selected) secondaryContainer() else containerHighC(), 14)
            }
            val nameTv = tv(
                if (isDetected) stored else "$stored · ${L.t("cfg_file_missing")}",
                13.5f, textC()
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                isSingleLine = true
            }
            val badge = tv(
                L.t(if (stored in selected) "cfg_selected" else "cfg_add"),
                12f, if (stored in selected) accentC() else dimC(), true
            )
            row.addView(nameTv)
            row.addView(badge)
            row.isClickable = true
            row.setOnClickListener {
                if (selected.remove(stored)) {
                    row.background = rounded(containerHighC(), 14)
                    badge.text = L.t("cfg_add")
                    badge.setTextColor(dimC())
                } else {
                    selected.add(stored)
                    row.background = rounded(secondaryContainer(), 14)
                    badge.text = L.t("cfg_selected")
                    badge.setTextColor(accentC())
                }
            }
            parent.addView(row)
        }
    }

    private fun saveConfig() {
        val root = cfgRoot
        if (root == null) {
            dot(L.t("cfg_missing"))
            return
        }
        val out = JSONObject(root.toString())
        for (e in cfgEntries) {
            val key = e.path.substringAfterLast('.')
            val parentPath = e.path.substringBeforeLast('.', "")
            var target = out
            if (parentPath.isNotEmpty()) {
                for (part in parentPath.split('.')) {
                    target = target.optJSONObject(part) ?: JSONObject().also { target.put(part, it) }
                }
            }
            try {
                when (e.kind) {
                    "bool" -> target.put(key, e.sw?.isChecked ?: false)
                    "int" -> target.put(key, e.edit?.text?.toString()?.trim()?.toInt() ?: 0)
                    "long" -> target.put(key, e.edit?.text?.toString()?.trim()?.toLong() ?: 0L)
                    "double" -> target.put(key, e.edit?.text?.toString()?.trim()?.toDouble() ?: 0.0)
                    "array" -> {
                        val arr = JSONArray()
                        (e.edit?.text?.toString() ?: "").split(',')
                            .map { it.trim() }.filter { it.isNotEmpty() }
                            .forEach { item -> arr.put(item.toLongOrNull() ?: item) }
                        target.put(key, arr)
                    }
                    else -> target.put(key, e.edit?.text?.toString() ?: "")
                }
            } catch (ex: Exception) {
                dot(L.t("cfg_bad_number") + e.path)
                return
            }
        }

        for (l in cfgLists) {
            val key = l.path.substringAfterLast('.')
            val parentPath = l.path.substringBeforeLast('.', "")
            var target = out
            if (parentPath.isNotEmpty()) {
                for (part in parentPath.split('.')) {
                    target = target.optJSONObject(part) ?: JSONObject().also { target.put(part, it) }
                }
            }
            val arr = JSONArray()
            l.selected.forEach { arr.put(it) }
            target.put(key, arr)
        }

        val dir = File(filesDir, "server")
        val f = File(dir, "config.json")
        try {
            val ts = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
            f.copyTo(File(dir, "config.json.bak.$ts"), overwrite = true)
            val baks = dir.listFiles { _, n -> n.startsWith("config.json.bak.") }
                ?.sortedBy { it.name } ?: emptyList()
            baks.dropLast(5).forEach { it.delete() }
            val tmp = File(dir, "config.json.tmp")
            tmp.writeText(out.toString(2))
            if (!tmp.renameTo(f)) {
                f.writeText(out.toString(2))
                tmp.delete()
            }
        } catch (ex: Exception) {
            dot("保存失败: ${ex.message}")
            return
        }
        cfgRoot = out
        AlertDialog.Builder(this)
            .setMessage(L.t("cfg_saved"))
            .setPositiveButton(L.t("btn_restart")) { _, _ -> send(ACTION_RESTART) }
            .setNegativeButton(L.t("cancel"), null)
            .show()
    }

    private fun dot(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // ---- 免责声明（未同意 / 声明版本更新时弹出，必须选择退出或同意）----
    private fun maybeShowDisclaimer() {
        val agreed = prefs.getInt("disclaimer_version", 0)
        if (agreed >= Disclaimer.VERSION) return
        showDisclaimer()
    }

    private fun showDisclaimer() {
        val d = Dialog(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surfaceC(), 28)
            setPadding(dp(22), dp(18), dp(22), dp(14))
        }
        box.addView(tv(L.t("disclaimer_title"), 18f, textC(), true))
        val scroll = ScrollView(this)
        val body = tv(Disclaimer.text(L.lang), 12.5f, dimC()).apply {
            setTextIsSelectable(true)
            setLineSpacing(dp(2).toFloat(), 1.0f)
            setPadding(0, dp(12), 0, dp(12))
        }
        scroll.addView(body, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        box.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        row.addView(actionButton(L.t("disclaimer_exit"), ButtonStyle.OUTLINED) {
            d.dismiss()
            finishAffinity()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) }
        })
        row.addView(actionButton(L.t("disclaimer_agree"), ButtonStyle.FILLED) {
            prefs.edit().putInt("disclaimer_version", Disclaimer.VERSION).commit()
            d.dismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
        })
        box.addView(row)
        d.setContentView(box)
        d.setCancelable(false)
        d.show()
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        d.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.82f).toInt()
        )
    }

    private fun buildSettingsPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(24))
        }

        // 外观
        content.addView(sectionCard(L.t("set_language")) {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, 0)
            }
            row.addView(chip(L.t("lang_zh"), L.lang == "zh") { setLanguage("zh") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
            })
            row.addView(chip(L.t("lang_en"), L.lang == "en") { setLanguage("en") }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            })
            addView(row)
            addView(divider().apply { setPadding(0, 0, 0, 0); layoutParams = lp(marginTop = 14, marginBottom = 6) })
            addView(tv(L.t("set_theme"), 13f, dimC(), true))
            val themeBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(2), 0, 0)
            }
            val all = AppTheme.entries
            var k = 0
            while (k < all.size) {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(4), 0, 0)
                }
                for (n in 0 until 2) {
                    val idx = k + n
                    if (idx >= all.size) {
                        row.addView(View(this@MainActivity).apply {
                            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                        })
                        continue
                    }
                    val t = all[idx]
                    row.addView(chip(L.t(t.labelKey), theme == t) {
                        prefs.edit()
                            .putString("app_theme", t.key)
                            .putString("dark_mode", if (t.dark) "dark" else "light")
                            .apply()
                        recreate()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                            .apply { if (n == 0) marginEnd = dp(8) }
                    })
                }
                themeBox.addView(row)
                k += 2
            }
            addView(themeBox)
            addView(tv(
                when {
                    GlassShader.available() && GlassShader.probe() -> L.t("theme_shader_ok")
                    glassGl != null -> L.t("theme_shader_gl")
                    else -> L.t("theme_shader_legacy")
                },
                11f, dimC()
            ).apply { setPadding(0, dp(8), 0, 0) })
        })

        // FTP
        content.addView(sectionCard(L.t("set_ftp")) {
            addView(switchRow(L.t("set_ftp_switch"), null, prefs.getBoolean("ftp_enabled", true)) { on ->
                prefs.edit().putBoolean("ftp_enabled", on).apply()
                // 立即生效：开→自动启动 FTP，关→停止 FTP（无需重启服务器）
                try { send(OmpServerService.ACTION_FTP_TOGGLE) } catch (e: Exception) {}
            })

            val portRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            portRow.addView(tv(L.t("set_ftp_port"), 14f, textC()).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val portInput = textField(prefs.getInt("ftp_port", 2122).toString(), numeric = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(46)).apply { marginEnd = dp(8) }
            }
            portRow.addView(portInput)
            portRow.addView(actionButton(L.t("save"), ButtonStyle.FILLED) {
                val v = portInput.text.toString().toIntOrNull() ?: 2122
                prefs.edit().putInt("ftp_port", v).apply()
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(L.t("set_ftp_saved") + " $v (${L.t("set_ftp_restart")})")
                    .setPositiveButton("OK", null).show()
            }.apply { layoutParams = LinearLayout.LayoutParams(dp(76), dp(46)) })
            addView(portRow)

            val acctRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            acctRow.addView(tv(L.t("set_ftp_account"), 14f, textC()).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val userInput = textField(prefs.getString("ftp_user", "") ?: "", hint = L.t("set_ftp_user_hint")).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) }
            }
            val passInput = textField(prefs.getString("ftp_pass", "") ?: "", hint = L.t("set_ftp_pass_hint"), password = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) }
            }
            acctRow.addView(userInput)
            acctRow.addView(passInput)
            acctRow.addView(actionButton(L.t("save"), ButtonStyle.TONAL) {
                val u = userInput.text.toString().trim()
                val p = passInput.text.toString()
                prefs.edit().putString("ftp_user", u).putString("ftp_pass", p).apply()
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(L.t("set_ftp_saved_acct") + " (${L.t("set_ftp_restart")})")
                    .setPositiveButton("OK", null).show()
            }.apply { layoutParams = LinearLayout.LayoutParams(dp(76), dp(46)) })
            addView(acctRow)
            addView(tv(L.t("set_ftp_note"), 11f, dimC()).apply { setPadding(0, dp(10), 0, 0) })
        })

        // 运行
        content.addView(sectionCard(L.t("set_auto_restart")) {
            addView(switchRow(L.t("set_auto_restart_desc"), null, prefs.getBoolean("auto_restart", false)) { on ->
                prefs.edit().putBoolean("auto_restart", on).apply()
            })
            addView(tv(L.t("set_auto_restart_note"), 11f, dimC()).apply { setPadding(0, dp(6), 0, 0) })
            addView(divider().apply { layoutParams = lp(marginTop = 14, marginBottom = 12) })
            addView(tv(L.t("set_keeplive"), 13f, dimC(), true))
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            val inWl = pm.isIgnoringBatteryOptimizations(packageName)
            addView(tv(L.t("set_keeplive_status") + " : " + (if (inWl) L.t("set_keeplive_yes") else L.t("set_keeplive_no")),
                13f, if (inWl) greenC() else redC()).apply { setPadding(0, dp(6), 0, 0) })
            if (!inWl) {
                addView(actionButton(L.t("set_keeplive_btn"), ButtonStyle.OUTLINED) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:" + packageName)))
                    } catch (e: Exception) {
                        try { AlertDialog.Builder(this@MainActivity).setMessage("" + e).setPositiveButton("OK", null).show() } catch (e2: Exception) {}
                    }
                }.apply {
                    layoutParams = lp(dp(200), dp(44), marginTop = 12)
                })
            }
        })

        // FRP
        content.addView(sectionCard(L.t("frp_title")) {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(2), 0, 0)
            }
            row.addView(actionButton(L.t("manage"), ButtonStyle.TONAL, "ic_cloud") { showFrpDialog() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
            })
            row.addView(actionButton(L.t("frp_import"), ButtonStyle.OUTLINED, "ic_download") { importFrpConfig() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            })
            addView(row)
            addView(switchRow(L.t("frp_autostart"), L.t("frp_autostart_desc"),
                prefs.getBoolean("frp_auto_start", true)) { on ->
                prefs.edit().putBoolean("frp_auto_start", on).commit()
            })
            addView(tv(L.t("frp_config_hint"), 11f, dimC()).apply { setPadding(0, dp(10), 0, 0) })
        })

        // MCP 服务端
        content.addView(sectionCard(L.t("mcp_title")) {
            addView(switchRow(L.t("mcp_enable"), L.t("mcp_enable_desc"), prefs.getBoolean("mcp_enabled", false)) { on ->
                if (on) ensureMcpToken()
                prefs.edit().putBoolean("mcp_enabled", on).commit()
                mcpKeyVisible = false
                refreshMcpUi()
                applyMcpToService()
            })
            addView(divider().apply { layoutParams = lp(marginTop = 14, marginBottom = 12) })

            addView(tv(L.t("mcp_address"), 11f, dimC(), true))
            val addr = TextView(this@MainActivity).apply {
                textSize = 13f
                setTextColor(textC())
                setPadding(0, dp(4), 0, dp(6))
                setTextIsSelectable(true)
                setOnLongClickListener {
                    val v = (it as TextView).text.toString()
                    if (v.startsWith("http")) { copyText(v); true } else false
                }
            }
            mcpAddrText = addr
            addView(addr)

            addView(tv(L.t("mcp_port"), 11f, dimC(), true).apply { setPadding(0, dp(6), 0, 0) })
            val prow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val pe = textField(prefs.getInt("mcp_port", 8765).toString(), "8765", numeric = true)
            pe.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            mcpPortInput = pe
            prow.addView(pe)
            prow.addView(actionButton(L.t("mcp_save"), ButtonStyle.TONAL) { saveMcpPort() }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(44))
            })
            addView(prow)

            addView(tv(L.t("mcp_token"), 11f, dimC(), true).apply { setPadding(0, dp(14), 0, 0) })
            val trow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val key = TextView(this@MainActivity).apply {
                textSize = 13f
                setTextColor(textC())
                typeface = Typeface.MONOSPACE
                setPadding(0, dp(6), 0, dp(6))
                setTextIsSelectable(true)
                setOnLongClickListener { copyText(ensureMcpToken()); true }
            }
            mcpKeyText = key
            trow.addView(key, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val showBtn = actionButton(L.t("mcp_show"), ButtonStyle.TEXT) {
                mcpKeyVisible = !mcpKeyVisible
                refreshMcpUi()
            }
            mcpShowBtn = showBtn
            trow.addView(showBtn)
            trow.addView(iconButton("ic_refresh", accentC()) { rotateMcpToken() })
            addView(trow)

            addView(tv(L.t("mcp_hint"), 11f, dimC()).apply { setPadding(0, dp(8), 0, 0) })
            refreshMcpUi()
        })

        // 检查更新
        content.addView(sectionCard(L.t("update_title")) {
            addView(tv("v" + UpdateChecker.currentVersionName(this@MainActivity) +
                " (" + UpdateChecker.currentVersionCode(this@MainActivity) + ")", 13f, dimC()))
            addView(actionButton(L.t("update_check"), ButtonStyle.OUTLINED, "ic_refresh") {
                UpdateChecker.check(this@MainActivity, true) { showUpdateSheet(it) }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)
                ).apply { topMargin = dp(10) }
            })
            addView(tv(L.t("update_hint"), 11f, dimC()).apply { setPadding(0, dp(8), 0, 0) })
        })

        // 关于
        content.addView(sectionCard(null) {
            addView(tv("OMP Server v2.0", 14f, textC(), true))
            addView(tv(L.t("set_about"), 11f, dimC()).apply { setPadding(0, dp(4), 0, 0) })
        })

        val scroll = ScrollView(this)
        scroll.addView(content)
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        page.addView(scroll)
        return page
    }

    // ---------- UI 组件 ----------
    private enum class ButtonStyle { FILLED, TONAL, OUTLINED, TEXT }

    private fun actionButton(text: String, style: ButtonStyle, iconName: String? = null, onClick: () -> Unit): LinearLayout {
        val fg = when (style) {
            ButtonStyle.FILLED -> onAccent()
            ButtonStyle.TONAL -> onSecondaryContainer()
            ButtonStyle.OUTLINED, ButtonStyle.TEXT -> accentC()
        }
        val bg: Drawable = when (style) {
            ButtonStyle.FILLED -> rippleBg(onAccent(), rounded(accentC(), 999), rounded(Color.WHITE, 999))
            ButtonStyle.TONAL -> rippleBg(onSecondaryContainer(), rounded(secondaryContainer(), 999), rounded(Color.WHITE, 999))
            ButtonStyle.OUTLINED -> rippleBg(accentC(), rounded(Color.TRANSPARENT, 999, 1f, outlineC()), rounded(Color.WHITE, 999))
            ButtonStyle.TEXT -> rippleBg(accentC(), rounded(Color.TRANSPARENT, 999), rounded(Color.WHITE, 999))
        }
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setBackground(bg)
            setPadding(dp(if (style == ButtonStyle.TEXT) 14 else 18), 0, dp(if (style == ButtonStyle.TEXT) 14 else 18), 0)
            setOnClickListener { onClick() }
        }
        if (iconName != null) {
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) }
                setImageDrawable(loadIcon(iconName))
                setColorFilter(fg, PorterDuff.Mode.SRC_IN)
            }
            b.addView(iv)
        }
        b.addView(tv(text, 14f, fg).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        return b
    }

    private fun iconButton(name: String, tint: Int, onClick: () -> Unit): ImageView =
        ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setImageDrawable(loadIcon(name))
            setColorFilter(tint, PorterDuff.Mode.SRC_IN)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rippleBg(tint, rounded(Color.TRANSPARENT, 999), rounded(Color.WHITE, 999))
            setOnClickListener { onClick() }
        }

    private fun chip(text: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            isSingleLine = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (selected) {
                setTextColor(onSecondaryContainer())
                background = rippleBg(onSecondaryContainer(), rounded(secondaryContainer(), 999), rounded(Color.WHITE, 999))
            } else {
                setTextColor(dimC())
                background = rippleBg(accentC(), rounded(Color.TRANSPARENT, 999, 1f, outlineC()), rounded(Color.WHITE, 999))
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun card(color: Int, radiusDp: Int, paddingDp: Int = 0): LinearLayout {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
        }
        if (palette.glass && Color.alpha(color) > 0) {
            val d: Drawable = when {
                useAgs() -> GlassPanelDrawable(v, root, radiusDp, color, palette)
                // GLES 烘焙可用时卡片透明，由离屏背景显示折射；否则退回半透明描边，避免“只剩文字”
                glassGl != null -> GlassCardDrawable(v, root, radiusDp, color, palette)
                else -> rounded(color, radiusDp)
            }
            if (d is GlassPane) glassPanels.add(d)
            v.background = d
        } else {
            v.background = rounded(color, radiusDp)
        }
        return v
    }

    private fun sectionCard(title: String?, block: LinearLayout.() -> Unit): LinearLayout {
        val c = card(containerC(), 24, 16).apply {
            layoutParams = lp(marginBottom = 12)
        }
        if (title != null) {
            c.addView(tv(title, 13f, accentC(), true).apply {
                letterSpacing = 0.08f
                setPadding(0, 0, 0, dp(10))
            })
        }
        c.block()
        return c
    }

    private fun switchRow(label: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(tv(label, 15f, textC()))
        if (subtitle != null) col.addView(tv(subtitle, 12f, dimC()))
        row.addView(col)
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        row.addView(sw)
        return row
    }

    private fun textField(value: String, hint: String = "", password: Boolean = false, numeric: Boolean = false): EditText =
        EditText(this).apply {
            setText(value)
            this.hint = hint
            textSize = 14f
            setTextColor(textC())
            setHintTextColor(dimC())
            background = rounded(containerHighC(), 12)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isSingleLine = true
            inputType = when {
                numeric -> InputType.TYPE_CLASS_NUMBER
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT
            }
        }

    private fun rounded(color: Int, radiusDp: Int, strokeDp: Float = 0f, strokeColor: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            // 玻璃主题默认给所有圆角元素加一圈半透明高光描边
            if (strokeDp > 0f) {
                setStroke(dp(strokeDp.toInt().coerceAtLeast(1)), strokeColor)
            } else if (palette.glass && Color.alpha(color) > 0) {
                setStroke(dp(1), palette.glassStroke())
            }
        }

    private fun rippleBg(color: Int, content: Drawable, mask: Drawable? = null): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(Color.argb(48, Color.red(color), Color.green(color), Color.blue(color))),
            content, mask
        )

    private fun loadIcon(name: String): Drawable? = try {
        resources.getDrawable(resources.getIdentifier(name, "drawable", packageName), null)
    } catch (e: Exception) { null }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(outlineVariant())
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
    }

    private fun lp(w: Int = LinearLayout.LayoutParams.MATCH_PARENT, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
                  weight: Float = 0f, marginTop: Int = 0, marginBottom: Int = 0,
                  marginStart: Int = 0, marginEnd: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight).apply {
            topMargin = dp(marginTop); bottomMargin = dp(marginBottom)
            this.marginStart = dp(marginStart); this.marginEnd = dp(marginEnd)
        }

    private fun copyText(text: String) {
        try {
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("openmp", text))
            android.widget.Toast.makeText(this, L.t("copied"), android.widget.Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {}
    }

    // ---------- 工具 ----------
    private fun setLanguage(l: String) {
        MainActivity.userLang = l
        L.lang = l
        recreate()
    }

    private fun send(action: String) {
        try {
            val i = Intent(this, OmpServerService::class.java).setAction(action)
            startService(i)
        } catch (t: Throwable) {
            android.util.Log.e("omp-ui", "send($action) failed", t)
        }
    }

    // ---------- FRP ----------
    private fun frpcConfigFile(): File = File(serverDir, "frpc/frpc.toml")

    // 实时进程检测（同 UID 子进程，pidof 可靠；不依赖持久化 state 文件）
    private fun isProcAlive(needle: String): Boolean = try {
        // 遍历 /proc，匹配进程 cmdline 里第一个参数（可执行名）的 basename 是否包含 needle。
        // 不依赖 pidof 精确进程名（frpc 以 libfrpc.so 启动、omp-server 以 libompserver.so / 完整路径启动，pidof 匹配不到）。
        // 匹配前把 needle 与 basename 都归一化（去掉非字母数字），使 "omp-server" 能同时匹配 "omp-server" 和 "libompserver.so"。
        val norm = needle.filter { it.isLetterOrDigit() }
        var found = false
        val proc = File("/proc")
        proc.listFiles()?.forEach { d ->
            if (found) return@forEach
            if (!d.isDirectory || !d.name.all { it.isDigit() }) return@forEach
            try {
                val cmd = File(d, "cmdline").readBytes().toString(Charsets.ISO_8859_1)
                    .substringBefore('\u0000').substringBefore(' ')
                val base = cmd.substringAfterLast('/').filter { it.isLetterOrDigit() }
                if (base.contains(norm)) found = true
            } catch (e: Exception) {}
        }
        found
    } catch (e: Exception) { false }

    private fun refreshFrpStatus() {
        try {
            // 用实时进程检测：pidof frpc > 0 才是真正运行（避免持久化标志残留导致的假状态）
            val running = isProcAlive("frpc")
            frpStatusText?.text = L.t(if (running) "frp_status_running" else "frp_status_stopped")
            frpStatusText?.setTextColor(if (running) greenC() else dimC())
        } catch (e: Exception) {}
    }

    private data class FrpInfo(val addr: String, val port: String, val proxies: Int)

    /** 轻量解析 frpc.toml，用于在管理面板展示服务器地址 / 端口 / 代理条数。 */
    private fun readFrpInfo(): FrpInfo {
        val f = frpcConfigFile()
        if (!f.exists()) return FrpInfo("", "", 0)
        val txt = try { f.readText() } catch (e: Exception) { return FrpInfo("", "", 0) }
        val addr = Regex("(?m)^\\s*serverAddr\\s*=\\s*\"([^\"]*)\"").find(txt)?.groupValues?.get(1) ?: ""
        val port = Regex("(?m)^\\s*serverPort\\s*=\\s*(\\d+)").find(txt)?.groupValues?.get(1) ?: ""
        val proxies = Regex("(?m)^\\s*\\[\\[proxies\\]\\]").findAll(txt).count()
        return FrpInfo(addr, port, proxies)
    }

    /** 管理面板里的行式操作入口（图标 + 文字 + 水波纹）。 */
    private fun rowAction(icon: String, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(13), dp(10), dp(13))
            background = rippleBg(textC(), rounded(Color.TRANSPARENT, 16))
            isClickable = true
            setOnClickListener { onClick() }
            addView(ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) }
                setImageDrawable(loadIcon(icon))
                setColorFilter(accentC(), PorterDuff.Mode.SRC_IN)
            })
            addView(tv(label, 14f, textC()).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }

    private fun sheet(titleText: String, onClose: (() -> Unit)? = null): Pair<Dialog, LinearLayout> {
        val d = Dialog(this)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surfaceC(), 28)
            setPadding(dp(18), dp(16), dp(18), dp(18))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv(titleText, 19f, textC(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(iconButton("ic_clear", dimC()) { d.dismiss() })
        sheet.addView(head)
        if (onClose != null) d.setOnDismissListener { onClose() }
        return d to sheet
    }

    private fun showFrpDialog() {
        val (d, sheet) = sheet(L.t("frp_title"))
        sheet.addView(tv(L.t("frp_note"), 11f, dimC()).apply { setPadding(0, dp(6), 0, dp(12)) })

        // 状态卡：运行状态 + 服务器地址 + 代理条数
        val info = readFrpInfo()
        val statusCard = card(containerHighC(), 18, 14).apply { layoutParams = lp(marginBottom = 12) }
        val srow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dot = View(this).apply {
            background = rounded(dimC(), 5)
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) }
        }
        srow.addView(dot)
        val statusText = tv(L.t("frp_status_stopped"), 14f, dimC(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        srow.addView(statusText)
        statusCard.addView(srow)
        if (info.addr.isNotEmpty() || info.port.isNotEmpty()) {
            statusCard.addView(tv((info.addr.ifEmpty { "-" }) + " : " + info.port.ifEmpty { "-" }, 12f, dimC()).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }
        if (info.proxies > 0) {
            statusCard.addView(tv(L.t("frp_proxies") + ": " + info.proxies, 12f, dimC()).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        sheet.addView(statusCard)

        // 启动 / 停止
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(marginBottom = 10)
        }
        val startBtn = actionButton(L.t("frp_start"), ButtonStyle.FILLED, "ic_play") {
            send(ACTION_FRPC_START)
            Handler(Looper.getMainLooper()).postDelayed({ refreshFrpStatus() }, 1500)
        }
        startBtn.layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) }
        val stopBtn = actionButton(L.t("frp_stop"), ButtonStyle.TONAL, "ic_stop") {
            send(ACTION_FRPC_STOP)
            Handler(Looper.getMainLooper()).postDelayed({ refreshFrpStatus() }, 1500)
        }
        stopBtn.layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
        actions.addView(startBtn)
        actions.addView(stopBtn)
        sheet.addView(actions)

        sheet.addView(rowAction("ic_edit", L.t("frp_edit_config")) { d.dismiss(); showFrpEdit() })
        sheet.addView(rowAction("ic_download", L.t("frp_import")) { d.dismiss(); importFrpConfig() })
        sheet.addView(rowAction("ic_file", L.t("frp_open_log")) { d.dismiss(); showFrpLog() })

        // 面板打开期间每 2 秒刷新一次真实进程状态
        val h = Handler(Looper.getMainLooper())
        val upd = object : Runnable {
            override fun run() {
                val running = isProcAlive("frpc")
                statusText.text = L.t(if (running) "frp_status_running" else "frp_status_stopped")
                statusText.setTextColor(if (running) greenC() else dimC())
                (dot.background as? GradientDrawable)?.setColor(if (running) greenC() else dimC())
                h.postDelayed(this, 2000)
            }
        }
        d.setOnDismissListener { h.removeCallbacksAndMessages(null) }
        h.post(upd)

        showSheet(d, sheet)
    }

    private fun showFrpEdit() {
        val f = frpcConfigFile()
        if (!f.exists()) {
            AlertDialog.Builder(this).setMessage(L.t("frp_no_config")).setPositiveButton("OK", null).show()
            return
        }
        try {
            val raw = f.readBytes()
            // 优先按 UTF-8，失败按 GBK
            var text = try { String(raw, Charsets.UTF_8) } catch (e: Exception) { "" }
            if (text.isEmpty() || text.contains('\uFFFD')) {
                text = try { String(raw, Charset.forName("GBK")) } catch (e: Exception) { String(raw, Charsets.ISO_8859_1) }
            }
            val input = EditText(this).apply {
                setText(text)
                setTextColor(textC())
                setBackgroundColor(containerHighC())
                gravity = Gravity.TOP or Gravity.START
                isSingleLine = false
                minLines = 14
                setTextSize(11f)
            }
            val scroll = ScrollView(this); scroll.addView(input)
            AlertDialog.Builder(this)
                .setTitle(L.t("frp_title") + " - " + f.name)
                .setView(scroll)
                .setPositiveButton(L.t("save")) { _, _ ->
                    try { f.writeText(input.text.toString()) } catch (e: Exception) { AlertDialog.Builder(this@MainActivity).setMessage("$e").setPositiveButton("OK", null).show() }
                }
                .setNegativeButton(L.t("cancel"), null)
                .show()
        } catch (e: Exception) {
            AlertDialog.Builder(this).setMessage("$e").setPositiveButton("OK", null).show()
        }
    }

    private fun importFrpConfig() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/octet-stream", "*/*"))
            }
            startActivityForResult(intent, REQ_IMPORT_FRP)
        } catch (e: Exception) {
            AlertDialog.Builder(this).setMessage("$e").setPositiveButton("OK", null).show()
        }
    }

    /** 统一的现代弹层展示：透明窗口 + 圆角面板 + ScrollView。 */
    private fun showSheet(d: Dialog, sheet: LinearLayout) {
        val scroll = ScrollView(this)
        scroll.addView(sheet, android.widget.FrameLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        d.setContentView(scroll)
        d.setCanceledOnTouchOutside(true)
        d.show()
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun showFrpLog() {
        val (d, sheet) = sheet(L.t("frp_open_log"))
        val logView = TextView(this).apply {
            setText(readFrpLogText())
            textSize = 10.5f
            setTextColor(textC())
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
        }
        val sv = ScrollView(this).apply {
            addView(logView, android.widget.FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.55f).toInt()
            ).apply { topMargin = dp(10) }
        }
        sheet.addView(sv)
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        btns.addView(actionButton(L.t("copy"), ButtonStyle.OUTLINED, "ic_copy") {
            copyText(logView.text.toString())
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f) })
        sheet.addView(btns)
        showSheet(d, sheet)
        scrollBottom(sv)
    }

    // ---------- 版本更新（Material 风格弹层） ----------

    private fun showUpdateSheet(info: UpdateInfo) {
        val sizeText = if (info.size > 0)
            String.format(Locale.US, "%.1f MB", info.size / 1048576.0) else ""
        val (d, sheet) = sheet(L.t("update_title"))
        sheet.addView(tv(L.t("update_new"), 12f, dimC()).apply { setPadding(0, dp(4), 0, dp(12)) })

        val c = card(containerHighC(), 18, 14)
        c.addView(tv(L.t("update_current") + ": v" + UpdateChecker.currentVersionName(this@MainActivity), 12f, dimC()))
        c.addView(tv(
            L.t("update_latest") + ": v" + info.versionName +
                (if (sizeText.isNotEmpty()) "  (" + sizeText + ")" else ""),
            16f, textC(), true
        ).apply { setPadding(0, dp(8), 0, 0) })
        if (info.notes.isNotBlank()) {
            c.addView(divider().apply { setPadding(0, dp(10), 0, 0) })
            c.addView(tv(info.notes, 12f, dimC()).apply { setPadding(0, dp(10), 0, 0) })
        }
        sheet.addView(c)

        // 四个选项：加速站下载 / GitHub 下载 / 暂不更新 / 忽略此版本
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        row1.addView(actionButton(L.t("update_mirror"), ButtonStyle.FILLED, "ic_download") {
            d.dismiss()
            showUpdateProgress(info, true)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f) })
        row1.addView(actionButton(L.t("update_github"), ButtonStyle.OUTLINED, "ic_cloud") {
            d.dismiss()
            showUpdateProgress(info, false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(8) }
        })
        sheet.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        row2.addView(actionButton(L.t("update_later"), ButtonStyle.TEXT, null) {
            d.dismiss()
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f) })
        row2.addView(actionButton(L.t("update_ignore"), ButtonStyle.TEXT, null) {
            UpdateChecker.ignore(this@MainActivity, info.versionCode)
            d.dismiss()
            android.widget.Toast.makeText(
                this@MainActivity, L.t("update_ignored"), android.widget.Toast.LENGTH_SHORT
            ).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(8) }
        })
        sheet.addView(row2)
        showSheet(d, sheet)
    }

    private fun showUpdateProgress(info: UpdateInfo, useMirror: Boolean) {
        val (d, sheet) = sheet(L.t("update_downloading"))
        d.setCancelable(false)
        val pct = tv("0%", 30f, textC(), true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
        }
        sheet.addView(pct)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(accentC())
            progressBackgroundTintList = ColorStateList.valueOf(outlineVariant())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6))
        }
        sheet.addView(bar)
        val hint = tv(L.t("update_verifying"), 12f, dimC()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
            visibility = View.INVISIBLE
        }
        sheet.addView(hint)
        showSheet(d, sheet)

        UpdateChecker.download(
            this,
            info,
            useMirror,
            onProgress = { p ->
                bar.progress = p
                pct.text = "$p%"
                if (p >= 100) hint.visibility = View.VISIBLE
            },
            onDone = { f ->
                d.dismiss()
                if (f != null) ApkInstaller.install(this, f)
            }
        )
    }

    private fun readFrpLogText(): String = try {
        val f = File(getExternalFilesDir(null), "frpc_log.txt")
        if (f.exists()) f.readText().takeLast(20000) else "(no log)"
    } catch (e: Exception) { "(no log)" }

    // ---------- MCP 设置 ----------

    private fun ensureMcpToken(): String {
        var t = prefs.getString("mcp_token", "").orEmpty()
        if (t.isEmpty()) {
            t = McpServer.generateToken()
            prefs.edit().putString("mcp_token", t).commit()
        }
        return t
    }

    private fun refreshMcpUi() {
        val enabled = prefs.getBoolean("mcp_enabled", false)
        val port = prefs.getInt("mcp_port", 8765)
        mcpAddrText?.apply {
            text = if (enabled) "http://${localIp()}:$port/mcp" else L.t("mcp_off")
            setTextColor(if (enabled) accentC() else dimC())
        }
        mcpKeyText?.text = if (mcpKeyVisible) ensureMcpToken() else "•".repeat(24)
        val label = if (mcpKeyVisible) L.t("mcp_hide") else L.t("mcp_show")
        mcpShowBtn?.let { b ->
            val labelView = b.getChildAt(b.childCount - 1) as? TextView
            labelView?.text = label
        }
    }

    private fun saveMcpPort() {
        val v = mcpPortInput?.text?.toString()?.trim()?.toIntOrNull()
        if (v == null || v !in 1024..65535) {
            AlertDialog.Builder(this).setMessage(L.t("mcp_bad_port")).setPositiveButton("OK", null).show()
            return
        }
        if (v == prefs.getInt("ftp_port", 2121)) {
            AlertDialog.Builder(this).setMessage(L.t("mcp_port_clash")).setPositiveButton("OK", null).show()
            return
        }
        if (!prefs.getBoolean("mcp_enabled", false)) {
            prefs.edit().putInt("mcp_port", v).commit()
            refreshMcpUi()
            return
        }
        prefs.edit().putInt("mcp_port", v).commit()
        refreshMcpUi()
        applyMcpToService()
    }

    private fun rotateMcpToken() {
        AlertDialog.Builder(this)
            .setTitle(L.t("mcp_rotate"))
            .setMessage(L.t("mcp_rotate_confirm"))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(L.t("mcp_rotate")) { _, _ ->
                prefs.edit().putString("mcp_token", McpServer.generateToken()).commit()
                mcpKeyVisible = true
                refreshMcpUi()
                if (prefs.getBoolean("mcp_enabled", false)) applyMcpToService()
            }
            .show()
    }

    /** 把当前 MCP 设置推给后台服务（服务内部会重启监听）。 */
    private fun applyMcpToService() {
        try {
            // 服务在 :server 独立进程，SharedPreferences 缓存不共享，
            // 因此把当前设置随 Intent 一起传过去，开关能立即生效。
            val i = Intent(this, OmpServerService::class.java)
                .setAction(OmpServerService.ACTION_MCP_APPLY)
                .putExtra("mcp_enabled", prefs.getBoolean("mcp_enabled", false))
                .putExtra("mcp_port", prefs.getInt("mcp_port", 8765))
                .putExtra("mcp_token", ensureMcpToken())
            startService(i)
        } catch (e: Exception) {
            try {
                AlertDialog.Builder(this).setMessage("MCP service: $e").setPositiveButton("OK", null).show()
            } catch (e2: Exception) {}
        }
    }

    private fun refreshState() {
        // 实时读取服务进程写入的 state.txt（跨进程真实状态）
        var running = false
        var phase = "stopped"
        var port = 0
        var start = 0L
        var beat = 0L
        var gm = ""
        var err = ""
        try {
            val f = File(filesDir, "state.txt")
            if (f.exists()) {
                val m = HashMap<String, String>()
                f.readLines().forEach { l -> val i = l.indexOf('='); if (i > 0) m[l.substring(0, i)] = l.substring(i + 1) }
                running = m["running"] == "1"
                phase = m["phase"] ?: if (running) "running" else "stopped"
                port = m["port"]?.toIntOrNull() ?: 0
                start = m["start"]?.toLongOrNull() ?: 0L
                beat = m["lastbeat"]?.toLongOrNull() ?: 0L
                gm = m["gamemode"] ?: ""
                err = m["error"] ?: ""
            }
        } catch (e: Exception) {}
        val fresh = System.currentTimeMillis() - beat < 10000
        // 最终运行判定：以实时进程检测为准（pidof omp-server），
        // 避免关闭 APP / 进程被杀后 state.txt 的持久 running 标志残留导致假"运行中"
        val actuallyRunning = running && isProcAlive("omp-server")
        val state = when {
            !actuallyRunning -> 0
            phase == "starting" -> 1
            !fresh -> 0
            else -> 2
        }
        stateText?.text = when (state) {
            0 -> L.t("state_stopped")
            1 -> L.t("state_starting")
            else -> L.t("state_running")
        }
        stateText?.setTextColor(statusColor(state))
        applyStatusCard(state)
        errText?.text = if (err.isNotEmpty()) L.t("state_error") + ": " + err else ""
        errText?.visibility = if (err.isNotEmpty()) View.VISIBLE else View.GONE
        portText?.text = if (port > 0) port.toString() else "—"
        uptimeText?.text = fmtUptime(if (state == 0) 0 else start)
        gmText?.text = L.t("state_gamemode") + " · " + (if (gm.isNotEmpty()) gm else "—")
        // 顶部状态胶囊
        topChipText?.text = when (state) {
            0 -> L.t("state_stopped")
            1 -> L.t("state_starting")
            else -> L.t("state_running")
        }.replace("● ", "")
        topChipDot?.background = rounded(statusColor(state), 999)
        // 服务器从"运行/启动中"转为"已停止"：清空服务器日志（仅 server_log.txt，不动 app 日志）
        try {
            if (prevServerActive && state == 0) {
                try { File(getExternalFilesDir(null), "server_log.txt").delete() } catch (e: Exception) {}
                lastLog.remove(serverLogView)
            }
            prevServerActive = state != 0
        } catch (e: Exception) {}
        if (currentPage == 0) pullServerLog()
        if (currentPage == 2) listFiles()
    }

    private fun fmtUptime(startedAt: Long): String {
        if (startedAt <= 0) return "—"
        val s = (System.currentTimeMillis() - startedAt) / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return String.format("%02d:%02d:%02d", h, m, sec)
    }

    private fun tick() {
        handler.postDelayed({
            refreshState()
            refreshFrpStatus()
            tick()
        }, 900)
    }

    private fun ftpAddr(): String {
        val port = prefs.getInt("ftp_port", 2122)
        return "ftp://" + localIp() + ":" + port
    }

    private fun localIp(): String {
        try {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { ni ->
                if (!ni.isUp || ni.isLoopback) return@forEach
                ni.inetAddresses?.toList()?.forEach { addr ->
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress
                }
            }
        } catch (e: Exception) {}
        return "127.0.0.1"
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        try {
            if (requestCode == REQ_OPEN) {
                val uri = data.data!!
                contentResolver.openInputStream(uri)?.use { input ->
                    val target = File(pendingUploadDir, lastPath(uri) ?: "upload.bin")
                    target.outputStream().use { out -> input.copyTo(out) }
                }
                listFiles()
            } else if (requestCode == REQ_SAVE) {
                val src = pendingDownload ?: return
                contentResolver.openOutputStream(data.data!!)?.use { out ->
                    src.inputStream().use { input -> input.copyTo(out) }
                }
            } else if (requestCode == REQ_IMPORT_FRP) {
                val uri = data.data!!
                val frpDir = File(serverDir, "frpc").apply { mkdirs() }
                val target = File(frpDir, "frpc.toml")
                contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { out -> input.copyTo(out) }
                }
                AlertDialog.Builder(this).setMessage(L.t("frp_imported")).setPositiveButton("OK", null).show()
            }
        } catch (t: Throwable) {
            AlertDialog.Builder(this).setMessage("transfer failed: $t").setPositiveButton("OK", null).show()
        }
    }

    private fun lastPath(uri: android.net.Uri): String? {
        val c = contentResolver.query(uri, null, null, null, null)
        c?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return it.getString(idx)
            }
        }
        return uri.lastPathSegment
    }

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(size)
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
