package com.openmp.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.text.Editable
import android.text.TextWatcher
import android.view.animation.DecelerateInterpolator
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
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

    // ---------- Material 3 设计令牌 ----------
    private fun isDark(): Boolean = when (darkOverride) {
        "light" -> false
        "dark" -> true
        else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun col(l: String, d: String): Int = Color.parseColor(if (isDark()) d else l)

    private fun bgC(): Int = col("#FEF7FF", "#141218")                 // surface
    private fun surfaceC(): Int = col("#FEF7FF", "#141218")
    private fun containerC(): Int = col("#F3EDF7", "#211F26")          // surface container
    private fun containerHighC(): Int = col("#ECE6F0", "#2B2930")      // surface container high
    private fun textC(): Int = col("#1D1B20", "#E6E0E9")               // on surface
    private fun dimC(): Int = col("#49454F", "#CAC4D0")                // on surface variant
    private fun accentC(): Int = col("#6750A4", "#D0BCFF")             // primary
    private fun onAccent(): Int = col("#FFFFFF", "#381E72")            // on primary
    private fun secondaryContainer(): Int = col("#E8DEF8", "#4A4458")
    private fun onSecondaryContainer(): Int = col("#1D192B", "#E8DEF8")
    private fun outlineC(): Int = col("#79747E", "#938F99")
    private fun outlineVariant(): Int = col("#CAC4D0", "#49454F")
    private fun redC(): Int = col("#B3261E", "#F2B8B5")
    private fun greenC(): Int = col("#146C2E", "#6DD58C")
    private fun amberC(): Int = col("#8A5100", "#FFB74D")

    private fun statusColor(state: Int): Int = when (state) {
        0 -> redC()
        1 -> amberC()
        else -> greenC()
    }

    /** 整张 1:1 状态卡用状态色表达：10% 状态色背景 + 状态色描边。 */
    private fun applyStatusCard(state: Int) {
        if (state == lastStatusState) return
        lastStatusState = state
        val c = statusColor(state)
        val tint = blend(containerHighC(), c, 0.10f)
        val border = Color.argb(230, Color.red(c), Color.green(c), Color.blue(c))
        statusCardRef?.background = rounded(tint, 24, 1.5f, border)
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
    private lateinit var contentFrame: FrameLayout
    private var resourceDetail: View? = null   // 资源详情（叠加在页面容器上）
    private var detailPkgId: String? = null
    private var backArmedAt = 0L               // 二次返回退出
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
    private var serverLogScroll: LogScrollView? = null
    private var mcpAddrText: TextView? = null
    private var mcpKeyText: TextView? = null
    private var mcpPortInput: EditText? = null
    private var mcpShowBtn: LinearLayout? = null
    private var mcpKeyVisible = false
    private val userScrolled = HashMap<TextView, Boolean>()
    private val lastLog = HashMap<TextView, String>()
    private val lastLogStamp = HashMap<TextView, Long>()
    private val lastLogPath = HashMap<TextView, String>()
    private var logCfgEnable = true
    private var logCfgFile = "log.txt"
    private var logCfgStamp = -1L
    private val pages = arrayOfNulls<View>(5)
    private var resListBox: LinearLayout? = null
    private var resStatusText: TextView? = null
    private var resCatalog: Resources.Catalog? = null
    private var resFilter = 0            // 0 全部 / 1 插件 / 2 组件 / 3 Pawn 库
    private var resQuery = ""
    private var resBusy = false
    private var ticking = false
    private var shownPage = -1
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MainActivity.userLang != null) L.lang = MainActivity.userLang!! else L.init(resources.configuration.locale.language)
        darkOverride = prefs.getString("dark_mode", "auto") ?: "auto"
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
                // 保留上次运行的 server_log.txt：冷启动/后台返回时日志不再变空白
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
                setBackgroundColor(bgC())
            }
            root.addView(buildTopBar())
            contentFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            pageBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            }
            contentFrame.addView(pageBox)
            root.addView(contentFrame)
            root.addView(buildBottomNav())
            setContentView(root)
            showPage(0)
            UpdateChecker.autoCheck(this) { showUpdateSheet(it) }
            maybeShowDisclaimer()
            syncAssetsIfOutdated()
        } catch (t: Throwable) {
            android.util.Log.e("omp-ui", "MAIN UI FAILED", t)
            throw t
        }
        startTicking()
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
            Triple("ic_cloud", L.t("tab_resources"), 3),
            Triple("ic_settings", L.t("tab_settings"), 4)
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
        if (i == shownPage) {
            closeResourceDetail()
            return
        }
        closeResourceDetail()
        shownPage = i
        currentPage = i
        val titles = arrayOf(L.t("tab_server"), L.t("tab_config"), L.t("tab_files"), L.t("tab_resources"), L.t("tab_settings"))
        topTitle.text = titles.getOrElse(i) { "" }
        val page: View = pages[i] ?: run {
            val built: View = when (i) {
                0 -> buildServerPage()
                1 -> buildConfigPage()
                2 -> buildFilesPage()
                3 -> buildResourcesPage()
                else -> buildSettingsPage()
            }
            pages[i] = built
            pageBox.addView(built, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
            built
        }
        for (j in pages.indices) pages[j]?.visibility = if (j == i) View.VISIBLE else View.GONE
        if (i == 0) {
            serverLogView?.let { userScrolled[it] = false }
            pullServerLog()
            scrollBottom(serverLogScroll)
        }
        if (i == 2) listFiles()
        for ((j, item) in navItems.withIndex()) {
            val on = j == i
            item.third.background = rounded(if (on) secondaryContainer() else Color.TRANSPARENT, 999)
            item.first.setColorFilter(if (on) onSecondaryContainer() else dimC(), PorterDuff.Mode.SRC_IN)
            item.second.setTextColor(if (on) onSecondaryContainer() else dimC())
            item.second.typeface = if (on) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
        }
        // 页面过渡：淡入 + 轻微上移，避免生硬切换
        page.alpha = 0f
        page.translationY = dp(8).toFloat()
        page.animate().alpha(1f).translationY(0f).setDuration(180L)
            .setInterpolator(DecelerateInterpolator()).start()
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
        lastStatusState = -1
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
            setPadding(dp(16), dp(8), dp(28), dp(12))
            text = ""
        }
        val sls = LogScrollView(this)
        sls.addView(serverLogView)
        val logBar = LogScrollbar(this, sls)
        sls.onScrollCallback = { logBar.invalidate() }
        sls.onFollowChanged = { follow -> serverLogView?.let { userScrolled[it] = !follow } }
        val logWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        logWrap.addView(sls, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 滑块作为不随 ScrollView 滚动的独立覆盖层，固定在日志卡右侧
        logWrap.addView(logBar, FrameLayout.LayoutParams(dp(32), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        serverLogScroll = sls
        logCard.addView(logWrap)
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

    private fun pullServerLog() { pullInto(serverLogView, activeLogFile()) }

    /**
     * 服务器运行时会自己写 server/<logging.file>（默认 log.txt），这才是真正的服务器日志；
     * 服务的 stdout 捕获（server_log.txt）只在日志关闭或文件尚未生成时兜底。
     */
    private fun activeLogFile(): File {
        val fallback = serverLogFile ?: File(serverDir, "log.txt")
        return try {
            val cfg = File(serverDir, "config.json")
            val stamp = if (cfg.exists()) cfg.lastModified() * 1000003L + cfg.length() else -1L
            if (stamp != logCfgStamp) {
                logCfgStamp = stamp
                if (cfg.exists()) {
                    val o = JSONObject(cfg.readText())
                    val lg = o.optJSONObject("logging")
                    logCfgEnable = lg?.optBoolean("enable", true) ?: true
                    val name = lg?.optString("file", "log.txt").orEmpty().trim()
                    logCfgFile = if (name.isEmpty()) "log.txt" else name
                } else {
                    logCfgEnable = true
                    logCfgFile = "log.txt"
                }
            }
            if (!logCfgEnable) return fallback
            val f = File(serverDir, logCfgFile)
            if (f.exists() && f.length() > 0L) f else fallback
        } catch (t: Throwable) {
            fallback
        }
    }

    /** 自适应解码：优先 UTF-8，坏字符过多时按 GBK（旧脚本常见）。 */
    private fun decodeLog(buf: ByteArray, skip: Long): String {
        // 服务器日志里的中文是 GB2312/GBK 编码；只有能严格按 UTF-8 解码时才用 UTF-8
        for (off in 0..3) {
            if (off >= buf.size) break
            val s = strictUtf8(buf, off)
            if (s != null) return if (skip > 0 || off > 0) s.trimStart('\uFFFD') else s
        }
        val text = String(buf, Charset.forName("GB18030"))
        // 从文件中间开始读时，首字符可能是被截断的多字节字符
        return if (skip > 0) text.trimStart('\uFFFD') else text
    }

    private fun strictUtf8(buf: ByteArray, off: Int): String? = try {
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        dec.decode(ByteBuffer.wrap(buf, off, buf.size - off)).toString()
    } catch (_: Exception) {
        null
    }

    private fun scrollBottom(sc: ScrollView?) {
        if (sc == null) return
        try {
            if (sc is LogScrollView) sc.followBottom()
            else sc.post { sc.post { sc.fullScroll(ScrollView.FOCUS_DOWN) } }
        } catch (e: Exception) {}
    }

    /**
     * 日志滚动容器：只负责内容滚动与自动跟随。
     * 自动跟随只由真实触摸控制，setText 重排不会再把"自动滚到底"误判为用户上滑，
     * 从而避免日志刷新时跳到最顶部。右侧快速滑块由独立的覆盖层 LogScrollbar 绘制/处理。
     */
    private inner class LogScrollView(ctx: Context) : ScrollView(ctx) {
        var onFollowChanged: ((Boolean) -> Unit)? = null
        var onScrollCallback: (() -> Unit)? = null
        private var touchActive = false
        private var pendingBottom = false

        init {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
        }

        fun maxScroll(): Int {
            val child = getChildAt(0) ?: return 0
            return maxOf(0, child.height - (height - paddingTop - paddingBottom))
        }

        fun isNearBottom(): Boolean = maxScroll() - scrollY <= dp(40)

        fun notifyFollow() {
            onFollowChanged?.invoke(isNearBottom())
        }

        fun scrollToRatio(ratio: Float) {
            scrollTo(0, (maxScroll() * ratio.coerceIn(0f, 1f)).toInt())
            onScrollCallback?.invoke()
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> touchActive = true
            }
            val handled = super.dispatchTouchEvent(ev)
            if (touchActive) {
                if (ev.actionMasked == MotionEvent.ACTION_MOVE) notifyFollow()
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    touchActive = false
                    notifyFollow()
                }
            }
            return handled
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            onScrollCallback?.invoke()
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (pendingBottom) scrollToBottomInternal()
            onScrollCallback?.invoke()
        }

        private fun scrollToBottomInternal() {
            pendingBottom = false
            scrollTo(0, maxScroll())
            onScrollCallback?.invoke()
        }

        /** 立即/布局完成后滚动到底部，供自动跟随使用。 */
        fun followBottom() {
            pendingBottom = true
            post { if (pendingBottom) scrollToBottomInternal() }
            invalidate()
        }
    }

    /**
     * 日志右侧快速滚动滑块：独立 View 覆盖在 ScrollView 右侧，不随日志内容滚动。
     * 拖动/点击轨道按比例快速定位，拖动期间暂停自动跟随，拖回底部自动恢复。
     */
    private inner class LogScrollbar(ctx: Context, private val sc: LogScrollView) : View(ctx) {
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dimC()
            alpha = 190
        }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dimC()
            alpha = 38
        }
        private var dragging = false
        private var grabOffset = 0f

        init {
            setBackgroundColor(Color.TRANSPARENT)
        }

        private fun trackTopPx(): Float = dp(10).toFloat()
        private fun trackBottomPx(): Float = (height - dp(10)).toFloat()

        private fun thumbHeightPx(): Float {
            val track = trackBottomPx() - trackTopPx()
            val child = sc.getChildAt(0) ?: return 0f
            if (track <= 0f || child.height <= 0 || sc.height <= 0) return 0f
            val h = track * sc.height / child.height
            return h.coerceIn(dp(28).toFloat(), track)
        }

        private fun thumbTopPx(): Float {
            val range = sc.maxScroll()
            if (range <= 0) return trackTopPx()
            val avail = (trackBottomPx() - trackTopPx() - thumbHeightPx()).coerceAtLeast(1f)
            return trackTopPx() + avail * (sc.scrollY.toFloat() / range)
        }

        private fun moveThumbTo(y: Float) {
            val trackH = trackBottomPx() - trackTopPx()
            val avail = (trackH - thumbHeightPx()).coerceAtLeast(1f)
            val ratio = ((y - grabOffset - trackTopPx()) / avail).coerceIn(0f, 1f)
            sc.scrollToRatio(ratio)
            sc.notifyFollow()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (sc.maxScroll() <= 0) return
            val trackW = dp(4).toFloat()
            val right = width - dp(5).toFloat()
            val left = right - trackW
            val top = trackTopPx()
            val bottom = trackBottomPx()
            if (bottom <= top) return
            val radius = trackW / 2f
            canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, trackPaint)
            val th = thumbHeightPx()
            if (th <= 0f) return
            val ttop = thumbTopPx()
            val thumbLeft = left - dp(1)
            val thumbRight = right + dp(1)
            val tr = (thumbRight - thumbLeft) / 2f
            canvas.drawRoundRect(RectF(thumbLeft, ttop, thumbRight, ttop + th), tr, tr, thumbPaint)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (sc.maxScroll() <= 0) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val th = thumbHeightPx()
                    val tt = thumbTopPx()
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    grabOffset = if (ev.y >= tt && ev.y <= tt + th) ev.y - tt else th / 2f
                    moveThumbTo(ev.y)
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (dragging) {
                    moveThumbTo(ev.y)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                    dragging = false
                    sc.notifyFollow()
                    invalidate()
                    return true
                }
            }
            return dragging
        }
    }

    private fun pullInto(v: TextView?, f: File?) {
        val vv = v ?: return
        val ff = f ?: return
        // 选中/复制时完全暂停刷新，避免打断选取
        try {
            if (vv.selectionStart >= 0 && vv.selectionEnd > vv.selectionStart) return
        } catch (e: Exception) {}
        // 换了一个日志文件（启动/停止、配置切换）时清掉旧内容与缓存
        val path = ff.absolutePath
        if (lastLogPath[vv] != path) {
            lastLogPath[vv] = path
            lastLog.remove(vv)
            lastLogStamp[vv] = -1L
            userScrolled[vv] = false
            if (vv.text.isNotEmpty()) vv.text = ""
        }
        // 用户真手上滑离开底部 → 固定住不刷新；从未滚动或已在底部 → 每次刷新并自动滚到底（显示最新）
        if (userScrolled[vv] == true) return
        if (!ff.exists()) {
            // 服务器未运行时显示空日志（只在状态变化时更新一次，避免反复清空抖动）
            if (lastLog[vv] != "") { vv.text = ""; lastLog[vv] = "" }
            lastLogStamp[vv] = -1L
            return
        }
        try {
            val raf = RandomAccessFile(ff, "r")
            val len = raf.length()
            // 文件没变就不读、不刷新：900ms 轮询时避免反复解析上百 KB 日志造成卡顿
            val stamp = len * 1000003L + ff.lastModified()
            if (lastLogStamp[vv] == stamp && lastLog[vv] != null) { raf.close(); return }
            lastLogStamp[vv] = stamp
            val skip = if (len > 200000) len - 200000 else 0L
            raf.seek(skip)
            val buf = ByteArray((len - skip).toInt())
            raf.readFully(buf)
            raf.close()
            val text = decodeLog(buf, skip)
            // 内容无变化：不刷新、不滚动（消除上下拉扯）
            if (lastLog[vv] == text) return
            lastLog[vv] = text
            vv.text = text
            scrollBottom(vv.parent as? LogScrollView)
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
    private val cfgDocsZh: Map<String, Pair<String, String>> = mapOf(
        // 根级
        "announce" to ("公开服务器" to "是否把服务器公告到 open.mp 主列表"),
        "name" to ("服务器名称" to "显示在服务器列表和登录界面的名字"),
        "max_players" to ("最大玩家数" to "服务器允许同时在线的玩家上限"),
        "password" to ("服务器密码" to "留空表示无密码"),
        "language" to ("语言" to "服务器默认语言，例如 Chinese；留空跟随客户端"),
        "website" to ("网站" to "服务器网站地址"),
        "logo" to ("Logo 地址" to "服务器列表显示的图标 URL"),
        "enable_query" to ("允许查询" to "允许服务器浏览器 / 查询工具获取信息"),
        "chat_input_filter" to ("聊天输入过滤" to "过滤聊天输入中的非法字符"),
        "max_bots" to ("最大机器人" to "允许连接的 NPC 上限，0 表示不限制"),
        "sleep" to ("主循环休眠 (ms)" to "每帧休眠毫秒数，越大 CPU 占用越低、响应越慢"),
        "use_dyn_ticks" to ("动态 Tick" to "按负载自动调整 tick 频率，降低空闲时的占用"),

        // 横幅 / Discord
        "banners" to ("横幅" to "服务器列表页的横幅图片，分深色 / 浅色两套"),
        "banners.dark" to ("深色横幅" to "深色主题下的横幅图片 URL"),
        "banners.light" to ("浅色横幅" to "浅色主题下的横幅图片 URL"),
        "discord" to ("Discord" to "Discord 邀请信息"),
        "discord.invite" to ("Discord 邀请" to "服务器 Discord 邀请链接"),

        // 游戏规则
        "game" to ("游戏" to "游戏规则与同步相关的全局设置"),
        "game.mode" to ("游戏模式" to "gamemode 名称，如 simpletdm"),
        "game.map" to ("地图" to "地图名称，显示在服务器信息里"),
        "game.time" to ("时间" to "游戏内时间，0-23"),
        "game.weather" to ("天气" to "天气 ID，0-20"),
        "game.gravity" to ("重力" to "重力系数，默认 0.008，数值越大下落越快"),
        "game.chat_radius" to ("聊天范围" to "聊天距离（米），需开启“启用聊天范围”"),
        "game.use_chat_radius" to ("启用聊天范围" to "超出范围的玩家收不到聊天"),
        "game.nametag_draw_radius" to ("名牌绘制距离" to "玩家名牌的绘制半径（米）"),
        "game.use_nametags" to ("显示名牌" to "是否绘制玩家头顶名牌"),
        "game.use_nametag_los" to ("名牌视线检测" to "被墙体遮挡时隐藏名牌"),
        "game.player_marker_draw_radius" to ("玩家标记距离" to "玩家标记的绘制半径（米）"),
        "game.use_player_marker_draw_radius" to ("限制标记距离" to "只在设定半径内绘制玩家标记"),
        "game.player_marker_mode" to ("玩家标记模式" to "0 关闭 / 1 雷达 / 2 世界标记"),
        "game.allow_interior_weapons" to ("室内武器" to "室内是否允许使用武器"),
        "game.death_drop_amount" to ("死亡掉落金钱" to "死亡时掉落的现金数量，0 不掉落"),
        "game.group_player_objects" to ("玩家对象分组" to "按组批量同步玩家对象，略微省带宽"),
        "game.lag_compensation_mode" to ("延迟补偿" to "0 关闭 / 1 开启，用于缓解高延迟射击"),
        "game.use_all_animations" to ("允许所有动画" to "放开动画库限制"),
        "game.use_entry_exit_markers" to ("进出门标记" to "显示可进入建筑的门标记"),
        "game.use_instagib" to ("一击必杀" to "开启后任何命中都直接击杀"),
        "game.use_manual_engine_and_lights" to ("手动引擎与灯光" to "由脚本控制引擎和灯光状态"),
        "game.use_player_ped_anims" to ("行人动画" to "允许玩家使用行人（NPC）动画"),
        "game.use_stunt_bonuses" to ("特技奖励" to "开启特技动作的金钱奖励"),
        "game.use_vehicle_friendly_fire" to ("载具友伤" to "同一载具内玩家能否互相伤害"),
        "game.use_zone_names" to ("区域名称" to "显示玩家所在区域的名字"),
        "game.validate_animations" to ("校验动画" to "拒绝非法的动画 ID，防止客户端崩溃"),
        "game.vehicle_respawn_time" to ("载具重生时间" to "载具被摧毁后重新生成的时间（毫秒）"),

        // 网络
        "network" to ("网络" to "端口、同步频率与传输参数"),
        "network.port" to ("服务器端口" to "游戏使用的 UDP/TCP 端口"),
        "network.bind" to ("绑定地址" to "留空表示监听所有网卡"),
        "network.public_addr" to ("公网地址" to "FRP 等场景可填，用于公告公网地址"),
        "network.use_lan_mode" to ("局域网模式" to "跳过公网地址检测，仅局域网内使用"),
        "network.allow_037_clients" to ("允许 0.3.7 客户端" to "兼容 SA-MP 0.3.7 客户端连接"),
        "network.use_omp_encryption" to ("open.mp 加密" to "启用 open.mp 的加密协议，客户端需支持"),
        "network.mtu" to ("MTU" to "最大传输单元，默认 576，一般保持默认"),
        "network.multiplier" to ("带宽倍数" to "数据包发送频率倍率，默认 10"),
        "network.stream_rate" to ("流速率" to "实体流加载的检查间隔（毫秒）"),
        "network.stream_radius" to ("流半径" to "实体流加载半径（米）"),
        "network.player_timeout" to ("玩家超时" to "无响应多久后断开玩家（毫秒）"),
        "network.on_foot_sync_rate" to ("步行同步" to "步行状态同步间隔（毫秒）"),
        "network.in_vehicle_sync_rate" to ("载具同步" to "载具状态同步间隔（毫秒）"),
        "network.aiming_sync_rate" to ("瞄准同步" to "瞄准状态同步间隔（毫秒）"),
        "network.player_marker_sync_rate" to ("标记同步" to "玩家标记同步间隔（毫秒）"),
        "network.time_sync_rate" to ("时间同步" to "游戏时间同步间隔（毫秒）"),
        "network.acks_limit" to ("确认包上限" to "等待确认的数据包上限"),
        "network.messages_limit" to ("消息队列上限" to "每个玩家待发送消息的上限"),
        "network.message_hole_limit" to ("消息空洞上限" to "乱序消息空洞超过此值按丢包处理"),
        "network.grace_period" to ("连接宽限期" to "进入服务器后的缓冲时间（毫秒）"),
        "network.minimum_connection_time" to ("最短连接时长" to "短于该时长的连接不计入限制（毫秒）"),
        "network.minimum_send_bits_per_second" to ("最低发送带宽" to "每玩家最低发送速率（bit/s）"),
        "network.cookie_reseed_time" to ("Cookie 刷新" to "连接 Cookie 的重新生成间隔（毫秒）"),
        "network.limits_ban_time" to ("超限封禁" to "触发连接限制后的封禁时长（毫秒）"),
        "network.http_threads" to ("HTTP 线程数" to "内置 HTTP 客户端的工作线程数"),

        // NPC
        "npc" to ("NPC" to "NPC 的同步频率与跳帧参数"),
        "npc.process_update_rate" to ("NPC 更新间隔" to "NPC 逻辑更新间隔（毫秒）"),
        "npc.on_foot_sync_rate" to ("步行同步" to "NPC 步行同步间隔（毫秒）"),
        "npc.in_vehicle_sync_rate" to ("载具同步" to "NPC 载具同步间隔（毫秒）"),
        "npc.aiming_sync_rate" to ("瞄准同步" to "NPC 瞄准同步间隔（毫秒）"),
        "npc.on_foot_sync_skip_update_limit" to ("步行跳帧上限" to "步行同步最多跳过的帧数"),
        "npc.in_vehicle_sync_skip_update_limit" to ("载具跳帧上限" to "载具同步最多跳过的帧数"),
        "npc.aim_sync_skip_update_limit" to ("瞄准跳帧上限" to "瞄准同步最多跳过的帧数"),

        // 脚本
        "pawn" to ("脚本" to "主脚本、附属脚本与传统插件"),
        "pawn.main_scripts" to ("主脚本" to "自动检测 gamemodes/ 下的 .amx，保存为名称（不带后缀）"),
        "pawn.side_scripts" to ("附属脚本" to "自动检测 filterscripts/ 下的 .amx，保存为 filterscripts/名称"),
        "pawn.legacy_plugins" to ("传统插件" to "自动检测 plugins/ 下的 .so，保存为名称（不带后缀）"),

        // RCON
        "rcon" to ("远程控制台" to "RCON 相关设置"),
        "rcon.enable" to ("启用 RCON" to "允许远程控制台连接服务器"),
        "rcon.password" to ("RCON 密码" to "务必修改默认密码"),
        "rcon.allow_teleport" to ("允许传送" to "允许通过 RCON 传送玩家"),

        // 日志
        "logging" to ("日志" to "日志文件与记录内容"),
        "logging.enable" to ("写日志文件" to "关闭后不再生成日志"),
        "logging.file" to ("日志文件名" to "相对服务器根目录的文件名"),
        "logging.use_timestamp" to ("日志带时间戳" to "每行日志前加时间"),
        "logging.timestamp_format" to ("时间戳格式" to "strftime 语法，例如 [%Y-%m-%dT%H:%M:%S%z]"),
        "logging.use_prefix" to ("日志级别前缀" to "在日志行前加级别，如 [info]"),
        "logging.log_chat" to ("记录聊天" to "把玩家聊天写进日志"),
        "logging.log_connection_messages" to ("记录连接" to "记录玩家连接与断开"),
        "logging.log_deaths" to ("记录死亡" to "记录玩家死亡信息"),
        "logging.log_queries" to ("记录查询" to "记录服务器浏览器查询"),
        "logging.log_cookies" to ("记录 Cookie" to "记录连接 Cookie 交换，调试用"),
        "logging.log_sqlite" to ("记录 SQLite" to "记录 SQLite 操作"),
        "logging.log_sqlite_queries" to ("记录 SQL 语句" to "记录具体 SQL 查询，日志会很大"),

        // 封面 / 资源服务
        "artwork" to ("封面" to "服务器封面与模型下载服务"),
        "artwork.enable" to ("启用封面" to "开启封面 / 模型下载服务"),
        "artwork.port" to ("封面端口" to "资源服务监听的端口"),
        "artwork.cdn" to ("CDN 前缀" to "资源下载地址前缀，留空使用内置服务"),
        "artwork.models_path" to ("模型目录" to "模型文件所在目录（相对服务器根目录）"),
        "artwork.web_server_bind" to ("绑定地址" to "资源服务绑定地址，留空监听所有网卡"),

        // SampVoice
        "sampvoice" to ("SampVoice 语音" to "open.mp Android 扩展，非原版配置"),
        "sampvoice.port" to ("语音端口" to "语音服务使用的 UDP 端口"),
        "sampvoice.threads" to ("语音线程数" to "语音编码与网络线程数"),
        "sampvoice.updaterate" to ("语音更新率" to "语音位置更新间隔（毫秒）")
    )
    /** 英文标签/说明；未收录的键回退为 key 的可读形式。 */
    private val cfgDocsEn: Map<String, Pair<String, String>> = mapOf(
        "announce" to ("Public server" to "Announce the server on the open.mp master list"),
        "name" to ("Server name" to "Shown in the server list and connect screen"),
        "max_players" to ("Max players" to "Maximum players allowed online at once"),
        "password" to ("Password" to "Leave empty for no password"),
        "language" to ("Language" to "Server default language, e.g. Chinese; empty follows the client"),
        "website" to ("Website" to "Server website URL"),
        "logo" to ("Logo URL" to "Icon URL shown in the server list"),
        "enable_query" to ("Allow queries" to "Let server browsers and query tools read server info"),
        "chat_input_filter" to ("Chat input filter" to "Strip illegal characters from chat input"),
        "max_bots" to ("Max bots" to "NPC connection limit, 0 means unlimited"),
        "sleep" to ("Main loop sleep (ms)" to "Milliseconds slept per frame; higher means lower CPU and slower response"),
        "use_dyn_ticks" to ("Dynamic ticks" to "Adjust tick rate to load, reducing idle CPU use"),
        "banners" to ("Banners" to "Server list banner images, dark and light variants"),
        "banners.dark" to ("Dark banner" to "Banner image URL for the dark theme"),
        "banners.light" to ("Light banner" to "Banner image URL for the light theme"),
        "discord" to ("Discord" to "Discord invite info"),
        "discord.invite" to ("Discord invite" to "Server Discord invite link"),
        "game" to ("Game" to "Global gameplay and sync settings"),
        "game.mode" to ("Game mode" to "Gamemode name, e.g. simpletdm"),
        "game.map" to ("Map" to "Map name shown in server info"),
        "game.time" to ("Time" to "In-game time, 0-23"),
        "game.weather" to ("Weather" to "Weather ID, 0-20"),
        "game.gravity" to ("Gravity" to "Gravity factor, default 0.008; higher falls faster"),
        "game.chat_radius" to ("Chat radius" to "Chat distance (m); enable chat radius first"),
        "game.use_chat_radius" to ("Enable chat radius" to "Players outside the radius do not receive chat"),
        "game.nametag_draw_radius" to ("Nametag draw radius" to "Draw radius for player nametags (m)"),
        "game.use_nametags" to ("Show nametags" to "Draw nametags above players"),
        "game.use_nametag_los" to ("Nametag line of sight" to "Hide nametags behind walls"),
        "game.player_marker_draw_radius" to ("Marker draw radius" to "Draw radius for player markers (m)"),
        "game.use_player_marker_draw_radius" to ("Limit marker radius" to "Only draw player markers within the radius"),
        "game.player_marker_mode" to ("Marker mode" to "0 off / 1 radar / 2 world marker"),
        "game.allow_interior_weapons" to ("Interior weapons" to "Allow weapons inside interiors"),
        "game.death_drop_amount" to ("Death drop cash" to "Cash dropped on death, 0 disables"),
        "game.group_player_objects" to ("Group player objects" to "Sync player objects in groups to save bandwidth"),
        "game.lag_compensation_mode" to ("Lag compensation" to "0 off / 1 on, helps high-latency shooting"),
        "game.use_all_animations" to ("Allow all animations" to "Remove animation library restrictions"),
        "game.use_entry_exit_markers" to ("Entry/exit markers" to "Show markers for enterable buildings"),
        "game.use_instagib" to ("Instagib" to "Any hit kills instantly"),
        "game.use_manual_engine_and_lights" to ("Manual engine & lights" to "Scripts control engine and light state"),
        "game.use_player_ped_anims" to ("Ped animations" to "Allow players to use pedestrian (NPC) animations"),
        "game.use_stunt_bonuses" to ("Stunt bonuses" to "Enable cash rewards for stunts"),
        "game.use_vehicle_friendly_fire" to ("Vehicle friendly fire" to "Players in one vehicle can damage each other"),
        "game.use_zone_names" to ("Zone names" to "Show the player's current zone name"),
        "game.validate_animations" to ("Validate animations" to "Reject invalid animation IDs to prevent client crashes"),
        "game.vehicle_respawn_time" to ("Vehicle respawn time" to "Respawn delay after a vehicle is destroyed (ms)"),
        "network" to ("Network" to "Ports, sync rates and transport parameters"),
        "network.port" to ("Port" to "Game UDP/TCP port"),
        "network.bind" to ("Bind address" to "Leave empty to listen on all interfaces"),
        "network.public_addr" to ("Public address" to "Public address to announce (e.g. behind FRP)"),
        "network.use_lan_mode" to ("LAN mode" to "Skip public address detection, LAN only"),
        "network.allow_037_clients" to ("Allow 0.3.7 clients" to "Accept SA-MP 0.3.7 clients"),
        "network.use_omp_encryption" to ("open.mp encryption" to "Enable open.mp encryption; clients must support it"),
        "network.mtu" to ("MTU" to "Maximum transmission unit, default 576; usually keep default"),
        "network.multiplier" to ("Bandwidth multiplier" to "Packet send rate multiplier, default 10"),
        "network.stream_rate" to ("Stream rate" to "Entity streaming check interval (ms)"),
        "network.stream_radius" to ("Stream radius" to "Entity streaming radius (m)"),
        "network.player_timeout" to ("Player timeout" to "Disconnect players after this much silence (ms)"),
        "network.on_foot_sync_rate" to ("On-foot sync" to "On-foot state sync interval (ms)"),
        "network.in_vehicle_sync_rate" to ("Vehicle sync" to "Vehicle state sync interval (ms)"),
        "network.aiming_sync_rate" to ("Aiming sync" to "Aiming state sync interval (ms)"),
        "network.player_marker_sync_rate" to ("Marker sync" to "Player marker sync interval (ms)"),
        "network.time_sync_rate" to ("Time sync" to "Game time sync interval (ms)"),
        "network.acks_limit" to ("Ack limit" to "Packets awaiting acknowledgement"),
        "network.messages_limit" to ("Message queue limit" to "Queued outgoing messages per player"),
        "network.message_hole_limit" to ("Message hole limit" to "Reorder holes above this count are treated as loss"),
        "network.grace_period" to ("Grace period" to "Buffer time after joining (ms)"),
        "network.minimum_connection_time" to ("Minimum connection time" to "Shorter connections do not count toward limits (ms)"),
        "network.minimum_send_bits_per_second" to ("Minimum send rate" to "Minimum send rate per player (bit/s)"),
        "network.cookie_reseed_time" to ("Cookie reseed" to "Connection cookie regeneration interval (ms)"),
        "network.limits_ban_time" to ("Limit ban time" to "Ban duration after connection limit is hit (ms)"),
        "network.http_threads" to ("HTTP threads" to "Worker threads for the built-in HTTP client"),
        "npc" to ("NPC" to "NPC sync rates and frame skipping"),
        "npc.process_update_rate" to ("NPC update rate" to "NPC logic update interval (ms)"),
        "npc.on_foot_sync_rate" to ("On-foot sync" to "NPC on-foot sync interval (ms)"),
        "npc.in_vehicle_sync_rate" to ("Vehicle sync" to "NPC vehicle sync interval (ms)"),
        "npc.aiming_sync_rate" to ("Aiming sync" to "NPC aiming sync interval (ms)"),
        "npc.on_foot_sync_skip_update_limit" to ("On-foot skip limit" to "Max frames skipped for on-foot sync"),
        "npc.in_vehicle_sync_skip_update_limit" to ("Vehicle skip limit" to "Max frames skipped for vehicle sync"),
        "npc.aim_sync_skip_update_limit" to ("Aiming skip limit" to "Max frames skipped for aiming sync"),
        "pawn" to ("Scripts" to "Main scripts, side scripts and legacy plugins"),
        "pawn.main_scripts" to ("Main scripts" to "Scans gamemodes/ for .amx; saved as name without extension"),
        "pawn.side_scripts" to ("Side scripts" to "Scans filterscripts/ for .amx; saved as filterscripts/name"),
        "pawn.legacy_plugins" to ("Legacy plugins" to "Scans plugins/ for .so; saved as name without extension"),
        "rcon" to ("Remote console" to "RCON settings"),
        "rcon.enable" to ("Enable RCON" to "Allow remote console connections"),
        "rcon.password" to ("RCON password" to "Change the default password"),
        "rcon.allow_teleport" to ("Allow teleport" to "Allow teleporting players over RCON"),
        "logging" to ("Logging" to "Log file and recorded content"),
        "logging.enable" to ("Write log file" to "Turn off to stop writing logs"),
        "logging.file" to ("Log file name" to "Path relative to the server root"),
        "logging.use_timestamp" to ("Timestamps" to "Prefix each log line with the time"),
        "logging.timestamp_format" to ("Timestamp format" to "strftime syntax, e.g. [%Y-%m-%dT%H:%M:%S%z]"),
        "logging.use_prefix" to ("Level prefix" to "Prefix lines with the level, e.g. [info]"),
        "logging.log_chat" to ("Log chat" to "Write player chat to the log"),
        "logging.log_connection_messages" to ("Log connections" to "Log player connect and disconnect"),
        "logging.log_deaths" to ("Log deaths" to "Log player deaths"),
        "logging.log_queries" to ("Log queries" to "Log server browser queries"),
        "logging.log_cookies" to ("Log cookies" to "Log connection cookie exchange (debug)"),
        "logging.log_sqlite" to ("Log SQLite" to "Log SQLite operations"),
        "logging.log_sqlite_queries" to ("Log SQL statements" to "Log actual SQL queries; logs grow large"),
        "artwork" to ("Artwork" to "Server artwork and model download service"),
        "artwork.enable" to ("Enable artwork" to "Start the artwork/model download service"),
        "artwork.port" to ("Artwork port" to "Port the resource service listens on"),
        "artwork.cdn" to ("CDN prefix" to "Resource URL prefix; empty uses the built-in service"),
        "artwork.models_path" to ("Models directory" to "Model files directory (relative to server root)"),
        "artwork.web_server_bind" to ("Bind address" to "Resource service bind address; empty listens on all interfaces"),
        "sampvoice" to ("SampVoice" to "open.mp Android extension, not a stock option"),
        "sampvoice.port" to ("Voice port" to "UDP port used by voice"),
        "sampvoice.threads" to ("Voice threads" to "Encoding and network thread count"),
        "sampvoice.updaterate" to ("Voice update rate" to "Voice position update interval (ms)")
    )

    private fun cfgDoc(path: String): Pair<String, String> {
        val src = if (L.lang == "en") cfgDocsEn else cfgDocsZh
        src[path]?.let { return it }
        val key = path.substringAfterLast('.')
        val label = key.replace('_', ' ').replaceFirstChar { it.uppercase() }
        return label to ""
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
            box.addView(sectionCard(label, hint) {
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
                parent.addView(cfgLabel(label, hint, 15f, true).apply { setPadding(0, dp(12), 0, dp(2)) })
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
            col.addView(cfgLabel(label.ifEmpty { path }, hint, 15f))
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

        parent.addView(cfgLabel(label.ifEmpty { path }, hint, 15f).apply { setPadding(0, dp(8), 0, dp(2)) })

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
        val edit = textField(text, if (kind == "array") L.t("cfg_array_hint") else "")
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
        parent.addView(cfgLabel(label.ifEmpty { path }, hint, 15f).apply { setPadding(0, dp(8), 0, dp(2)) })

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
            dot(L.t("cfg_save_fail").replace("%s", ex.message ?: ""))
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
            addView(tv(L.t("set_darkmode"), 13f, dimC(), true))
            val dm = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            val modes = listOf(
                "auto" to L.t("set_dark_auto"),
                "light" to L.t("set_dark_light"),
                "dark" to L.t("set_dark_dark")
            )
            for ((idx, m) in modes.withIndex()) {
                dm.addView(chip(m.second, darkOverride == m.first) {
                    prefs.edit().putString("dark_mode", m.first).apply()
                    recreate()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { if (idx < 2) marginEnd = dp(8) }
                })
            }
            addView(dm)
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

    // ---------- 资源页（GitHub 索引 + 搜索/分类 + 在线安装） ----------
    private fun buildResourcesPage(): LinearLayout {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(6))
        }

        // 顶部：索引状态 + 刷新
        val head = card(containerC(), 20, 14).apply { layoutParams = lp(marginBottom = 10) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }
            setImageDrawable(loadIcon("ic_cloud"))
            setColorFilter(accentC(), PorterDuff.Mode.SRC_IN)
            scaleType = ImageView.ScaleType.FIT_CENTER
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        resStatusText = tv(L.t("res_loading"), 13f, textC(), true)
        col.addView(resStatusText)
        col.addView(tv(L.t("res_source_hint"), 10f, dimC()).apply { setPadding(0, dp(2), 0, 0) })
        row.addView(col)
        row.addView(iconButton("ic_refresh", dimC()) { loadResources() })
        head.addView(row)
        page.addView(head)

        // 搜索
        val search = EditText(this).apply {
            hint = L.t("res_search_hint")
            setSingleLine(true)
            textSize = 14f
            setTextColor(textC())
            setHintTextColor(dimC())
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(containerHighC(), 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40)
            ).apply { bottomMargin = dp(8) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    resQuery = s?.toString().orEmpty().trim().lowercase()
                    renderResources()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        page.addView(search)

        // 类型筛选：全部 / 插件 / 组件 / Pawn 库
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(marginBottom = 8)
        }
        val kindChips = mutableListOf<TextView>()
        val kindLabels = listOf(L.t("res_all"), L.t("res_plugins"), L.t("res_components"), L.t("res_library"))
        kindLabels.forEachIndexed { idx, label ->
            val c = chip(label, resFilter == idx) {
                resFilter = idx
                kindChips.forEachIndexed { j, v -> styleResChip(v, j == idx) }
                renderResources()
            }.apply {
                textSize = 12f
                setPadding(dp(12), 0, dp(12), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)
                ).apply { marginEnd = dp(8) }
            }
            kindChips.add(c)
            chipRow.addView(c)
        }
        page.addView(chipRow)

        // 列表
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resListBox = listBox
        val sc = ScrollView(this)
        sc.addView(listBox)
        sc.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        page.addView(sc)

        page.addView(tv(L.t("res_restart_hint"), 10f, dimC()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })

        loadResources()
        return page
    }

    private fun styleResChip(c: TextView, on: Boolean) {
        c.setTextColor(if (on) onSecondaryContainer() else dimC())
        c.background = if (on) {
            rippleBg(onSecondaryContainer(), rounded(secondaryContainer(), 999), rounded(Color.WHITE, 999))
        } else {
            rippleBg(accentC(), rounded(Color.TRANSPARENT, 999, 1f, outlineC()), rounded(Color.WHITE, 999))
        }
    }

    private fun resBadge(text: String, bg: Int, fg: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 10f
        setTextColor(fg)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = rounded(bg, 999)
    }

    private fun loadResources() {
        val st = resStatusText ?: return
        st.text = L.t("res_loading")
        resListBox?.removeAllViews()
        Resources.pool.execute {
            val (cat, cached) = Resources.fetchCatalog(this@MainActivity)
            handler.post {
                if (cat == null) {
                    st.text = L.t("res_fail")
                    return@post
                }
                resCatalog = cat
                updateResStatus(cached)
                renderResources()
            }
        }
    }

    private fun updateResStatus(cached: Boolean = false) {
        val st = resStatusText ?: return
        val cat = resCatalog ?: return
        val installed = cat.packages.count { Resources.installed(serverDir, it) != null }
        var text = L.t("res_loaded").replace("%s", cat.packages.size.toString())
        if (installed > 0) text += " · " + L.t("res_installed_count").replace("%s", installed.toString())
        if (cached) text += L.t("res_cached")
        st.text = text
    }

    private fun renderResources() {
        val box = resListBox ?: return
        box.removeAllViews()
        val cat = resCatalog
        if (cat == null || cat.packages.isEmpty()) {
            box.addView(tv(L.t("res_empty"), 12f, dimC()).apply { setPadding(dp(4), dp(12), dp(4), dp(12)) })
            return
        }
        val q = resQuery
        val list = cat.packages.filter { p ->
            val kindOk = when (resFilter) {
                1 -> p.isPlugin
                2 -> p.isComponent
                3 -> p.isLibrary
                else -> true
            }
            val qOk = q.isEmpty() ||
                p.displayName.lowercase().contains(q) ||
                p.id.lowercase().contains(q) ||
                p.displayDescription.lowercase().contains(q)
            kindOk && qOk
        }
        if (list.isEmpty()) {
            box.addView(tv(L.t("res_no_match"), 12f, dimC()).apply { setPadding(dp(4), dp(12), dp(4), dp(12)) })
            return
        }
        for (p in list) box.addView(pkgCard(p))
    }

    private fun pkgCard(p: Resources.Pkg): LinearLayout {
        val ins = Resources.installed(serverDir, p)
        val outdated = Resources.hasUpdate(serverDir, p)
        val c = card(containerC(), 20, 14).apply {
            layoutParams = lp(marginBottom = 10)
            isClickable = true
            setOnClickListener { showResourceDetail(p) }
        }

        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headRow.addView(tv(p.displayName, 15f, textC(), true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val kindLabel = when {
            p.isLibrary -> L.t("res_library")
            p.isPlugin -> L.t("res_plugins")
            else -> L.t("res_components")
        }
        headRow.addView(resBadge(kindLabel, secondaryContainer(), onSecondaryContainer()).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        })
        c.addView(headRow)

        val meta = StringBuilder("v").append(p.version)
        if (p.size > 0) meta.append(" · ").append(Resources.humanSize(p.size))
        if (p.abi.isNotEmpty()) meta.append(" · ").append(p.abi)
        c.addView(tv(meta.toString(), 11f, dimC()).apply { setPadding(0, dp(5), 0, 0) })

        if (p.description.isNotEmpty()) {
            c.addView(tv(p.displayDescription, 12f, dimC()).apply {
                setPadding(0, dp(6), 0, 0)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            })
        }

        // 包内含文件：明确告知 .so / .inc 各自落到哪里
        val files = p.expectedFiles
        if (files.isNotEmpty()) {
            val shown = if (p.isLibrary && files.size > 4) files.take(4) + listOf("… +${files.size - 4}") else files
            c.addView(tv(shown.joinToString("\n") { "· $it" }, 10f, dimC()).apply {
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(2).toFloat(), 1f)
            })
        }

        // 已安装状态
        if (ins != null) {
            val label: String
            val color: Int
            if (outdated && ins.known) {
                label = L.t("res_installed_v").replace("%s", ins.version ?: "") + " → v" + p.version
                color = amberC()
            } else if (ins.known) {
                label = L.t("res_installed_v").replace("%s", ins.version ?: "")
                color = greenC()
            } else {
                label = L.t("res_installed_unknown")
                color = dimC()
            }
            c.addView(tv(label, 11f, color, true).apply { setPadding(0, dp(6), 0, 0) })
        }

        val progress = tv("", 11f, accentC(), true).apply {
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        c.addView(progress)

        // 已安装且为同版本时不再提供安装按钮，避免重复安装
        val primaryLabel: String? = when {
            ins == null -> L.t("res_install")
            outdated -> L.t("res_update")
            !ins.known -> L.t("res_update_to").replace("%s", p.version)
            else -> null
        }
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        if (primaryLabel != null) {
            val primary = actionButton(
                primaryLabel,
                if (ins == null) ButtonStyle.FILLED else ButtonStyle.TONAL,
                "ic_download"
            ) { doInstall(p, progress) }
            primary.layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
                .apply { if (ins != null) marginEnd = dp(8) }
            btns.addView(primary)
        }
        if (ins != null) {
            val rm = actionButton(L.t("res_uninstall"), ButtonStyle.OUTLINED) { confirmUninstall(p) }
            rm.layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            btns.addView(rm)
        }
        if (btns.childCount > 0) c.addView(btns)
        return c
    }

    // ---------- 资源详情（叠加页，纳入返回栈） ----------
    private fun kindLabel(p: Resources.Pkg): String = when {
        p.isLibrary -> L.t("res_library")
        p.isPlugin -> L.t("res_plugins")
        else -> L.t("res_components")
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            copyText(url)
            dot(url)
        }
    }

    private fun closeResourceDetail() {
        val v = resourceDetail ?: return
        resourceDetail = null
        detailPkgId = null
        contentFrame.removeView(v)
    }

    private fun showResourceDetail(p: Resources.Pkg) {
        closeResourceDetail()
        detailPkgId = p.id
        val ins = Resources.installed(serverDir, p)
        val outdated = Resources.hasUpdate(serverDir, p)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgC())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(24))
        }
        scroll.addView(box, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        // 顶部：返回 + 标题
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(2))
        }
        head.addView(iconButton("ic_parent", textC()) { closeResourceDetail() })
        head.addView(tv(L.t("res_detail"), 18f, textC(), true).apply {
            setPadding(dp(8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        box.addView(head)

        // 标题卡
        val title = card(containerC(), 20, 16).apply { layoutParams = lp(marginTop = 4, marginBottom = 10) }
        title.addView(tv(p.displayName, 18f, textC(), true))
        val badges = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        badges.addView(resBadge(kindLabel(p), secondaryContainer(), onSecondaryContainer()))
        if (p.version.isNotEmpty()) {
            badges.addView(tv("v" + p.version, 12f, dimC()).apply { setPadding(dp(8), 0, 0, 0) })
        }
        if (p.size > 0) {
            badges.addView(tv(Resources.humanSize(p.size), 12f, dimC()).apply { setPadding(dp(8), 0, 0, 0) })
        }
        title.addView(badges)
        if (ins != null) {
            val label: String
            val color: Int
            if (outdated && ins.known) {
                label = L.t("res_installed_v").replace("%s", ins.version ?: "") + " → v" + p.version
                color = amberC()
            } else if (ins.known) {
                label = L.t("res_installed_v").replace("%s", ins.version ?: "")
                color = greenC()
            } else {
                label = L.t("res_installed_unknown")
                color = dimC()
            }
            title.addView(tv(label, 11f, color, true).apply { setPadding(0, dp(8), 0, 0) })
        }
        box.addView(title)

        // 介绍 + 上游仓库
        val desc = sectionCard(L.t("res_detail_desc"))
        desc.addView(tv(p.displayDescription.ifEmpty { L.t("res_desc_empty") }, 13f, textC()).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
        })
        if (p.homepage.isNotEmpty()) {
            desc.addView(tv(L.t("res_repo"), 11f, accentC(), true).apply {
                setPadding(0, dp(12), 0, 0)
                letterSpacing = 0.08f
            })
            desc.addView(tv(p.homepage, 12f, accentC()).apply {
                setPadding(0, dp(4), 0, 0)
                setLineSpacing(dp(2).toFloat(), 1f)
                isClickable = true
                setOnClickListener { openUrl(p.homepage) }
            })
        }
        box.addView(desc)

        // 信息
        val info = sectionCard(L.t("res_detail_info"))
        fun addInfo(label: String, value: String) {
            if (value.isEmpty()) return
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            row.addView(tv(label, 12f, dimC()).apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(tv(value, 12f, textC()).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            info.addView(row)
        }
        addInfo(L.t("res_kind"), kindLabel(p))
        addInfo(L.t("res_version"), "v" + p.version)
        if (p.abi.isNotEmpty()) addInfo("ABI", p.abi)
        addInfo(L.t("res_size"), if (p.size > 0) Resources.humanSize(p.size) else L.t("res_not_provided"))
        addInfo(L.t("res_install_to"), p.installTo.ifEmpty { L.t("res_not_provided") })
        addInfo(L.t("res_author"), p.author)
        addInfo(L.t("res_license"), p.license)
        if (p.requires.isNotEmpty()) addInfo(L.t("res_requires"), p.requires.joinToString(", "))
        addInfo("sha256", p.sha256)
        box.addView(info)

        // 文件清单
        if (p.expectedFiles.isNotEmpty()) {
            val files = sectionCard(L.t("res_files"))
            files.addView(tv(p.expectedFiles.joinToString("\n") { "· $it" }, 11f, dimC()).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
            })
            box.addView(files)
        }

        // 操作
        val action = sectionCard(L.t("res_detail_action"))
        val progress = tv("", 11f, accentC(), true).apply {
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        action.addView(progress)
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        val primaryLabel: String? = when {
            ins == null -> L.t("res_install")
            outdated -> L.t("res_update")
            !ins.known -> L.t("res_update_to").replace("%s", p.version)
            else -> null
        }
        if (primaryLabel != null) {
            val b = actionButton(primaryLabel, if (ins == null) ButtonStyle.FILLED else ButtonStyle.TONAL, "ic_download") {
                doInstall(p, progress)
            }
            b.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (ins != null) marginEnd = dp(8) }
            btns.addView(b)
        }
        if (ins != null) {
            val b = actionButton(L.t("res_uninstall"), ButtonStyle.OUTLINED) { confirmUninstall(p) }
            b.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            btns.addView(b)
        }
        if (btns.childCount > 0) action.addView(btns)
        box.addView(action)

        resourceDetail = scroll
        contentFrame.addView(scroll)
        scroll.alpha = 0f
        scroll.translationX = dp(24).toFloat()
        scroll.animate().alpha(1f).translationX(0f).setDuration(180L)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    private fun doInstall(p: Resources.Pkg, progress: TextView) {
        if (resBusy) {
            dot(L.t("res_downloading"))
            return
        }
        resBusy = true
        progress.visibility = View.VISIBLE
        progress.text = L.t("res_downloading") + " 0%"
        Resources.pool.execute {
            val r = Resources.downloadAndInstall(this@MainActivity, serverDir, p) { pct ->
                handler.post { progress.text = L.t("res_downloading") + " " + pct + "%" }
            }
            handler.post {
                resBusy = false
                progress.visibility = View.GONE
                when (r) {
                    is Resources.Result.Ok -> {
                        dot(r.message)
                        updateResStatus()
                        renderResources()
                        if (detailPkgId == p.id) showResourceDetail(p)
                    }
                    is Resources.Result.Err -> dot("✗ " + r.message)
                }
            }
        }
    }

    private fun confirmUninstall(p: Resources.Pkg) {
        AlertDialog.Builder(this)
            .setTitle(L.t("res_remove_title"))
            .setMessage(L.t("res_remove_msg").replace("%s", p.displayName))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(L.t("res_uninstall")) { _, _ ->
                Resources.pool.execute {
                    val r = Resources.uninstall(this@MainActivity, serverDir, p)
                    handler.post {
                        when (r) {
                            is Resources.Result.Ok -> {
                                dot(r.message)
                                updateResStatus()
                                renderResources()
                                if (detailPkgId == p.id) showResourceDetail(p)
                            }
                            is Resources.Result.Err -> dot("✗ " + r.message)
                        }
                    }
                }
            }
            .show()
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

    private fun card(color: Int, radiusDp: Int, paddingDp: Int = 0): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(color, radiusDp)
            setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
        }

    /** 标题后的 ⓘ：点击弹出中文说明，避免每个选项都常驻一行注释。 */
    private fun attachHint(label: TextView, title: String, hint: String): TextView {
        if (hint.isEmpty()) return label
        val base = label.text.toString()
        val sp = SpannableStringBuilder(base).append("  ⓘ")
        sp.setSpan(RelativeSizeSpan(0.8f), base.length + 2, base.length + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sp.setSpan(ForegroundColorSpan(dimC()), base.length + 2, base.length + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        label.text = sp
        label.setOnClickListener { showCfgHint(title, hint) }
        return label
    }

    private fun cfgLabel(text: String, hint: String, size: Float, bold: Boolean = false): TextView =
        attachHint(tv(text, size, textC(), bold), text, hint)

    private fun showCfgHint(title: String, hint: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(hint)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun sectionCard(title: String?, hint: String = "", block: LinearLayout.() -> Unit = {}): LinearLayout {
        val c = card(containerC(), 24, 16).apply {
            layoutParams = lp(marginBottom = 12)
        }
        if (title != null) {
            c.addView(attachHint(tv(title, 13f, accentC(), true), title, hint).apply {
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
            if (strokeDp > 0f) setStroke(dp(1), strokeColor)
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
        topChipDot?.background = rounded(when (state) { 0 -> redC(); 1 -> amberC(); else -> greenC() }, 999)
        // 停止时保留上一次运行的日志（不清空），下次启动服务器时才会重新生成，
        // 避免后台切回时因状态抖动误删日志造成空白。
        if (currentPage == 0) pullServerLog()
    }

    private fun fmtUptime(startedAt: Long): String {
        if (startedAt <= 0) return "—"
        val s = (System.currentTimeMillis() - startedAt) / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return String.format("%02d:%02d:%02d", h, m, sec)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!ticking) return
            refreshState()
            refreshFrpStatus()
            handler.postDelayed(this, 1000L)
        }
    }

    /**
     * APK 更新后即使服务器未重启，也把官方 Pawn include 刷新到最新。
     * 只同步 include，不碰运行中已加载的组件与库。
     */
    private fun syncAssetsIfOutdated() {
        // 不依赖 .asset_ver：每次打开 App 都覆盖一次官方 include（37 个小文件，开销可忽略）。
        // 这样即使版本号曾被提前写入、或上次复制中途失败，也能自愈。
        try {
            startService(
                Intent(this, OmpServerService::class.java)
                    .setAction(OmpServerService.ACTION_SYNC_ASSETS)
            )
        } catch (e: Exception) {}
    }

    override fun onBackPressed() {
        // 层级返回：详情 → 文件上級 → 首页 → 二次确认退出
        if (resourceDetail != null) {
            closeResourceDetail()
            return
        }
        if (shownPage == 2 && fileCurrentDir.absolutePath != serverDir.absolutePath) {
            goParent()
            return
        }
        if (shownPage != 0) {
            showPage(0)
            return
        }
        val now = System.currentTimeMillis()
        if (now - backArmedAt < 2000L) {
            super.onBackPressed()
            return
        }
        backArmedAt = now
        dot(L.t("back_exit_hint"))
    }

    private fun startTicking() {
        if (ticking) return
        ticking = true
        handler.post(tickRunnable)
    }

    override fun onResume() {
        super.onResume()
        startTicking()
        if (::pageBox.isInitialized) {
            when (currentPage) {
                0 -> { refreshState(); pullServerLog() }
                2 -> listFiles()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        ticking = false
        handler.removeCallbacks(tickRunnable)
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
