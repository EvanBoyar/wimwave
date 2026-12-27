package com.wimwave.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.wimwave.Job
import com.wimwave.R
import com.wimwave.Rig
import com.wimwave.dialText
import com.wimwave.stepText
import kotlin.math.roundToInt

@Composable
fun Settings(rig: Rig, onBack: () -> Unit, onMeasure: () -> Unit) {
    val f = LocalFinish.current
    var confirm by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var station by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(R.drawable.ic_back, "Back", onClick = onBack)
            Text("Settings", style = Type.heading, color = f.ink, modifier = Modifier.padding(start = 8.dp).semantics { heading() })
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Group("Your station")
            Item("Callsign", rig.callsign.value.ifBlank { "Not set" }, rig.callsign.changed, rig.callsign::reset) { QuietButton(if (rig.callsign.changed) "Change" else "Add") { station = true } }
            HorizontalDivider(color = f.line)
            Item("Grid square", rig.grid.value.ifBlank { "Not set" }, rig.grid.changed, rig.grid::reset) { QuietButton(if (rig.grid.changed) "Change" else "Add") { station = true } }
            Text("WSPR sends these. Nothing else uses them.", style = Type.small, color = f.quiet)

            Group("Dial")
            Item("Frequency", "${rig.dialText()} kHz ${rig.mode.value.name}, ${rig.whereabouts}",
                rig.dial.changed || rig.band.changed || rig.mode.changed, rig::resetDial)
            HorizontalDivider(color = f.line)
            Item("Tuning step", stepText(rig.step.value), rig.step.changed, rig.step::reset)
            HorizontalDivider(color = f.line)
            Item("Line rate", "${"%,d".format(rig.lineRate.roundToInt())} lines a second\n${rig.rateNote}", rig.rateChanged, rig::resetRate)
            Text("How fast your screen draws. It decides how closely the dial matches a real radio.", style = Type.small, color = f.quiet)
            Row(Modifier.offset(x = (-12).dp)) {
                QuietButton("Enter a value") { typing = true }
                QuietButton("Measure it", onClick = onMeasure)
            }

            Group("Sound")
            MicGain(rig)

            Group("Morse")
            Speed(rig)
            Item("Morse message", rig.message.value.ifBlank { "Empty" }, rig.message.changed, rig.message::reset)

            Group("Digital")
            Item("Text", rig.text.value.ifBlank { "Empty" }, rig.text.changed, rig.text::reset)
            HorizontalDivider(color = f.line)
            Item("Show the whole picture", "Adds black bars where the shape doesn't fit", rig.wholePicture.changed, { rig.showWhole(false) }) { Toggle(rig.wholePicture, rig::showWhole) }

            Group("Transmitting")
            Item("Start with the beacon", "Find it by ear first, then switch to your sound", rig.beaconFirst.changed, rig.beaconFirst::reset) { Toggle(rig.beaconFirst) }
            HorizontalDivider(color = f.line)
            Item("Full brightness", "Turns the screen all the way up while it's sending", rig.fullBrightness.changed, rig.fullBrightness::reset) { Toggle(rig.fullBrightness) }
            HorizontalDivider(color = f.line)
            Item("Repeat messages", "Keeps sending text or Morse until you stop it", rig.repeat.changed, rig.repeat::reset) { Toggle(rig.repeat) }
            HorizontalDivider(color = f.line)
            Item("Stop automatically", "Rests the screen if you forget", rig.autoStop.changed, rig.autoStop::reset)
            Keys(listOf(3, 10, 30), rig.autoStop.value, { "$it min" }) { rig.autoStop.value = it }

            Group("Range experiment")
            Item("Stripe layout", if (rig.halves.value) "The two halves work against each other" else "The whole screen works together", rig.halves.changed, rig.halves::reset)
            Keys(listOf(false, true), rig.halves.value, { if (it) "Halves" else "Whole" }) { rig.halves.value = it }
            Text("Halves may carry further on some phones. The test below plays four layouts to find out where your phone's signal comes from. Hold the radio still, a little above the screen, and count the beeps before each tone: 1 is the whole screen, 2 is every other column, 3 is the left half and 4 is the right half.",
                style = Type.small, color = f.quiet, modifier = Modifier.padding(top = 10.dp))
            QuietButton("Play the test", Modifier.offset(x = (-12).dp)) { rig.start(Job.COMPARE) }

            Spacer(Modifier.height(32.dp))
            QuietButton("Reset all settings", Modifier.offset(x = (-12).dp)) { confirm = true }
            Spacer(Modifier.height(32.dp))
        }
    }
    if (typing) NumberBox("Line rate", "Lines a second", "Set", { typing = false }, "Expected for this phone: ${"%,d".format(rig.expectedRate.roundToInt())}") { v ->
        if (v == null) "Enter a number, such as ${"%,d".format(rig.expectedRate.roundToInt())}." else rig.enterRate(v)
    }
    if (station) StationBox(rig) { station = false }
    if (confirm) AlertDialog({ confirm = false }, containerColor = f.raised, titleContentColor = f.ink, textContentColor = f.quiet,
        title = { Text("Reset all settings?", style = Type.heading) },
        text = { Text("Everything goes back to how it was when you installed the app, including the line rate.", style = Type.small) },
        confirmButton = { QuietButton("Reset all") { rig.resetAll(); confirm = false } }, dismissButton = { QuietButton("Cancel") { confirm = false } })
}

@Composable
private fun Group(name: String) = Text(name, style = Type.heading, color = LocalFinish.current.ink, modifier = Modifier.padding(top = 26.dp, bottom = 6.dp).semantics { heading() })

@Composable
private fun Item(name: String, about: String, changed: Boolean, onReset: () -> Unit, control: @Composable () -> Unit = {}) {
    val f = LocalFinish.current
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(name, style = Type.item, color = f.ink)
            Text(about, style = Type.small, color = f.quiet)
        }
        ResetTap(name, changed, onReset)
        control()
    }
}
