package com.wimwave

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import com.wimwave.audio.SampleFeed
import com.wimwave.dsp.FrameSource
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Draws one picture per refresh, keeping count of any it missed so the signal stays in step. */
class LineRenderer(
    surface: Surface, private val width: Int, private val height: Int, private val refresh: Double,
    private val frames: FrameSource, private val feed: SampleFeed,
    /** Called on the drawing thread when a message or file runs out. */
    private val onProgramEnd: () -> Unit,
    private val onProblem: (String) -> Unit,
) : Choreographer.FrameCallback {
    private val thread = HandlerThread("lines", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var display: EGLDisplay
    private lateinit var context: EGLContext
    private lateinit var target: EGLSurface
    private val levels = ByteArray(height)
    private var layout = 0
    private val upload = ByteBuffer.allocateDirect(height)
    private val period = 1e9 / refresh
    private var last = 0L
    private var first = 0L
    @Volatile private var refreshes = 0L
    @Volatile private var drawn = 0L
    @Volatile private var span = 0L
    @Volatile private var running = true

    /** The display's real refresh rate, from its own timestamps, once there is enough to go on. */
    val measuredRefresh: Double? get() = if (refreshes > 300) refreshes * 1e9 / span else null
    /** True when the display is stuck at a lower refresh rate than asked for. */
    val slow: Boolean get() = drawn > 200 && refreshes > 1.7 * drawn

    init {
        handler.post {
            try { setUp(surface); Choreographer.getInstance().postFrameCallback(this) }
            catch (e: Exception) { running = false; onProblem("The screen couldn't start sending: ${e.message}") }
        }
    }

    private fun setUp(surface: Surface) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "no EGL" }
        val cfg = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_NONE), 0, cfg, 0, 1, n, 0)
        check(n[0] > 0) { "no matching display format" }
        context = EGL14.eglCreateContext(display, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        target = EGL14.eglCreateWindowSurface(display, cfg[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, target, target, context)) { "no drawing surface" }

        val p = GLES30.glCreateProgram()
        for ((type, text) in listOf(GLES30.GL_VERTEX_SHADER to VERTEX, GLES30.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, text)
            GLES30.glCompileShader(s)
            GLES30.glAttachShader(p, s)
        }
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] == GLES30.GL_TRUE) { GLES30.glGetProgramInfoLog(p) }
        GLES30.glUseProgram(p)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(p, "height"), height)
        layout = GLES30.glGetUniformLocation(p, "layoutKind")
        GLES30.glUniform1i(GLES30.glGetUniformLocation(p, "middle"), width / 2)
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_R8, 1, height)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun doFrame(time: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        val steps = if (last == 0L) 1 else ((time - last) / period).roundToInt()
        if (steps < 1) return
        if (first == 0L) first = time else { span = time - first; refreshes += steps }
        last = time
        drawn++
        repeat(steps.coerceAtMost(12)) { frames.render(levels) { feed.next() } }
        upload.clear()
        upload.put(levels).flip()
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 1, height, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, upload)
        GLES30.glUniform1i(layout, frames.layout.ordinal)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        // Aim each picture at its own refresh, so a late one doesn't push the rest back.
        EGLExt.eglPresentationTimeANDROID(display, target, time + (2 * period).toLong())
        EGL14.eglSwapBuffers(display, target)
        if (feed.finished) { feed.rewind(); onProgramEnd() }
    }

    fun stop() {
        running = false
        handler.post {
            Choreographer.getInstance().removeFrameCallback(this)
            if (::display.isInitialized) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (::target.isInitialized) EGL14.eglDestroySurface(display, target)
                if (::context.isInitialized) EGL14.eglDestroyContext(display, context)
            }
        }
        thread.quitSafely()
        thread.join(500)
    }

    private companion object {
        const val VERTEX = """#version 300 es
void main() { gl_Position = vec4(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0, 0.0, 1.0); }"""
        const val FRAGMENT = """#version 300 es
precision highp float;
precision highp int;
uniform highp sampler2D levels;
uniform int height;
uniform int layoutKind;
uniform int middle;
out vec4 color;
void main() {
    float v = texelFetch(levels, ivec2(0, height - 1 - int(gl_FragCoord.y)), 0).r;
    int x = int(gl_FragCoord.x);
    bool left = x < middle;
    if (layoutKind == 1 && !left) v = 1.0 - v;
    if (layoutKind == 2 && x % 2 == 1) v = 1.0 - v;
    if (layoutKind == 3 && !left) v = 0.5;
    if (layoutKind == 4 && left) v = 0.5;
    color = vec4(vec3(v), 1.0);
}"""
    }
}
