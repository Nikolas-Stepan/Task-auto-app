package app.spillway.agent

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import app.spillway.core.agent.ActionStatus
import app.spillway.core.agent.AgentTool
import app.spillway.core.agent.EvidenceKind
import app.spillway.core.agent.ProposedAction
import app.spillway.core.agent.ToolArgumentException
import app.spillway.core.agent.ToolContext
import app.spillway.core.agent.ToolOutcome
import app.spillway.core.agent.ToolSpec
import app.spillway.core.agent.tools.optStr
import app.spillway.core.agent.tools.prop
import app.spillway.core.agent.tools.schema
import app.spillway.core.agent.tools.str
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

private fun Context.granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
private fun parseLocal(s: String, field: String): LocalDateTime = try { LocalDateTime.parse(s) } catch (e: DateTimeParseException) {
    throw ToolArgumentException("$field must be a local date-time like 2025-12-13T19:00")
}

/** Free/busy for a time range. Titles are included only for the requested range. */
class ReadCalendarTool(private val context: Context) : AgentTool {
    override val spec = ToolSpec("read_calendar", "List the user's calendar events between two local date-times (ISO, e.g. 2025-12-13T00:00).",
        schema(listOf("from", "to")) { prop("from", "string", "Start, local ISO date-time"); prop("to", "string", "End, local ISO date-time") })
    override val sideEffect = false
    override suspend fun propose(args: JsonObject) = ProposedAction.ReadCalendar(args.str("from"), args.str("to"))
    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome {
        if (!context.granted(Manifest.permission.READ_CALENDAR)) return ToolOutcome(ActionStatus.FAILED, "Calendar permission is not granted. Ask the user about their availability instead.")
        val zone = ZoneId.systemDefault()
        val from = parseLocal(args.str("from"), "from").atZone(zone).toInstant().toEpochMilli()
        val to = parseLocal(args.str("to"), "to").atZone(zone).toInstant().toEpochMilli()
        if (to <= from || to - from > 62L * 86_400_000) throw ToolArgumentException("Range must be positive and at most 62 days")
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { android.content.ContentUris.appendId(it, from); android.content.ContentUris.appendId(it, to) }.build()
        val rows = mutableListOf<String>()
        context.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY),
            null, null, CalendarContract.Instances.BEGIN)?.use { c ->
            while (c.moveToNext() && rows.size < 80) {
                val b = java.time.Instant.ofEpochMilli(c.getLong(1)).atZone(zone).toLocalDateTime()
                val e = java.time.Instant.ofEpochMilli(c.getLong(2)).atZone(zone).toLocalDateTime()
                rows += (if (c.getInt(3) == 1) "all day ${b.toLocalDate()}" else "$b – $e") + ": " + (c.getString(0) ?: "(busy)")
            }
        }
        return ToolOutcome(ActionStatus.SUCCEEDED, if (rows.isEmpty()) "No events in that range." else rows.joinToString("\n"), evidence = EvidenceKind.RESEARCH)
    }
}

/**
 * Creates an event tagged with the idempotency key (UID_2445), so a retry after a crash can find the
 * event instead of creating a duplicate, and the result is verified by reading it back.
 */
class CreateCalendarEventTool(private val context: Context) : AgentTool {
    override val spec = ToolSpec("create_calendar_event", "Add an event to the user's calendar. Times are local ISO date-times.",
        schema(listOf("title", "start", "end")) {
            prop("title", "string", "Event title"); prop("start", "string", "Start, local ISO date-time"); prop("end", "string", "End, local ISO date-time")
            prop("location", "string", "Optional location"); prop("description", "string", "Optional notes, may include source links")
            prop("calendar", "string", "Optional calendar name")
        })
    override val sideEffect = true
    override suspend fun propose(args: JsonObject) = ProposedAction.CreateCalendarEvent(args.str("title"), args.str("start"), args.str("end"), args.optStr("location"), args.optStr("calendar"))

    private fun findByUid(uid: String): Long? = context.contentResolver.query(
        CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID), "${CalendarContract.Events.UID_2445} = ? AND ${CalendarContract.Events.DELETED} = 0", arrayOf(uid), null,
    )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    private fun calendarId(name: String?): Long? = context.contentResolver.query(
        CalendarContract.Calendars.CONTENT_URI,
        arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.IS_PRIMARY),
        "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${CalendarContract.Calendars.VISIBLE} = 1", null, null,
    )?.use { c ->
        var first: Long? = null; var primary: Long? = null
        while (c.moveToNext()) {
            val id = c.getLong(0)
            if (name != null && c.getString(1).equals(name, ignoreCase = true)) return@use id
            if (first == null) first = id
            if (c.getInt(2) == 1 && primary == null) primary = id
        }
        primary ?: first
    }

    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome {
        if (!context.granted(Manifest.permission.WRITE_CALENDAR)) return ToolOutcome(ActionStatus.FAILED, "Calendar write permission is not granted.")
        findByUid(idempotencyKey)?.let { return verified(it) }
        val zone = ZoneId.systemDefault()
        val start = parseLocal(args.str("start"), "start").atZone(zone)
        val end = parseLocal(args.str("end"), "end").atZone(zone)
        if (!end.isAfter(start)) throw ToolArgumentException("end must be after start")
        val cal = calendarId(args.optStr("calendar")) ?: return ToolOutcome(ActionStatus.FAILED, "No writable calendar on this phone.")
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal)
            put(CalendarContract.Events.TITLE, args.str("title"))
            put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, end.toInstant().toEpochMilli())
            put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
            args.optStr("location")?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            put(CalendarContract.Events.DESCRIPTION, (args.optStr("description") ?: "") + "\n\nAdded by Spillway")
            put(CalendarContract.Events.UID_2445, idempotencyKey)
        }
        context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: throw IOException("Calendar provider did not confirm the insert")
        val id = findByUid(idempotencyKey) ?: throw IOException("Event not found after insert")
        return verified(id)
    }

    private fun verified(id: Long) = ToolOutcome(ActionStatus.SUCCEEDED, "Calendar event created and verified (id $id).",
        externalRef = "calendar-event:$id", evidence = EvidenceKind.CALENDAR_EVENT_VERIFIED, userNote = "Added to your calendar")

    override suspend fun reconcile(idempotencyKey: String, args: JsonObject): ToolOutcome? {
        if (!context.granted(Manifest.permission.READ_CALENDAR)) return null
        return findByUid(idempotencyKey)?.let(::verified) ?: ToolOutcome(ActionStatus.FAILED, "Not created")
    }
}

/** Writes a message draft. Nothing is sent. */
class DraftMessageTool : AgentTool {
    override val spec = ToolSpec("draft_message", "Prepare a message draft for the user to review. Does NOT send anything.",
        schema(listOf("channel", "recipient_name", "address", "body")) {
            prop("channel", "string", "sms, email or whatsapp"); prop("recipient_name", "string", "Who it is for")
            prop("address", "string", "Only an address provided by the user. Leave empty to let them choose the recipient in their messaging app."); prop("body", "string", "Message text")
        })
    override val sideEffect = false
    override suspend fun propose(args: JsonObject): ProposedAction? = null
    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext) = ToolOutcome(
        ActionStatus.SUCCEEDED, "Draft saved (not sent): to ${args.str("recipient_name")} via ${args.str("channel")}: ${args.str("body")}",
        externalRef = "draft:${idempotencyKey.takeLast(12)}", evidence = EvidenceKind.MESSAGE_DRAFT, userNote = "Draft ready – not sent",
    )
}

/**
 * Hands a message to the user's own app (Messages, e-mail, WhatsApp). The user presses send there and
 * confirms here; only then does it count as sent.
 */
class HandOffMessageTool : AgentTool {
    override val spec = ToolSpec("hand_off_message", "Open the user's messaging app with the message filled in, for them to send. Use when direct sending isn't available.",
        schema(listOf("channel", "recipient_name", "address", "body")) {
            prop("channel", "string", "sms, email or whatsapp"); prop("recipient_name", "string", "Who it is for")
            prop("address", "string", "Only an address provided by the user. Leave empty to let them choose the recipient in their messaging app."); prop("body", "string", "Message text")
        })
    override val sideEffect = true
    override suspend fun propose(args: JsonObject): ProposedAction? = null // the user is the one who sends
    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext) = ToolOutcome(
        ActionStatus.UNKNOWN, "Handed to the user to send via ${args.str("channel")}.",
        userNote = "Ready to send in your ${args.str("channel")} app",
        needsUserConfirmation = "Open the message to ${args.str("recipient_name")}, send it, then confirm here. Did you send it?",
        evidenceIfConfirmed = EvidenceKind.MESSAGE_SENT_USER_CONFIRMED,
    )
}
