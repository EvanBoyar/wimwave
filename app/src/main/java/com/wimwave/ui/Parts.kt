package com.wimwave.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.composed
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wimwave.R

@Composable
fun Glyph(@DrawableRes id: Int, label: String?, tint: Color = LocalFinish.current.ink, size: Dp = 24.dp) =
    Icon(painterResource(id), label, Modifier.size(size), tint)

@Composable
fun IconTap(@DrawableRes id: Int, label: String, tint: Color = LocalFinish.current.ink, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(48.dp), enabled = enabled) { Glyph(id, label, if (enabled) tint else tint.copy(alpha = 0.35f)) }

/** Steps once when tapped, and keeps stepping, faster and faster, while held. */
fun Modifier.holdToRepeat(label: String, onStep: () -> Unit): Modifier = composed {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown().consume()
            step()
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val held = scope.launch {
                delay(400)
                var wait = 140L
                while (true) { step(); delay(wait); wait = (wait * 92 / 100).coerceAtLeast(45) }
            }
            waitForUpOrCancellation()
            held.cancel()
        }
    }.semantics { role = Role.Button; contentDescription = label; onClick { step(); true } }
}

/** One text size for every number a dial can show, so nothing shifts as it moves. Digits are all the same width. */
@Composable
fun dialStyle(widest: String, room: Dp, largest: Dp): TextStyle {
    val ems = widest.count { it.isDigit() } * 0.455f + widest.count { !it.isDigit() } * 0.21f
    val size = minOf(largest, room / ems)
    return with(LocalDensity.current) { Type.dial.copy(fontSize = size.toSp(), lineHeight = (largest * 1.05f).toSp(), fontFeatureSettings = "tnum") }
}

/** The one red button on any screen. It always starts something. */
@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, red: Boolean = true, onClick: () -> Unit) {
    val f = LocalFinish.current
    Button(onClick, modifier.heightIn(min = 60.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (red) f.red else f.ink, contentColor = if (red) f.onRed else f.faceplate,
            disabledContainerColor = f.line, disabledContentColor = f.quiet)) { Text(text, style = Type.button, textAlign = TextAlign.Center) }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val f = LocalFinish.current
    TextButton(onClick, modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = f.blue)) { Text(text, style = Type.item, textAlign = TextAlign.Center) }
}

/** A row of keys, one pressed in, like the band buttons on a receiver. */
@Composable
fun <T> Keys(items: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val f = LocalFinish.current
    Row(modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(10.dp)).background(f.line).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { item ->
            val on = item == selected
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).background(if (on) f.ink else f.raised)
                .selectable(on, role = Role.RadioButton) { onSelect(item) }, contentAlignment = Alignment.Center) {
                Text(label(item), style = Type.item, color = if (on) f.faceplate else f.ink)
            }
        }
    }
}

/** Tabs, joined to whatever sits above them. The open one is underlined. */
@Composable
fun <T> Tabs(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val f = LocalFinish.current
    Column {
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            items.forEach { item ->
                val on = item == selected
                Column(Modifier.weight(1f).selectable(on, role = Role.Tab) { onSelect(item) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.heightIn(min = 53.dp), contentAlignment = Alignment.Center) { Text(label(item), style = Type.button, color = if (on) f.ink else f.quiet) }
                    Box(Modifier.fillMaxWidth().height(3.dp).background(if (on) f.blue else Color.Transparent))
                }
            }
        }
        HorizontalDivider(color = f.line)
    }
}

/** A slider with its name, its value, and a way back to the default that appears only when it has been moved. */
@Composable
fun Knob(name: String, value: String, position: Float, range: ClosedFloatingPointRange<Float>, changed: Boolean, onReset: () -> Unit, onChange: (Float) -> Unit) {
    val f = LocalFinish.current
    Column {
        Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = Type.small, color = f.ink, modifier = Modifier.weight(1f))
            Text(value, style = Type.small, color = f.quiet)
            ResetTap(name, changed, onReset)
        }
        Slider(position, onChange, valueRange = range, modifier = Modifier.height(36.dp),
            colors = SliderDefaults.colors(thumbColor = f.ink, activeTrackColor = f.ink, inactiveTrackColor = f.line))
    }
}

@Composable
fun ResetTap(name: String, changed: Boolean, onReset: () -> Unit) =
    AnimatedVisibility(changed, enter = fadeIn(), exit = fadeOut()) { IconTap(R.drawable.ic_reset, "Reset $name", LocalFinish.current.blue, onClick = onReset) }

@Composable
fun Note(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val f = LocalFinish.current
    Column(modifier.fillMaxWidth().border(1.dp, f.line, RoundedCornerShape(10.dp)).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (action == null) 14.dp else 4.dp)) {
        Text(text, style = Type.small, color = f.ink)
        if (action != null) Text(action, style = Type.item, color = f.blue, modifier = Modifier.clickable(role = Role.Button, onClick = onAction).padding(vertical = 13.dp))
    }
}

@Composable
fun textFieldColors() = LocalFinish.current.let { f ->
    OutlinedTextFieldDefaults.colors(focusedBorderColor = f.blue, unfocusedBorderColor = f.quiet, focusedLabelColor = f.blue, unfocusedLabelColor = f.quiet,
        focusedTextColor = f.ink, unfocusedTextColor = f.ink, cursorColor = f.blue, focusedContainerColor = f.raised, unfocusedContainerColor = f.raised)
}

val fieldText: TextStyle get() = Type.body
