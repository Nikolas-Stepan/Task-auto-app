package app.spillway.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.model.AlertStyle
import app.spillway.core.model.ReminderPreset
import app.spillway.core.reminder.SkipTarget
import app.spillway.core.time.WakingHours
import app.spillway.data.AppSettings
import app.spillway.data.Format
import app.spillway.data.ThemeMode
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val skipOptions = listOf(SkipTarget.Hours(3), SkipTarget.Hours(6), SkipTarget.TomorrowMorning, SkipTarget.Days(1), SkipTarget.Days(2), SkipTarget.Days(3), SkipTarget.Days(7), SkipTarget.Days(14))
private val presets = ReminderPreset.entries.filter { it != ReminderPreset.CUSTOM }

@Composable
fun SettingsScreen(nav: NavController) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val s by graph.settings.flow.collectAsStateWithLifecycle()
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { resumed++; onPauseOrDispose { } }
    var pickStart by remember { mutableStateOf(false) }
    var pickEnd by remember { mutableStateOf(false) }
    val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

    // Reminder settings change when the next reminder is due → re-plan alarms right away.
    fun updateReminders(f: (AppSettings) -> AppSettings) { graph.settings.update(f); graph.scope.launch { graph.tick() } }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { resumed++ }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        graph.settings.update { it.copy(smsSendingEnabled = ok) }
    }

    Scaffold(topBar = { BackBar("Settings", nav) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // ---------------------------------------------------------------- reminders
            SectionTitle("Reminders")
            Text("Waking hours", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { pickStart = true }) { Text("From " + s.reminders.wakingHours.start.format(timeFmt)) }
                OutlinedButton(onClick = { pickEnd = true }) { Text("Until " + s.reminders.wakingHours.end.format(timeFmt)) }
            }
            Note("Reminders due during quiet hours wait until the window opens. Tasks with a specific time still respect this unless you switch it off on the task.")

            Text("Skip ahead goes to…", style = MaterialTheme.typography.labelLarge)
            val sk = s.reminders.skipAhead
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Choice("Short intervals", sk.subDaily, skipOptions, ::skipLabel) { t -> updateReminders { it.copy(reminders = it.reminders.copy(skipAhead = sk.copy(subDaily = t))) } }
                Choice("Daily", sk.daily, skipOptions, ::skipLabel) { t -> updateReminders { it.copy(reminders = it.reminders.copy(skipAhead = sk.copy(daily = t))) } }
                Choice("Weekly+", sk.weeklyOrLonger, skipOptions, ::skipLabel) { t -> updateReminders { it.copy(reminders = it.reminders.copy(skipAhead = sk.copy(weeklyOrLonger = t))) } }
            }

            Text("Default reminder frequency", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Choice("Due today", s.reminders.dueTodayPreset, presets, { Format.interval(it.defaultInterval) }) { p -> updateReminders { it.copy(reminders = it.reminders.copy(dueTodayPreset = p)) } }
                Choice("Has a date", s.reminders.datedPreset, presets, { Format.interval(it.defaultInterval) }) { p -> updateReminders { it.copy(reminders = it.reminders.copy(datedPreset = p)) } }
                Choice("No date", s.reminders.undatedPreset, presets, { Format.interval(it.defaultInterval) }) { p -> updateReminders { it.copy(reminders = it.reminders.copy(undatedPreset = p)) } }
                Choice("After “I'll do it now”, check in", s.reminders.inProgressCheckIn, listOf(15L, 30L, 60L, 120L, 240L).map(Duration::ofMinutes), { "after " + intervalLabel(it) }) { d ->
                    updateReminders { it.copy(reminders = it.reminders.copy(inProgressCheckIn = d)) }
                }
            }

            Text("How reminders get your attention", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Choice("Ordinary tasks", s.reminders.alertStyle, AlertStyle.entries, ::alertLabel) { a -> updateReminders { it.copy(reminders = it.reminders.copy(alertStyle = a)) } }
                Choice("Urgent tasks", s.reminders.urgentAlertStyle, AlertStyle.entries, ::alertLabel) { a -> updateReminders { it.copy(reminders = it.reminders.copy(urgentAlertStyle = a)) } }
                Choice("Alarm rings for", s.reminders.alarmRingFor, listOf(1L, 2L, 5L, 10L).map(Duration::ofMinutes), { intervalLabel(it) }) { d ->
                    updateReminders { it.copy(reminders = it.reminders.copy(alarmRingFor = d)) }
                }
            }
            Note(alertExplainer)

            // ---------------------------------------------------------------- permissions & timing
            SectionTitle("Notifications and timing")
            key(resumed) {
                val notifOk = NotificationManagerCompat.from(context).areNotificationsEnabled()
                val exactOk = graph.alarms.canScheduleExact()
                val batteryOk = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
                val micOk = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                StatusRow("Notifications", notifOk, if (notifOk) "On" else "Off – reminders can't be shown.") {
                    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else open(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
                StatusRow("Exact alarms", exactOk, if (exactOk) "Allowed – reminders fire on time (within about a minute)." else "Not allowed – Android may deliver reminders several minutes late.") {
                    open(context, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName)))
                }
                StatusRow("Battery", batteryOk, if (batteryOk) "Unrestricted." else "Optimised – usually fine. If reminders arrive late or not at all, set Spillway to Unrestricted.") {
                    open(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
                val fullOk = graph.notifier.canUseFullScreen()
                StatusRow("Full-screen alarms", fullOk, if (fullOk) "Allowed – alarm reminders can fill the screen." else "Off – alarm reminders still ring, but only as a banner.") {
                    if (Build.VERSION.SDK_INT >= 34) open(context, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + context.packageName)))
                }
                StatusRow("Microphone", micOk, if (micOk) "Allowed" else "Asked the first time you record.") {
                    open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)))
                }
            }
            Note("Android decides final delivery. Spillway sets one alarm for the next reminder plus a 15-minute safety check, and re-plans after reboot, time-zone changes and app updates. Some manufacturer battery savers (including Samsung's \"sleeping apps\") can still delay or block them – see docs/REMINDERS.md.")

            // ---------------------------------------------------------------- on-device AI
            SectionTitle("On-device AI")
            TextButton(onClick = { nav.navigate("models") }) { Text("Models – download, verify, delete") }
            ToggleRow("Use the on-device language model to split tasks", s.useLocalLlm) { v -> graph.settings.update { it.copy(useLocalLlm = v) } }
            Note("Off, or not installed: the basic rule-based parser is used, and the review screen says so.")
            ToggleRow("Suggest categories and reminder frequency", s.useDecisionModel) { v -> graph.settings.update { it.copy(useDecisionModel = v) } }
            ToggleRow("Use Android's on-device speech recogniser when Whisper isn't installed", s.allowSystemRecognizer) { v -> graph.settings.update { it.copy(allowSystemRecognizer = v) } }
            var lang by remember { mutableStateOf(s.speechLanguage.orEmpty()) }
            OutlinedTextField(lang, { lang = it; graph.settings.update { st -> st.copy(speechLanguage = it.trim().ifBlank { null }) } }, Modifier.fillMaxWidth(),
                label = { Text("Speech language (e.g. en, hu – blank = detect)") }, singleLine = true)
            var vocab by remember { mutableStateOf(s.vocabularyHint.orEmpty()) }
            OutlinedTextField(vocab, { vocab = it; graph.settings.update { st -> st.copy(vocabularyHint = it.ifBlank { null }) } }, Modifier.fillMaxWidth(),
                label = { Text("Names and words to listen for (helps spelling)") })

            // ---------------------------------------------------------------- AI jobs
            SectionTitle("AI jobs")
            TextButton(onClick = { nav.navigate("providers") }) { Text("AI providers and keys") }
            TextButton(onClick = { nav.navigate("policies") }) { Text("AI permissions – what it may do without asking") }
            TextButton(onClick = { nav.navigate(Dest.DISPATCH) }) { Text("All AI jobs (Dispatch)") }
            ToggleRow("Allow sending SMS directly (otherwise messages open in your app for you to send)", s.smsSendingEnabled) { v ->
                if (v && context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) smsPermission.launch(Manifest.permission.SEND_SMS)
                else graph.settings.update { it.copy(smsSendingEnabled = v) }
            }
            PreferencesEditor()

            // ---------------------------------------------------------------- appearance
            SectionTitle("Appearance")
            Choice("Theme", s.theme, ThemeMode.entries, { it.name.prettyEnum() }) { t -> graph.settings.update { it.copy(theme = t) } }
            ToggleRow("Haptic feedback", s.haptics) { v -> graph.settings.update { it.copy(haptics = v) } }
            ToggleRow("High contrast", s.highContrast) { v -> graph.settings.update { it.copy(highContrast = v) } }
            ToggleRow("Reduce motion (also follows the system's animation setting)", s.reduceMotion) { v -> graph.settings.update { it.copy(reduceMotion = v) } }
            Note("Animations follow the system “Remove animations” setting.")
            Text("Spillway – everything runs on this phone. No account, no server.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 24.dp))
        }
    }

    if (pickStart) PickTime(s.reminders.wakingHours.start, onDismiss = { pickStart = false }, onPicked = { t -> setWaking(graph, t, null) })
    if (pickEnd) PickTime(s.reminders.wakingHours.end, onDismiss = { pickEnd = false }, onPicked = { t -> setWaking(graph, null, t) })
}

/** Shared with the task editor. */
fun alertLabel(a: AlertStyle): String = when (a) {
    AlertStyle.STANDARD -> "Notification"
    AlertStyle.POPUP -> "Pop-up"
    AlertStyle.ALARM -> "Alarm"
}

const val alertExplainer = "Notification: an ordinary notice, grouped and rate-limited. " +
    "Pop-up: drops down over whatever you're doing, with sound and all four buttons, every time. " +
    "Alarm: rings on the alarm volume and fills the screen (also when locked) until you answer; after the ring time it stays as a silent notice. " +
    "A task can override this in its reminder settings. Do Not Disturb still applies unless you allow Spillway in it."

private fun setWaking(graph: app.spillway.AppGraph, start: LocalTime?, end: LocalTime?) {
    val cur = graph.settings.current.reminders.wakingHours
    val next = runCatching { WakingHours(start ?: cur.start, end ?: cur.end) }.getOrNull() ?: return // start == end is rejected
    graph.settings.update { it.copy(reminders = it.reminders.copy(wakingHours = next)) }
    graph.scope.launch { graph.tick() }
}

@Composable
private fun StatusRow(title: String, ok: Boolean, detail: String, onFix: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onFix).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Note(detail, attention = !ok)
        }
        if (!ok) TextButton(onClick = onFix) { Text("Fix") }
    }
}

@Composable
fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    app.spillway.design.components.ToggleRow(label, checked, onChange)

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/** Things the AI may read with the read_preferences tool. Stored locally; sent only when a job reads them. */
@Composable
private fun PreferencesEditor() {
    val graph = LocalGraph.current
    val p = graph.settings.flow.collectAsStateWithLifecycle().value.preferences
    var city by remember { mutableStateOf(p.homeCity.orEmpty()) }
    var budget by remember { mutableStateOf(p.dateBudget.orEmpty()) }
    var interests by remember { mutableStateOf(p.interests.joinToString(", ")) }
    var dietary by remember { mutableStateOf(p.dietary.orEmpty()) }
    var radius by remember { mutableStateOf(p.travelRadiusKm?.toString().orEmpty()) }
    fun save() = graph.settings.update {
        it.copy(preferences = it.preferences.copy(
            homeCity = city.trim().ifBlank { null }, dateBudget = budget.trim().ifBlank { null },
            interests = interests.split(',').map(String::trim).filter(String::isNotEmpty),
            dietary = dietary.trim().ifBlank { null }, travelRadiusKm = radius.trim().toIntOrNull(),
        ))
    }
    Text("About you (only read by AI jobs that need it)", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
    OutlinedTextField(city, { city = it; save() }, Modifier.fillMaxWidth(), label = { Text("Home city") }, singleLine = true)
    OutlinedTextField(budget, { budget = it; save() }, Modifier.fillMaxWidth(), label = { Text("Typical budget for outings") }, singleLine = true)
    OutlinedTextField(interests, { interests = it; save() }, Modifier.fillMaxWidth(), label = { Text("Interests (comma separated)") })
    OutlinedTextField(dietary, { dietary = it; save() }, Modifier.fillMaxWidth(), label = { Text("Dietary needs") }, singleLine = true)
    OutlinedTextField(radius, { radius = it.filter(Char::isDigit); save() }, Modifier.fillMaxWidth(), label = { Text("How far you'll travel (km)") }, singleLine = true)
}
