package com.wimwave.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wimwave.Job
import com.wimwave.OnAirState
import com.wimwave.Program
import com.wimwave.R
import com.wimwave.Rig
import com.wimwave.dialText
import com.wimwave.khz
import com.wimwave.STEPS
import com.wimwave.stepText
import com.wimwave.widestDialText
import kotlin.math.roundToInt

const val RAIL_WIDTH_DP = 100

/** Slides the controls in over the stripes and away again. */
@Composable
fun OnAirRail(rig: Rig, state: OnAirState, onStop: () -> Unit, onBeacon: () -> Unit, onSend: (Boolean) -> Unit, onStep: (Int) -> Unit, onHeard: () -> Unit) =
    AnimatedVisibility(state.controls, enter = slideInHorizontally(tween(180)) { it }, exit = slideOutHorizontally(tween(180)) { it }) {
        Rail(rig, state, onStop, onBeacon, onSend, onStep, onHeard)
    }

/** Always black, so it adds as little as possible to what the screen is sending. */
@Composable
private fun Rail(rig: Rig, state: OnAirState, onStop: () -> Unit, onBeacon: () -> Unit, onSend: (Boolean) -> Unit, onStep: (Int) -> Unit, onHeard: () -> Unit) {
    val f = LocalFinish.current
    Column(Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 8.dp, vertical = 44.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when (state.job) {
            Job.SEND, Job.BEACON -> {
                Text(if (state.startsIn != null) "Waiting" else if (state.sending) "On air" else "Beacon", style = Type.item, color = if (state.sending && state.startsIn == null) f.pointer else f.lettering)
                Spacer(Modifier.height(16.dp))
                if (state.sending) {
                    RailStep(R.drawable.ic_up, "Higher frequency") { onStep(1) }
                    // A fixed space, so the keys stay put whatever the number is.
                    Column(Modifier.height(84.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(rig.dialText(), style = dialStyle(rig.widestDialText, 82.dp, 40.dp), color = f.lettering, maxLines = 1, softWrap = false)
                        Text("kHz ${rig.mode.value.name}", style = Type.small, color = f.quiet, maxLines = 1)
                    }
                    RailStep(R.drawable.ic_down, "Lower frequency") { onStep(-1) }
                    Spacer(Modifier.height(10.dp))
                    RailButton("Step\n${stepText(rig.step.value)}") { rig.step.value = STEPS[(STEPS.indexOf(rig.step.value) + 1) % STEPS.size] }
                    Spacer(Modifier.height(14.dp))
                    val clock = state.startsIn ?: state.left
                    if (clock != null) {
                        Text(if (state.startsIn != null) "Starts in" else "Left", style = Type.small, color = f.quiet)
                        Text("%d:%02d".format(clock / 60, clock % 60), style = Type.heading, color = f.lettering)
                    } else if (rig.nudged) Text("Sent at ${rig.dialText(rig.plan.rfHz)}", style = Type.small, color = f.lettering, textAlign = TextAlign.Center)
                    else Text(if (rig.program == Program.KEY) "Hold the stripes to key. Tap with two fingers for controls." else "Volume keys tune too", style = Type.small,
                        color = if (state.keyDown) f.pointer else f.quiet, textAlign = TextAlign.Center)
                } else Text("Listen at ${rig.beaconSpots.joinToString(", ") { (it / 1000).roundToInt().toString() }} kHz", style = Type.small, color = f.quiet, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
                if (state.sending) RailButton("Play beacon", onClick = onBeacon)
                else if (rig.blocked == null) {
                    if (rig.canSendOnBeacon) RailButton("Send ${short(rig.program)} here") { onSend(true) }
                    if (!rig.onBeaconSpot || !rig.canSendOnBeacon) { Spacer(Modifier.height(10.dp)); RailButton("Send at ${rig.dialText()}") { onSend(false) } }
                }
            }
            Job.FIND_BEACON -> {
                Text("Turn the radio's dial slowly", style = Type.item, color = f.lettering, textAlign = TextAlign.Center)
                Spacer(Modifier.height(14.dp))
                Text("Listen for one long beep, then two short", style = Type.small, color = f.quiet, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                BeepMark(f.lettering)
                Spacer(Modifier.weight(1f))
                RailButton("I hear it", strong = true, onHeard)
            }
            Job.MEASURE, Job.RECORD -> {
                Text(if (state.job == Job.RECORD) "Recording the radio" else "Listening to the radio", style = Type.item, color = f.lettering, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                Canvas(Modifier.size(64.dp).semantics { contentDescription = "Measuring" }) {
                    val s = Stroke(6.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(Color(0xFF2A3338), 0f, 360f, false, style = s)
                    drawArc(f.glow, -90f, 360f * state.progress, false, style = s)
                }
                Spacer(Modifier.height(24.dp))
                Text("Leave everything where it is", style = Type.small, color = f.quiet, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
            }
            Job.MATCH -> {
                Text(if (state.secondPass) "Once more, slowly" else "Listen for a warble", style = Type.item, color = f.lettering, textAlign = TextAlign.Center)
                Spacer(Modifier.height(14.dp))
                Text(if (state.secondPass) "Tap when it's clearest" else "Tap when it plays over the station", style = Type.small, color = f.quiet, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                Text("${state.trying}", style = Type.dial.copy(fontSize = 34.sp), color = f.lettering)
                Spacer(Modifier.weight(1f))
                RailButton("I hear it", strong = true, onHeard)
            }
            Job.SHARPEN -> {
                Text("Find one clean note", style = Type.item, color = f.lettering, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                RailStep(R.drawable.ic_up, "More lines") { onStep(1) }
                Column(Modifier.height(84.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text("${state.trying}", style = Type.dial.copy(fontSize = 34.sp), color = f.lettering, maxLines = 1)
                    Text("lines", style = Type.small, color = f.quiet)
                }
                RailStep(R.drawable.ic_down, "Fewer lines") { onStep(-1) }
                Spacer(Modifier.height(16.dp))
                Text("Radio on ${khz(rig.sharpenAt)} LSB", style = Type.small, color = f.lettering, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text("Rough means one off. Silent means more", style = Type.small, color = f.quiet, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
                RailButton("It's clean", strong = true, onHeard)
            }
        }
        Spacer(Modifier.height(10.dp))
        val stop = !state.guided
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(f.lettering).clickable(role = Role.Button, onClick = onStop).padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(if (stop) R.drawable.ic_stop else R.drawable.ic_close, null, Color(0xFF0B3C60), 26.dp)
            Spacer(Modifier.height(4.dp))
            Text(if (stop) "Stop" else "Cancel", style = Type.item, color = Color(0xFF0B3C60))
        }
    }
}

private fun short(p: Program) = when (p) {
    Program.TONE -> "tone"; Program.MIC -> "voice"; Program.FILE -> "file"; Program.MESSAGE -> "message"; Program.KEY -> "Morse"; Program.WSPR -> "WSPR"
    Program.TEXT -> "text"; Program.PICTURE -> "picture"
}

@Composable
private fun RailStep(icon: Int, label: String, onStep: () -> Unit) =
    Box(Modifier.size(width = 84.dp, height = 68.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1D2529)).holdToRepeat(label, onStep), contentAlignment = Alignment.Center) {
        Glyph(icon, null, LocalFinish.current.lettering, 30.dp)
    }

@Composable
private fun RailButton(text: String, strong: Boolean = false, onClick: () -> Unit) {
    val f = LocalFinish.current
    Box(Modifier.fillMaxWidth().heightIn(min = if (strong) 96.dp else 60.dp).clip(RoundedCornerShape(10.dp)).background(if (strong) f.glow else Color(0xFF1D2529)).clickableRole(onClick).padding(6.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.item, color = if (strong) Color(0xFF04263F) else f.lettering, textAlign = TextAlign.Center)
    }
}

private fun Modifier.clickableRole(onClick: () -> Unit) = clickable(role = Role.Button, onClick = onClick)

/** The beacon's rhythm: long, short, short. */
@Composable
fun BeepMark(color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(76.dp, 10.dp)) {
    val h = size.height
    for ((a, b) in listOf(0f to 0.46f, 0.6f to 0.74f, 0.86f to 1f)) drawRoundRect(color, Offset(a * size.width, 0f), Size((b - a) * size.width, h), androidx.compose.ui.geometry.CornerRadius(h / 2))
}
