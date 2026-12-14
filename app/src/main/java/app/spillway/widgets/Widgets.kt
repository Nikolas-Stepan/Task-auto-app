package app.spillway.widgets

import app.spillway.data.shownTitle
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.spillway.R
import app.spillway.SpillwayApp
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.reminder.TaskView
import app.spillway.data.Format
import app.spillway.data.TaskItem
import app.spillway.design.components.refNumber
import app.spillway.notifications.Notifier
import app.spillway.reminders.ActionReceiver
import app.spillway.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/*
 * Widgets use buttons, not swipes: RemoteViews cannot do real swipe gestures and we don't fake them.
 */

private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

object WidgetUpdater {
    const val EXTRA_START_CAPTURE = "start_capture"

    fun requestUpdate(context: Context) {
        widgetScope.launch { update(context) }
    }

    suspend fun update(context: Context) {
        val g = SpillwayApp.graph(context)
        val mgr = AppWidgetManager.getInstance(context)
        val quick = mgr.getAppWidgetIds(ComponentName(context, QuickCaptureWidget::class.java))
        val next = mgr.getAppWidgetIds(ComponentName(context, NextTaskWidget::class.java))
        val desk = mgr.getAppWidgetIds(ComponentName(context, TodayWidget::class.java))
        quick.forEach { mgr.updateAppWidget(it, captureViews(context)) }
        if (next.isEmpty() && desk.isEmpty()) return
        val items = g.tasks.snapshot()
        val now = Instant.now(); val zone = ZoneId.systemDefault()
        val today = items.filter { it.view == TaskView.TODAY }.sortedWith(compareBy({ it.dueAt ?: it.occurrence.nextReminderAt ?: Instant.MAX }, { it.task.createdAt }))
        val q = queue(items, today)
        next.forEach { mgr.updateAppWidget(it, nextViews(context, q, nextPage(context), now, zone)) }
        desk.forEach { mgr.updateAppWidget(it, todayViews(context, today, items, now, zone)) }
    }

    private fun open(context: Context, code: Int, build: Intent.() -> Unit) = PendingIntent.getActivity(
        context, code, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(build),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Opens the app's capture screen (used when the widget can't record by itself, e.g. no microphone permission yet). */
    private fun captureInApp(context: Context) = open(context, 100) { putExtra(EXTRA_START_CAPTURE, true) }

    /** The capture key: records right in the widget when possible, else opens the app's capture screen. */
    private fun captureKey(context: Context): PendingIntent =
        if (WidgetCaptureService.canRunFromWidget(context)) WidgetCaptureService.intent(context, WidgetCaptureService.ACTION_TOGGLE)
        else captureInApp(context)

    private fun self(context: Context, cls: Class<*>, action: String, code: Int) = PendingIntent.getBroadcast(
        context, code, Intent(context, cls).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun captureViews(context: Context) = RemoteViews(context.packageName, R.layout.widget_capture).apply {
        val st = WidgetCaptureState.sanitize(context, WidgetCaptureService.running).let {
            // A filed/problem card is a receipt, not a permanent fixture.
            if ((it.phase == WidgetCaptureState.Phase.FILED || it.phase == WidgetCaptureState.Phase.PROBLEM) && System.currentTimeMillis() - it.at > 3 * 3600_000L) WidgetCaptureState.State() else it
        }
        val key = captureKey(context)
        setOnClickPendingIntent(R.id.cap_key, key)
        setOnClickPendingIntent(R.id.cap_text, key)
        setViewVisibility(R.id.cap_clock, android.view.View.GONE)
        setViewVisibility(R.id.cap_side, android.view.View.GONE)
        setViewVisibility(R.id.cap_dismiss, android.view.View.GONE)
        setViewVisibility(R.id.cap_titles, android.view.View.GONE)
        setImageViewResource(R.id.cap_key, R.drawable.ic_mic)
        setContentDescription(R.id.cap_key, context.getString(R.string.capture_desc))
        val dismiss = self(context, QuickCaptureWidget::class.java, QuickCaptureWidget.ACTION_DISMISS, 301)
        when (st.phase) {
            WidgetCaptureState.Phase.READY -> {
                setTextViewText(R.id.cap_title, context.getString(R.string.capture))
                setTextViewText(R.id.cap_meta, if (WidgetCaptureService.canRunFromWidget(context)) "Tap · speak your list · tap again" else context.getString(R.string.capture_meta))
            }
            WidgetCaptureState.Phase.RECORDING -> {
                setImageViewResource(R.id.cap_key, R.drawable.ic_stop)
                setContentDescription(R.id.cap_key, "Stop and file")
                setTextViewText(R.id.cap_title, "Listening…")
                setViewVisibility(R.id.cap_clock, android.view.View.VISIBLE)
                setChronometer(R.id.cap_clock, st.startedAt, null, true)
                setTextViewText(R.id.cap_meta, "Tap to stop and file")
                setViewVisibility(R.id.cap_side, android.view.View.VISIBLE)
                setTextViewText(R.id.cap_side, "Cancel")
                setOnClickPendingIntent(R.id.cap_side, WidgetCaptureService.intent(context, WidgetCaptureService.ACTION_CANCEL))
            }
            WidgetCaptureState.Phase.PROCESSING -> {
                setTextViewText(R.id.cap_title, "Sorting into slips…")
                setTextViewText(R.id.cap_meta, "On the phone · nothing leaves it")
            }
            WidgetCaptureState.Phase.FILED -> {
                setTextViewText(R.id.cap_title, "Filed ${st.count} slip${if (st.count == 1) "" else "s"}")
                setTextViewText(R.id.cap_meta, "Not reviewed · tap a slip in the app to edit")
                setViewVisibility(R.id.cap_side, android.view.View.VISIBLE)
                setTextViewText(R.id.cap_side, context.getString(R.string.undo))
                setOnClickPendingIntent(R.id.cap_side, self(context, QuickCaptureWidget::class.java, QuickCaptureWidget.ACTION_UNDO, 302))
                setViewVisibility(R.id.cap_dismiss, android.view.View.VISIBLE)
                setOnClickPendingIntent(R.id.cap_dismiss, dismiss)
                setViewVisibility(R.id.cap_titles, android.view.View.VISIBLE)
                setTextViewText(R.id.cap_titles, st.titles.joinToString("\n") { "▪ $it" })
                setOnClickPendingIntent(R.id.cap_titles, open(context, 103) { putExtra(Notifier.EXTRA_OPEN_QUEUE, true) })
            }
            WidgetCaptureState.Phase.PROBLEM -> {
                setTextViewText(R.id.cap_title, "Not filed")
                setTextViewText(R.id.cap_meta, "Tap the key to try again")
                setViewVisibility(R.id.cap_dismiss, android.view.View.VISIBLE)
                setOnClickPendingIntent(R.id.cap_dismiss, dismiss)
                setViewVisibility(R.id.cap_titles, android.view.View.VISIBLE)
                setTextViewText(R.id.cap_titles, st.message ?: "Something went wrong.")
                setOnClickPendingIntent(R.id.cap_titles, captureInApp(context))
            }
        }
    }

    private fun action(context: Context, item: TaskItem, kind: String) = PendingIntent.getBroadcast(
        context, ("w" + item.occurrence.id + kind).hashCode(),
        Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.ACTION)
            .putExtra(ActionReceiver.EXTRA_OCC, item.occurrence.id)
            .putExtra(ActionReceiver.EXTRA_VERSION, item.occurrence.version)
            .putExtra(ActionReceiver.EXTRA_KIND, kind),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun meta(item: TaskItem, now: Instant, zone: ZoneId): String = listOfNotNull(
        item.dueAt?.let { "due " + Format.whenShort(it, now, zone) },
        item.occurrence.nextReminderAt?.let { "notice " + Format.whenShort(it, now, zone) },
    ).joinToString(" · ")

    /** What the next-slip widget pages through: today first, then anything else waiting on the desk. */
    private fun queue(items: List<TaskItem>, today: List<TaskItem>): List<TaskItem> =
        today + items.filter { it.view != TaskView.TODAY && it.occurrence.status == OccurrenceStatus.OPEN && it.occurrence.reminderCount > 0 }
            .sortedBy { it.occurrence.firstReminderAt ?: Instant.MAX }

    fun nextViews(context: Context, queue: List<TaskItem>, page: Int, now: Instant, zone: ZoneId) = RemoteViews(context.packageName, R.layout.widget_next).apply {
        val item = queue.getOrNull(if (queue.isEmpty()) 0 else page.mod(queue.size))
        setOnClickPendingIntent(R.id.next_page, self(context, NextTaskWidget::class.java, NextTaskWidget.ACTION_PAGE, 310))
        setViewVisibility(R.id.next_page, if (queue.size > 1) android.view.View.VISIBLE else android.view.View.GONE)
        if (item == null) {
            setTextViewText(R.id.next_label, context.getString(R.string.next_label))
            setTextViewText(R.id.next_title, context.getString(R.string.nothing_due))
            setTextViewText(R.id.next_meta, "")
            setTextViewText(R.id.next_ref, "")
            setViewVisibility(R.id.next_actions, android.view.View.GONE)
            setOnClickPendingIntent(R.id.widget_root, captureKey(context))
        } else {
            val pos = queue.indexOf(item) + 1
            setTextViewText(R.id.next_label, if (queue.size > 1) "${context.getString(R.string.next_label)} · $pos of ${queue.size}" else context.getString(R.string.next_label))
            setTextViewText(R.id.next_title, item.task.shownTitle)
            setTextViewText(R.id.next_meta, meta(item, now, zone))
            setTextViewText(R.id.next_ref, refNumber('D', item.occurrence.id))
            setViewVisibility(R.id.next_actions, android.view.View.VISIBLE)
            setOnClickPendingIntent(R.id.next_done, action(context, item, ActionReceiver.DONE))
            setOnClickPendingIntent(R.id.next_later, action(context, item, ActionReceiver.LATER))
            setOnClickPendingIntent(R.id.next_skip, action(context, item, ActionReceiver.SKIP))
            setOnClickPendingIntent(R.id.next_now, action(context, item, ActionReceiver.NOW))
            setOnClickPendingIntent(R.id.widget_root, open(context, item.occurrence.id.hashCode()) { putExtra(Notifier.EXTRA_OPEN_OCC, item.occurrence.id) })
        }
    }

    fun todayViews(context: Context, today: List<TaskItem>, all: List<TaskItem>, now: Instant, zone: ZoneId) =
        RemoteViews(context.packageName, R.layout.widget_today).apply {
            setTextViewText(R.id.today_count, context.getString(R.string.today_count, today.size))
            val recording = WidgetCaptureState.sanitize(context, WidgetCaptureService.running).phase == WidgetCaptureState.Phase.RECORDING
            setImageViewResource(R.id.today_capture, if (recording) R.drawable.ic_stop else R.drawable.ic_mic)
            setOnClickPendingIntent(R.id.today_capture, captureKey(context))
            setOnClickPendingIntent(R.id.widget_root, open(context, 101) {})
            val upcoming = today + all.filter { it.view == TaskView.UPCOMING && it.occurrence.status == OccurrenceStatus.OPEN }
                .sortedBy { it.dueAt ?: Instant.MAX }.take(5)
            val builder = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1).setHasStableIds(true)
            upcoming.take(12).forEach { item ->
                val occ = item.occurrence
                val row = RemoteViews(context.packageName, R.layout.widget_today_row).apply {
                    setTextViewText(R.id.row_title, item.task.shownTitle)
                    setTextViewText(R.id.row_meta, meta(item, now, zone).ifEmpty { if (item.view == TaskView.TODAY) "today" else "upcoming" })
                    setContentDescription(R.id.row_done, "Done: " + item.task.title)
                    setContentDescription(R.id.row_later, "Later: " + item.task.title)
                    fun fill(kind: String) = Intent().putExtra(WidgetTapActivity.EXTRA_OCC, occ.id).putExtra(WidgetTapActivity.EXTRA_VERSION, occ.version)
                        .putExtra(WidgetTapActivity.EXTRA_KIND, kind)
                    setOnClickFillInIntent(R.id.row_done, fill(ActionReceiver.DONE))
                    setOnClickFillInIntent(R.id.row_later, fill(ActionReceiver.LATER))
                    setOnClickFillInIntent(R.id.row_open, fill(WidgetTapActivity.OPEN))
                }
                builder.addItem(occ.id.hashCode().toLong(), row)
            }
            setRemoteAdapter(R.id.today_list, builder.build())
            // Rows can only carry fill-ins for one template; a tiny invisible activity routes each tap.
            setPendingIntentTemplate(R.id.today_list, PendingIntent.getActivity(
                context, 102, Intent(context, WidgetTapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            setViewVisibility(R.id.today_list, if (upcoming.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE)
            setViewVisibility(R.id.today_empty, if (upcoming.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE)
        }
}

private fun nextPage(context: Context) = context.getSharedPreferences("widget_capture", Context.MODE_PRIVATE).getInt("nextPage", 0)
private fun setNextPage(context: Context, p: Int) = context.getSharedPreferences("widget_capture", Context.MODE_PRIVATE).edit().putInt("nextPage", p).apply()

abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = WidgetUpdater.requestUpdate(context)
}

/** Runs [block] off the main thread while keeping the broadcast alive. */
private fun BroadcastReceiver.async(block: suspend () -> Unit) {
    val pending = goAsync()
    widgetScope.launch { try { block() } finally { pending.finish() } }
}

class QuickCaptureWidget : BaseWidget() {
    companion object {
        const val ACTION_UNDO = "app.spillway.widget.CAPTURE_UNDO"
        const val ACTION_DISMISS = "app.spillway.widget.CAPTURE_DISMISS"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_UNDO -> async {
                val st = WidgetCaptureState.get(context)
                val n = st.captureId?.let { SpillwayApp.graph(context).tasks.withdrawCapture(it) } ?: 0
                WidgetCaptureState.set(context, WidgetCaptureState.State(WidgetCaptureState.Phase.PROBLEM,
                    message = "Withdrew $n slip${if (n == 1) "" else "s"}. The transcript stays in the archive."))
            }
            ACTION_DISMISS -> WidgetCaptureState.set(context, WidgetCaptureState.State())
            else -> super.onReceive(context, intent)
        }
    }
}

class NextTaskWidget : BaseWidget() {
    companion object { const val ACTION_PAGE = "app.spillway.widget.NEXT_PAGE" }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_PAGE) { setNextPage(context, nextPage(context) + 1); WidgetUpdater.requestUpdate(context) }
        else super.onReceive(context, intent)
    }
}
class TodayWidget : BaseWidget()
