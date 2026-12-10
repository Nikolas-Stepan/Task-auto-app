package app.spillway.ui

import app.spillway.design.raw
import app.spillway.design.tr
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.capture.Stage
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.DeckState
import app.spillway.design.components.DictationDeck
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.MonoText
import app.spillway.design.components.Notice
import app.spillway.design.components.RelayButton
import app.spillway.design.components.SlipActions
import app.spillway.design.components.Tone
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii
import kotlinx.coroutines.delay

/**
 * The dictation deck: record → (transcribe on the phone) → correct the transcript → make slips.
 * Typing is always available, so capture works with no speech model installed.
 */
@Composable
fun CaptureScreen(nav: NavController, vm: CaptureViewModel, autoStart: Boolean) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val level by vm.audio.level.collectAsStateWithLifecycle()
    val currentLevel by rememberUpdatedState(level)
    var askedAuto by rememberSaveable { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val haptics = Relay.haptics
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        if (granted && vm.startRecording()) haptics.confirm()
    }
    fun record() {
        if (vm.audio.hasPermission()) { if (vm.startRecording()) haptics.confirm() } else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun stop() { haptics.tick(); vm.stopRecording() }

    // Counter and waveform: a local clock while recording (works for both Whisper and the system
    // recogniser) and a rolling window of input levels.
    var elapsed by remember { mutableLongStateOf(0L) }
    val levels = remember { mutableStateListOf<Float>() }
    LaunchedEffect(ui.phase) {
        if (ui.phase != CapturePhase.RECORDING) return@LaunchedEffect
        val start = System.currentTimeMillis(); levels.clear()
        while (true) {
            elapsed = System.currentTimeMillis() - start
            levels.add(currentLevel.coerceIn(0f, 1f)); if (levels.size > 120) levels.removeAt(0)
            delay(50)
        }
    }
    LaunchedEffect(autoStart) {
        if (autoStart && !askedAuto && ui.phase == CapturePhase.IDLE) { askedAuto = true; record() }
    }

    val deck = when (ui.phase) {
        CapturePhase.RECORDING -> DeckState.RECORDING
        CapturePhase.TRANSCRIBING, CapturePhase.EXTRACTING -> DeckState.PROCESSING
        else -> DeckState.READY
    }
    val status = when (ui.phase) {
        CapturePhase.RECORDING -> if (ui.usingSystemRecognizer) "Listening" else "Recording"
        CapturePhase.TRANSCRIBING -> "Transcribing on this phone"
        CapturePhase.EXTRACTING -> if (ui.stage == Stage.DECIDING) "Suggesting reminders" else "Sorting into slips"
        else -> if (ui.transcript.isNotBlank()) "Ready – check the transcript" else "Ready"
    }
    val hasText = ui.transcript.isNotBlank()

    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar("Incoming dispatch", nav) {
            if (ui.phase != CapturePhase.IDLE || hasText) RelayButton("Start over", { vm.reset(); typing = false; elapsed = 0; levels.clear() }, kind = ButtonKind.QUIET)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Grid.gutter, vertical = Grid.x3),
            verticalArrangement = Arrangement.spacedBy(Grid.x4),
        ) {
            DictationDeck(
                state = deck, elapsedMs = elapsed, levels = levels, status = status,
                onRecord = { typing = false; record() }, onStop = ::stop,
                engine = engineLine(vm, ui.usingSystemRecognizer, ui.sttEngine),
                onCancel = if (deck == DeckState.READY) null else ({ vm.cancel() }),
                secondaryKey = if (deck != DeckState.PROCESSING && !hasText && !typing) ({
                    RelayButton("Type instead", { if (deck == DeckState.RECORDING) vm.cancel(); typing = true }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Keyboard)
                }) else null,
            )

            if (ui.phase == CapturePhase.RECORDING) {
                if (ui.usingSystemRecognizer && ui.partial.isNotBlank()) Text(raw(ui.partial), style = Relay.type.body, color = Relay.colors.inkMuted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                MonoText("Cancel discards the recording. Audio never leaves this phone.")
            }
            if (ui.phase == CapturePhase.TRANSCRIBING) MonoText("One model is loaded at a time, so this can take a moment.")
            if (ui.phase == CapturePhase.EXTRACTING) MonoText("Nothing is filed until you check the slips.")
            if (permissionDenied) Notice("Microphone access was denied. You can type instead, or allow it in system settings.", tone = Tone.SIGNAL, title = "Microphone")

            if (deck == DeckState.READY && (hasText || typing)) {
                TranscriptEditor(
                    ui.transcript, vm::editTranscript,
                    label = when { ui.sttEngine != null -> "Transcript"; else -> "Dictate by typing" },
                    autoFocus = typing && !hasText,
                )
                ui.sttEngine?.let { MonoText("Heard with $it. Correct anything it got wrong – the original is kept in Archive.") }
            }
            ui.message?.let { Notice(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, tone = Tone.SIGNAL) }
        }
        // Outside the scrolling area, so the keyboard never covers Make slips.
        if (deck == DeckState.READY && (hasText || typing)) {
            SlipActions(Modifier.padding(horizontal = Grid.gutter, vertical = Grid.x2)) {
                RelayButton("Make slips", { vm.extract { nav.navigate("review") } }, enabled = hasText, icon = RelayIcons.Receipt)
                RelayButton("Record again", { vm.reset(); elapsed = 0; record() }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Mic)
            }
        }
    }
}

private fun engineLine(vm: CaptureViewModel, system: Boolean, used: String?): String = when {
    used != null -> used
    system -> "Android on-device recogniser"
    vm.speechEngineReady() -> "Whisper · on this phone"
    vm.systemRecognizerAvailable() -> "Android on-device recogniser"
    else -> "No speech model – type, or install Whisper in Settings"
}

@Composable
private fun TranscriptEditor(text: String, onChange: (String) -> Unit, label: String, autoFocus: Boolean) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(autoFocus) { if (autoFocus) runCatching { focus.requestFocus() } }
    val c = Relay.colors
    // The field keeps its own copy of the text: fed straight from the view model's flow, fast typing loses or
    // reorders characters. Changes from outside (a new transcript, Start over) are copied in.
    var value by remember { mutableStateOf(text) }
    // The flow echoes what was typed a frame or more late. An echo of something typed here is not a change
    // from outside; copying it back would wipe the characters typed since.
    val sent = remember { ArrayDeque<String>() }
    LaunchedEffect(text) {
        when {
            text == value -> sent.clear()
            text in sent -> Unit
            else -> { sent.clear(); value = text }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(Grid.x1)) {
        MonoLabel(label)
        OutlinedTextField(
            value, { value = it; sent.addLast(it); if (sent.size > 64) sent.removeFirst(); onChange(it) }, Modifier.fillMaxWidth().heightIn(min = 160.dp).focusRequester(focus).semantics { contentDescription = label },
            textStyle = Relay.type.body, shape = Radii.slip,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = c.paperRaised, unfocusedContainerColor = c.paperRaised,
                focusedBorderColor = c.ink, unfocusedBorderColor = c.edge, cursorColor = c.ink,
            ),
        )
    }
}
