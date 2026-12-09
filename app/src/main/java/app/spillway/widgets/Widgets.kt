package app.spillway.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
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
        val items = g.tasks.snapshot()
        val mgr = AppWidgetManager.getInstance(context)
        val now = Instant.now(); val zone = ZoneId.systemDefault()
        mgr.getAppWidgetIds(ComponentName(context, QuickCaptureWidget::class.java)).forEach { mgr.updateAppWidget(it, captureViews(context)) }
        val today = items.filter { it.view == TaskView.TODAY }.sortedWith(compareBy({ it.dueAt ?: it.occurrence.nextReminderAt ?: Instant.MAX }, { it.task.createdAt }))
        mgr.getAppWidgetIds(ComponentName(context, NextTaskWidget::class.java)).forEach { mgr.updateAppWidget(it, nextViews(context, today.firstOrNull(), now, zone)) }
        mgr.getAppWidgetIds(ComponentName(context, TodayWidget::class.java)).forEach { mgr.updateAppWidget(it, todayViews(context, today, items, now, zone)) }
    }

    private fun open(context: Context, code: Int, build: Intent.() -> Unit) = PendingIntent.getActivity(
        context, code, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(build),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun capture(context: Context) = open(context, 100) { putExtra(EXTRA_START_CAPTURE, true) }

    fun captureViews(context: Context) = RemoteViews(context.packageName, R.layout.widget_capture).apply {
        setOnClickPendingIntent(R.id.widget_root, capture(context))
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

    fun nextViews(context: Context, item: TaskItem?, now: Instant, zone: ZoneId) = RemoteViews(context.packageName, R.layout.widget_next).apply {
        if (item == null) {
            setTextViewText(R.id.next_title, context.getString(R.string.nothing_due))
            setTextViewText(R.id.next_meta, "")
            setTextViewText(R.id.next_ref, "")
            setViewVisibility(R.id.next_actions, android.view.View.GONE)
            setOnClickPendingIntent(R.id.widget_root, capture(context))
        } else {
            setTextViewText(R.id.next_title, item.task.title)
            setTextViewText(R.id.next_meta, meta(item, now, zone))
            setTextViewText(R.id.next_ref, refNumber('D', item.occurrence.id))
            setViewVisibility(R.id.next_actions, android.view.View.VISIBLE)
            setOnClickPendingIntent(R.id.next_done, action(context, item, ActionReceiver.DONE))
            setOnClickPendingIntent(R.id.next_later, action(context, item, ActionReceiver.LATER))
            setOnClickPendingIntent(R.id.widget_root, open(context, item.occurrence.id.hashCode()) { putExtra(Notifier.EXTRA_OPEN_OCC, item.occurrence.id) })
        }
    }

    fun todayViews(context: Context, today: List<TaskItem>, all: List<TaskItem>, now: Instant, zone: ZoneId) =
        RemoteViews(context.packageName, R.layout.widget_today).apply {
            setTextViewText(R.id.today_count, context.getString(R.string.today_count, today.size))
            setOnClickPendingIntent(R.id.today_capture, capture(context))
            setOnClickPendingIntent(R.id.widget_root, open(context, 101) {})
            val upcoming = today + all.filter { it.view == TaskView.UPCOMING && it.occurrence.status == OccurrenceStatus.OPEN }
                .sortedBy { it.dueAt ?: Instant.MAX }.take(5)
            val builder = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(1).setHasStableIds(true)
            upcoming.take(12).forEach { item ->
                val row = RemoteViews(context.packageName, R.layout.widget_today_row).apply {
                    setTextViewText(R.id.row_title, item.task.title)
                    setTextViewText(R.id.row_meta, meta(item, now, zone).ifEmpty { if (item.view == TaskView.TODAY) "today" else "upcoming" })
                    setOnClickFillInIntent(R.id.row_root, Intent().putExtra(Notifier.EXTRA_OPEN_OCC, item.occurrence.id))
                }
                builder.addItem(item.occurrence.id.hashCode().toLong(), row)
            }
            setRemoteAdapter(R.id.today_list, builder.build())
            setPendingIntentTemplate(R.id.today_list, PendingIntent.getActivity(
                context, 102, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            setViewVisibility(R.id.today_list, if (upcoming.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE)
            setViewVisibility(R.id.today_empty, if (upcoming.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE)
        }
}

abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = WidgetUpdater.requestUpdate(context)
}

class QuickCaptureWidget : BaseWidget()
class NextTaskWidget : BaseWidget()
class TodayWidget : BaseWidget()
