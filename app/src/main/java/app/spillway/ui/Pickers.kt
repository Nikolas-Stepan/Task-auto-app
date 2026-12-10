package app.spillway.ui

import app.spillway.design.tr
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** Material date picker. The picker works in UTC milliseconds, so convert via UTC to avoid off-by-one days. */
@Composable
fun PickDate(initial: LocalDate?, onDismiss: () -> Unit, onPicked: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = (initial ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }) { Text(tr("OK")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    ) { DatePicker(state) }
}

@Composable
fun PickTime(initial: LocalTime?, onDismiss: () -> Unit, onPicked: (LocalTime) -> Unit, extraButton: (@Composable () -> Unit)? = null) {
    val t = initial ?: LocalTime.of(9, 0)
    val state = rememberTimePickerState(t.hour, t.minute)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onPicked(LocalTime.of(state.hour, state.minute)); onDismiss() }) { Text(tr("OK")) } },
        dismissButton = { extraButton?.invoke() ?: TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
        text = { TimePicker(state) },
    )
}

/** Date then time, as one flow. */
@Composable
fun PickDateTime(initialDate: LocalDate?, initialTime: LocalTime?, onDismiss: () -> Unit, onPicked: (LocalDate, LocalTime) -> Unit) {
    var date by remember { mutableStateOf<LocalDate?>(null) }
    if (date == null) PickDate(initialDate, onDismiss = { if (date == null) onDismiss() }, onPicked = { date = it })
    else PickTime(initialTime, onDismiss = onDismiss, onPicked = { onPicked(date!!, it) })
}

/** A small labelled dropdown for enums and presets. */
@Composable
fun <T> Choice(label: String, current: T, options: List<T>, name: (T) -> String, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(tr("$label: ${name(current)}")) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(tr(name(o))) }, onClick = { open = false; onChoose(o) }) }
        }
    }
}

fun String.prettyEnum() = lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
