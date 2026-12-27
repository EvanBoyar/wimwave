package com.wimwave.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wimwave.R
import com.wimwave.Rig
import com.wimwave.STEPS
import com.wimwave.stepText
import com.wimwave.dsp.Planner
import com.wimwave.dialText
import com.wimwave.khz
import com.wimwave.widestDialText
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor

fun strengthWord(db: Double) = when {
    db > -4 -> "Strong signal"
    db > -9 -> "Good signal"
    db > -16 -> "Weak signal"
    else -> "Very weak signal"
}

/** The lit dial. Drag the scale under the red pointer. The bright ridge shows where the screen sends best. */
@Composable
fun Dial(rig: Rig, onBand: () -> Unit, onMode: () -> Unit, onType: () -> Unit) {
    val f = LocalFinish.current
    // One lamp behind the whole glass, centred low where the pointer meets the scale.
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(f.glassTop, f.glassBottom))).drawBehind {
        drawRect(Brush.radialGradient(listOf(f.glow.copy(alpha = 0.78f), f.glow.copy(alpha = 0.22f), f.glow.copy(alpha = 0f)), Offset(size.width / 2, size.height * 0.8f), size.width * 0.72f))
    }) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Pick(rig.band.value.name, "Change band", onBand)
                Pick(rig.mode.value.name, "Change the radio's mode", onMode.takeIf { rig.modes().size > 1 })
                Spacer(Modifier.width(8.dp))
                Text(strengthWord(Planner.strengthDb(rig.plan.rfHz, rig.lineRate)).let { if (rig.nudged) it.removeSuffix(" signal") + ", sent at ${rig.dialText(rig.plan.rfHz)}" else it }, style = Type.small, color = f.lettering.copy(alpha = 0.85f), textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                StepKey(R.drawable.ic_minus, "Lower frequency") { rig.step(-1) }
                BoxWithConstraints(Modifier.weight(1f).clickable(onClickLabel = "Type a frequency", role = Role.Button, onClick = onType)) {
                    val style = dialStyle(rig.widestDialText, maxWidth - 46.dp, 84.dp)
                    Row(Modifier.fillMaxWidth().height(90.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        Text(rig.dialText(), style = style, color = f.lettering, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                        Text("kHz", style = Type.dial.copy(fontSize = 24.sp), color = f.lettering.copy(alpha = 0.85f), modifier = Modifier.padding(start = 8.dp).alignByBaseline())
                    }
                }
                StepKey(R.drawable.ic_plus, "Higher frequency") { rig.step(1) }
            }
            Scale(rig)
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Steps of", style = Type.small, color = f.lettering.copy(alpha = 0.85f), modifier = Modifier.weight(1f))
                for (s in STEPS) {
                    val on = rig.step.value == s
                    Box(Modifier.heightIn(min = 48.dp).selectable(on, role = Role.RadioButton) { rig.step.value = s }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                        Text(stepText(s), style = Type.item, color = if (on) f.glassBottom else f.lettering,
                            modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(if (on) f.lettering else f.lettering.copy(alpha = 0f)).padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
            }
    }
}

/** A setting on the glass that opens a list. Without [onClick] there is only one choice, so it just says what it is. */
@Composable
private fun Pick(text: String, label: String, onClick: (() -> Unit)?) {
    val f = LocalFinish.current
    Row((if (onClick != null) Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onClick) else Modifier).heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Type.item, color = f.lettering, maxLines = 1)
        if (onClick != null) { Spacer(Modifier.width(5.dp)); Glyph(R.drawable.ic_down, null, f.lettering, 18.dp) }
    }
}

@Composable
private fun StepKey(icon: Int, label: String, onStep: () -> Unit) =
    Box(Modifier.size(56.dp).holdToRepeat(label, onStep), contentAlignment = Alignment.Center) { Glyph(icon, null, LocalFinish.current.lettering, 26.dp) }

@Composable
private fun Scale(rig: Rig) {
    val f = LocalFinish.current
    val measurer = rememberTextMeasurer()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val band = rig.band.value
    val mode = rig.mode.value
    val step = rig.stepHz
    val rate = rig.lineRate
    val gap = with(LocalDensity.current) { 11.dp.toPx() }          // between dial marks
    val lo = rig.range.start
    val hi = rig.range.endInclusive
    // Kept in dial marks rather than Hz, which a Float can't hold finely enough on the high bands.
    val at = remember(band, step) { Animatable((rig.dial.value / step).toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(at, rig.dial.value, dragging) { if (!dragging) at.animateTo((rig.dial.value / step).toFloat(), spring(stiffness = 600f, visibilityThreshold = 0.02f)) }

    val ridge = remember(band, rate) {
        val n = 400
        val db = DoubleArray(n + 1) { Planner.strengthDb(band.lo + (band.hi - band.lo) * it / n, rate) }
        val top = db.max()
        FloatArray(n + 1) { ((db[it] - top + 26) / 26).coerceIn(0.0, 1.0).toFloat() }
    }
    val label = Type.dial.copy(fontSize = 19.sp, color = f.lettering)
    val every = 10          // marks between numerals

    Canvas(
        Modifier.fillMaxWidth().height(124.dp).clipToBounds()
                .draggable(rememberDraggableState { d ->
                    val v = (at.value - d / gap).coerceIn((lo / step).toFloat(), (hi / step).toFloat())
                    scope.launch { at.snapTo(v) }
                    val before = rig.dial.value
                    rig.tune(v.toDouble() * step)
                    if (rig.dial.value != before) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }, Orientation.Horizontal, onDragStarted = { dragging = true }, onDragStopped = { dragging = false })
                .semantics {
                    contentDescription = "Tuning dial"
                    stateDescription = "${rig.dialText()} kilohertz"
                    progressBarRangeInfo = ProgressBarRangeInfo(rig.dial.value.toFloat(), lo.toFloat()..hi.toFloat())
                    setProgress { v -> rig.tune(v.toDouble()); true }
                }
    ) {
        val mid = size.width / 2
        val here = at.value.toDouble() * step
        fun x(hz: Double) = mid + ((hz - here) / step * gap).toFloat()
        val base = size.height - 38.dp.toPx()

        // The ridge: how well the screen sends at each frequency.
        val p = Path()
        var open = false
        var px = -4f
        while (px <= size.width + 4) {
            val hz = here + (px - mid) / gap * step
            val k = (hz - band.lo) / (band.hi - band.lo) * (ridge.size - 1)
            if (k >= 0 && k < ridge.size - 1) {
                val i = floor(k).toInt()
                val h = ridge[i] + (ridge[i + 1] - ridge[i]) * (k - i).toFloat()
                val y = base - 8.dp.toPx() - h * (base - 14.dp.toPx())
                if (!open) { p.moveTo(px, base - 8.dp.toPx()); open = true }
                p.lineTo(px, y)
            } else if (open) { p.lineTo(px, base - 8.dp.toPx()); break }
            px += 3f
        }
        if (open) { p.lineTo(px.coerceAtMost(size.width + 4), base - 8.dp.toPx()); p.close(); drawPath(p, Brush.verticalGradient(listOf(f.lettering.copy(alpha = 0.42f), f.lettering.copy(alpha = 0.08f)), 0f, base)) }

        // Marks and numerals.
        val from = floor((here - mid / gap * step) / step).toInt() - 1
        val until = from + (size.width / gap).toInt() + 3
        for (m in from..until) {
            val hz = m * step
            if (hz < band.lo || hz > band.hi) continue
            val big = m % every == 0
            val half = m % (every / 2) == 0
            // Faint where the screen has to send a little to one side.
            val ok = abs(Planner.nearest(hz, mode, rate).rfHz - hz) < 60
            val len = (if (big) 18.dp else if (half) 13.dp else 8.dp).toPx()
            drawLine(f.lettering.copy(alpha = if (ok) 0.95f else 0.28f), Offset(x(hz), base - len + 4.dp.toPx()), Offset(x(hz), base + 4.dp.toPx()), (if (big) 2.dp else 1.2.dp).toPx())
            if (big) {
                val t = measurer.measure(khz(hz), label)
                drawText(t, topLeft = Offset(x(hz) - t.size.width / 2f, base + 7.dp.toPx()))
            }
        }

        run {
            drawRect(f.pointer, Offset(mid - 1.25.dp.toPx(), 0f), Size(2.5.dp.toPx(), base + 4.dp.toPx()))
            // Spill of light from the pointer.
            drawRect(Brush.horizontalGradient(listOf(f.pointer.copy(alpha = 0f), f.pointer.copy(alpha = 0.22f), f.pointer.copy(alpha = 0f)), mid - 14.dp.toPx(), mid + 14.dp.toPx()),
                Offset(mid - 14.dp.toPx(), 0f), Size(28.dp.toPx(), base + 4.dp.toPx()))
        }
    }
}
