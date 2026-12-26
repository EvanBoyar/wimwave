package com.wimwave

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.wimwave.audio.ClipLoader
import com.wimwave.audio.PictureLoader
import com.wimwave.audio.Source
import com.wimwave.dsp.Band
import com.wimwave.dsp.Bands
import com.wimwave.dsp.Data
import com.wimwave.dsp.Mode
import com.wimwave.dsp.Modulator
import com.wimwave.dsp.Morse
import com.wimwave.dsp.Plan
import com.wimwave.dsp.Planner
import com.wimwave.dsp.Rtty
import com.wimwave.dsp.ScreenTiming
import com.wimwave.dsp.Sstv
import com.wimwave.dsp.Wspr
import com.wimwave.dsp.baseFactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Program(val title: String, val about: String, val cw: Boolean, val data: Data? = null) {
    TONE("Test tone", "A steady two-note buzz", false),
    MIC("Microphone", "Your voice, live", false),
    FILE("Audio file", "Music or a recording", false),
    TEXT("Text", "Type it and a radio with RTTY prints it", false, Data.RTTY),
    PICTURE("Picture", "A photo, sent as Robot 36 SSTV", false),
    MESSAGE("Morse message", "Type it and the phone keys it", true),
    KEY("Morse key", "Hold the screen to key by hand", true),
    WSPR("WSPR", "Your callsign, in a very weak signal", false, Data.WSPR),
}

/** What the full-screen transmitter is there to do. */
enum class Job { SEND, BEACON, FIND_BEACON, MEASURE, MATCH }

/** How a job ended, when the main screen needs to react. */
sealed interface Outcome {
    data object HeardBeacon : Outcome
    data object Measured : Outcome
    data class Failed(val why: String) : Outcome
    data class Note(val text: String) : Outcome
}

/** Everything the app knows, shared by the main screen and the transmitter. */
class Rig(private val app: Application) {
    private val prefs = app.getSharedPreferences("wimwave", Context.MODE_PRIVATE)
    private val scope = MainScope()

    /** A saved setting that knows its default, so each one can be reset by itself. */
    inner class Setting<T : Any>(private val key: String, val default: T, private val read: (String) -> T?, private val write: (T) -> String = { it.toString() }) {
        private val state: MutableState<T> = mutableStateOf(prefs.getString(key, null)?.let(read) ?: default)
        var value: T
            get() = state.value
            set(v) { state.value = v; prefs.edit().putString(key, write(v)).apply() }
        val changed: Boolean get() = state.value != default
        fun reset() { state.value = default; prefs.edit().remove(key).apply() }
    }

    val panel: Display.Mode = fastestMode(app)

    // Sound
    val micGain = Setting("micGain", 24, { it.toIntOrNull() })
    val wpm = Setting("wpm", 18, { it.toIntOrNull() })
    val message = Setting("message", "CQ CQ TEST", { it })
    val repeat = Setting("repeat", false, { it.toBooleanStrictOrNull() })
    // Text and pictures
    val text = Setting("text", "HELLO FROM WIMWAVE", { it })
    /** Keep the whole picture in view, with black bars, in place of filling the frame. */
    val wholePicture = Setting("wholePicture", false, { it.toBooleanStrictOrNull() })
    // WSPR
    val wspr = Setting("wspr", false, { it.toBooleanStrictOrNull() })
    val callsign = Setting("callsign", "", { it })
    val grid = Setting("grid", "", { it })
    // Transmitting
    val autoStop = Setting("autoStop", 3, { it.toIntOrNull() })
    val beaconFirst = Setting("beaconFirst", false, { it.toBooleanStrictOrNull() })
    // How fast the screen draws. Starts from the display timing in Google's kernel source.
    val lines = Setting("lines", ScreenTiming.defaultLines(Build.DEVICE, panel.physicalHeight), { it.toIntOrNull() })
    val refresh = Setting("refresh", panel.refreshRate.toDouble(), { it.toDoubleOrNull() })
    /** Where the line rate came from: "expected", "measured" or "entered". */
    private val rateFrom = Setting("rateFrom", if (prefs.getString("measured", null) == "true") "measured" else "expected", { it })
    // The dial
    val band = Setting("band", Bands.all[0], { n -> Bands.all.firstOrNull { it.name == n } }, { it.name })
    val mode = Setting("mode", Mode.AM, { n -> Mode.entries.firstOrNull { it.name == n } })
    val dial = Setting("dial", 1000e3, { it.toDoubleOrNull() })
    /** How far one step of the dial goes, in tenths of a kilohertz. */
    val step = Setting("step", 100, { it.toIntOrNull() })
    val stepHz get() = step.value * 100.0
    private val chosen = Setting("program", Program.TONE, { n -> Program.entries.firstOrNull { it.name == n } })
    val welcomed = Setting("welcomed", false, { it.toBooleanStrictOrNull() })

    val lineRate get() = lines.value * refresh.value
    val beaconSpots: List<Double> get() = ScreenTiming.beaconSpots(lineRate, 1700e3).filter { it >= 530e3 }

    val programs: List<Program> get() = Program.entries.filter { if (it == Program.WSPR) wspr.value else it.data != null || it.cw == (mode.value == Mode.CW) }
    val program: Program get() = chosen.value.takeIf { it in programs } ?: programs.first { it.data == null }
    /** What kind of data is about to be sent, if any. */
    private val data get() = program.data

    fun choose(p: Program) {
        val was = program
        chosen.value = p
        if (p == was) return
        if (p.data != null) tuneFor(p.data) else if (was.data != null) leaveData()
    }

    /** Hams meet at agreed spots in each band. On the AM band any spot will do. */
    private fun tuneFor(d: Data) {
        val spot = band.value.spot(d)
        if (spot != null) { mode.value = d.mode; dial.value = spot } else if (mode.value !in d.onAmBand) mode.value = Mode.AM
        keepInBand()
    }

    private fun allowed(b: Band, m: Mode, d: Data?) = b.segment(m, d) != null && (d == null || !b.broadcast || m in d.onAmBand)

    private fun leaveData() {
        if (chosen.value.data != null) chosen.value = Program.TONE
        if (band.value.segment(mode.value) == null) mode.value = band.value.usualMode
        keepInBand()
    }

    /** Turns the experiment on or off. */
    fun useWspr(on: Boolean) {
        val was = program == Program.WSPR
        wspr.value = on
        if (was && !on) { chosen.value = Program.TONE; leaveData() }
    }

    val range: ClosedFloatingPointRange<Double> get() = band.value.range(mode.value, data) ?: band.value.lo..band.value.hi
    val plan: Plan by derivedStateOf { Planner.nearest(dial.value, mode.value, lineRate) }
    /** True when the screen can't hit the dial exactly and sends a little to one side instead. */
    val nudged get() = abs(plan.rfHz - dial.value) > 60

    fun modes(b: Band): List<Mode> = listOf(Mode.AM, Mode.CW, Mode.USB, Mode.LSB, Mode.FM).filter { b.segment(it) != null || b.segment(it, data) != null }

    fun pickBand(b: Band) {
        val sending = chosen.value.takeIf { data != null }
        band.value = b
        mode.value = b.usualMode
        step.value = if (b.broadcast) 100 else 10
        dial.value = Bands.best(b, mode.value, lineRate) ?: range.start
        sending?.data?.let { chosen.value = sending; tuneFor(it) }
    }

    fun pickMode(m: Mode) {
        val d = data
        mode.value = m
        if (d != null && !allowed(band.value, m, d)) leaveData()
        keepInBand()
    }

    /** Moves to the closest dial mark. */
    fun tune(hz: Double) {
        val r = range
        var v = Math.rint(hz / stepHz) * stepHz
        if (v < r.start - 1) v = Math.ceil(r.start / stepHz) * stepHz
        if (v > r.endInclusive + 1) v = Math.floor(r.endInclusive / stepHz) * stepHz
        if (v != dial.value) dial.value = v
    }

    /** Keeps the frequency when the mode or step changes, unless it no longer fits the band. */
    private fun keepInBand() { if (dial.value !in range.start - 1..range.endInclusive + 1) tune(dial.value) }

    /** Takes a typed frequency, switching band if needed. Returns what to say if it can't be used. */
    fun enter(khz: Double): String? {
        val hz = khz * 1000
        val w = data
        val b = band.value.takeIf { it.fits(hz, mode.value, w) } ?: Bands.all.firstOrNull { it.fits(hz, mode.value, w) } ?: Bands.all.firstOrNull { it.fits(hz, it.usualMode) }
            ?: return "That's outside the AM and US ham bands."
        val m = if (b.fits(hz, mode.value, w)) mode.value else b.usualMode
        band.value = b; mode.value = m; dial.value = hz
        if (w != null && !allowed(b, m, w)) leaveData()
        return null
    }

    /** One step up or down, landing on a round number. */
    fun step(dir: Int) {
        val at = dial.value / stepHz
        val next = (if (dir > 0) Math.floor(at + 1.001) else Math.ceil(at - 1.001)) * stepHz
        if (next in range.start - 1..range.endInclusive + 1) dial.value = next
    }

    /** Moves the dial onto the closest place the beacon is heard, so a radio already there hears what comes next. */
    fun tuneToBeacon() { dial.value = nearestBeacon }
    val nearestBeacon: Double get() = lineRate / 2 * (2 * (dial.value / lineRate - 0.5).roundToInt().coerceAtLeast(0) + 1)
    val onBeaconSpot get() = abs(dial.value - nearestBeacon) < 1
    /** On the beacon's own carrier SSB's two sidebands would overlap, and FM's two copies would cancel. */
    val canSendOnBeacon get() = mode.value == Mode.AM || mode.value == Mode.CW

    val rateNote: String get() = when (rateFrom.value) {
        "measured" -> "Measured with your radio"
        "entered" -> "Entered by you"
        else -> if (Build.DEVICE == "cubs") "Expected for the Pixel 11" else "Estimated for this phone"
    }
    val rateChanged get() = rateFrom.value != "expected" || lines.changed || refresh.changed
    val expectedRate get() = lines.default * refresh.default
    /** Slowest and fastest a panel this tall could plausibly draw. */
    val rateLimits: ClosedFloatingPointRange<Double> get() = panel.physicalHeight.let { it * refresh.default..it * refresh.default * 1.4 }

    fun saveMeasurement(newLines: Int, newRefresh: Double) = setRate(newLines, newRefresh, "measured")

    /** Uses a typed line rate exactly as given. Returns what to say if it can't be right. */
    fun enterRate(perSecond: Double): String? {
        val r = rateLimits
        if (perSecond !in r) return "Use a number from ${"%,d".format(r.start.roundToInt())} to ${"%,d".format(r.endInclusive.roundToInt())}."
        val n = (perSecond / refresh.default).roundToInt().coerceAtLeast(panel.physicalHeight)
        setRate(n, perSecond / n, "entered")
        return null
    }

    private fun setRate(n: Int, hz: Double, from: String) { lines.value = n; refresh.value = hz; rateFrom.value = from }

    fun resetRate() { lines.reset(); refresh.reset(); rateFrom.reset(); prefs.edit().remove("measured").apply(); rateFrom.value = "expected" }

    fun resetDial() { band.reset(); mode.reset(); dial.reset() }

    fun resetAll() {
        listOf(micGain, wpm, message, repeat, autoStop, beaconFirst, chosen, step, text, wholePicture, wspr, callsign, grid).forEach { it.reset() }
        resetRate(); resetDial()
    }

    // ---- audio file

    var clipName by mutableStateOf<String?>(null); private set
    var clipLoading by mutableStateOf(false); private set
    var clipProblem by mutableStateOf<String?>(null); private set
    private var clipUri: Uri? = null
    private var clip: FloatArray? = null
    private var clipRate = 0
    private val clipRateNeeded get() = lineRate.roundToInt().let { it / baseFactor(it) }
    val clipReady get() = clip != null && !clipLoading

    fun loadClip(uri: Uri, name: String, then: () -> Unit = {}) {
        clipLoading = true
        clipProblem = null
        val rate = clipRateNeeded
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ClipLoader.load(app, uri, rate) } }
            clipLoading = false
            r.onSuccess { clip = it; clipRate = rate; clipUri = uri; clipName = name; then() }
                .onFailure { clipProblem = "That file couldn't be read. Try an MP3, M4A or WAV." }
        }
    }

    // ---- picture

    /** The chosen picture, exactly as it will be sent. */
    var picture by mutableStateOf<Bitmap?>(null); private set
    var pictureLoading by mutableStateOf(false); private set
    var pictureProblem by mutableStateOf<String?>(null); private set
    private var pictureUri: Uri? = null

    fun loadPicture(uri: Uri) {
        pictureLoading = true
        pictureProblem = null
        val whole = wholePicture.value
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { PictureLoader.load(app, uri, whole) } }
            pictureLoading = false
            r.onSuccess { picture = it; pictureUri = uri }.onFailure { pictureProblem = "That picture couldn't be opened. Try another one." }
        }
    }

    fun showWhole(on: Boolean) { wholePicture.value = on; pictureUri?.let(::loadPicture) }

    // ---- starting the transmitter

    /** Opens the full-screen transmitter. Set by the main screen. */
    var open: ((Job) -> Unit)? = null
    var job = Job.SEND; private set
    var station = 0.0; private set
    var outcome by mutableStateOf<Outcome?>(null)

    val needsMic get() = program == Program.MIC
    /** Why Transmit can't be pressed yet, or null when it can. */
    val blocked: String? get() = when {
        program == Program.FILE && clipLoading -> "Loading your file"
        program == Program.FILE && clip == null -> "Choose a file first"
        program == Program.MESSAGE && Morse.units(message.value).isEmpty() -> "Write a message first"
        program == Program.TEXT && Rtty.clean(text.value).isEmpty() -> "Write something first"
        program == Program.PICTURE && pictureLoading -> "Opening your picture"
        program == Program.PICTURE && picture == null -> "Choose a picture first"
        program == Program.WSPR && !Wspr.callOk(callsign.value) -> "Enter your callsign first"
        program == Program.WSPR && !Wspr.gridOk(grid.value) -> "Enter your grid square first, such as FN42"
        else -> null
    }

    fun start(j: Job, stationHz: Double = 0.0) {
        outcome = null
        val uri = clipUri
        // A new measurement changes the rate that files are prepared at.
        if ((j == Job.SEND || j == Job.BEACON) && program == Program.FILE && uri != null && clipRate != clipRateNeeded) {
            loadClip(uri, clipName ?: "Audio file") { start(j) }
            return
        }
        job = j
        station = stationHz
        open?.invoke(j)
    }

    /**
     * The plan to draw. WSPR has to land within 100 Hz, so it also allows for how fast this display really refreshes,
     * going by its own timestamps. A line rate typed in by hand is left alone.
     */
    fun planFor(trueRefresh: Double?): Plan {
        val ratio = (trueRefresh ?: return plan) / refresh.value
        return if (program == Program.WSPR && rateFrom.value != "entered" && abs(ratio - 1) < 0.002) plan.correctedFor(lineRate * ratio) else plan
    }

    fun modulator() = Modulator(plan, micGain.value.toDouble())

    fun source(): Source? = when (program) {
        Program.TONE -> Source.TwoTone
        Program.MIC -> Source.Mic
        Program.FILE -> clip?.let { Source.Clip(it) }
        Program.MESSAGE -> Source.Text(message.value, wpm.value, repeat.value)
        Program.KEY -> Source.HandKey
        Program.TEXT -> Source.Tones(Rtty.tones(text.value), repeat.value)
        Program.PICTURE -> picture?.let { Source.Tones(Sstv.tones(PictureLoader.pixels(it))) }
        Program.WSPR -> if (blocked == null) Source.Whisper(Wspr.encode(callsign.value, grid.value)) else null
    }

    companion object {
        /** The fastest refresh rate at the panel's full resolution. */
        @Suppress("DEPRECATION")
        fun fastestMode(ctx: Context): Display.Mode {
            val d = (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            return d.supportedModes.maxWith(compareBy({ it.physicalHeight }, { it.refreshRate }))
        }
    }
}

/** A frequency in kHz as a radio dial would show it: 1000, 1012.5, 7195. */
fun khz(hz: Double): String = "%.2f".format(java.util.Locale.US, hz / 1000).trimEnd('0').trimEnd('.')

/** The dial's number: whole kilohertz, with a tenth when stepping in tenths or when it isn't whole. */
fun Rig.dialText(hz: Double = dial.value): String {
    val whole = step.value >= 10 && abs(hz / 1000 - Math.rint(hz / 1000)) < 0.05
    return (if (whole) "%.0f" else "%.1f").format(java.util.Locale.US, hz / 1000)
}

/** The widest number this band can show, for choosing one text size that fits them all. */
val Rig.widestDialText: String get() = "%.1f".format(java.util.Locale.US, range.endInclusive / 1000)

val STEPS = listOf(100, 10, 1)
fun stepText(tenths: Int) = when (tenths) { 100 -> "10 kHz"; 10 -> "1 kHz"; else -> "0.1 kHz" }
