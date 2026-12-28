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
import com.wimwave.audio.Clip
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
import com.wimwave.dsp.Whistle
import com.wimwave.dsp.Wspr
import com.wimwave.dsp.baseFactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** The kinds of thing to send, one tab each. */
enum class Tab(val title: String) { SOUND("Sound"), MORSE("Morse"), DIGITAL("Digital") }

enum class Program(val tab: Tab, val title: String, val about: String, val data: Data? = null) {
    TONE(Tab.SOUND, "Test tone", "A steady two-note buzz"),
    MIC(Tab.SOUND, "Microphone", "Your voice, live"),
    FILE(Tab.SOUND, "Audio file", "Music or a recording"),
    MESSAGE(Tab.MORSE, "Morse message", "Type it and the phone keys it"),
    KEY(Tab.MORSE, "Morse key", "Hold the screen to key by hand"),
    TEXT(Tab.DIGITAL, "Text", "Printed at the far end by RTTY", Data.RTTY),
    PICTURE(Tab.DIGITAL, "Picture", "A photo, as Robot 36 SSTV"),
    WSPR(Tab.DIGITAL, "WSPR", "Your callsign, too faint to hear", Data.WSPR),
}

/** What the full-screen transmitter is there to do. */
enum class Job { SEND, BEACON, FIND_BEACON, MEASURE, MATCH, SHARPEN, RECORD }

/** How a job ended, when the main screen needs to react. */
sealed interface Outcome {
    data object HeardBeacon : Outcome
    data object Measured : Outcome
    data object Recorded : Outcome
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
    // The station
    val callsign = Setting("callsign", "", { it })
    val grid = Setting("grid", "", { it })
    // Transmitting
    /** Turn the screen all the way up while the stripes are showing. */
    val fullBrightness = Setting("fullBrightness", true, { it.toBooleanStrictOrNull() })
    val beaconFirst = Setting("beaconFirst", false, { it.toBooleanStrictOrNull() })
    // How fast the screen draws. Starts from the display timing in Google's kernel source.
    val lines = Setting("lines", ScreenTiming.defaultLines(Build.DEVICE, panel.physicalHeight), { it.toIntOrNull() })
    val refresh = Setting("refresh", ScreenTiming.defaultRefresh(Build.DEVICE, panel.refreshRate.toDouble()), { it.toDoubleOrNull() })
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

    init {
        // Before 1.15 a stumble at the start could be saved as the refresh rate.
        if (rateFrom.value != "entered" && abs(refresh.value / refresh.default - 1) > 0.0008) refresh.reset()
    }

    val lineRate get() = lines.value * refresh.value
    val beaconSpots: List<Double> get() = ScreenTiming.beaconSpots(lineRate, 1700e3).filter { it >= 530e3 }

    // ---- what to send

    /** What was last used in each tab, so coming back to one finds it as it was. */
    private val last = Tab.entries.associateWith { t -> Setting("last$t", Program.entries.first { it.tab == t }, { n -> Program.entries.firstOrNull { it.name == n && it.tab == t } }) }
    private class Place(val band: Band, val mode: Mode, val dial: Double)
    private val places = HashMap<Tab, Place>()

    val program: Program get() = chosen.value
    val tab: Tab get() = program.tab
    private val data get() = program.data

    /** The ways a radio can be set for what is being sent. */
    val modes: List<Mode> get() = if (tab == Tab.MORSE) listOf(Mode.CW) else listOf(Mode.AM, Mode.USB, Mode.LSB, Mode.FM)

    /** Where hams usually meet on a band for this kind of signal, if there is an agreed place. */
    private fun spot(p: Program, b: Band): Double? = when (p) { Program.WSPR -> b.wspr; Program.TEXT -> b.rtty; Program.PICTURE -> b.sstv; else -> null }

    /** A place to jump to, with everything set as it usually is there. */
    class Preset(val band: Band, val mode: Mode, val hz: Double)

    /** The agreed places for [p], after the AM band, which any radio can hear. Empty when there are none. */
    fun presets(p: Program): List<Preset> {
        val spots = Bands.all.mapNotNull { b -> spot(p, b)?.let { Preset(b, p.data?.mode ?: b.voiceMode, it) } }
        if (spots.isEmpty()) return spots
        val am = Bands.all[0]
        return listOf(Preset(am, Mode.AM, if (am.name == band.value.name && dial.value in am) dial.value else Bands.best(am, Mode.AM, lineRate) ?: 1000e3)) + spots
    }

    fun isAt(p: Preset) = band.value == p.band && mode.value == p.mode && abs(dial.value - p.hz) < 1

    fun use(p: Preset) {
        places.clear()
        band.value = p.band; mode.value = p.mode; dial.value = p.hz
        step.value = if (p.band.broadcast) 100 else 10
    }

    fun usualMode(b: Band = band.value) = if (tab == Tab.MORSE) Mode.CW else if (b.broadcast) Mode.AM else data?.mode ?: b.voiceMode

    fun pickTab(t: Tab) {
        if (t == tab) return
        places[tab] = Place(band.value, mode.value, dial.value)
        chosen.value = last.getValue(t).value
        val back = places[t]?.takeIf { it.band == band.value }
        if (back != null) {
            mode.value = back.mode
            // The AM band has one dial for everything. On the ham bands each kind has its own part.
            if (!back.band.broadcast) dial.value = back.dial
        }
        settle(fresh = back == null)
    }

    fun choose(p: Program) {
        val was = data
        chosen.value = p
        last.getValue(p.tab).value = p
        settle(fresh = p.data != was)
    }

    /** Makes the mode suit what is being sent. On the ham bands a [fresh] start also goes to the usual place for it. */
    private fun settle(fresh: Boolean) {
        val b = band.value
        if (mode.value !in modes || fresh && !b.broadcast) mode.value = usualMode(b)
        if (fresh && !b.broadcast) spot(program, b).let { at ->
            if (at != null) dial.value = at else if (!b.fits(dial.value, mode.value, data)) dial.value = Bands.best(b, mode.value, lineRate) ?: b.lo
        }
    }

    /** The dial goes anywhere the screen can send. */
    val range: ClosedFloatingPointRange<Double> get() = Bands.reach
    /** Moves the dial, keeping track of which band that is. */
    private fun go(hz: Double) {
        dial.value = hz
        val b = Bands.near(hz)
        if (b != band.value) band.value = b
    }
    /** The band's name, or the closest one's when the dial is between bands. */
    val whereabouts: String get() = if (dial.value in band.value) band.value.name else "Near ${band.value.name}"

    /** A gentle word when the dial is somewhere this isn't usually sent. It never stops anything. */
    val suggestion: String? get() {
        val b = band.value
        val name = if (b.broadcast) "AM" else b.name
        val kind = when (tab) { Tab.SOUND -> "Voice"; Tab.MORSE -> "Morse"; Tab.DIGITAL -> when (program) { Program.TEXT -> "RTTY"; Program.WSPR -> "WSPR"; else -> "SSTV" } }
        if (dial.value !in b) return "Between bands. $name is ${khz(b.lo.coerceAtLeast(if (b.broadcast) 530e3 else 0.0))} to ${khz(if (b.broadcast) 1700e3 else b.hi)}"
        if (b.broadcast) return null
        val at = spot(program, b)
        if (program == Program.WSPR && at != null) return if (mode.value == Mode.USB && abs(dial.value - at) < 101) null else "WSPR on $name is usually ${khz(at)} USB"
        if (b.fits(dial.value, mode.value, data)) return null
        val u = b.range(usualMode(b), data)?.takeIf { it.start < it.endInclusive } ?: return "$name is usually Morse and text"
        return "$kind on $name is usually ${khz(Math.ceil(u.start / 1000) * 1000)} to ${khz(Math.floor(u.endInclusive / 1000) * 1000)}"
    }

    val plan: Plan by derivedStateOf { Planner.nearest(dial.value, mode.value, lineRate) }
    /** True when the screen can't hit the dial exactly and sends a little to one side instead. */
    val nudged get() = abs(plan.rfHz - dial.value) > 60

    fun pickBand(b: Band) {
        places.clear()
        band.value = b
        mode.value = usualMode(b)
        step.value = if (b.broadcast) 100 else 10
        dial.value = spot(program, b) ?: Bands.best(b, mode.value, lineRate) ?: b.lo
    }

    fun pickMode(m: Mode) { if (m in modes) mode.value = m }

    /** Moves to the closest dial mark. */
    fun tune(hz: Double) {
        val v = (Math.rint(hz / stepHz) * stepHz).coerceIn(range)
        if (v != dial.value) go(v)
    }

    /** Takes a typed frequency. Returns what to say if the screen can't get there at all. */
    fun enter(khz: Double): String? {
        val hz = khz * 1000
        if (hz !in range) return "The screen can send from ${khz(range.start)} to ${khz(range.endInclusive)} kHz."
        val was = band.value
        // A mode picked on purpose carries over to another band. One that was only the usual thing there doesn't.
        val wasUsual = mode.value == usualMode(was)
        go(hz)
        if (band.value != was) {
            places.clear()
            step.value = if (band.value.broadcast) 100 else 10
            if (wasUsual) mode.value = usualMode()
        }
        return null
    }

    /** One step up or down, landing on a round number. */
    fun step(dir: Int) {
        val at = dial.value / stepHz
        val next = (if (dir > 0) Math.floor(at + 1.001) else Math.ceil(at - 1.001)) * stepHz
        if (next in range) go(next)
    }

    /** Moves the dial onto the closest place the beacon is heard, so a radio already there hears what comes next. */
    fun tuneToBeacon() = go(nearestBeacon)
    val nearestBeacon: Double get() = lineRate / 2 * (2 * (dial.value / lineRate - 0.5).roundToInt().coerceAtLeast(0) + 1)
    val onBeaconSpot get() = abs(dial.value - nearestBeacon) < 1
    /** On the beacon's own carrier SSB's two sidebands would overlap, and FM's two copies would cancel. */
    val canSendOnBeacon get() = mode.value == Mode.AM || mode.value == Mode.CW

    val rateNote: String get() = when (rateFrom.value) {
        "measured" -> "Measured with your radio"
        "entered" -> "Entered by you"
        "sharpened" -> "Fine-tuned for SSB"
        else -> if (Build.DEVICE == "cubs") "Expected for the Pixel 11" else "Estimated for this phone"
    }
    val rateChanged get() = rateFrom.value != "expected" || lines.changed || refresh.changed
    val expectedRate get() = lines.default * refresh.default
    /** Slowest and fastest a panel this tall could plausibly draw. */
    val rateLimits: ClosedFloatingPointRange<Double> get() = panel.physicalHeight.let { it * refresh.default..it * refresh.default * 1.4 }

    fun saveMeasurement(newLines: Int, newRefresh: Double) = setRate(newLines, newRefresh, "measured")

    /** The dial setting, in LSB, for fine-tuning by ear. */
    val sharpenAt get() = Whistle.dial(lines.value, refresh.value)
    /** Where the radio listens for a recording. Lower down, a wandering screen clock moves the sound less. */
    var recordAt by mutableStateOf(480e3)
    val recording = java.io.File(app.cacheDir, "recordings/wimwave-recording.wav")
    fun saveSharpened(newLines: Int, newRefresh: Double) = setRate(newLines, newRefresh, "sharpened")
    /** SSB needs the line count to be exactly right, which only fine-tuning can promise. */
    val roughSsb get() = ssb && ssbLimit == null && rateFrom.value != "sharpened"
    private val ssb get() = mode.value == Mode.USB || mode.value == Mode.LSB
    private val ssbLimit = ScreenTiming.ssbLimit(Build.DEVICE)
    /** True when the dial is too high for this phone's screen to send clear SSB. */
    val ssbTooHigh get() = ssb && ssbLimit != null && dial.value > ssbLimit

    /** Goes to the ham band where SSB is clearest, leaving the sideband alone. */
    fun goWhereSsbWorks() {
        val m = mode.value
        pickBand(Bands.all.first { it.name == "2200 m" })
        if (program != Program.WSPR) { mode.value = m; dial.value = 137e3 }
    }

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

    fun resetDial() { places.clear(); band.reset(); mode.reset(); dial.reset(); settle(fresh = false) }

    fun resetAll() {
        listOf(micGain, wpm, message, repeat, beaconFirst, fullBrightness, chosen, step, text, wholePicture, callsign, grid).forEach { it.reset() }
        last.values.forEach { it.reset() }
        resetRate(); resetDial()
    }

    // ---- audio file

    var clipName by mutableStateOf<String?>(null); private set
    var clipLoading by mutableStateOf(false); private set
    var clipProblem by mutableStateOf<String?>(null); private set
    private var clipUri: Uri? = null
    private var clip: Clip? = null
    private val clips = java.io.File(app.cacheDir, "clips").apply { deleteRecursively() }
    private var clipRate = 0
    private val clipRateNeeded get() = lineRate.roundToInt().let { it / baseFactor(it) }
    val clipReady get() = clip != null && !clipLoading

    fun loadClip(uri: Uri, name: String, then: () -> Unit = {}) {
        clipLoading = true
        clipProblem = null
        val rate = clipRateNeeded
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                clips.mkdirs()
                val file = java.io.File.createTempFile("clip", ".pcm", clips)
                // Once it is open the file needn't keep its name, so nothing is left behind whatever happens next.
                runCatching { ClipLoader.load(app, uri, rate, file) }.also { file.delete() }
            }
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
        program == Program.WSPR && !Wspr.callOk(callsign.value) -> "Add your callsign first"
        program == Program.WSPR && !Wspr.gridOk(grid.value) -> "Add your grid square first"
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
     * The plan to draw. SSB and WSPR have to land very close, so they also allow for how fast the display is refreshing
     * right now, going by its own timestamps. A line rate typed in by hand is left alone.
     */
    fun planFor(trueRefresh: Double?): Plan {
        val ratio = (trueRefresh ?: return plan) / refresh.value
        return if ((program == Program.WSPR || ssb) && rateFrom.value != "entered" && abs(ratio - 1) < 0.01) plan.correctedFor(lineRate * ratio) else plan
    }

    fun modulator() = Modulator(plan, micGain.value.toDouble())

    fun source(): Source? = when (program) {
        Program.TONE -> Source.TwoTone
        Program.MIC -> Source.Mic
        Program.FILE -> clip?.let { Source.Recording(it) }
        Program.MESSAGE -> Source.Text(message.value, wpm.value, repeat.value)
        Program.KEY -> Source.HandKey
        Program.TEXT -> Source.Tones(Rtty.tones(text.value), repeat.value)
        Program.PICTURE -> picture?.let { Source.Tones(Sstv.tones(PictureLoader.pixels(it))) }
        Program.WSPR -> if (blocked == null) Source.Whisper(Wspr.encode(callsign.value, grid.value)) else null
    }

    /** What to do with the radio, in one line. */
    val radioTip: String get() = "Set your radio to ${dialText(plan.rfHz)} ${mode.value.name} and lay it on the screen"

    /** Saves the callsign and grid square, either of which can be blank. Returns what is wrong, if anything is. */
    fun setStation(call: String, square: String): String? {
        val c = call.trim().uppercase(); val g = square.trim().uppercase()
        if (c.isNotEmpty() && !Wspr.callOk(c)) return "That callsign doesn't look right. It should be like K1ABC."
        if (g.isNotEmpty() && !Wspr.gridOk(g)) return "That grid square doesn't look right. It should be like FN42."
        callsign.value = c; grid.value = g
        return null
    }

    // Settings saved by an older version may not go together any more.
    init { settle(fresh = false) }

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

/** The widest number around here, for choosing one text size that fits them all. */
val Rig.widestDialText: String get() = "%.1f".format(java.util.Locale.US, maxOf(band.value.hi, dial.value) / 1000)

val STEPS = listOf(100, 10, 1)
fun stepText(tenths: Int) = when (tenths) { 100 -> "10 kHz"; 10 -> "1 kHz"; else -> "0.1 kHz" }
