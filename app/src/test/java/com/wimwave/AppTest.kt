package com.wimwave

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.wimwave.dsp.*
import com.wimwave.ui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowDisplayManager
import java.io.File

/** Makes the test device look like a Pixel 11 with a fresh install. */
class Pixel11 : org.junit.rules.ExternalResource() {
    override fun before() {
        ShadowBuild.setDevice("cubs")
        fun mode(id: Int, hz: Float) = ShadowDisplayManager.ModeBuilder.modeBuilder(id).setWidth(1080).setHeight(2424).setRefreshRate(hz).build()
        ShadowDisplayManager.setSupportedModes(0, mode(0, 60f), mode(1, 120f))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h923dp-420dpi")
class AppTest {
    @get:Rule(order = 0) val pixel = Pixel11()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()
    private val rig get() = (rule.activity.application as WimwaveApp).rig
    private fun ui(b: () -> Unit) { rule.runOnUiThread(b); rule.waitForIdle() }
    private fun shot(n: String) { rule.waitForIdle(); rule.onRoot().captureRoboImage("build/shots/$n.png") }
    /** The newest window: a sheet or dialog, when one is open. */
    private fun shotTop(n: String) { val all = rule.onAllNodes(isRoot()); all[all.fetchSemanticsNodes().size - 1].captureRoboImage("build/shots/$n.png") }
    private fun tap(t: String) { rule.onNodeWithText(t).performClick(); rule.waitForIdle() }
    private fun opened() = org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity

    @Before fun fresh() = ui { rig.resetAll(); rig.welcomed.reset() }

    private fun walk(theme: String) {
        shot("$theme-1-welcome")
        tap("Get started"); shot("$theme-2-how")
        tap("Open the dial"); assertTrue(rig.welcomed.value); shot("$theme-3-main")
        assertEquals(2472 * 119.85, rig.lineRate, 0.01); assertEquals(1000e3, rig.plan.rfHz, 0.5)
        tap("Audio file"); shot("$theme-4-file"); rule.onNodeWithText("Transmit").assertIsNotEnabled()
        tap("Morse"); shot("$theme-5-cw"); tap("Digital"); shot("$theme-5b-digital"); tap("Sound"); assertEquals(Program.FILE, rig.program)
        rule.onNodeWithContentDescription("Settings").performClick()
        ui { rig.wpm.value = 25; rig.micGain.value = 12; rig.beaconFirst.value = true }; shot("$theme-6-settings")
        tap("Measure it"); shot("$theme-7-find")
        tap("Start the beacon"); assertNotNull(opened()); assertEquals(Job.FIND_BEACON, rig.job)
        ui { rig.outcome = Outcome.HeardBeacon }; shot("$theme-8-measure")
        ui { rig.outcome = Outcome.Failed("The phone couldn't hear the radio. Check it's still on the beacon, turn it up, and try again.") }; shot("$theme-8b-failed")
        tap("Do it by ear instead"); shot("$theme-8c-ear"); tap("Back")
        ui { rig.saveMeasurement(2468, 120.02); rig.outcome = Outcome.Measured }; shot("$theme-9-done")
        assertEquals("Measured with your radio", rig.rateNote)
    }

    @Test fun light() = walk("light")
    @Test @Config(qualifiers = "+night") fun dark() = walk("dark")

    @Test fun dialGoesAnywhere() {
        tap("Get started"); tap("Open the dial")
        val start = rig.dial.value
        // Holding keeps going. Letting go stops it.
        rule.onNodeWithContentDescription("Higher frequency").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(2500); rule.onNodeWithContentDescription("Higher frequency").performTouchInput { up() }; rule.waitForIdle()
        val held = rig.dial.value; assertTrue("held to $held", held >= start + 100e3)
        rule.mainClock.advanceTimeBy(1000); assertEquals(held, rig.dial.value, 0.1); ui { rig.tune(start) }
        rule.onNodeWithContentDescription("Higher frequency").performClick(); rule.waitForIdle()
        assertTrue(rig.dial.value > start)
        rule.onNodeWithContentDescription("Tuning dial").performTouchInput { swipeLeft(centerX + 200, centerX - 200) }; rule.waitForIdle()
        assertTrue("${rig.dial.value}", rig.dial.value > start + 50e3)
        rule.onNodeWithContentDescription("Tuning dial").performTouchInput { swipeRight(centerX - 100, centerX + 100) }; rule.waitForIdle()
        ui { assertNull(rig.enter(7180.0)) }; assertNull(rig.suggestion)
        assertEquals("40 m", rig.band.value.name); assertEquals(7180e3, rig.dial.value, 0.1); shot("light-a-40m")
        // Anywhere is fine. Out of the way places only get a gentle word.
        ui { assertNull(rig.enter(7050.0)) }; assertEquals("Voice on 40 m is usually 7128 to 7300", rig.suggestion); assertNull(rig.blocked); rule.onNodeWithText("Transmit").assertIsEnabled(); shot("light-a-suggest")
        ui { assertNull(rig.enter(6000.0)) }; assertTrue(rig.suggestion!!.startsWith("Between bands")); assertEquals("Near 60 m", rig.whereabouts); assertNull(rig.blocked); assertEquals(6000e3, rig.plan.rfHz, 0.5); shot("light-a-between")
        ui { assertNull(rig.enter(2500.0)); assertNotNull(rig.enter(50.0)); assertNotNull(rig.enter(99999.0)) }; assertEquals(2500e3, rig.dial.value, 0.1)
        // Tuning past the edge of a band carries on into whatever is next.
        ui { rig.pickBand(com.wimwave.dsp.Bands.all[0]); rig.step.value = 100; rig.tune(1700e3); repeat(12) { rig.step(1) } }; assertEquals("1820", rig.dialText()); assertEquals("160 m", rig.whereabouts); assertEquals(Mode.AM, rig.mode.value)
        ui { rig.pickBand(com.wimwave.dsp.Bands.all[0]); assertNull(rig.enter(7180.0)) }; assertEquals(Mode.LSB, rig.mode.value)
        rule.onNodeWithText("40 m").performClick(); rule.waitForIdle(); rule.onAllNodes(isRoot())[1].captureRoboImage("build/shots/light-b-bands.png")
        assertEquals(rig.dial.value, rig.plan.rfHz, 0.5)
        ui { rig.resetDial(); rig.step.reset(); repeat(3) { rig.step(1) } }; assertEquals(1030e3, rig.dial.value, 0.1); assertEquals(1030e3, rig.plan.rfHz, 0.5); assertFalse(rig.nudged)
        ui { rig.enter(1035.0) }; assertEquals(1036942.2, rig.plan.rfHz, 0.5); assertTrue(rig.nudged); ui { rig.enter(1030.0) }
        ui { rig.step.value = 1; rig.step(1) }; assertEquals("1030.1", rig.dialText())
        ui { rig.step.value = 10; rig.step(1) }; assertEquals("1031", rig.dialText()); ui { rig.step.value = 100; rig.step(-1) }; assertEquals("1030", rig.dialText())
        ui { repeat(300) { rig.step(1) } }; assertEquals("4030", rig.dialText()); ui { repeat(900) { rig.step(-1) } }; assertEquals("100", rig.dialText())
    }

    @Test fun fmOnTheDial() {
        tap("Get started"); tap("Open the dial"); tap("AM"); rule.waitForIdle(); shotTop("light-d-modes"); rule.onNodeWithText("Ham receivers. This is narrow FM").performClick(); rule.waitForIdle(); assertEquals(Mode.FM, rig.mode.value); assertEquals(1000e3, rig.plan.rfHz, 0.5); shot("light-d-fm")
        ui { assertNull(rig.enter(29600.0)) }; assertEquals("10 m", rig.band.value.name); assertEquals(Mode.FM, rig.mode.value); shot("light-d-fm10")
        ui { rig.pickBand(com.wimwave.dsp.Bands.all.first { it.name == "40 m" }) }; assertEquals(Mode.LSB, rig.mode.value)
    }

    @Test fun textAndPictures() {
        tap("Get started"); tap("Open the dial"); tap("Digital"); rule.mainClock.advanceTimeBy(1500); rule.waitForIdle()
        assertEquals(Program.TEXT, rig.program); assertEquals(Mode.AM, rig.mode.value); assertNull(rig.blocked); rule.onNodeWithText("Text to send").assertIsDisplayed(); shot("light-f-text")
        ui { rig.text.value = "\u263A" }; assertNotNull(rig.blocked); ui { rig.text.reset() }
        band("20 m"); assertEquals(Mode.LSB, rig.mode.value); assertEquals("14088", rig.dialText()); assertEquals(Program.TEXT, rig.program)
        band("AM broadcast"); ui { rig.pickMode(Mode.FM) }; assertEquals(Program.TEXT, rig.program); ui { rig.pickMode(Mode.AM) }
        rule.onNodeWithText("Picture").performScrollTo(); tap("Picture"); assertEquals("Choose a picture first", rig.blocked)
        // A tall picture: filled, then with bars.
        val f = java.io.File(rule.activity.cacheDir, "p.png"); val b = android.graphics.Bitmap.createBitmap(900, 1600, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(b).apply { val p = android.graphics.Paint(1); p.shader = android.graphics.LinearGradient(0f, 0f, 0f, 1600f, intArrayOf(0xFF27448A.toInt(), 0xFFE58A5C.toInt(), 0xFF2B5D3A.toInt()), null, android.graphics.Shader.TileMode.CLAMP); drawPaint(p)
            p.shader = null; p.color = 0xFFFFE9A8.toInt(); drawCircle(560f, 760f, 130f, p); p.color = 0xFF173B2A.toInt(); drawRect(0f, 980f, 900f, 1600f, p) }
        val whole = com.wimwave.audio.PictureLoader.fit(b, true); val full = com.wimwave.audio.PictureLoader.fit(b, false)
        assertEquals(0xFF000000.toInt(), whole.getPixel(5, 120)); assertNotEquals(0xFF000000.toInt(), full.getPixel(5, 120)); assertEquals(320, full.width); assertEquals(240, full.height)
        f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        ui { rig.loadPicture(android.net.Uri.fromFile(f)) }; rule.waitUntil(8000) { !rig.pictureLoading }
        println("PICTURE ${rig.pictureProblem} ${rig.picture}")
        if (rig.picture != null) { assertNull(rig.blocked); rule.onNodeWithText("Picture").performScrollTo(); rule.onNodeWithText("Change picture").performScrollTo(); shot("light-f-picture") }
    }

    private fun band(n: String) = ui { rig.pickBand(com.wimwave.dsp.Bands.all.first { it.name == n }) }

    @Test fun wspr() {
        tap("Get started"); tap("Open the dial"); tap("Digital"); rule.onNodeWithText("WSPR").performScrollTo(); tap("WSPR"); assertEquals(Mode.AM, rig.mode.value); assertEquals("Add your callsign first", rig.blocked); rule.onNodeWithText("Transmit").assertIsNotEnabled()
        rule.mainClock.advanceTimeBy(1500); 
        rule.onNodeWithText("Add").assertIsDisplayed()
        ui { assertNotNull(rig.setStation("HELLO", "FN42")); assertNotNull(rig.setStation("K1ABC", "ZZ99")); assertEquals("", rig.callsign.value); assertNull(rig.setStation("k1abc ", "fn42")) }
        assertNull(rig.blocked); assertTrue(rig.source() is com.wimwave.audio.Source.Whisper); rule.onNodeWithText("From K1ABC in FN42").assertIsDisplayed(); shot("light-e-am")
        band("30 m"); assertEquals(Mode.USB, rig.mode.value); assertEquals("10138.7", rig.dialText()); assertEquals(Program.WSPR, rig.program); assertFalse(rig.nudged)
        band("40 m"); assertEquals("7038.6", rig.dialText()); shot("light-e-40m")
        // One tap to each usual spot, sideband and all. Anything else is still fine.
        assertEquals(14, rig.presets(Program.WSPR).size); for (x in rig.presets(Program.WSPR).drop(1)) { ui { rig.use(x) }; assertTrue(rig.isAt(x)); assertEquals(Mode.USB, rig.mode.value); assertNull("${x.band.name}", rig.suggestion); assertFalse(rig.nudged) }
        rule.onNodeWithText("20 m").performScrollTo(); tap("20 m"); assertEquals("14095.6", rig.dialText()); ui { rig.pickMode(Mode.LSB) }; assertEquals("WSPR on 20 m is usually 14095.6 USB", rig.suggestion); assertNull(rig.blocked)
        for (p in listOf(Program.PICTURE, Program.TEXT)) { ui { rig.choose(p) }; for (x in rig.presets(p).drop(1)) { ui { rig.use(x) }; assertNull("$p ${x.band.name}", rig.suggestion); assertFalse("$p ${x.band.name}", rig.nudged) } }
        ui { rig.choose(Program.PICTURE) }; assertEquals(listOf(Mode.LSB, Mode.USB), listOf("40 m", "20 m").map { n -> rig.presets(Program.PICTURE).first { it.band.name == n }.mode }); assertTrue(rig.presets(Program.MIC).isEmpty())
        ui { rig.choose(Program.WSPR) }
        rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle(); shot("light-e-settings")
        rule.onNodeWithContentDescription("Reset Callsign").performClick(); rule.waitForIdle(); assertEquals("", rig.callsign.value); assertEquals("FN42", rig.grid.value)
    }

    /** Each tab keeps its own place, and nothing in one can leave another in a state that makes no sense. */
    @Test fun tabsKeepTheirPlace() {
        // The AM band has one dial. Whatever is tuned in stays tuned in.
        ui { rig.tune(1240e3); rig.pickTab(Tab.DIGITAL) }; assertEquals("1240", rig.dialText()); assertEquals(Mode.AM, rig.mode.value)
        ui { rig.pickTab(Tab.MORSE) }; assertEquals("1240", rig.dialText()); assertEquals(Mode.CW, rig.mode.value); ui { rig.pickTab(Tab.SOUND) }; assertEquals(Mode.AM, rig.mode.value); assertEquals("1240", rig.dialText())
        band("20 m"); assertEquals(Mode.USB, rig.mode.value); ui { rig.tune(14230e3); rig.choose(Program.MIC); rig.pickTab(Tab.DIGITAL) }
        assertEquals(Program.TEXT, rig.program); assertEquals(Mode.LSB, rig.mode.value); assertEquals("14088", rig.dialText())
        ui { rig.pickTab(Tab.SOUND) }; assertEquals(Program.MIC, rig.program); assertEquals(Mode.USB, rig.mode.value); assertEquals("14230", rig.dialText())
        band("30 m"); assertNull(rig.blocked); assertEquals("30 m is usually Morse and text", rig.suggestion)
        for (b in com.wimwave.dsp.Bands.all) for (t in Tab.entries) for (p in Program.entries.filter { it.tab == t }) { ui { rig.pickBand(b); rig.pickTab(t); rig.choose(p) }
            assertTrue("${b.name} $p", rig.mode.value in rig.modes); assertTrue("${b.name} $p ${rig.dial.value}", rig.dial.value in b) }
    }

    /** Pretends the keyboard is up, or not. */
    private fun keyboard(px: Int) = ui { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(rule.activity.window.decorView,
        androidx.core.view.WindowInsetsCompat.Builder().setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, px)).setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), px > 0).build()) }

    /** Whatever is being typed has to stay between the top of the page and the keyboard. */
    @Test fun typingStaysInSight() {
        val kb = 920; tap("Get started"); tap("Open the dial"); val tall = rule.onAllNodes(isRoot())[0].fetchSemanticsNode().size.height
        fun clear(label: String, name: String) { rule.mainClock.advanceTimeBy(1200); rule.waitForIdle(); val n = rule.onNodeWithText(label).fetchSemanticsNode(); val b = n.boundsInRoot
            println("TYPING $name: field ${b.top.toInt()} to ${b.bottom.toInt()}, keyboard from ${tall - kb}"); assertTrue("$name $b", b.height >= n.size.height - 2 && b.top >= 0 && b.bottom <= tall - kb); rule.onAllNodes(isRoot())[0].captureRoboImage("build/shots/light-k-$name.png") }
        tap("Digital"); rule.onNodeWithText("Text to send").performClick(); keyboard(kb); clear("Text to send", "text")
        ui { rig.text.value = "CQ CQ CQ DE K1ABC K1ABC K1ABC. THE WEATHER HERE IS COLD AND CLEAR AND THE BAND IS WIDE OPEN. HOW COPY? " .repeat(2) }; clear("Text to send", "long")
        rule.onNodeWithText("Transmit").assertIsDisplayed(); keyboard(0); rule.mainClock.advanceTimeBy(800); rule.onNodeWithContentDescription("Tuning dial").assertIsDisplayed()
        tap("Morse"); rule.onNodeWithText("Message").performClick(); keyboard(kb); clear("Message", "morse"); keyboard(0); rule.mainClock.advanceTimeBy(800); rule.waitForIdle()
        rule.onNodeWithText("1000").performClick(); keyboard(kb); clear("Frequency in kHz", "frequency")
        rule.onNodeWithText("Frequency in kHz").performTextInput("9999999"); tap("Go"); clear("Frequency in kHz", "wrong"); tap("Cancel"); keyboard(0)
        rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle(); rule.onAllNodesWithText("Add")[0].performClick(); keyboard(kb); clear("Callsign", "callsign"); clear("Grid square", "grid")
        rule.onNodeWithText("Callsign").performTextInput("k1abc"); rule.onNodeWithText("Grid square").performTextInput("fn42"); tap("Save"); assertEquals("K1ABC", rig.callsign.value); assertEquals("FN42", rig.grid.value)
        keyboard(0); tap("Enter a value"); keyboard(kb); clear("Lines a second", "rate"); tap("Cancel")
    }

    /** Full brightness belongs to the transmit screen alone, and only when it's wanted. */
    @Test fun brightness() {
        fun whileSending(): Float { val c = org.robolectric.Robolectric.buildActivity(OnAirActivity::class.java).create(); return c.get().window.attributes.screenBrightness.also { c.destroy() } }
        ui { rig.start(Job.SEND) }; assertTrue(rig.fullBrightness.value); assertEquals(1f, whileSending(), 0f)
        tap("Get started"); tap("Open the dial"); rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Full brightness").performScrollTo(); shot("light-m-brightness")
        ui { rig.fullBrightness.value = false }; assertEquals(-1f, whileSending(), 0f); assertEquals(-1f, rule.activity.window.attributes.screenBrightness, 0f)
        rule.onNodeWithContentDescription("Reset Full brightness").performScrollTo().performClick(); rule.waitForIdle(); assertTrue(rig.fullBrightness.value)
    }

    @Test fun stepKeysOnTheDial() {
        tap("Get started"); tap("Open the dial"); ui { rig.tune(1030e3) }; shot("light-c-1030")
        tap("0.1 kHz"); rule.onNodeWithContentDescription("Higher frequency").performClick(); rule.waitForIdle(); assertEquals("1030.1", rig.dialText()); shot("light-c-fine")
    }

    @Test fun eachSettingResetsAlone() {
        ui { rig.saveMeasurement(2468, 120.0); rig.wpm.value = 30; rig.micGain.value = 3; rig.repeat.value = true; rig.message.value = "HI" }
        tap("Get started"); tap("Open the dial")
        rule.onNodeWithContentDescription("Settings").performClick()
        rule.onNodeWithContentDescription("Reset Morse speed").performScrollTo().performClick(); rule.waitForIdle()
        assertEquals(18, rig.wpm.value); assertEquals(3, rig.micGain.value)
        rule.onNodeWithContentDescription("Reset Morse speed").assertDoesNotExist()
        for (n in listOf("Microphone boost", "Morse message", "Repeat messages")) rule.onNodeWithContentDescription("Reset $n").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(listOf(rig.micGain, rig.message, rig.repeat).none { it.changed }); assertEquals(2468, rig.lines.value)
        rule.onNodeWithContentDescription("Reset Line rate").performScrollTo().performClick(); rule.waitForIdle()
        assertEquals(2472 * 119.85, rig.lineRate, 0.01); assertEquals("Expected for the Pixel 11", rig.rateNote)
        ui { assertNull(rig.enterRate(296000.0)) }; assertEquals(296000.0, rig.lineRate, 0.01); assertEquals("Entered by you", rig.rateNote)
        assertNotNull(rig.enterRate(1000.0)); assertNotNull(rig.enterRate(900000.0)); assertEquals(296000.0, rig.lineRate, 0.01)
        ui { rig.wpm.value = 9 }
        rule.onNodeWithText("Reset all settings").performScrollTo().performClick(); tap("Reset all"); assertEquals(18, rig.wpm.value)
    }

    @Test fun fineTuning() {
        tap("Get started"); tap("Open the dial"); rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle(); rule.onNodeWithText("Fine-tune").performScrollTo().performClick(); rule.waitForIdle()
        shot("light-s-how"); tap("Start"); assertNotNull(opened()); assertEquals(Job.SHARPEN, rig.job); assertTrue(rig.sharpenAt in 1800e3..2000e3)
        ui { rig.saveSharpened(2470, 119.9); rig.outcome = Outcome.Note("Fine-tuned.") }
        assertEquals("Fine-tuned for SSB", rig.rateNote); assertEquals(2470 * 119.9, rig.lineRate, 0.01)
        ui { rig.resetRate() }; assertEquals(2472 * 119.85, rig.lineRate, 0.01)
    }

    /** This phone's screen is too unsteady for SSB except low down, so the app says so and offers the way there. */
    @Test fun whereSsbWorks() {
        tap("Get started"); tap("Open the dial"); val hint = "SSB is rough up here. Try 2200 m"
        rule.onNodeWithText(hint).assertDoesNotExist()
        ui { rig.pickBand(com.wimwave.dsp.Bands.all.first { it.name == "160 m" }) }; assertEquals(Mode.LSB, rig.mode.value); shot("light-u-rough")
        tap(hint); assertEquals(137e3, rig.dial.value, 0.1); assertEquals("2200 m", rig.band.value.name); assertEquals(Mode.LSB, rig.mode.value); assertEquals(137e3, rig.plan.rfHz, 0.5)
        rule.onNodeWithText(hint).assertDoesNotExist(); rule.onNodeWithText("Transmit").assertIsEnabled(); shot("light-u-2200")
        // SSB follows the display's own rate while sending. AM stays put, since its two copies have to line up.
        fun lands(p: com.wimwave.dsp.Plan, real: Double) = p.n * real + p.side * p.offsetHz * real / rig.lineRate
        assertEquals(137e3, lands(rig.planFor(119.88), 2472 * 119.88), 0.01)
        ui { rig.pickMode(Mode.AM) }; assertSame(rig.plan, rig.planFor(119.88))
    }

    /** A long recording plays to its last sample, and starts over when asked. */
    @Test fun longSongsPlayToTheEnd() {
        val rate = 49378; val length = rate * 600 + 123
        val file = java.io.File.createTempFile("clip", ".pcm")
        fun at(i: Int) = ((i * 7919L) % 60000 - 30000) / 32768f
        val clip = com.wimwave.audio.ClipWriter(file).use { w -> for (i in 0 until length) w.add(at(i)); w.finish() }.also { file.delete() }
        assertEquals(length, clip.size)
        val feed = com.wimwave.audio.SampleFeed(com.wimwave.audio.Source.Recording(clip), rate)
        for (i in 0 until length) { if (i % 9973 == 0) assertFalse(feed.finished); if (kotlin.math.abs(feed.next() - at(i)) > 1e-4) fail("sample $i") }
        assertTrue(feed.finished); assertEquals(0f, feed.next(), 0f); feed.rewind(); assertFalse(feed.finished); assertEquals(at(0), feed.next(), 1e-4f)
    }

    /** Nothing ends a transmission but its own end or the Stop button. */
    @Test fun nothingStopsByItself() {
        ui { rig.start(Job.SEND) }
        val c = org.robolectric.Robolectric.buildActivity(OnAirActivity::class.java).create().start().resume()
        repeat(4) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(20)) }
        assertFalse(c.get().isFinishing); assertNull(rig.outcome); c.get().finish()
    }

    /** Every picture has to land on its own refresh, although the times are out by 50 microseconds or so. */
    @Test fun everyPictureGetsItsOwnRefresh() {
        val r = java.util.Random(3); val real = 1e9 / 119.848; val asked = 1e9 / 119.85
        fun shown(ask: (Long) -> Long) = (0 until 5000).map { i -> kotlin.math.ceil(ask((i * real + r.nextGaussian() * 46_000).toLong()) / real).toInt() }.toSet().size
        assertEquals(5000, shown { com.wimwave.dsp.askFor(it, asked) })
        assertTrue(shown { it } < 4500)
        // Whatever the gap between the wake-up and the refresh, consecutive pictures get consecutive refreshes.
        for (gap in listOf(0.0, 0.3, 0.5, 0.6, 0.61, 0.9)) {
            val p = com.wimwave.dsp.SlotPicker(asked); val c = com.wimwave.dsp.RefreshClock(119.85)
            val steps = (1..3000).map { i -> c.add(p.pick((i * real + r.nextGaussian() * 46_000).toLong(), LongArray(6) { ((i + it + gap) * real).toLong() })) }
            assertTrue("$gap", steps.all { it == 1 })
        }
    }

    /** The way this phone's timestamps really go: 120 Hz for four seconds, a stumble, and then the truth. */
    @Test fun refreshIsMeasuredPastTheStumble() {
        val c = com.wimwave.dsp.RefreshClock(119.85); var t = 1_000_000_000L; c.add(t); var n = 0L
        fun go(us: Double) { t += (us * 1000).toLong(); n += c.add(t) }
        go(16622.0); repeat(58) { go(8320.0) }; go(14418.0); repeat(449) { go(8320.0) }; go(5032.0); go(5518.0); repeat(5) { go(8344.0) }; go(14431.0)
        repeat(100) { go(8343.9) }; assertNull(c.hz)
        repeat(3000) { go(8343.9 + if (it % 2 == 0) 40 else -40); c.hz?.let { h -> assertEquals(119.848, h, 0.01) } }
        go(16687.8); assertEquals(119.848, c.hz!!, 0.003)
    }

    @Test fun recording() {
        tap("Get started"); tap("Open the dial"); rule.onNodeWithContentDescription("Settings").performClick(); rule.waitForIdle(); rule.onNodeWithText("Fine-tune").performScrollTo().performClick(); rule.waitForIdle()
        tap("No clean note? Record it"); shot("light-t-record"); tap("1850 kHz"); assertEquals(1850e3, rig.recordAt, 0.1); tap("480 kHz")
        org.robolectric.Shadows.shadowOf(rule.activity.application).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        tap("Record"); assertNotNull(opened()); assertEquals(Job.RECORD, rig.job)
        val sound = FloatArray(1000) { kotlin.math.sin(it * 0.1).toFloat() * 0.01f }
        com.wimwave.audio.Wav.write(rig.recording, sound, 48000, "dial=480000.0\nframes=0,8333")
        val b = java.nio.ByteBuffer.wrap(rig.recording.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(b.capacity() - 8, b.getInt(4)); assertEquals(2000, b.getInt(40)); assertTrue((0 until 1000).maxOf { b.getShort(44 + 2 * it).toInt() } > 31000)
        assertTrue(String(rig.recording.readBytes().copyOfRange(2044, b.capacity())).startsWith("wimw")); assertTrue(String(rig.recording.readBytes()).contains("frames=0,8333"))
        ui { rig.outcome = Outcome.Recorded }; shot("light-t-recorded"); tap("Share the recording")
        val chosen = opened(); assertEquals(android.content.Intent.ACTION_CHOOSER, chosen.action)
        @Suppress("DEPRECATION") val send = chosen.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals("content://com.wimwave.files/recordings/wimwave-recording.wav", send.clipData!!.getItemAt(0).uri.toString())
    }

    @Test fun worksWithoutMeasuring() {
        tap("Get started"); tap("Open the dial"); tap("Transmit"); assertNotNull(opened()); assertEquals(Job.SEND, rig.job)
        val a = org.robolectric.Robolectric.buildActivity(OnAirActivity::class.java).create().start().resume().get(); assertFalse(a.isFinishing)
        val before = rig.dial.value
        a.onKeyDown(android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue(rig.dial.value > before); a.finish()
        // Going from the beacon to a program has to stay where the radio already is.
        ui { rig.tuneToBeacon() }; assertEquals(1036942.2, rig.dial.value, 0.5); assertEquals(rig.lineRate / 2, rig.plan.offsetHz, 0.5); assertEquals("1036.9", rig.dialText())
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h923dp-420dpi")
class RailTest {
    @get:Rule(order = 0) val pixel = Pixel11()
    @get:Rule(order = 1) val rule = createComposeRule()

    private fun rail(name: String, job: Job, tweak: (Rig, OnAirState) -> Unit = { _, _ -> }) {
        val rig = (ApplicationProvider.getApplicationContext<android.app.Application>() as WimwaveApp).rig
        rig.resetAll()
        val st = OnAirState(job); tweak(rig, st)
        val rows = ByteArray(2424)
        (if (job == Job.SEND) ScreenFrames(rig.lines.value, 2424, rig.modulator(), 120.0) else ScreenFrames(rig.lines.value, 2424, null, 120.0)).let { f -> var i = 0; repeat(30) { f.render(rows) { kotlin.math.sin(i++ * 0.09).toFloat() * 0.2f } } }
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                Canvas(Modifier.fillMaxSize()) { for (y in 0 until size.height.toInt()) { val v = (rows[y.coerceAtMost(2423)].toInt() and 255) / 255f; drawRect(Color(v, v, v), Offset(0f, y.toFloat()), Size(size.width, 1f)) } }
                Box(Modifier.align(androidx.compose.ui.Alignment.CenterEnd).width(RAIL_WIDTH_DP.dp).fillMaxHeight()) { WimwaveTheme(dark = true) { OnAirRail(rig, st, {}, {}, {}, { rig.step(it) }, {}) } }
            }
        }
        rule.onRoot().captureRoboImage("build/shots/rail-$name.png")
    }
    @Test fun send() = rail("send", Job.SEND)
    /** The fields from the station dialog, which the test tools can't photograph while the dialog itself is open. */
    @Test fun station() { rule.setContent { WimwaveTheme(dark = false) { Box(Modifier.background(com.wimwave.ui.LocalFinish.current.raised).padding(24.dp)) { com.wimwave.ui.StationFields("K1ABC", {}, "ZZ99", {}, "That grid square doesn't look right. It should be like FN42.", {}) } } }; rule.onRoot().captureRoboImage("build/shots/station.png") }
    @Test fun nudged() = rail("nudged", Job.SEND) { r, _ -> r.enter(1035.0); r.step.value = 10 }
    @Test fun wsprWaiting() = rail("wspr", Job.SEND) { r, st -> r.callsign.value = "K1ABC"; r.grid.value = "FN42"; r.choose(Program.WSPR); st.startsIn = 47 }
    @Test fun pictureSending() = rail("picture", Job.SEND) { r, st -> r.choose(Program.PICTURE); st.left = 28 }
    @Test fun recordingRail() = rail("record", Job.RECORD) { _, s -> s.progress = 0.4f }
    @Test fun sharpen() = rail("sharpen", Job.SHARPEN) { _, s -> s.trying = 2455 }
    @Test fun hidden() = rail("hidden", Job.SEND) { _, s -> s.controls = false }
    @Test fun keysStayPut() {
        rail("40m", Job.SEND) { r, _ -> r.enter(7195.0); r.pickMode(Mode.LSB) }
        val rig = (ApplicationProvider.getApplicationContext<android.app.Application>() as WimwaveApp).rig
        fun spots() = listOf("Higher frequency", "Lower frequency").map { rule.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() }
        val first = spots()
        repeat(12) { rule.onNodeWithContentDescription("Higher frequency").performClick(); rule.waitForIdle(); assertEquals(first, spots()); if (it == 5) { rig.step.value = 1; rule.waitForIdle() } }; rule.onRoot().captureRoboImage("build/shots/rail-fine.png")
    }
    @Test fun beacon() = rail("beacon", Job.BEACON) { _, s -> s.sending = false }
    @Test fun find() = rail("find", Job.FIND_BEACON)
    @Test fun measure() = rail("measure", Job.MEASURE) { _, s -> s.progress = 0.62f }
    @Test fun match() = rail("match", Job.MATCH) { _, s -> s.trying = 2736 }
}
