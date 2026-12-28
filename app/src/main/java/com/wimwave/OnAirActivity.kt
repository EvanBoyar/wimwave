package com.wimwave

import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import com.wimwave.audio.MicTap
import com.wimwave.audio.SampleFeed
import com.wimwave.dsp.BeaconAndSend
import com.wimwave.dsp.FrameSource
import com.wimwave.dsp.LineMeter
import com.wimwave.dsp.LinePattern
import com.wimwave.dsp.LineSweep
import com.wimwave.dsp.Whistle
import com.wimwave.dsp.WhistleSteps
import com.wimwave.audio.Wav
import com.wimwave.dsp.Modulator
import com.wimwave.dsp.ScreenFrames
import com.wimwave.ui.OnAirRail
import com.wimwave.ui.RAIL_WIDTH_DP
import com.wimwave.ui.WimwaveTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What the rail beside the stripes shows. */
class OnAirState(val job: Job) {
    var sending by mutableStateOf(job == Job.SEND)
    var progress by mutableFloatStateOf(0f)
    var trying by mutableIntStateOf(0)
    var secondPass by mutableStateOf(false)
    var keyDown by mutableStateOf(false)
    /** Seconds until a WSPR message starts, and seconds left of whatever is being sent. Null when there is no telling. */
    var startsIn by mutableStateOf<Int?>(null)
    var left by mutableStateOf<Int?>(null)
    /** The controls cover part of the signal, so while sending they step aside until the stripes are tapped. */
    var controls by mutableStateOf(true)
    val guided get() = job != Job.SEND && job != Job.BEACON
}

/**
 * The transmitter. Stripes fill the whole screen. Controls slide in over the right side when asked for, and leave again.
 * They are as tall as the screen on purpose: that takes the same bite out of every line, so it weakens the signal
 * slightly but adds no buzz. The volume keys tune, so a radio lying on the screen needn't be moved.
 */
class OnAirActivity : ComponentActivity(), SurfaceHolder.Callback {
    private val rig get() = (application as WimwaveApp).rig
    private lateinit var state: OnAirState
    private var feed: SampleFeed? = null
    private var renderer: LineRenderer? = null
    private var program: BeaconAndSend? = null
    private var sweep: LineSweep? = null
    private var whistle: Whistle? = null
    private var mic: MicTap? = null
    private var modulator: Modulator? = null
    private var hiding: kotlinx.coroutines.Job? = null
    private lateinit var controls: ComposeView

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state = OnAirState(rig.job).also { if (rig.job == Job.SEND) it.sending = !rig.beaconFirst.value }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            if (Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            preferredDisplayModeId = rig.panel.modeId
            // Only for this window, so the phone goes back to its own brightness as soon as it closes.
            if (rig.fullBrightness.value) screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
        }
        val rail = (RAIL_WIDTH_DP * resources.displayMetrics.density).roundToInt()
        val stripes = SurfaceView(this).apply {
            holder.setFormat(PixelFormat.RGBX_8888)
            holder.addCallback(this@OnAirActivity)
            contentDescription = "Transmitting stripes"
            // The radio is lying here, so ignore touches unless they are the Morse key.
            setOnTouchListener { _, e ->
                if (state.sending && rig.program == Program.KEY) when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> key(true)
                    MotionEvent.ACTION_POINTER_DOWN -> { key(false); showControls() }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> key(false)
                } else if (e.actionMasked == MotionEvent.ACTION_DOWN) showControls()
                true
            }
        }
        controls = ComposeView(this).apply {
            setContent {
                WimwaveTheme(dark = true) {
                    OnAirRail(rig, state, onStop = ::finish, onBeacon = { switchTo(false) }, onSend = ::send, onStep = { step(it); showControls() }, onHeard = ::heard)
                }
            }
        }
        val root = FrameLayout(this)
        root.addView(stripes, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(controls, FrameLayout.LayoutParams(rail, FrameLayout.LayoutParams.MATCH_PARENT, android.view.Gravity.END))
        setContentView(root)
        showControls(5000)

        val minutes = if (state.job == Job.SEND || state.job == Job.BEACON) rig.autoStop.value.let { if (rig.program == Program.WSPR) maxOf(it, 10) else it } else 5
        lifecycleScope.launch {
            delay(minutes * 60_000L)
            rig.outcome = Outcome.Note("Stopped after $minutes minutes. You can change that in Settings.")
            finish()
        }
        if (!state.guided) lifecycleScope.launch {
            while (true) {
                val w = feed?.tones?.takeIf { state.sending }
                val wait = w?.untilStart ?: 0.0
                if (state.startsIn != null && wait == 0.0) showControls()
                state.startsIn = if (wait > 0) kotlin.math.ceil(wait).toInt() else null
                state.left = if (w != null && wait == 0.0) kotlin.math.ceil(w.left).toInt() else null
                // Settle on the exact frequency while waiting. Once the tones start, it must not move.
                // Voice and pictures in SSB follow the display's drift all the way through.
                if (wait > 1 || w == null || rig.program != Program.WSPR) modulator?.plan = rig.planFor(renderer?.measuredRefresh)
                delay(250)
            }
        }
        if (state.job == Job.MATCH) lifecycleScope.launch {
            while (true) { sweep?.let { state.trying = it.lines; state.secondPass = it.fine }; delay(120) }
        }
    }

    /** Brings the controls in, and sends them away again after a quiet moment. */
    private fun showControls(forMs: Long = 4000) {
        controls.visibility = View.VISIBLE
        state.controls = true
        hiding?.cancel()
        if (state.guided) return
        hiding = lifecycleScope.launch {
            delay(forMs)
            state.controls = false
            delay(220)          // let them slide out before touches go to the stripes
            controls.visibility = View.GONE
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        // Keep the controls up for as long as they are being used.
        if (state.controls && !state.guided && e.x > controls.left) showControls()
        return super.dispatchTouchEvent(e)
    }

    override fun onKeyDown(code: Int, e: android.view.KeyEvent): Boolean {
        val dir = when (code) { android.view.KeyEvent.KEYCODE_VOLUME_UP -> 1; android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> return super.onKeyDown(code, e) }
        if (state.job == Job.SHARPEN) { step(dir); return true }
        if (state.guided || !state.sending) return super.onKeyDown(code, e)
        step(dir)
        showControls(1800)
        return true
    }

    private fun key(down: Boolean) { feed?.keyDown = down; state.keyDown = down }

    private fun switchTo(sending: Boolean) {
        val p = program ?: return
        if (sending && !p.sending) feed?.rewind()
        p.sending = sending
        state.sending = sending
    }

    private fun step(dir: Int) {
        whistle?.let { w ->
            w.lines = (w.lines + dir).coerceIn(rig.panel.physicalHeight, rig.panel.physicalHeight * 6 / 5)
            state.trying = w.lines
            return
        }
        rig.step(dir)
        modulator?.plan = rig.planFor(renderer?.measuredRefresh)
    }

    /** Starts sending, either where the beacon is being heard or at the dial's own frequency. */
    private fun send(onBeacon: Boolean) {
        if (onBeacon) rig.tuneToBeacon()
        modulator?.plan = rig.planFor(renderer?.measuredRefresh)
        switchTo(true)
    }

    private fun heard() {
        if (state.job == Job.FIND_BEACON) { rig.outcome = Outcome.HeardBeacon; finish(); return }
        whistle?.let {
            rig.saveSharpened(it.lines, renderer?.measuredRefresh ?: rig.refresh.value)
            rig.outcome = Outcome.Note("Fine-tuned. Your screen draws ${"%,d".format(it.lines)} lines each time it refreshes, and SSB now uses that.")
            finish()
            return
        }
        val found = sweep?.heard() ?: return
        rig.saveMeasurement(found, renderer?.measuredRefresh ?: rig.refresh.value)
        rig.outcome = Outcome.Measured
        finish()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.run {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else @Suppress("DEPRECATION") {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun surfaceCreated(h: SurfaceHolder) {
        if (Build.VERSION.SDK_INT >= 30) h.surface.setFrameRate(rig.panel.refreshRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
        stopSending()
        // Early layouts can still leave room for the system bars. Wait for one row per panel line.
        if (height != rig.panel.physicalHeight) return
        val refresh = rig.refresh.value
        try {
            val frames: FrameSource = when (state.job) {
                Job.MEASURE -> LinePattern(height, refresh)
                Job.MATCH -> LineSweep(rig.station, height, refresh).also { sweep = it }
                Job.SHARPEN -> Whistle(rig.sharpenAt, height, if (state.trying > 0) state.trying else rig.lines.value) { renderer?.measuredRefresh ?: refresh }
                    .also { whistle = it; state.trying = it.lines }
                Job.RECORD -> WhistleSteps(rig.recordAt, height, rig.panel.refreshRate.toDouble())
                Job.FIND_BEACON -> ScreenFrames(rig.lines.value, height, null, refresh)
                else -> BeaconAndSend(ScreenFrames(rig.lines.value, height, null, refresh),
                    ScreenFrames(rig.lines.value, height, rig.modulator().also { modulator = it }, refresh), state.sending).also { program = it }
            }
            val f = SampleFeed(if (program != null) rig.source() else null, frames.baseRate)
            f.start()
            feed = f
            renderer = LineRenderer(h.surface, width, height, refresh, frames, f, onProgramEnd = {
                if (program?.sending == true) {
                    program?.sending = false
                    runOnUiThread {
                        state.sending = false
                        if (state.job == Job.SEND) {
                            if (rig.program == Program.WSPR) rig.outcome = Outcome.Note("WSPR message sent. The receiver shows it a few seconds after the two minutes end.")
                            finish()
                        }
                    }
                }
            }, onProblem = ::fail)
            if (state.job == Job.MEASURE) measure(height)
            if (state.job == Job.RECORD) record(height)
        } catch (e: Exception) { fail(e.message ?: "The screen couldn't start sending.") }
    }

    private fun fail(why: String) = runOnUiThread {
        rig.outcome = if (state.job == Job.MEASURE) Outcome.Failed(why) else Outcome.Note(why)
        finish()
    }

    /** Records the radio through the whole pattern, and saves it with what the display said about its own timing. */
    private fun record(height: Int) {
        val hz = rig.panel.refreshRate.toDouble()
        val length = WhistleSteps.FRAMES / hz + 1.5
        val began = System.nanoTime()
        val tap = MicTap(getSystemService(AUDIO_SERVICE) as AudioManager, length.toInt() + 1)
        mic = tap
        lifecycleScope.launch {
            while (tap.seconds < length) { state.progress = (tap.seconds / length).toFloat(); delay(100) }
            val times = renderer?.frameTimes() ?: return@launch
            val sound = tap.copy()
            withContext(Dispatchers.IO) {
                Wav.write(rig.recording, sound, MicTap.RATE, "version=${packageManager.getPackageInfo(packageName, 0).versionName}\nmodel=${Build.DEVICE}\ndial=${rig.recordAt}\n" +
                    "height=$height\nrefresh=$hz\npitch=${Whistle.PITCH}\nquiet=${WhistleSteps.QUIET}\neach=${WhistleSteps.EACH}\nfirst=${WhistleSteps.FIRST}\nlast=${WhistleSteps.LAST}\n" +
                    "lines=${rig.lines.value}\nlineRate=${rig.lineRate}\nfrom=${rig.rateNote}\nmicBegan=$began\nframes=${times.joinToString(",") { ((it - times[0]) / 1000).toString() }}\nfirstFrame=${times.firstOrNull()}\n")
            }
            state.progress = 1f
            rig.outcome = Outcome.Recorded
            finish()
        }
    }

    private fun measure(height: Int) {
        val tap = MicTap(getSystemService(AUDIO_SERVICE) as AudioManager, 24)
        mic = tap
        lifecycleScope.launch {
            var next = 9.0
            var clarity = 0.0
            while (next < 24) {
                while (tap.seconds < next) { state.progress = (tap.seconds / next).toFloat().coerceAtMost(0.96f); delay(60) }
                val sound = tap.copy()
                val hz = renderer?.measuredRefresh ?: rig.refresh.default
                // The first half second is the radio's volume settling.
                val r = withContext(Dispatchers.Default) { LineMeter.analyse(sound.copyOfRange(MicTap.RATE / 2, sound.size), MicTap.RATE, height, hz) }
                val lines = r.lines
                if (lines != null) {
                    state.progress = 1f
                    rig.saveMeasurement(lines.roundToInt(), hz)
                    rig.outcome = Outcome.Measured
                    delay(350)
                    finish()
                    return@launch
                }
                clarity = r.clarity
                next += 5
            }
            fail(if (renderer?.slow == true) "The display is running slowly. Turn on Smooth Display and turn off Battery Saver, then try again."
                else if (clarity > 0.6) "The phone heard the radio, but not clearly. Turn it up a little and keep the room quiet."
                else "The phone couldn't hear the radio. Check it's still on the beacon, turn it up, and try again.")
        }
    }

    override fun surfaceDestroyed(h: SurfaceHolder) = stopSending()

    override fun onPause() {
        super.onPause()
        if (renderer?.slow == true && rig.outcome == null)
            rig.outcome = Outcome.Note("The display ran below ${rig.panel.refreshRate.roundToInt()} Hz, so the signal had gaps. Turn on Smooth Display and turn off Battery Saver.")
        stopSending()
        finish()
    }

    private fun stopSending() {
        renderer?.stop(); renderer = null
        feed?.stop(); feed = null
        mic?.stop(); mic = null
        program = null
        modulator = null
        sweep = null
        whistle = null
    }
}
