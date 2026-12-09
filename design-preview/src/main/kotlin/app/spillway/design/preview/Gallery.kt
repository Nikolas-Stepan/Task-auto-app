package app.spillway.design.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.components.AuthorisationSlip
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.ConfirmationReceipt
import app.spillway.design.components.ConfirmationStamp
import app.spillway.design.components.DeckState
import app.spillway.design.components.DestinationHeader
import app.spillway.design.components.DictationDeck
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.EmptyState
import app.spillway.design.components.FieldRow
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.MonoText
import app.spillway.design.components.Notice
import app.spillway.design.components.Origin
import app.spillway.design.components.RelayButton
import app.spillway.design.components.RelayDestination
import app.spillway.design.components.RelayIconButton
import app.spillway.design.components.RelayNavBar
import app.spillway.design.components.RelayTopBar
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.SettingRow
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.StatusTag
import app.spillway.design.components.SwipeAction
import app.spillway.design.components.SwipeSlip
import app.spillway.design.components.ToggleRow
import app.spillway.design.components.Tone
import app.spillway.design.components.TrackEvent
import app.spillway.design.components.TrackState
import app.spillway.design.components.TrackingTimeline
import app.spillway.design.components.refNumber
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid

/* Sample content only – these sheets exercise the components; the app feeds them real data. */

@Composable
fun Frame(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Relay.colors.paper)) { content() }
}

private val destinations = listOf(
    RelayDestination("desk", "Desk", RelayIcons.Desk, badge = 2),
    RelayDestination("schedule", "Schedule", RelayIcons.Schedule),
    RelayDestination("dispatch", "Dispatch", RelayIcons.Dispatch, badge = 1),
    RelayDestination("archive", "Archive", RelayIcons.Archive),
)

@Composable
private fun Screen(nav: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth(), content = content)
        if (nav != null) RelayNavBar(destinations, nav, {}, {})
    }
}

@Composable
private fun Gutter(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().padding(start = Grid.gutter, end = Grid.gutter, top = Grid.x3), verticalArrangement = Arrangement.spacedBy(Grid.x3), content = content)

@Composable
private fun TaskSlipSample(title: String, ref: String, fields: List<Triple<String, String, Origin?>>, tone: Tone? = null, status: (@Composable () -> Unit)? = null, stamp: String? = null, actions: Boolean = true) {
    Box {
        DispatchSlip(
            kind = "Dispatch slip", ref = ref, tone = tone, status = status,
            stub = if (!actions) null else ({
                app.spillway.design.components.SlipActions {
                    RelayButton("Done", {}, Modifier.weight(1f), ButtonKind.CONFIRM, RelayIcons.Check)
                    RelayButton("Later", {}, kind = ButtonKind.SECONDARY, icon = RelayIcons.Defer)
                    RelayIconButton(RelayIcons.Forward, "Forward to AI", {}, tint = Relay.colors.delegation)
                    RelayIconButton(RelayIcons.More, "More", {})
                }
            }),
        ) {
            SlipTitle(title)
            fields.forEach { (l, v, o) -> FieldRow(l, v, origin = o) }
        }
        if (stamp != null) ConfirmationStamp(stamp, Modifier.align(Alignment.TopEnd).padding(top = 40.dp, end = 16.dp))
    }
}

@Composable
fun DeskSheet() = Screen("desk") {
    DestinationHeader("Desk", "WED 9 DEC · 3 OPEN · 1 IN HAND") {
        RelayIconButton(RelayIcons.Settings, "Settings", {})
    }
    Gutter {
        SectionHeader("Redelivered", count = 1)
        SwipeSlip(SwipeAction("Start now", RelayIcons.Play, Tone.NEUTRAL) {}, SwipeAction("Later", RelayIcons.Defer, Tone.DEFERRED) {}) {
            TaskSlipSample(
                "Call the dentist about the crown", refNumber('D', "a1"),
                listOf(Triple("Due", "Today, 17:00", Origin.STATED), Triple("Reminds", "Every 30 min · next 14:30", Origin.DEFAULT), Triple("Owner", "You", null)),
                status = { StatusTag("2nd notice", Tone.NEUTRAL) },
            )
        }
        SectionHeader("In hand", count = 1)
        TaskSlipSample(
            "Draft the Q1 budget note", refNumber('D', "b2"),
            listOf(Triple("Started", "11:05 · 1 h 20 min ago", null), Triple("Reminds", "Check-in at 13:00", Origin.SET_BY_YOU)),
            actions = false, status = { StatusTag("In hand", Tone.NEUTRAL) },
        )
        SectionHeader("Today", count = 1)
        TaskSlipSample(
            "Buy oat milk and batteries", refNumber('D', "c3"),
            listOf(Triple("Due", "Today", Origin.SUGGESTED), Triple("Repeats", "—", null)),
            stamp = "Done",
        )
    }
}

@Composable
fun CaptureSheet() = Screen(null) {
    RelayTopBar("New dispatch", onBack = {}, ref = refNumber('C', "cap1"))
    Gutter {
        Spacer(Modifier.height(Grid.x2))
        DictationDeck(
            state = DeckState.RECORDING, elapsedMs = 42_300,
            levels = List(80) { i -> (0.15f + 0.8f * kotlin.math.abs(kotlin.math.sin(i * 0.37f) * kotlin.math.cos(i * 0.11f))) },
            status = "Listening. Talk as long as you like – tap Stop when you're done.",
            engine = "whisper base · on device", onRecord = {}, onStop = {}, onCancel = {},
        )
        DictationDeck(
            state = DeckState.READY, elapsedMs = 0, levels = emptyList(),
            status = "Nothing leaves the phone. Speech is transcribed on this device.",
            onRecord = {}, onStop = {},
            secondaryKey = { app.spillway.design.components.TransportKey(RelayIcons.Keyboard, "Type", {}, size = 64.dp, fill = androidx.compose.ui.graphics.Color.Transparent, ink = Relay.colors.ink, ring = Relay.colors.edge) },
        )
    }
}

@Composable
fun ReviewSheet() = Screen(null) {
    RelayTopBar("3 slips to file", onBack = {}, ref = "FROM " + refNumber('C', "cap1"))
    Gutter {
        Notice("Solid marks are what you said. Dashed marks are suggestions – check them before filing.", title = "How to read these slips")
        DispatchSlip("Slip 1 of 3", ref = refNumber('D', "r1"), stub = {
            Row(horizontalArrangement = Arrangement.spacedBy(Grid.x2)) {
                RelayButton("Edit", {}, kind = ButtonKind.SECONDARY, icon = RelayIcons.Edit)
                RelayButton("Remove", {}, kind = ButtonKind.QUIET)
            }
        }) {
            SlipTitle("Text Anna about Saturday dinner")
            FieldRow("Due", "Fri 11 Dec, 18:00", origin = Origin.STATED, onClick = {})
            FieldRow("Reminds", "Fri 09:00, then hourly", origin = Origin.SUGGESTED, onClick = {})
            FieldRow("Repeats", "Not repeating", origin = Origin.DEFAULT, onClick = {})
            FieldRow("People", "Anna", origin = Origin.STATED, onClick = {})
            FieldRow("Owner", "You", origin = Origin.DEFAULT, onClick = {})
            MonoText("“…and text Anna about dinner on Saturday by Friday evening…”")
        }
        DispatchSlip("Slip 2 of 3", ref = refNumber('D', "r2")) {
            SlipTitle("Pay the electricity bill")
            FieldRow("Due", "Mon 14 Dec", origin = Origin.SET_BY_YOU, onClick = {})
            FieldRow("Amount", "EUR 64.20", origin = Origin.STATED, onClick = {})
            FieldRow("Repeats", "Monthly on the 14th", origin = Origin.SUGGESTED, onClick = {})
            Notice("Is this every month, or just this once?", tone = Tone.SIGNAL, title = "Question")
        }
        RelayButton("File 3 slips", {}, Modifier.fillMaxWidth(), ButtonKind.PRIMARY, RelayIcons.Check)
    }
}

@Composable
fun DispatchSheet() = Screen("dispatch") {
    DestinationHeader("Dispatch", "2 FORWARDED · 1 NEEDS YOU")
    Gutter {
        SectionHeader("Tracking · " + refNumber('J', "job1"))
        SlipTitle("Book a table for Saturday, 4 people")
        TrackingTimeline(
            listOf(
                TrackEvent("10:02", "Forwarded to Claude", TrackState.YOU, "Outcome: calendar event"),
                TrackEvent("10:02", "Searched three restaurants near Andrássy út", TrackState.DONE, evidence = listOf("3 sources")),
                TrackEvent("10:04", "Wants to add a calendar event", TrackState.AWAITING_YOU, "Waiting for your authorisation"),
                TrackEvent("—", "Create event and verify it exists", TrackState.NOTE),
            ),
        )
        AuthorisationSlip(
            "Add to calendar", listOf("Title" to "Dinner – Borkonyha", "When" to "Sat 12 Dec, 19:30–21:30", "Calendar" to "Personal", "Guests" to "None"),
            reason = "Calendar writes need your approval (Settings → Policies).", ref = refNumber('A', "auth1"), onApprove = {}, onDecline = {},
        )
        SectionHeader("Blocked")
        TrackingTimeline(listOf(TrackEvent("09:40", "Couldn't reach the shop's checkout", TrackState.BLOCKED, "The page asked for a login. Nothing was ordered."), TrackEvent("09:41", "Stopped and handed back to you", TrackState.FAILED)))
    }
}

@Composable
fun ArchiveSheet() = Screen("archive") {
    DestinationHeader("Archive", "LAST 14 DAYS · 9 FILED")
    Gutter {
        ConfirmationReceipt(
            "Dinner booked in your calendar", "Event “Dinner – Borkonyha” created for Sat 12 Dec 19:30 and read back from the calendar.",
            verified = true, evidence = listOf("Calendar event id 4812 read back", "Approved by you 10:05"), issued = "Wed 9 Dec 10:06", ref = refNumber('R', "job1"),
        )
        ConfirmationReceipt(
            "Gift card ordered", "Order placed at the merchant. Delivery and redemption are not tracked.",
            verified = false, evidence = emptyList(), issued = "Tue 8 Dec 16:40", ref = refNumber('R', "job2"), statusNote = "Ordered – delivery not yet confirmed",
        )
        SectionHeader("Filed")
        TaskSlipSample("Renew bike insurance", refNumber('D', "z1"), listOf(Triple("Done", "Mon 7 Dec 18:12", null)), actions = false, status = { StatusTag("Done", Tone.COMPLETION) })
    }
}

@Composable
fun ComponentsSheet() = Screen(null) {
    RelayTopBar("Relay components", onBack = {}, ref = "DESIGN SYSTEM")
    Gutter {
        SectionHeader("Buttons")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Grid.x2), verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
            RelayButton("Primary", {})
            RelayButton("Secondary", {}, kind = ButtonKind.SECONDARY)
            RelayButton("Quiet", {}, kind = ButtonKind.QUIET)
            RelayButton("Record", {}, kind = ButtonKind.SIGNAL, icon = RelayIcons.Mic)
            RelayButton("Forward", {}, kind = ButtonKind.DELEGATE, icon = RelayIcons.Forward)
            RelayButton("Done", {}, kind = ButtonKind.CONFIRM, icon = RelayIcons.Check)
            RelayButton("Stop job", {}, kind = ButtonKind.DESTRUCTIVE)
            RelayButton("Disabled", {}, enabled = false)
        }
        SectionHeader("Status")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Grid.x2), verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
            StatusTag("Needs you", Tone.SIGNAL); StatusTag("Verified", Tone.COMPLETION); StatusTag("Forwarded", Tone.DELEGATION)
            StatusTag("Blocked", Tone.EXCEPTION); StatusTag("Deferred", Tone.DEFERRED); StatusTag("Open", Tone.NEUTRAL)
        }
        SectionHeader("Stamps")
        Row(horizontalArrangement = Arrangement.spacedBy(Grid.x6)) {
            ConfirmationStamp("Done", tone = Tone.COMPLETION, animate = false)
            ConfirmationStamp("Forwarded", tone = Tone.DELEGATION, animate = false)
            ConfirmationStamp("Redeliver 16:00", tone = Tone.DEFERRED, animate = false)
        }
        SectionHeader("Origin")
        Column {
            FieldRow("Due", "Fri 18:00", origin = Origin.STATED); FieldRow("Reminds", "Hourly", origin = Origin.SUGGESTED)
            FieldRow("Repeats", "Weekly", origin = Origin.SET_BY_YOU); FieldRow("Owner", "You", origin = Origin.DEFAULT)
        }
        SectionHeader("Icons")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Grid.x3), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
            listOf(
                RelayIcons.Mic, RelayIcons.Record, RelayIcons.Stop, RelayIcons.Play, RelayIcons.Desk, RelayIcons.Schedule, RelayIcons.Dispatch, RelayIcons.Archive,
                RelayIcons.Check, RelayIcons.Defer, RelayIcons.SkipAhead, RelayIcons.Forward, RelayIcons.Settings, RelayIcons.Close, RelayIcons.Back, RelayIcons.Plus,
                RelayIcons.Lock, RelayIcons.Alert, RelayIcons.Repeat, RelayIcons.Bell, RelayIcons.Edit, RelayIcons.Receipt, RelayIcons.Transcript, RelayIcons.Keyboard,
                RelayIcons.More, RelayIcons.Clock, RelayIcons.Person, RelayIcons.Info,
            ).forEach { Icon(it, it.name, Modifier.size(28.dp), tint = Relay.colors.ink) }
        }
        SectionHeader("Notices & rows")
        Notice("Exact alarms are off, so reminders may arrive up to 10 minutes late.", tone = Tone.SIGNAL, title = "Permission")
        Notice("The provider refused this request. Nothing was sent.", tone = Tone.EXCEPTION, title = "Blocked")
        ToggleRow("Haptics", true, {}, detail = "A short tick when a swipe commits")
        SettingRow("Waking hours", value = "07:30–22:30", onClick = {})
        EmptyState("Nothing on the desk", "When something is on your mind, press the yellow key and talk.")
        Spacer(Modifier.width(1.dp))
        MonoLabel("ref " + refNumber('D', "example"))
        Text(" ")
        MonoText("")
    }
}
