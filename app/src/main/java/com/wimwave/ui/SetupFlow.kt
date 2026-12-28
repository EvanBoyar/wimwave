package com.wimwave.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.wimwave.Job
import com.wimwave.R
import com.wimwave.Rig
import com.wimwave.khz
import kotlin.math.roundToInt

/** The welcome, and the optional steps that measure the screen with a radio. */
@Composable
fun SetupFlow(rig: Rig, page: Page, problem: String?, go: (Page) -> Unit, leave: () -> Unit) {
    val f = LocalFinish.current
    var denied by remember(page) { mutableStateOf(false) }
    val mic = rememberMic { denied = true }
    val ctx = LocalContext.current
    fun share() {
        val file = FileProvider.getUriForFile(ctx, "com.wimwave.files", rig.recording)
        val send = Intent(Intent.ACTION_SEND).setType("audio/x-wav").putExtra(Intent.EXTRA_STREAM, file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, file)
        ctx.startActivity(Intent.createChooser(send, "Share the recording"))
    }
    when (page) {
        Page.WELCOME -> Step(
            picture = { RadioOnPhone(waves = true) }, title = "Your screen is a radio transmitter",
            action = "Get started", onAction = { go(Page.HOW) },
        ) {
            Body("Wimwave draws fast stripes that a nearby AM radio picks up as sound. The range is a few centimeters.")
            Body("The stripes flicker. Don't look at them if flashing lights can give you seizures.", quiet = true)
        }
        Page.HOW -> Step(
            picture = { RadioOnPhone(waves = false) }, title = "How to send",
            action = "Open the dial", onAction = leave,
        ) {
            Numbered(1, "Pick a frequency on the phone and tune an AM radio to match.")
            Numbered(2, "Tap Transmit and lay the radio flat on the stripes.")
            Numbered(3, "Nothing yet? Tap Beacon and turn the radio's dial until you hear beeps. Small radios are often off by 100 or more.")
        }
        Page.FIND -> Step(
            picture = { RadioOnPhone(waves = false) }, title = "Find the beacon",
            action = "Start the beacon", onAction = { rig.start(Job.FIND_BEACON) }, other = "Cancel", onOther = { go(Page.SETTINGS) },
        ) {
            Numbered(1, "Switch your radio to AM and turn it up.")
            Numbered(2, "Start the beacon and lay the radio flat on the stripes.")
            Numbered(3, "Turn the radio's dial slowly until you hear one long beep and two short ones.")
        }
        Page.MEASURE -> Step(
            picture = { Listening() }, title = "Let the phone listen",
            action = if (problem == null) "Measure" else "Try again", onAction = { denied = false; mic { rig.start(Job.MEASURE) } },
            other = if (problem == null) "Cancel" else "Do it by ear instead", onOther = { go(if (problem == null) Page.SETTINGS else Page.STATION) },
        ) {
            if (problem != null) { Note(problem); Spacer(Modifier.height(16.dp)) }
            if (denied) { Note("This step needs the microphone. Allow it in your phone's settings, then come back."); Spacer(Modifier.height(16.dp)) }
            Body("Leave the radio on the beacon, with no earphones plugged in. The phone plays a pattern through it, listens for about ten seconds, and works out your screen's exact speed.")
            Body("That's what makes the numbers on the dial true. Nothing is saved or sent anywhere.", quiet = true)
        }
        Page.STATION -> {
            var text by remember { mutableStateOf("") }
            val khz = text.trim().toDoubleOrNull()?.takeIf { it in 530.0..1700.0 }
            Step(picture = null, title = "Measure by ear", action = "Start", enabled = khz != null, onAction = { khz?.let { rig.start(Job.MATCH, it * 1000) } },
                other = "Back", onOther = { go(Page.MEASURE) }) {
                Numbered(1, "Tune your radio to an AM station you know. A fainter one works best.")
                Numbered(2, "Enter its frequency here.")
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().staysInView().padding(start = 32.dp, bottom = 16.dp), singleLine = true, textStyle = fieldText, colors = textFieldColors(),
                    label = { Text("Station in kHz") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Numbered(3, "Lay the radio on the stripes and tap I hear it when a warble plays over the station. It repeats once more, slowly, to narrow it down.")
            }
        }
        Page.SHARPEN -> Step(picture = null, title = "Fine-tune for SSB", action = "Start", onAction = { rig.start(Job.SHARPEN) }, other = "Cancel", onOther = { go(Page.SETTINGS) }) {
            Body("AM and FM still sound fine when the phone is slightly wrong about how many lines your screen draws. SSB doesn't. This sets the number by ear.")
            Numbered(1, "Set an SSB radio to ${khz(rig.sharpenAt)} kHz LSB, with its antenna on the screen.")
            Numbered(2, "Tap Start. The phone sends one steady whistle.")
            Numbered(3, "Tap the arrows one step at a time. A rough or doubled note means you're one line off. Silence means you're further away.")
            Numbered(4, "When it's a single clean note, tap It's clean.")
            Body("The volume keys work as arrows too.", quiet = true)
            QuietButton("No clean note? Record it", Modifier.offset(x = (-12).dp)) { go(Page.RECORD) }
        }
        Page.RECORD -> Step(picture = null, title = "Record the radio", action = "Record", onAction = { denied = false; mic { rig.start(Job.RECORD) } }, other = "Back", onOther = { go(Page.SHARPEN) }) {
            if (denied) { Note("This step needs the microphone. Allow it in your phone's settings, then come back."); Spacer(Modifier.height(16.dp)) }
            Body("If no count gives a clean note, your screen's clock may be wandering. This records what the radio hears, along with the screen's own timing, so it can be studied.")
            Numbered(1, "Set the radio to this frequency in LSB, with its antenna on the screen.")
            Keys(listOf(480, 1850), (rig.recordAt / 1000).roundToInt(), { "$it kHz" }, Modifier.padding(start = 32.dp, bottom = 16.dp)) { rig.recordAt = it * 1000.0 }
            Numbered(2, "Turn the radio up and keep the room quiet, with the phone close to its speaker.")
            Numbered(3, "Tap Record and wait 45 seconds. A whistle should come and go.")
            Body("Try 480 first. The file stays on your phone unless you share it.", quiet = true)
        }
        Page.RECORDED -> Step(picture = null, title = "Recorded", action = "Share the recording", onAction = { share() }, other = "Record again", onOther = { go(Page.RECORD) }) {
            Body("The file has 45 seconds of sound from the phone's mic, and your screen's timing.")
            Body("If you didn't hear a whistle at any point, turn the radio up or try the other frequency before sharing it.", quiet = true)
        }
        else -> Step(
            picture = { DialPicture() }, title = "Measured",
            action = "Open the dial", onAction = leave, other = "Measure again", onOther = { go(Page.FIND) },
        ) {
            Body("Your screen draws ${"%,d".format(rig.lineRate.roundToInt())} lines a second. The dial now uses that.")
            Body("The beacon is at ${rig.beaconSpots.joinToString(", ") { (it / 1000).roundToInt().toString() }} kHz. If your radio showed something else, its own dial is off by that much.", quiet = true)
        }
    }
}

@Composable
private fun Step(picture: (@Composable () -> Unit)?, title: String, action: String, onAction: () -> Unit, enabled: Boolean = true, other: String? = null, onOther: () -> Unit = {}, body: @Composable ColumnScope.() -> Unit) {
    val f = LocalFinish.current
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (picture != null) Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(f.glassTop, f.glassBottom))).statusBarsPadding().height(300.dp)) { picture() }
            else Spacer(Modifier.statusBarsPadding().height(24.dp))
            Column(Modifier.padding(horizontal = 24.dp, vertical = 28.dp)) {
                Text(title, style = Type.title, color = f.ink, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(16.dp))
                body()
            }
        }
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = if (other == null) 24.dp else 8.dp)) {
            BigButton(action, Modifier.fillMaxWidth(), enabled = enabled, onClick = onAction)
            if (other != null) QuietButton(other, Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp), onOther)
        }
    }
}

@Composable
private fun Body(text: String, quiet: Boolean = false) =
    Text(text, style = if (quiet) Type.small else Type.body, color = LocalFinish.current.let { if (quiet) it.quiet else it.ink }, modifier = Modifier.padding(bottom = 14.dp))

@Composable
private fun Numbered(n: Int, text: String) = Row(Modifier.padding(bottom = 16.dp)) {
    val f = LocalFinish.current
    Text("$n", style = Type.dial.copy(fontSize = Type.heading.fontSize * 1.15f, lineHeight = Type.body.lineHeight), color = f.blue, modifier = Modifier.width(32.dp))
    Text(text, style = Type.body, color = f.ink)
}

// ---- pictures, drawn in the dial's own light

private fun DrawScope.glow(f: Finish, at: Offset, r: Float) = drawRect(Brush.radialGradient(listOf(f.glow.copy(alpha = 0.7f), f.glow.copy(alpha = 0f)), at, r))

private fun DrawScope.phone(f: Finish, left: Float, top: Float, w: Float, h: Float) {
    val r = 18.dp.toPx(); val b = 5.dp.toPx()
    drawRoundRect(Color(0xFF05141F), Offset(left, top), Size(w, h), CornerRadius(r))
    val pitch = 7.dp.toPx()
    clipRect(left + b, top + b, left + w - b, top + h - b) {
        drawRoundRect(Color(0xFF9FB2BE), Offset(left + b, top + b), Size(w - 2 * b, h - 2 * b), CornerRadius(r - b))
        var y = top + b
        while (y < top + h) { drawRect(Color(0xFF14222C), Offset(left + b, y), Size(w - 2 * b, pitch / 2)); y += pitch }
    }
    drawRoundRect(f.lettering.copy(alpha = 0.6f), Offset(left, top), Size(w, h), CornerRadius(r), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
}

private fun DrawScope.radio(f: Finish, left: Float, top: Float, w: Float, h: Float) {
    drawRoundRect(Color(0xFFE3E6E8), Offset(left, top), Size(w, h), CornerRadius(9.dp.toPx()))
    val m = 8.dp.toPx()
    drawRoundRect(f.glassTop, Offset(left + m, top + m), Size(w - 2 * m, h * 0.3f), CornerRadius(3.dp.toPx()))
    for (i in 0..8) drawLine(f.lettering, Offset(left + m * 1.8f + i * (w - 3.6f * m) / 8, top + m + h * 0.17f), Offset(left + m * 1.8f + i * (w - 3.6f * m) / 8, top + m + h * 0.25f), 1.dp.toPx())
    drawRect(f.pointer, Offset(left + w * 0.6f, top + m), Size(2.dp.toPx(), h * 0.3f))
    val d = 2.dp.toPx()
    for (r in 0..4) for (c in 0..12) drawCircle(Color(0xFF6F7C84), d / 2 + 0.3f, Offset(left + w * 0.12f + c * w * 0.063f, top + h * 0.5f + r * h * 0.09f))
}

@Composable
private fun RadioOnPhone(waves: Boolean) {
    val f = LocalFinish.current
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(size.width / 2, size.height / 2)
        glow(f, c, size.width * 0.6f)
        val w = 132.dp.toPx(); val h = 256.dp.toPx()
        phone(f, c.x - w / 2, c.y - h / 2, w, h)
        val rw = 156.dp.toPx(); val rh = 96.dp.toPx()
        rotate(-7f, c) { radio(f, c.x - rw / 2, c.y - rh / 2 + 6.dp.toPx(), rw, rh) }
        if (waves) for (side in listOf(-1, 1)) for (i in 0..2) {
            val r = (22 + i * 17).dp.toPx()
            val o = Offset(c.x + side * (rw / 2 + 2.dp.toPx()), c.y)
            drawArc(f.lettering.copy(alpha = 0.9f - i * 0.26f), if (side > 0) -34f else 146f, 68f, false, o - Offset(r, r), Size(2 * r, 2 * r),
                style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
    }
}

@Composable
private fun Listening() {
    val f = LocalFinish.current
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(size.width / 2, size.height / 2)
        glow(f, c, size.width * 0.6f)
        val rw = 176.dp.toPx(); val rh = 108.dp.toPx()
        radio(f, c.x - rw / 2, 46.dp.toPx(), rw, rh)
        // The same burst twice, the second one later: this is what the phone listens for.
        val y = size.height - 74.dp.toPx(); val span = size.width * 0.74f; val x0 = c.x - span / 2
        drawLine(f.lettering.copy(alpha = 0.35f), Offset(x0, y), Offset(x0 + span, y), 1.dp.toPx())
        for ((k, start) in listOf(0.06f, 0.56f).withIndex()) for (i in 0..15) {
            val t = i / 15f
            val a = kotlin.math.sin(Math.PI * t).toFloat() * (0.45f + 0.55f * kotlin.math.abs(kotlin.math.sin(i * 1.9)).toFloat()) * 34.dp.toPx()
            val x = x0 + span * (start + t * 0.38f)
            drawLine(if (k == 0) f.lettering else f.pointer, Offset(x, y - a), Offset(x, y + a), 3.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

@Composable
private fun DialPicture() {
    val f = LocalFinish.current
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(size.width / 2, size.height * 0.5f)
        glow(f, c, size.width * 0.6f)
        val gap = 13.dp.toPx()
        for (i in -20..20) {
            val big = i % 5 == 0
            val l = (if (big) 58 else 30).dp.toPx()
            drawLine(f.lettering.copy(alpha = 1f - kotlin.math.abs(i) / 22f), Offset(c.x + i * gap, c.y - l / 2), Offset(c.x + i * gap, c.y + l / 2), (if (big) 3 else 2).dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
        }
        drawLine(f.pointer, Offset(c.x, c.y - 74.dp.toPx()), Offset(c.x, c.y + 74.dp.toPx()), 5.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
    }
}
