package com.wimwave

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import androidx.annotation.RequiresApi
import com.wimwave.audio.SampleFeed
import com.wimwave.dsp.FrameSource
import com.wimwave.dsp.RefreshClock
import com.wimwave.dsp.SlotPicker
import com.wimwave.dsp.askFor
import java.nio.ByteBuffer

/** Draws one picture per refresh, keeping count of any it missed so the signal stays in step. */
class LineRenderer(
    surface: Surface, private val width: Int, private val height: Int, private val refresh: Double,
    private val frames: FrameSource, private val feed: SampleFeed,
    /** Called on the drawing thread when a message or file runs out. */
    private val onProgramEnd: () -> Unit,
    private val onProblem: (String) -> Unit,
) {
    private val thread = HandlerThread("lines", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var display: EGLDisplay
    private lateinit var context: EGLContext
    private lateinit var target: EGLSurface
    private val levels = ByteArray(height)
    private val upload = ByteBuffer.allocateDirect(height)
    private val period = 1e9 / refresh
    private val clock = RefreshClock(refresh)
    private val beat: Beat = if (Build.VERSION.SDK_INT >= 33) ToldBeat(period, ::draw) else GuessedBeat(period, ::draw)
    @Volatile private var refreshes = 0L
    @Volatile private var drawn = 0L
    @Volatile private var running = true
    /** When the display says each picture was due, for the first minute or so. */
    private val times = LongArray(8192)

    /** The display's real refresh rate, from its own timestamps, once there is enough to go on. */
    val measuredRefresh: Double? get() = clock.hz
    fun frameTimes(): LongArray = times.copyOf(drawn.toInt().coerceAtMost(times.size))
    /** True when the display is stuck at a lower refresh rate than asked for. */
    val slow: Boolean get() = drawn > 200 && refreshes > 1.7 * drawn

    init {
        handler.post {
            try { setUp(surface); beat.next() }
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
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_R8, 1, height)
        GLES30.glViewport(0, 0, width, height)
    }

    /** Draws the picture for the refresh at [time]. */
    private fun draw(time: Long) {
        if (!running) return
        beat.next()
        val steps = clock.add(time)
        if (steps < 1) return
        refreshes += steps
        if (drawn < times.size) times[drawn.toInt()] = time
        drawn++
        repeat(steps.coerceAtMost(12)) { frames.render(levels) { feed.next() } }
        upload.clear()
        upload.put(levels).flip()
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 1, height, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, upload)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        // Aim each picture at its own refresh, so a late one doesn't push the rest back.
        EGLExt.eglPresentationTimeANDROID(display, target, askFor(time, period))
        EGL14.eglSwapBuffers(display, target)
        if (feed.finished) { feed.rewind(); onProgramEnd() }
    }

    fun stop() {
        running = false
        handler.post {
            beat.stop()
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
out vec4 color;
void main() { color = vec4(vec3(texelFetch(levels, ivec2(0, height - 1 - int(gl_FragCoord.y)), 0).r), 1.0); }"""
    }
}

/** Calls back once per refresh with the time the next picture will be shown. */
private interface Beat {
    fun next()
    fun stop()
}

/** Android 13 and later list the coming refreshes. */
@RequiresApi(33)
private class ToldBeat(private val period: Double, private val draw: (Long) -> Unit) : Beat, Choreographer.VsyncCallback {
    private val slots = SlotPicker(period)
    override fun next() = Choreographer.getInstance().postVsyncCallback(this)
    override fun stop() = Choreographer.getInstance().removeVsyncCallback(this)
    override fun onVsync(data: Choreographer.FrameData) = draw(slots.pick(data.frameTimeNanos, LongArray(data.frameTimelines.size) { data.frameTimelines[it].expectedPresentationTimeNanos }))
}

/** Before that, two refreshes from now is as good a guess as any. */
private class GuessedBeat(private val period: Double, private val draw: (Long) -> Unit) : Beat, Choreographer.FrameCallback {
    override fun next() = Choreographer.getInstance().postFrameCallback(this)
    override fun stop() = Choreographer.getInstance().removeFrameCallback(this)
    override fun doFrame(time: Long) = draw(time + (2 * period).toLong())
}
