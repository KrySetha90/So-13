package com.fpslayer.overlay

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Sits between the screen capture (VirtualDisplay) and the MediaRecorder surface.
 *  - every new frame the screen produces is counted -> real FPS for the overlay ("Record + FPS layer")
 *  - the output is re-drawn at a fixed rate, so the video really has the 30/60/120 fps you picked,
 *    no matter what rate the screen / app produces.
 */
class GlRecorder(
    private val encoderSurface: Surface,
    private val w: Int, private val h: Int, private val fps: Int
) {
    private val thread = HandlerThread("GlRecorder").apply { start() }
    private val handler = Handler(thread.looper)

    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var tex = 0
    private var prog = 0
    private var aPos = 0
    private var aTex = 0
    private var uTex = 0
    private lateinit var st: SurfaceTexture
    private lateinit var input: Surface
    private val mtx = FloatArray(16)
    private val posBuf = fb(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texBuf = fb(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

    @Volatile private var newFrame = false
    @Volatile private var running = false
    private var hasFrame = false
    private var nextNs = 0L

    /** Creates the GL objects and returns the Surface the VirtualDisplay must draw into. */
    fun prepare(): Surface {
        val latch = CountDownLatch(1)
        var err: Throwable? = null
        handler.post {
            try { initGl() } catch (t: Throwable) { err = t } finally { latch.countDown() }
        }
        latch.await()
        err?.let { throw RuntimeException("GL init failed: ${it.message}") }
        return input
    }

    fun startLoop() {
        running = true
        nextNs = System.nanoTime()
        handler.post(tick)
    }

    fun release() {
        running = false
        handler.removeCallbacksAndMessages(null)
        val latch = CountDownLatch(1)
        handler.post { try { releaseGl() } catch (_: Throwable) { }; latch.countDown() }
        latch.await(2, TimeUnit.SECONDS)
        thread.quitSafely()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (newFrame) {
                newFrame = false
                try { st.updateTexImage(); st.getTransformMatrix(mtx); hasFrame = true } catch (_: Exception) { }
            }
            if (hasFrame) draw()
            val period = 1_000_000_000L / fps
            nextNs += period
            val now = System.nanoTime()
            if (nextNs < now - 100_000_000L) nextNs = now
            handler.postDelayed(this, maxOf(0L, (nextNs - now) / 1_000_000L))
        }
    }

    private fun draw() {
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniformMatrix4fv(uTex, 1, false, mtx, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(dpy, surf, System.nanoTime())
        EGL14.eglSwapBuffers(dpy, surf)
    }

    private fun initGl() {
        Matrix.setIdentityM(mtx, 0)
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) throw RuntimeException("eglInitialize")
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
            EGL14.EGL_NONE
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0)
        if (n[0] == 0) throw RuntimeException("no EGL config")
        ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surf = EGL14.eglCreateWindowSurface(dpy, cfgs[0], encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw RuntimeException("eglMakeCurrent")

        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        st = SurfaceTexture(tex)
        st.setDefaultBufferSize(w, h)
        st.setOnFrameAvailableListener({
            newFrame = true
            FpsEngine.frames.incrementAndGet()
        }, handler)
        input = Surface(st)

        val vs = "attribute vec4 aPos; attribute vec2 aTex; uniform mat4 uTex; varying vec2 vTex;" +
            "void main(){ gl_Position = aPos; vTex = (uTex * vec4(aTex, 0.0, 1.0)).xy; }"
        val fs = "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 vTex; uniform samplerExternalOES sTex;" +
            "void main(){ gl_FragColor = texture2D(sTex, vTex); }"
        prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(prog, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(prog)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException(GLES20.glGetProgramInfoLog(prog))
        aPos = GLES20.glGetAttribLocation(prog, "aPos")
        aTex = GLES20.glGetAttribLocation(prog, "aTex")
        uTex = GLES20.glGetUniformLocation(prog, "uTex")
    }

    private fun releaseGl() {
        if (dpy != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
            EGL14.eglTerminate(dpy)
        }
        dpy = EGL14.EGL_NO_DISPLAY; ctx = EGL14.EGL_NO_CONTEXT; surf = EGL14.EGL_NO_SURFACE
        try { input.release() } catch (_: Exception) { }
        try { st.release() } catch (_: Exception) { }
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val st = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, st, 0)
        if (st[0] == 0) throw RuntimeException(GLES20.glGetShaderInfoLog(s))
        return s
    }

    private fun fb(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }
}
