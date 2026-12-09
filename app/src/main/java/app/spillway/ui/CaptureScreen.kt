package app.spillway.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.capture.Stage

/**
 * Brain dump: record → (transcribe) → edit transcript → extract. Typing is always possible,
 * so the screen works with no model installed at all.
 */
@Composable
fun CaptureScreen(nav: NavController, vm: CaptureViewModel, autoStart: Boolean) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val level by vm.audio.level.collectAsStateWithLifecycle()
    val seconds by vm.audio.seconds.collectAsStateWithLifecycle()
    var askedAuto by rememberSaveable { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        if (granted) vm.startRecording()
    }
    fun record() { if (vm.audio.hasPermission()) vm.startRecording() else permission.launch(Manifest.permission.RECORD_AUDIO) }

    LaunchedEffect(autoStart) {
        if (autoStart && !askedAuto && ui.phase == CapturePhase.IDLE) { askedAuto = true; record() }
    }

    Scaffold(topBar = {
        BackBar("Brain dump", nav) {
            if (ui.phase != CapturePhase.IDLE || ui.transcript.isNotEmpty()) TextButton(onClick = { vm.reset() }) { Text("Start over") }
        }
    }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (ui.phase) {
                CapturePhase.IDLE -> {
                    Note("Say everything on your mind. Spillway splits it into tasks you can review before anything is saved.")
                    RecordButton(recording = false, level = 0f, onClick = ::record)
                    engineLine(vm)?.let { Note(it) }
                    if (permissionDenied) Note("Microphone access was denied. You can still type below, or allow it in system settings.", color = MaterialTheme.colorScheme.tertiary)
                    TranscriptEditor(ui.transcript, vm::editTranscript, label = "…or type here")
                }
                CapturePhase.RECORDING -> {
                    Text(
                        if (ui.usingSystemRecognizer) "Listening (Android on-device recogniser)" else "Recording · %d:%02d".format(seconds / 60, seconds % 60),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    RecordButton(recording = true, level = level, onClick = { vm.stopRecording() })
                    if (ui.usingSystemRecognizer && ui.partial.isNotBlank()) Note(ui.partial)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { vm.stopRecording() }) { Icon(Icons.Outlined.Stop, null); Spacer(Modifier.size(6.dp)); Text("Stop") }
                        OutlinedButton(onClick = { vm.cancel() }) { Icon(Icons.Outlined.Close, null); Spacer(Modifier.size(6.dp)); Text("Cancel") }
                    }
                    Note("Cancel throws the recording away. Audio is never uploaded.")
                }
                CapturePhase.TRANSCRIBING -> Working("Transcribing on this phone…", "Only one model is loaded at a time, so this can take a moment.") { vm.cancel() }
                CapturePhase.EXTRACTING -> Working(
                    when (ui.stage) { Stage.DECIDING -> "Suggesting reminders…"; else -> "Finding the tasks…" },
                    "Nothing is saved until you confirm the cards.",
                ) { vm.cancel() }
                CapturePhase.EDITING, CapturePhase.REVIEW, CapturePhase.SAVED -> {
                    ui.sttEngine?.let { Note("Transcribed with $it. Edit anything it got wrong – the original is kept with the tasks.") }
                    TranscriptEditor(ui.transcript, vm::editTranscript, label = "Transcript")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { vm.extract { nav.navigate("review") } }, enabled = ui.transcript.isNotBlank()) { Text("Make tasks") }
                        OutlinedButton(onClick = { vm.reset(); record() }) { Icon(Icons.Outlined.Mic, null); Spacer(Modifier.size(6.dp)); Text("Record again") }
                    }
                }
            }
            ui.message?.let { Note(it, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

private fun engineLine(vm: CaptureViewModel): String? = when {
    vm.speechEngineReady() -> "Speech is transcribed on this phone with Whisper."
    vm.systemRecognizerAvailable() -> "No Whisper model installed – Android's on-device recogniser will be used (labelled on the result)."
    else -> "No speech model installed. Typing works; Whisper can be downloaded in Settings → Models."
}

@Composable
private fun RecordButton(recording: Boolean, level: Float, onClick: () -> Unit) {
    val ring by animateFloatAsState(if (recording && !reduceMotion()) 1f + level.coerceIn(0f, 1f) * 0.35f else 1f, label = "level")
    Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
        if (recording) Box(Modifier.size((112 * ring).dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)))
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(96.dp).semantics { contentDescription = if (recording) "Stop recording" else "Start recording" },
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) { Icon(if (recording) Icons.Outlined.Stop else Icons.Outlined.Mic, null, Modifier.size(40.dp)) }
    }
}

@Composable
private fun TranscriptEditor(text: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(text, onChange, Modifier.fillMaxWidth().heightIn(min = 160.dp), label = { Text(label) })
}

@Composable
private fun Working(title: String, note: String, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator()
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Note(note)
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}
