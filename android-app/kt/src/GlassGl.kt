package com.openmp.app

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.SystemClock
import android.view.View
import android.view.ViewParent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 低版本（API < 33，没有 RuntimeShader）上的真实玻璃。
 *
 * 思路：普通 View 无法挂自定义着色器，于是用 GLES2 离屏渲染一整帧——
 * 先画全局渐变 + 光斑场景，再把每张卡片的矩形用圆角 SDF + 法线偏移的折射
 * 画一遍（图案从同一个场景函数采样，所以卡片与背景严丝合缝）。
 * 渲染结果读回 Bitmap，作为根布局的背景；卡片自身背景透明，文字仍由普通
 * View 绘制在上层。
 *
 * 分辨率取根视图的一半，约 10fps 重绘，避免低端机过热。
 */
class GlassGlRenderer private constructor() {

    companion object {
        /** 创建失败（无 EGL / 显存不足 / shader 编译失败）时返回 null，界面回退普通玻璃。 */
        fun create(): GlassGlRenderer? {
            val r = GlassGlRenderer()
            return if (r.init()) r else null
        }

        private const val VERTEX = """
attribute vec2 aPos;
uniform vec2 uSize;
uniform vec2 uOrigin;
uniform vec2 uPanel;
varying vec2 vScreen;
varying vec2 vLocal;
void main() {
    vLocal = aPos * uPanel;
    vScreen = uOrigin + vLocal;
    // 故意上下翻转：readPixels 从帧缓冲左下角开始，翻转后读回正好是正向 Bitmap
    vec2 ndc = vec2(vScreen.x / uSize.x * 2.0 - 1.0, vScreen.y / uSize.y * 2.0 - 1.0);
    gl_Position = vec4(ndc, 0.0, 1.0);
}
"""

        private const val SCENE_FN = """
vec3 liquidScene(vec2 p) {
    vec2 sz = max(uSize, vec2(1.0, 1.0));
    vec2 uv = p / sz;
    vec3 col = mix(uTop.rgb, uBottom.rgb, smoothstep(0.0, 1.0, uv.y));
    float t = uTime;
    vec2 c1 = sz * vec2(0.20 + 0.10 * sin(t * 0.21), 0.24 + 0.08 * cos(t * 0.17));
    vec2 c2 = sz * vec2(0.82 + 0.08 * cos(t * 0.15), 0.44 + 0.10 * sin(t * 0.19));
    vec2 c3 = sz * vec2(0.46 + 0.12 * sin(t * 0.13 + 2.0), 0.88 + 0.06 * cos(t * 0.23));
    col += uBlobA.rgb * (uBlobA.a * (1.0 - smoothstep(0.0, sz.x * 0.75, length(p - c1))));
    col += uBlobB.rgb * (uBlobB.a * (1.0 - smoothstep(0.0, sz.x * 0.65, length(p - c2))));
    col += uBlobC.rgb * (uBlobC.a * (1.0 - smoothstep(0.0, sz.x * 0.80, length(p - c3))));
    float w = sin(p.x * 0.011 + t * 0.32 + sin(p.y * 0.009 - t * 0.24) * 1.8)
            + sin(p.y * 0.014 - t * 0.27 + sin(p.x * 0.008 + t * 0.30) * 1.6);
    float caustic = pow(max(0.0, 0.5 + 0.22 * w), 7.0);
    col += vec3(0.10, 0.12, 0.17) * caustic * uTop.a;
    return col;
}
"""

        private const val SCENE_FRAG = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform vec2 uSize;
uniform float uTime;
uniform vec4 uTop;
uniform vec4 uBottom;
uniform vec4 uBlobA;
uniform vec4 uBlobB;
uniform vec4 uBlobC;
varying vec2 vScreen;
""" + SCENE_FN + """
void main() {
    gl_FragColor = vec4(liquidScene(vScreen), 1.0);
}
"""

        private const val PANEL_FRAG = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform vec2 uSize;
uniform float uTime;
uniform vec4 uTop;
uniform vec4 uBottom;
uniform vec4 uBlobA;
uniform vec4 uBlobB;
uniform vec4 uBlobC;
uniform vec2 uOrigin;
uniform vec2 uPanel;
uniform vec4 uParams; // x=圆角 y=边缘宽度 z=折射强度 w=磨砂半径
uniform vec4 uTint;
uniform vec3 uEdge;
varying vec2 vScreen;
varying vec2 vLocal;

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r, r);
    return min(max(q.x, q.y), 0.0) + length(max(q, vec2(0.0, 0.0))) - r;
}
""" + SCENE_FN + """
void main() {
    vec2 hs = max(uPanel * 0.5, vec2(1.0, 1.0));
    vec2 inner = max(hs - vec2(1.0, 1.0), vec2(0.0, 0.0));
    vec2 p = vLocal - hs;
    float sd = sdRoundBox(p, inner, uParams.x);
    if (sd > 1.0) discard;

    float e = 1.0;
    float dx = sdRoundBox(p + vec2(e, 0.0), inner, uParams.x) - sdRoundBox(p - vec2(e, 0.0), inner, uParams.x);
    float dy = sdRoundBox(p + vec2(0.0, e), inner, uParams.x) - sdRoundBox(p - vec2(0.0, e), inner, uParams.x);
    vec2 n = normalize(vec2(dx, dy) + vec2(0.0001, 0.0001));

    float depth = max(0.0, -sd);
    float rim = 1.0 - smoothstep(0.0, uParams.y, depth);
    vec2 baseP = uOrigin + vLocal;
    vec2 off = n * (uParams.z * rim);

    vec3 c = liquidScene(baseP + off) * 0.40;
    c += liquidScene(baseP + off + vec2(uParams.w, 0.0)) * 0.15;
    c += liquidScene(baseP + off - vec2(uParams.w, 0.0)) * 0.15;
    c += liquidScene(baseP + off + vec2(0.0, uParams.w)) * 0.15;
    c += liquidScene(baseP + off - vec2(0.0, uParams.w)) * 0.15;

    c = mix(c, uTint.rgb, uTint.a);

    float spec = pow(max(0.0, dot(n, normalize(vec2(-0.55, -0.83)))), 2.5) * rim;
    c += uEdge * spec * 0.55;

    vec2 q = vLocal / hs;
    float sheen = pow(max(0.0, 1.0 - abs(q.x + q.y * 0.7 - 0.9)), 16.0);
    c += vec3(0.09, 0.10, 0.13) * sheen;

    // 半分辨率下边缘会锯齿，用 SDF 距离做 1px 抗锯齿
    float alpha = 1.0 - smoothstep(-1.0, 1.0, sd);
    gl_FragColor = vec4(c, alpha);
}
"""
    }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var ready = false

    private var fbo = 0
    private var colorTex = 0
    private var viewW = 0
    private var viewH = 0
    private var sceneProg = 0
    private var panelProg = 0
    private var pixels: ByteBuffer? = null
    private var failed = false

    private val quad: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
            position(0)
        }

    private fun init(): Boolean {
        if (failed) return false
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return fail()
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) return fail()

            val cfgAttrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, cfgs, 0, 1, num, 0) || num[0] <= 0) {
                return fail()
            }
            val cfg = cfgs[0] ?: return fail()

            val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, cfg, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return fail()

            val surfAttrs = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
            )
            eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, cfg, surfAttrs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return fail()
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return fail()

            sceneProg = buildProgram(VERTEX, SCENE_FRAG)
            panelProg = buildProgram(VERTEX, PANEL_FRAG)
            if (sceneProg == 0 || panelProg == 0) return fail()
            ready = true
            return true
        } catch (t: Throwable) {
            android.util.Log.w("omp-glass", "GLES 玻璃初始化失败，回退普通玻璃", t)
            return fail()
        }
    }

    private fun fail(): Boolean {
        failed = true
        ready = false
        return false
    }

    private fun compile(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        if (sh == 0) return 0
        GLES20.glShaderSource(sh, src)
        GLES20.glCompileShader(sh)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            android.util.Log.w("omp-glass", "shader 编译失败: " + GLES20.glGetShaderInfoLog(sh))
            GLES20.glDeleteShader(sh)
            return 0
        }
        return sh
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        if (v == 0) return 0
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        if (f == 0) {
            GLES20.glDeleteShader(v)
            return 0
        }
        val p = GLES20.glCreateProgram()
        if (p == 0) return 0
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            android.util.Log.w("omp-glass", "program 链接失败: " + GLES20.glGetProgramInfoLog(p))
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun ensureSize(w: Int, h: Int): Boolean {
        if (w == viewW && h == viewH && fbo != 0) return true
        if (fbo == 0) {
            val ids = IntArray(2)
            GLES20.glGenFramebuffers(1, ids, 0)
            fbo = ids[0]
            GLES20.glGenTextures(1, ids, 1)
            colorTex = ids[1]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, colorTex)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, colorTex, 0
        )
        val st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            android.util.Log.w("omp-glass", "FBO 不完整: $st")
            fbo = 0
            return false
        }
        viewW = w
        viewH = h
        pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        return true
    }

    /** 供每帧调用；返回的 Bitmap 会被复用，不要保存引用之外的修改。 */
    fun render(root: View, panes: List<GlassPane>, palette: ThemePalette, time: Float): Bitmap? {
        if (!ready) return null
        val rw = root.width
        val rh = root.height
        if (rw <= 0 || rh <= 0) return null
        val w = (rw / 2).coerceAtLeast(1)
        val h = (rh / 2).coerceAtLeast(1)
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return null
        if (!ensureSize(w, h)) return null

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        drawQuad(sceneProg, palette, rw, rh, time, 0f, 0f, rw.toFloat(), rh.toFloat())

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val loc = IntArray(2)
        val rootLoc = IntArray(2)
        root.getLocationOnScreen(rootLoc)
        for (pane in panes) {
            val v = pane.view
            if (!v.isAttachedToWindow || v.width <= 0 || v.height <= 0) continue
            if (!insideRoot(v, root)) continue
            v.getLocationOnScreen(loc)
            val ox = (loc[0] - rootLoc[0]).toFloat()
            val oy = (loc[1] - rootLoc[1]).toFloat()
            drawPanel(
                palette, rw, rh, time,
                ox, oy, v.width.toFloat(), v.height.toFloat(),
                pane.radiusDp * v.resources.displayMetrics.density,
                pane.tintNow(), pane.edgeNow()
            )
        }

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glFinish()
        val buf = pixels ?: return null
        buf.rewind()
        GLES20.glReadPixels(
            0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf
        )
        buf.rewind()
        // 每帧新建 Bitmap：复用同一个对象时 HWUI 会按 generationId 复用旧纹理，
        // 直接写 native 像素不会让它失效，画面会冻在第一帧。
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    private fun insideRoot(v: View, root: View): Boolean {
        var p: ViewParent? = v.parent
        while (p != null) {
            if (p === root) return true
            p = p.parent
        }
        return false
    }

    private fun drawQuad(
        prog: Int,
        palette: ThemePalette,
        rw: Int,
        rh: Int,
        time: Float,
        ox: Float,
        oy: Float,
        pw: Float,
        ph: Float
    ) {
        GLES20.glUseProgram(prog)
        setCommon(prog, palette, rw, rh, time)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uOrigin"), ox, oy)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uPanel"), pw, ph)
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        if (aPos >= 0) {
            quad.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (aPos >= 0) GLES20.glDisableVertexAttribArray(aPos)
    }

    private fun drawPanel(
        palette: ThemePalette,
        rw: Int,
        rh: Int,
        time: Float,
        ox: Float,
        oy: Float,
        pw: Float,
        ph: Float,
        radiusPx: Float,
        tint: Int,
        edge: Int
    ) {
        GLES20.glUseProgram(panelProg)
        setCommon(panelProg, palette, rw, rh, time)
        val density = rootDensity
        GLES20.glUniform2f(GLES20.glGetUniformLocation(panelProg, "uOrigin"), ox, oy)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(panelProg, "uPanel"), pw, ph)
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(panelProg, "uParams"),
            radiusPx,
            (14f * density).coerceAtLeast(12f),
            7f * density,
            6f * density
        )
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(panelProg, "uTint"),
            r(tint), g(tint), b(tint), a(tint)
        )
        GLES20.glUniform3f(
            GLES20.glGetUniformLocation(panelProg, "uEdge"),
            r(edge), g(edge), b(edge)
        )
        val aPos = GLES20.glGetAttribLocation(panelProg, "aPos")
        if (aPos >= 0) {
            quad.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (aPos >= 0) GLES20.glDisableVertexAttribArray(aPos)
    }

    private var rootDensity = 3f

    fun setDensity(d: Float) {
        if (d > 0f) rootDensity = d
    }

    private fun setCommon(prog: Int, palette: ThemePalette, rw: Int, rh: Int, time: Float) {
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uSize"), rw.toFloat(), rh.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uTime"), time)
        setColor(prog, "uTop", palette.gradientTop)
        setColor(prog, "uBottom", palette.gradientBottom)
        setColor(prog, "uBlobA", palette.blobA)
        setColor(prog, "uBlobB", palette.blobB)
        setColor(prog, "uBlobC", palette.blobC)
    }

    private fun setColor(prog: Int, name: String, c: Int) {
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(prog, name),
            r(c), g(c), b(c), a(c)
        )
    }

    private fun r(c: Int): Float = Color.red(c) / 255f
    private fun g(c: Int): Float = Color.green(c) / 255f
    private fun b(c: Int): Float = Color.blue(c) / 255f
    private fun a(c: Int): Float = Color.alpha(c) / 255f

    /** 动画时间，按一小时取模避免长时间运行后精度下降。 */
    fun timeSeconds(): Float = (SystemClock.uptimeMillis() % 3_600_000L) / 1000f

    fun release() {
        ready = false
        try {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                )
                if (fbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
                if (colorTex != 0) GLES20.glDeleteTextures(1, intArrayOf(colorTex), 0)
                if (sceneProg != 0) GLES20.glDeleteProgram(sceneProg)
                if (panelProg != 0) GLES20.glDeleteProgram(panelProg)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
        } catch (t: Throwable) {
            // 释放失败不影响退出
        }
        fbo = 0
        colorTex = 0
        sceneProg = 0
        panelProg = 0
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        pixels = null
    }
}
