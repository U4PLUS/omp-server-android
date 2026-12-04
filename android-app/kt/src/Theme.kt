package com.openmp.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewParent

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

    private val GLASS_LIGHT = ThemePalette(
        bg = c("#EEF3FF"), surface = c("#B8FFFFFF"), container = c("#B8FFFFFF"),
        containerHigh = c("#D9FFFFFF"), text = c("#101A2E"), dim = c("#42536F"),
        accent = c("#2F6BFF"), onAccent = c("#FFFFFF"),
        secondaryContainer = c("#3D2F6BFF"), onSecondaryContainer = c("#123A8C"),
        outline = c("#66809FCC"), outlineVariant = c("#4D809FCC"),
        red = c("#C62828"), green = c("#1B7F3B"), amber = c("#8A5100"),
        glass = true, border = c("#80FFFFFF"),
        gradientTop = c("#F4F8FF"), gradientBottom = c("#FBF0FF"),
        blobA = c("#665B9BFF"), blobB = c("#4DD9A7F5"), blobC = c("#3D9E7BFF")
    )

    private val GLASS_DARK = ThemePalette(
        bg = c("#070B16"), surface = c("#29FFFFFF"), container = c("#29FFFFFF"),
        containerHigh = c("#3DFFFFFF"), text = c("#F2F5FF"), dim = c("#BCC8DF"),
        accent = c("#7FB0FF"), onAccent = c("#08122A"),
        secondaryContainer = c("#3D7FB0FF"), onSecondaryContainer = c("#DCE9FF"),
        outline = c("#5CFFFFFF"), outlineVariant = c("#3DFFFFFF"),
        red = c("#FF9A94"), green = c("#79E0A6"), amber = c("#FFC46B"),
        glass = true, border = c("#59FFFFFF"),
        gradientTop = c("#090F20"), gradientBottom = c("#1A1033"),
        blobA = c("#66305EFF"), blobB = c("#524D6BFF"), blobC = c("#3D00B3B3")
    )

    fun palette(theme: AppTheme): ThemePalette = when (theme) {
        AppTheme.M3_LIGHT -> M3_LIGHT
        AppTheme.M3_DARK -> M3_DARK
        AppTheme.GLASS_LIGHT -> GLASS_LIGHT
        AppTheme.GLASS_DARK -> GLASS_DARK
    }
}

/**
 * 玻璃主题共用的 AGSL 场景代码。
 *
 * 背景与卡片引用同一段函数，卡片才能精确采样“自己下面那一片背景”，
 * 折射出来的图案与背景完全对齐，而不是各画各的。
 */
internal object GlassShader {
    const val SCENE: String = """
uniform float2 uSize;
uniform float uTime;
uniform float4 uTop;
uniform float4 uBottom;
uniform float4 uBlobA;
uniform float4 uBlobB;
uniform float4 uBlobC;

float3 liquidScene(float2 p) {
    float2 sz = max(uSize, float2(1.0, 1.0));
    float2 uv = p / sz;
    float3 col = mix(uTop.rgb, uBottom.rgb, smoothstep(0.0, 1.0, uv.y));
    float t = uTime;
    float2 c1 = sz * float2(0.20 + 0.10 * sin(t * 0.21), 0.24 + 0.08 * cos(t * 0.17));
    float2 c2 = sz * float2(0.82 + 0.08 * cos(t * 0.15), 0.44 + 0.10 * sin(t * 0.19));
    float2 c3 = sz * float2(0.46 + 0.12 * sin(t * 0.13 + 2.0), 0.88 + 0.06 * cos(t * 0.23));
    col += uBlobA.rgb * (uBlobA.a * (1.0 - smoothstep(0.0, sz.x * 0.75, length(p - c1))));
    col += uBlobB.rgb * (uBlobB.a * (1.0 - smoothstep(0.0, sz.x * 0.65, length(p - c2))));
    col += uBlobC.rgb * (uBlobC.a * (1.0 - smoothstep(0.0, sz.x * 0.80, length(p - c3))));

    float w = sin(p.x * 0.011 + t * 0.32 + sin(p.y * 0.009 - t * 0.24) * 1.8)
            + sin(p.y * 0.014 - t * 0.27 + sin(p.x * 0.008 + t * 0.30) * 1.6);
    float caustic = pow(max(0.0, 0.5 + 0.22 * w), 7.0);
    col += float3(0.10, 0.12, 0.17) * caustic * uTop.a;
    return col;
}
"""

    private const val BACKDROP_MAIN = """
half4 main(float2 fragCoord) {
    float3 c = liquidScene(fragCoord);
    return half4(c.x, c.y, c.z, 1.0);
}
"""

    private const val PANEL_MAIN = """
uniform float2 uOrigin;
uniform float2 uPanel;
uniform float uRadius;
uniform float uRim;
uniform float uRefract;
uniform float uBlur;
uniform float4 uTint;
uniform float3 uEdge;

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r, r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0, 0.0))) - r;
}

half4 main(float2 fragCoord) {
    float2 hs = max(uPanel * 0.5, float2(1.0, 1.0));
    float2 inner = max(hs - float2(1.0, 1.0), float2(0.0, 0.0));
    float2 p = fragCoord - hs;
    float sd = sdRoundBox(p, inner, uRadius);
    if (sd > 1.5) {
        return half4(0.0, 0.0, 0.0, 0.0);
    }

    float e = 1.0;
    float dx = sdRoundBox(p + float2(e, 0.0), inner, uRadius) - sdRoundBox(p - float2(e, 0.0), inner, uRadius);
    float dy = sdRoundBox(p + float2(0.0, e), inner, uRadius) - sdRoundBox(p - float2(0.0, e), inner, uRadius);
    float2 n = normalize(float2(dx, dy) + float2(0.0001, 0.0001));

    float depth = max(0.0, -sd);
    float rim = 1.0 - smoothstep(0.0, uRim, depth);
    float2 baseP = uOrigin + fragCoord;
    float2 off = n * (uRefract * rim);

    // 磨砂：五个采样点，卡片越大越柔
    float3 c = liquidScene(baseP + off) * 0.40;
    c += liquidScene(baseP + off + float2(uBlur, 0.0)) * 0.15;
    c += liquidScene(baseP + off - float2(uBlur, 0.0)) * 0.15;
    c += liquidScene(baseP + off + float2(0.0, uBlur)) * 0.15;
    c += liquidScene(baseP + off - float2(0.0, uBlur)) * 0.15;

    c = mix(c, uTint.rgb, uTint.a);

    // 朝向光源的边会亮起来，形成真实玻璃的高光边
    float spec = pow(max(0.0, dot(n, normalize(float2(-0.55, -0.83)))), 2.5) * rim;
    c += uEdge * spec * 0.55;

    // 一道很淡的斜向反光
    float2 q = fragCoord / hs;
    float sheen = pow(max(0.0, 1.0 - abs(q.x + q.y * 0.7 - 0.9)), 16.0);
    c += float3(0.09, 0.10, 0.13) * sheen;

    return half4(c.x, c.y, c.z, 1.0);
}
"""

    fun backdropProgram(): String = SCENE + BACKDROP_MAIN

    fun panelProgram(): String = SCENE + PANEL_MAIN

    fun available(): Boolean = Build.VERSION.SDK_INT >= 33

    private var probeResult: Boolean? = null

    /** 编译一次真实卡片着色器：设置页据此显示本机是否真的走 AGSL。 */
    fun probe(): Boolean {
        probeResult?.let { return it }
        val ok = try {
            if (available()) { RuntimeShader(panelProgram()); true } else false
        } catch (t: Throwable) {
            false
        }
        probeResult = ok
        return ok
    }

    fun shader(program: String): Shader? = try {
        if (available()) RuntimeShader(program) else null
    } catch (t: Throwable) {
        null
    }
}

private fun colorR(c: Int): Float = Color.red(c) / 255f
private fun colorG(c: Int): Float = Color.green(c) / 255f
private fun colorB(c: Int): Float = Color.blue(c) / 255f
private fun colorA(c: Int): Float = Color.alpha(c) / 255f

/** 玻璃场景的公共 uniform：尺寸、时间、底色与三个光斑。 */
private fun Shader.setSceneUniforms(palette: ThemePalette, w: Int, h: Int, t: Float) {
    val rs = this as RuntimeShader
    rs.setFloatUniform("uSize", w.toFloat(), h.toFloat())
    rs.setFloatUniform("uTime", t)
    rs.setFloatUniform("uTop", colorR(palette.gradientTop), colorG(palette.gradientTop), colorB(palette.gradientTop), colorA(palette.gradientTop))
    rs.setFloatUniform("uBottom", colorR(palette.gradientBottom), colorG(palette.gradientBottom), colorB(palette.gradientBottom), colorA(palette.gradientBottom))
    rs.setFloatUniform("uBlobA", colorR(palette.blobA), colorG(palette.blobA), colorB(palette.blobA), colorA(palette.blobA))
    rs.setFloatUniform("uBlobB", colorR(palette.blobB), colorG(palette.blobB), colorB(palette.blobB), colorA(palette.blobB))
    rs.setFloatUniform("uBlobC", colorR(palette.blobC), colorG(palette.blobC), colorB(palette.blobC), colorA(palette.blobC))
}

/** 玻璃主题的整屏背景。API 33+ 用 AGSL，低版本退回 Canvas 渐变。 */
class GlassBackdropDrawable(private val palette: ThemePalette) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shader = GlassShader.shader(GlassShader.backdropProgram())
    private var legacyGradient: LinearGradient? = null
    private val legacyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var legacyBlobPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(bounds: Rect) {
        if (shader == null) {
            legacyGradient = LinearGradient(
                bounds.left.toFloat(), bounds.top.toFloat(),
                bounds.right.toFloat(), bounds.bottom.toFloat(),
                palette.gradientTop, palette.gradientBottom, Shader.TileMode.CLAMP
            )
        }
    }

    private fun timeSeconds(): Float = SystemClock.uptimeMillis() / 1000f

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val sh = shader
        if (sh != null) {
            sh.setSceneUniforms(palette, b.width(), b.height(), timeSeconds())
            paint.shader = sh
            canvas.drawRect(b, paint)
            return
        }
        // 兜底：静态渐变 + 缓慢漂移的径向光斑（CPU 绘制）
        legacyGradient?.let {
            legacyPaint.shader = it
            canvas.drawRect(b, legacyPaint)
        }
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val t = timeSeconds()
        legacyBlob(canvas, w * (0.22f + 0.10f * kotlin.math.sin(t * 0.21f)),
            h * (0.24f + 0.08f * kotlin.math.cos(t * 0.17f)), w * 0.75f, palette.blobA)
        legacyBlob(canvas, w * (0.82f + 0.08f * kotlin.math.cos(t * 0.15f)),
            h * (0.44f + 0.10f * kotlin.math.sin(t * 0.19f)), w * 0.65f, palette.blobB)
        legacyBlob(canvas, w * (0.46f + 0.12f * kotlin.math.sin(t * 0.13f + 2f)),
            h * (0.88f + 0.06f * kotlin.math.cos(t * 0.23f)), w * 0.80f, palette.blobC)
    }

    private fun legacyBlob(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        if (radius <= 0f || Color.alpha(color) == 0) return
        legacyBlobPaint.shader = RadialGradient(cx, cy, radius, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, legacyBlobPaint)
        legacyBlobPaint.shader = null
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        legacyPaint.alpha = alpha
        legacyBlobPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        legacyPaint.colorFilter = colorFilter
        legacyBlobPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("固定不透明背景")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * 玻璃面板的统一契约。
 *
 * API 33+ 每个卡片用 [GlassPanelDrawable] 单独着色；低版本由 GLES 离屏整体烘焙，
 * 卡片自身只保留 [GlassCardDrawable]（仅弹窗等非主界面需要绘制）。
 */
interface GlassPane {
    val view: View
    val radiusDp: Int
    fun tintNow(): Int
    fun edgeNow(): Int
    fun updateTint(tint: Int, edge: Int = -1)
}

/**
 * 玻璃卡片背景。
 *
 * 采样 [GlassBackdropDrawable] 使用的同一个 AGSL 场景，按圆角矩形到边缘的距离
 * 计算法线，产生边缘折射；再叠加多采样磨砂、朝向光源的高光边和斜向反光。
 * 卡片之间的图案与背景严格对齐，看起来才是“一块玻璃盖在背景上”。
 */
class GlassPanelDrawable(
    override val view: View,
    private val root: View,
    override val radiusDp: Int,
    tint: Int,
    private val palette: ThemePalette
) : Drawable(), GlassPane {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shader = GlassShader.shader(GlassShader.panelProgram())
    private val path = Path()
    private val loc = IntArray(2)
    private val rootLoc = IntArray(2)
    private val density = view.resources.displayMetrics.density
    private var tintColor = tint
    private var edgeColor = palette.border
    private val fallback = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * density
        setColor(tintColor)
        setStroke(kotlin.math.ceil(density).toInt().coerceAtLeast(1), palette.glassStroke())
    }
    private var lastW = -1
    private var lastH = -1

    override fun tintNow(): Int = tintColor

    override fun edgeNow(): Int = edgeColor

    override fun updateTint(tint: Int, edge: Int) {
        tintColor = tint
        if (edge != -1) edgeColor = edge
        fallback.setColor(tintColor)
        fallback.setStroke(kotlin.math.ceil(density).toInt().coerceAtLeast(1), edgeColor)
        invalidateSelf()
    }

    private fun timeSeconds(): Float = SystemClock.uptimeMillis() / 1000f

    override fun draw(canvas: Canvas) {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val sh = shader
        if (sh !is RuntimeShader) {
            fallback.setBounds(0, 0, w, h)
            fallback.draw(canvas)
            return
        }

        view.getLocationOnScreen(loc)
        root.getLocationOnScreen(rootLoc)
        val ox = (loc[0] - rootLoc[0]).toFloat()
        val oy = (loc[1] - rootLoc[1]).toFloat()
        val radiusPx = radiusDp * density

        sh.setSceneUniforms(palette, root.width, root.height, timeSeconds())
        sh.setFloatUniform("uOrigin", ox, oy)
        sh.setFloatUniform("uPanel", w.toFloat(), h.toFloat())
        sh.setFloatUniform("uRadius", radiusPx)
        sh.setFloatUniform("uRim", (14f * density).coerceAtLeast(12f))
        sh.setFloatUniform("uRefract", 7f * density)
        sh.setFloatUniform("uBlur", 6f * density)
        sh.setFloatUniform("uTint", colorR(tintColor), colorG(tintColor), colorB(tintColor), colorA(tintColor))
        sh.setFloatUniform("uEdge", colorR(edgeColor), colorG(edgeColor), colorB(edgeColor))

        if (w != lastW || h != lastH) {
            path.reset()
            path.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radiusPx, radiusPx, Path.Direction.CW)
            lastW = w
            lastH = h
        }
        paint.shader = sh
        canvas.save()
        canvas.clipPath(path)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("半透明背景")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 低版本（GLES 离屏烘焙）时的玻璃卡片。
 *
 * 主界面里的卡片由 [GlassGlRenderer] 整帧烘焙，这里不再重复绘制，只把背景留空；
 * 弹窗、对话框等位于独立窗口的卡片拿不到主界面烘焙，需要自己画一层半透明玻璃。
 */
class GlassCardDrawable(
    override val view: View,
    private val root: View,
    override val radiusDp: Int,
    tint: Int,
    private val palette: ThemePalette
) : Drawable(), GlassPane {

    private val density = view.resources.displayMetrics.density
    private var tintColor = tint
    private var edgeColor = palette.border
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var lastW = -1
    private var lastH = -1

    override fun tintNow(): Int = tintColor

    override fun edgeNow(): Int = edgeColor

    override fun updateTint(tint: Int, edge: Int) {
        tintColor = tint
        if (edge != -1) edgeColor = edge
        invalidateSelf()
    }

    private fun insideMainRoot(): Boolean {
        var p: ViewParent? = view.parent
        while (p != null) {
            if (p === root) return true
            p = p.parent
        }
        return false
    }

    override fun draw(canvas: Canvas) {
        if (insideMainRoot()) return
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val r = radiusDp * density
        if (w != lastW || h != lastH) {
            path.reset()
            path.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW)
            lastW = w
            lastH = h
        }
        canvas.save()
        canvas.clipPath(path)
        paint.style = Paint.Style.FILL
        paint.color = tintColor
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        val stroke = kotlin.math.ceil(density).coerceAtLeast(1f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = edgeColor
        val i = stroke / 2f
        canvas.drawRoundRect(i, i, w - i, h - i, r - i, r - i, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("半透明背景")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
