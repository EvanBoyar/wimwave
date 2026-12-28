package com.wimwave.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wimwave.Job
import com.wimwave.Outcome
import com.wimwave.Program
import com.wimwave.R
import com.wimwave.Rig
import com.wimwave.Tab
import com.wimwave.dsp.Band
import com.wimwave.dsp.Bands
import com.wimwave.dsp.Mode
import com.wimwave.dsp.Planner
import com.wimwave.dsp.Rtty
import com.wimwave.khz
import kotlin.math.roundToInt

enum class Page { MAIN, SETTINGS, WELCOME, HOW, FIND, MEASURE, DONE, STATION, SHARPEN, RECORD, RECORDED }

/** Runs [then] with the mic allowed, or [denied] if the person says no. */
@Composable
fun rememberMic(denied: () -> Unit): (() -> Unit) -> Unit {
    val ctx = LocalContext.current
    var next by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) next?.invoke() else denied(); next = null }
    return { then ->
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) then()
        else { next = then; ask.launch(Manifest.permission.RECORD_AUDIO) }
    }
}

@Composable
fun Wimwave(rig: Rig) {
    var page by rememberSaveable { mutableStateOf(if (rig.welcomed.value) Page.MAIN else Page.WELCOME) }
    var note by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(rig.outcome) {
        when (val o = rig.outcome) {
            Outcome.HeardBeacon -> { problem = null; page = Page.MEASURE }
            Outcome.Measured -> { rig.welcomed.value = true; problem = null; page = Page.DONE }
            Outcome.Recorded -> page = Page.RECORDED
            is Outcome.Failed -> { problem = o.why; page = Page.MEASURE }
            is Outcome.Note -> { note = o.text; if (page == Page.SHARPEN || page == Page.RECORD) page = Page.MAIN }
            null -> return@LaunchedEffect
        }
        rig.outcome = null
    }
    val leave = { rig.welcomed.value = true; page = Page.MAIN }
    BackHandler(page != Page.MAIN) {
        page = when (page) { Page.MEASURE -> Page.FIND; Page.HOW -> Page.WELCOME; Page.FIND -> Page.SETTINGS; Page.STATION -> Page.MEASURE; Page.SHARPEN -> Page.SETTINGS; Page.RECORD, Page.RECORDED -> Page.SHARPEN; else -> { leave(); Page.MAIN } }
    }
    // Boxes with something to type live in this window, so they rise with the keyboard like everything else here.
    val over = remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    CompositionLocalProvider(LocalOver provides over) { Box(Modifier.fillMaxSize().background(LocalFinish.current.faceplate)) {
        Box(if (over.value != null) Modifier.clearAndSetSemantics {} else Modifier) { when (page) {
            Page.MAIN -> Main(rig, note, { note = null }, { note = it }, { page = Page.SETTINGS }, { page = Page.SHARPEN })
            Page.SETTINGS -> Settings(rig, onBack = { page = Page.MAIN }, onMeasure = { page = Page.FIND }, onSharpen = { page = Page.SHARPEN })
            else -> SetupFlow(rig, page, problem, go = { page = it; problem = null }, leave = leave)
        } }
        over.value?.invoke()
    } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Main(rig: Rig, note: String?, clearNote: () -> Unit, say: (String) -> Unit, onSettings: () -> Unit, onSharpen: () -> Unit) {
    val f = LocalFinish.current
    var bands by remember { mutableStateOf(false) }
    var modes by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val mic = rememberMic { say("The microphone is off for this app. Allow it in your phone's settings, or choose something else to send.") }
    val focus = LocalFocusManager.current
    val keyboard = WindowInsets.isImeVisible
    fun start(job: Job) { focus.clearFocus(); clearNote(); if (rig.needsMic) mic { rig.start(job) } else rig.start(job) }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }) {
        // With the keyboard up there isn't room for the dial and the words being typed, and the words matter more.
        AnimatedVisibility(!keyboard, enter = expandVertically(), exit = shrinkVertically()) { Column {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Wimwave", style = Type.heading, color = f.ink, modifier = Modifier.weight(1f).semantics { heading() })
            IconTap(R.drawable.ic_settings, "Settings", onClick = onSettings)
        }
        Dial(rig, { bands = true }, { modes = true }, { typing = true })
        } }
        Tabs(Tab.entries, rig.tab, { it.title }) { focus.clearFocus(); rig.pickTab(it) }
        val scroll = key(rig.tab) { rememberScrollState() }
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(4.dp))
            Column(Modifier.selectableGroup()) {
                Program.entries.filter { it.tab == rig.tab }.forEachIndexed { i, p ->
                    if (i > 0) HorizontalDivider(color = f.line)
                    key(p) { ProgramRow(rig, p) }
                }
            }
            if (note != null) { Spacer(Modifier.height(12.dp)); Note(note, action = "OK", onAction = clearNote) }
            Spacer(Modifier.height(20.dp))
        }
        HorizontalDivider(color = if (scroll.canScrollForward) f.line else f.faceplate)
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 10.dp, bottom = 16.dp)) {
            if (!keyboard || rig.blocked != null) Text(rig.blocked ?: rig.suggestion ?: rig.radioTip, style = Type.small, color = f.quiet, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp))
            if (!keyboard && rig.ssbTooHigh && rig.blocked == null) QuietButton("SSB is rough up here. Try 2200 m", Modifier.align(Alignment.CenterHorizontally)) { rig.goWhereSsbWorks() }
            if (!keyboard && rig.roughSsb && rig.blocked == null) QuietButton("SSB rough or off pitch? Fine-tune it", Modifier.align(Alignment.CenterHorizontally), onSharpen)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                QuietButton("Beacon") { start(Job.BEACON) }
                BigButton("Transmit", Modifier.weight(1f), enabled = rig.blocked == null) { start(Job.SEND) }
            }
        }
    }
    if (bands) BandSheet(rig) { bands = false }
    if (modes) ModeSheet(rig) { modes = false }
    if (typing) TypeFrequency(rig) { typing = false }
}

private fun icon(p: Program) = when (p) {
    Program.TONE -> R.drawable.ic_tone; Program.MIC -> R.drawable.ic_mic; Program.FILE -> R.drawable.ic_file
    Program.MESSAGE -> R.drawable.ic_message; Program.KEY -> R.drawable.ic_key; Program.WSPR -> R.drawable.ic_wspr
    Program.TEXT -> R.drawable.ic_text; Program.PICTURE -> R.drawable.ic_picture
}

private fun nameOf(ctx: Context, uri: Uri): String = runCatching {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: "Audio file"

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ProgramRow(rig: Rig, p: Program) {
    val f = LocalFinish.current
    val on = rig.program == p
    // Opening a row can push what it needs below the fold, so bring it into view.
    val whole = remember { BringIntoViewRequester() }
    var tapped by remember { mutableStateOf(false) }
    LaunchedEffect(on) { if (on && tapped) { kotlinx.coroutines.delay(350); whole.bringIntoView() }; tapped = false }
    Column(Modifier.bringIntoViewRequester(whole)) {
        Row(Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton) { tapped = true; rig.choose(p) }.heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon(p), null, if (on) f.ink else f.quiet, 26.dp)
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.title, style = Type.item, color = f.ink)
                    if (p == Program.WSPR) Text("Experimental", style = Type.small, color = f.blue, modifier = Modifier.padding(start = 10.dp))
                }
                Text(p.about, style = Type.small, color = f.quiet)
            }
            if (on) Glyph(R.drawable.ic_check, null, f.blue)
        }
        AnimatedVisibility(on) { Box(Modifier.padding(start = 44.dp, bottom = 14.dp)) { ProgramOptions(rig, p) } }
    }
}

@Composable
private fun ProgramOptions(rig: Rig, p: Program) {
    val f = LocalFinish.current
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) rig.loadClip(uri, nameOf(ctx, uri)) }
    when (p) {
        Program.TONE, Program.KEY -> Unit
        Program.MIC -> Column {
            MicGain(rig)
            Text("Use earphones in the radio, or it will howl.", style = Type.small, color = f.quiet)
        }
        Program.FILE -> Column {
            rig.clipProblem?.let { Text(it, style = Type.small, color = f.red) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (rig.clipLoading) "Loading" else rig.clipName ?: "No file chosen", style = Type.small, color = f.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                QuietButton(if (rig.clipName == null) "Choose file" else "Change") { pick.launch(arrayOf("audio/*")) }
            }
        }
        Program.MESSAGE -> Column {
            OutlinedTextField(rig.message.value, { rig.message.value = it }, Modifier.fillMaxWidth().staysInView(), textStyle = fieldText, colors = textFieldColors(), label = { Text("Message") },
                trailingIcon = if (rig.message.changed) ({ IconTap(R.drawable.ic_reset, "Reset Message", f.blue) { rig.message.reset() } }) else null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done))
            Spacer(Modifier.height(6.dp))
            Speed(rig)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Repeat until stopped", style = Type.small, color = f.ink, modifier = Modifier.weight(1f))
                Toggle(rig.repeat)
            }
        }
        Program.TEXT -> Column {
            OutlinedTextField(rig.text.value, { rig.text.value = it.take(600) }, Modifier.fillMaxWidth().staysInView(), maxLines = 5, textStyle = fieldText, colors = textFieldColors(), label = { Text("Text to send") },
                trailingIcon = if (rig.text.changed) ({ IconTap(R.drawable.ic_reset, "Reset Text to send", f.blue) { rig.text.reset() } }) else null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
            Spacer(Modifier.height(8.dp))
            val seconds = remember(rig.text.value) { Rtty.tones(rig.text.value).seconds.roundToInt() }
            Text("Takes ${if (seconds < 100) "$seconds seconds" else "${(seconds / 60.0).roundToInt()} minutes"} and prints in capitals. To read it, play the radio into an RTTY decoder such as fldigi. If it prints nonsense, turn on the decoder's reverse setting.", style = Type.small, color = f.quiet)
            Presets(rig, p)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Repeat until stopped", style = Type.small, color = f.ink, modifier = Modifier.weight(1f))
                Toggle(rig.repeat)
            }
        }
        Program.PICTURE -> Column {
            Presets(rig, p)
            val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) rig.loadPicture(uri) }
            val open = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            rig.pictureProblem?.let { Text(it, style = Type.small, color = f.red) }
            val shown = rig.picture
            if (shown == null) Row(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(8.dp)).background(f.raised).clickable(role = Role.Button, onClick = open), Arrangement.Center, Alignment.CenterVertically) {
                Text(if (rig.pictureLoading) "Opening" else "Choose a picture", style = Type.item, color = f.blue)
            }
            else {
                Image(remember(shown) { shown.asImageBitmap() }, "Your picture as it will be sent", Modifier.fillMaxWidth().aspectRatio(4f / 3).clip(RoundedCornerShape(8.dp)))
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Show the whole picture", style = Type.small, color = f.ink, modifier = Modifier.weight(1f))
                    Toggle(rig.wholePicture, rig::showWhole)
                }
                QuietButton("Change picture", Modifier.offset(x = (-12).dp), onClick = open)
            }
            Spacer(Modifier.height(if (shown == null) 10.dp else 0.dp))
            Text("Takes 37 seconds. To see it, play the radio to the Robot36 app on another phone.", style = Type.small, color = f.quiet)
        }
        Program.WSPR -> Column {
            var editing by remember { mutableStateOf(false) }
            val call = rig.callsign.value; val grid = rig.grid.value
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (call.isEmpty() || grid.isEmpty()) "Needs your callsign and grid square" else "From $call in $grid", style = Type.small, color = f.ink, modifier = Modifier.weight(1f))
                QuietButton(if (call.isEmpty() || grid.isEmpty()) "Add" else "Change") { editing = true }
            }
            Presets(rig, p)
            Text("Starts at the next even minute and takes two. To read it, play the radio into WSJT-X on a computer, set to WSPR.", style = Type.small, color = f.quiet)
            if (editing) StationBox(rig) { editing = false }
        }
    }
}

/** The usual places for this kind of signal. One tap sets the band, the frequency and the radio mode. */
@Composable
private fun Presets(rig: Rig, p: Program) {
    val f = LocalFinish.current
    Column(Modifier.padding(top = 6.dp, bottom = 12.dp)) {
        Text("Usual spots", style = Type.item, color = f.ink, modifier = Modifier.padding(bottom = 8.dp))
        val scroll = rememberScrollState()
        val spots = rig.presets(p)
        val starts = remember { mutableStateMapOf<Int, Int>() }
        val chosen = spots.indexOfFirst { rig.isAt(it) }
        // Slide the one in use into sight, with a little of the one before it.
        LaunchedEffect(chosen, starts[chosen]) { starts[chosen]?.let { scroll.animateScrollTo((it - 120).coerceAtLeast(0)) } }
        Row(Modifier.horizontalScroll(scroll).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            spots.forEachIndexed { i, s ->
                val on = rig.isAt(s)
                Column(Modifier.onPlaced { starts[i] = it.positionInParent().x.toInt() }.clip(RoundedCornerShape(8.dp)).background(if (on) f.blue else f.raised).selectable(on, role = Role.RadioButton) { rig.use(s) }.padding(horizontal = 14.dp, vertical = 9.dp)) {
                    Text(if (s.band.broadcast) "AM radio" else s.band.name, style = Type.item, color = if (on) f.raised else f.ink)
                    Text("${khz(s.hz)} ${s.mode.name}", style = Type.small, color = if (on) f.raised else f.quiet)
                }
            }
        }
    }
}

/** Asks for the callsign and grid square together, since WSPR needs both. */
@Composable
fun StationBox(rig: Rig, close: () -> Unit) {
    val f = LocalFinish.current
    var call by remember { mutableStateOf(rig.callsign.value) }
    var grid by remember { mutableStateOf(rig.grid.value) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val save = { wrong = rig.setStation(call, grid); if (wrong == null) close() }
    TypingBox("Your station", "Save", save, close) { StationFields(call, { call = it; wrong = null }, grid, { grid = it; wrong = null }, wrong, save) }
}

/** What sits on top of the page, if anything. */
val LocalOver = staticCompositionLocalOf<MutableState<(@Composable () -> Unit)?>> { error("Nothing to show it on") }

/** A box with something to type. It stays above the keyboard and scrolls if there still isn't room. */
@Composable
fun TypingBox(title: String, action: String, onAction: () -> Unit, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val over = LocalOver.current
    val body by rememberUpdatedState<@Composable () -> Unit> {
        val f = LocalFinish.current
        BackHandler(onBack = close)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { close() } }.systemBarsPadding().imePadding().padding(20.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(f.raised).pointerInput(Unit) { detectTapGestures {} }.semantics { paneTitle = title }
                .verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 10.dp)) {
                Text(title, style = Type.heading, color = f.ink, modifier = Modifier.padding(bottom = 14.dp).semantics { heading() })
                content()
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.End) { QuietButton("Cancel", onClick = close); QuietButton(action, onClick = onAction) }
            }
        }
    }
    DisposableEffect(Unit) { over.value = { body() }; onDispose { over.value = null } }
}

/** Puts the cursor in a box as it opens. */
@Composable
private fun Modifier.startsHere(): Modifier {
    val here = remember { FocusRequester() }
    LaunchedEffect(Unit) { here.requestFocus() }
    return focusRequester(here)
}

/** Keeps what is being typed in sight while the keyboard comes up and the page changes shape around it. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Modifier.staysInView(): Modifier {
    val view = remember { BringIntoViewRequester() }
    var typing by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.isImeVisible
    LaunchedEffect(typing, keyboard) { if (typing && keyboard) { kotlinx.coroutines.delay(350); view.bringIntoView() } }
    return bringIntoViewRequester(view).onFocusChanged { typing = it.isFocused }
}

@Composable
internal fun StationFields(call: String, setCall: (String) -> Unit, grid: String, setGrid: (String) -> Unit, wrong: String?, done: () -> Unit) {
    val f = LocalFinish.current
    Column {
        ShortField("Callsign", call, setCall, done, Modifier.startsHere())
        Spacer(Modifier.height(10.dp))
        ShortField("Grid square", grid, setGrid, done)
        Text(wrong ?: "A grid square is a rough location, such as FN42.", style = Type.small, color = if (wrong != null) f.red else f.quiet, modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun ShortField(label: String, value: String, set: (String) -> Unit, done: () -> Unit, modifier: Modifier = Modifier) =
    OutlinedTextField(value, { t -> set(t.uppercase().filter { it.isLetterOrDigit() }.take(6)) }, modifier.fillMaxWidth(), singleLine = true, textStyle = fieldText, colors = textFieldColors(), label = { Text(label) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { done() })

@Composable
fun MicGain(rig: Rig) = Knob("Microphone boost", "${rig.micGain.value} dB", rig.micGain.value.toFloat(), 0f..40f, rig.micGain.changed, rig.micGain::reset) { rig.micGain.value = it.roundToInt() }

@Composable
fun Speed(rig: Rig) = Knob("Morse speed", "${rig.wpm.value} words a minute", rig.wpm.value.toFloat(), 5f..35f, rig.wpm.changed, rig.wpm::reset) { rig.wpm.value = it.roundToInt() }

@Composable
fun Toggle(s: Rig.Setting<Boolean>, set: (Boolean) -> Unit = { s.value = it }) {
    val f = LocalFinish.current
    Switch(s.value, set, colors = SwitchDefaults.colors(checkedTrackColor = f.blue, checkedThumbColor = f.raised, uncheckedTrackColor = f.raised, uncheckedBorderColor = f.quiet, uncheckedThumbColor = f.quiet))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BandSheet(rig: Rig, close: () -> Unit) {
    val f = LocalFinish.current
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = f.raised, contentColor = f.ink) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text("Band", style = Type.heading)
            Text("The screen is strongest on AM and fades on higher bands.", style = Type.small, color = f.quiet, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            Bands.all.forEach { b -> BandRow(rig, b) { rig.pickBand(b); close() } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSheet(rig: Rig, close: () -> Unit) {
    val f = LocalFinish.current
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true), containerColor = f.raised, contentColor = f.ink) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text("Radio mode", style = Type.heading)
            Text("Pick the one your radio is set to.", style = Type.small, color = f.quiet, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            rig.modes.forEach { m -> ModeRow(m, m == rig.mode.value, m == rig.usualMode()) { rig.pickMode(m); close() } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun ModeRow(m: Mode, on: Boolean, usual: Boolean, onClick: () -> Unit) {
    val f = LocalFinish.current
    Row(Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = onClick).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(m.name, style = Type.item, color = f.ink, modifier = Modifier.width(64.dp))
        Text(when (m) {
            Mode.AM -> "Works with any AM radio"
            Mode.FM -> "Ham receivers. This is narrow FM"
            Mode.CW -> "Ham and shortwave receivers"
            Mode.USB, Mode.LSB -> "Ham and shortwave receivers"
        }, style = Type.small, color = f.quiet, modifier = Modifier.weight(1f))
        if (usual) Text("Usual here", style = Type.small, color = f.blue)
        Box(Modifier.width(36.dp), contentAlignment = Alignment.CenterEnd) { if (on) Glyph(R.drawable.ic_check, null, f.blue) }
    }
}

@Composable
private fun BandRow(rig: Rig, b: Band, onClick: () -> Unit) {
    val f = LocalFinish.current
    val best = remember(b, rig.lineRate) { Bands.best(b, b.usualMode, rig.lineRate)?.let { Planner.strengthDb(it, rig.lineRate) } }
    val on = rig.band.value == b
    Row(Modifier.fillMaxWidth().then(if (best != null) Modifier.selectable(on, role = Role.RadioButton, onClick = onClick) else Modifier).heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(b.name, style = Type.item, color = if (best == null) f.quiet else f.ink)
            Text(if (b.broadcast) "530 to 1700 kHz" else "${khz(b.lo)} to ${khz(b.hi)} kHz", style = Type.small, color = f.quiet)
        }
        Text(best?.let { strengthWord(it).removeSuffix(" signal") } ?: "Out of reach", style = Type.small, color = f.quiet)
        Box(Modifier.width(36.dp), contentAlignment = Alignment.CenterEnd) { if (on) Glyph(R.drawable.ic_check, null, f.blue) }
    }
}

@Composable
private fun TypeFrequency(rig: Rig, close: () -> Unit) =
    NumberBox("Go to a frequency", "Frequency in kHz", "Go", close) { v -> if (v == null) "Enter a number, such as 1010." else rig.enter(v) }

/** Asks for one number. [use] takes it, or says what's wrong with it. */
@Composable
fun NumberBox(title: String, label: String, action: String, close: () -> Unit, about: String? = null, use: (Double?) -> String?) {
    val f = LocalFinish.current
    var text by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    val go = { wrong = use(text.replace(",", "").trim().toDoubleOrNull()); if (wrong == null) close() }
    TypingBox(title, action, go, close) {
        if (about != null) Text(about, style = Type.small, color = f.quiet, modifier = Modifier.padding(bottom = 14.dp))
        OutlinedTextField(text, { text = it; wrong = null }, Modifier.fillMaxWidth().startsHere(), singleLine = true, textStyle = fieldText, colors = textFieldColors(), label = { Text(label) }, isError = wrong != null,
            supportingText = wrong?.let { { Text(it, style = Type.small) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { go() })
    }
}
