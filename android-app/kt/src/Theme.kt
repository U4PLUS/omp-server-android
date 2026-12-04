package com.openmp.app

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * 主题注册表。新增主题只需在此追加枚举与调色板，UI 层统一从 [ThemePalette] 取色。
 */
enum class AppTheme(
    val key: String,
    val labelKey: String,
    val dark: Boolean,
    val glass: Boolean
) {
    M3_LIGHT("m3_light", "theme_m3_light", dark = false, glass = false),
    M3_DARK("m3_dark", "theme_m3_dark", dark = true, glass = false),
    GLASS_LIGHT("glass_light", "theme_glass_light", dark = false, glass = true),
    GLASS_DARK("glass_dark", "theme_glass_dark", dark = true, glass = true);

    companion object {
        fun from(key: String?): AppTheme? = entries.firstOrNull { it.key == key }

        /** 旧版本只有 dark_mode（auto/light/dark），迁移成对应的 Material 主题。 */
        fun legacy(ctx: Context, darkMode: String): AppTheme {
            val dark = when (darkMode) {
                "light" -> false
                "dark" -> true
                else -> (ctx.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
            return if (dark) M3_DARK else M3_LIGHT
        }
    }
}

/**
 * 一套主题的全部颜色。字段保持语义化，避免 UI 直接写死色值。
 */
data class ThemePalette(
    val bg: Int,
    val surface: Int,
    val container: Int,
    val containerHigh: Int,
    val text: Int,
    val dim: Int,
    val accent: Int,
    val onAccent: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val outline: Int,
    val outlineVariant: Int,
    val red: Int,
    val green: Int,
    val amber: Int,
    val glass: Boolean,
    val border: Int,
    val gradientTop: Int,
    val gradientBottom: Int,
    val blobA: Int,
    val blobB: Int,
    val blobC: Int
) {
    /** 玻璃主题下卡片的默认描边（半透明高光）。 */
    fun glassStroke(): Int = if (glass) border else Color.TRANSPARENT
}

object Themes {
    private fun c(hex: String): Int = Color.parseColor(hex)

    private val M3_LIGHT = ThemePalette(
        bg = c("#FEF7FF"), surface = c("#FEF7FF"), container = c("#F3EDF7"),
        containerHigh = c("#ECE6F0"), text = c("#1D1B20"), dim = c("#49454F"),
        accent = c("#6750A4"), onAccent = c("#FFFFFF"),
        secondaryContainer = c("#E8DEF8"), onSecondaryContainer = c("#1D192B"),
        outline = c("#79747E"), outlineVariant = c("#CAC4D0"),
        red = c("#B3261E"), green = c("#146C2E"), amber = c("#8A5100"),
        glass = false, border = Color.TRANSPARENT,
        gradientTop = c("#FEF7FF"), gradientBottom = c("#FEF7FF"),
        blobA = Color.TRANSPARENT, blobB = Color.TRANSPARENT, blobC = Color.TRANSPARENT
    )

    private val M3_DARK = ThemePalette(
        bg = c("#141218"), surface = c("#141218"), container = c("#211F26"),
        containerHigh = c("#2B2930"), text = c("#E6E0E9"), dim = c("#CAC4D0"),
        accent = c("#D0BCFF"), onAccent = c("#381E72"),
        secondaryContainer = c("#4A4458"), onSecondaryContainer = c("#E8DEF8"),
        outline = c("#938F99"), outlineVariant = c("#49454F"),
        red = c("#F2B8B5"), green = c("#6DD58C"), amber = c("#FFB74D"),
        glass = false, border = Color.TRANSPARENT,
        gradientTop = c("#141218"), gradientBottom = c("#141218"),
        blobA = Color.TRANSPARENT, blobB = Color.TRANSPARENT, blobC = Color.TRANSPARENT
    )

    // 玻璃卡片 = 半透明白（浅色）/ 半透明白（深色背景上提亮），描边为白色高光。
    private val GLASS_LIGHT = ThemePalette(
        bg = c("#EEF3FF"), surface = c("#B3FFFFFF"), container = c("#A6FFFFFF"),
        containerHigh = c("#CCFFFFFF"), text = c("#101A2E"), dim = c("#4B5A75"),
        accent = c("#2F6BFF"), onAccent = c("#FFFFFF"),
        secondaryContainer = c("#332F6BFF"), onSecondaryContainer = c("#123A8C"),
        outline = c("#66809FCC"), outlineVariant = c("#4D809FCC"),
        red = c("#C62828"), green = c("#1B7F3B"), amber = c("#8A5100"),
        glass = true, border = c("#66FFFFFF"),
        gradientTop = c("#F2F7FF"), gradientBottom = c("#FBF1FF"),
        blobA = c("#4D5B9BFF"), blobB = c("#3DD9A7F5"), blobC = c("#339E7BFF")
    )

    private val GLASS_DARK = ThemePalette(
        bg = c("#0A0F1C"), surface = c("#1FFFFFFF"), container = c("#1AFFFFFF"),
        containerHigh = c("#2EFFFFFF"), text = c("#F2F5FF"), dim = c("#B9C4DB"),
        accent = c("#7FB0FF"), onAccent = c("#08122A"),
        secondaryContainer = c("#337FB0FF"), onSecondaryContainer = c("#DCE9FF"),
        outline = c("#5CFFFFFF"), outlineVariant = c("#3DFFFFFF"),
        red = c("#FF9A94"), green = c("#79E0A6"), amber = c("#FFC46B"),
        glass = true, border = c("#33FFFFFF"),
        gradientTop = c("#0B1226"), gradientBottom = c("#160F2B"),
        blobA = c("#4D2F63FF"), blobB = c("#3D8B3DFF"), blobC = c("#2E00A6A6")
    )

    fun palette(theme: AppTheme): ThemePalette = when (theme) {
        AppTheme.M3_LIGHT -> M3_LIGHT
        AppTheme.M3_DARK -> M3_DARK
        AppTheme.GLASS_LIGHT -> GLASS_LIGHT
        AppTheme.GLASS_DARK -> GLASS_DARK
    }
}

/**
 * 玻璃主题的背景：线性渐变 + 三个缓慢漂移的径向光斑。
 *
 * 只做静态渐变也能看，但缓慢流动的光斑是“液态”观感的主要来源。
 * 帧率限制在约 25fps，避免低端机整屏重绘带来的耗电。
 */
class GlassBackdropDrawable(
    private val palette: ThemePalette,
    private val animated: Boolean = true
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var base: LinearGradient? = null
    private var phase = 0f
    private var lastFrame = 0L
    private var animator: ValueAnimator? = null

    override fun onBoundsChange(bounds: Rect) {
        base = LinearGradient(
            bounds.left.toFloat(), bounds.top.toFloat(),
            bounds.right.toFloat(), bounds.bottom.toFloat(),
            palette.gradientTop, palette.gradientBottom, Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val lg = base
        if (lg != null) {
            paint.shader = lg
            canvas.drawRect(b, paint)
        }
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val angle = phase * 2f * Math.PI.toFloat()
        blob(canvas, w * (0.22f + 0.10f * sin(angle)), h * (0.22f + 0.06f * cos(angle)), w * 0.75f, palette.blobA)
        blob(canvas, w * (0.82f + 0.08f * cos(angle * 0.8f)), h * (0.42f + 0.08f * sin(angle * 0.8f)), w * 0.65f, palette.blobB)
        blob(canvas, w * (0.45f + 0.12f * sin(angle * 1.3f + 1.2f)), h * (0.86f + 0.05f * cos(angle)), w * 0.8f, palette.blobC)
        paint.shader = null
    }

    private fun blob(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        if (radius <= 0f || Color.alpha(color) == 0) return
        paint.shader = RadialGradient(cx, cy, radius, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun getOpacity(): Int = PixelFormat.OPAQUE

    fun start() {
        if (!animated || animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 18_000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                val now = SystemClock.uptimeMillis()
                if (now - lastFrame >= 40L) {
                    lastFrame = now
                    invalidateSelf()
                }
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
    }
}
