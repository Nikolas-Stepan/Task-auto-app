package app.spillway.widgets

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.spillway.notifications.Notifier
import app.spillway.reminders.ActionReceiver
import app.spillway.ui.MainActivity

/**
 * Desk-widget rows can only send their taps to one template, so this invisible activity routes each one:
 * the tick box and the clock are answered in place (nothing opens), a tap on the slip opens it.
 */
class WidgetTapActivity : Activity() {
    companion object {
        const val EXTRA_OCC = "occurrenceId"
        const val EXTRA_VERSION = "version"
        const val EXTRA_KIND = "kind"
        const val OPEN = "open"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val occ = intent.getStringExtra(EXTRA_OCC)
        val kind = intent.getStringExtra(EXTRA_KIND)
        if (occ != null) when (kind) {
            OPEN -> startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(Notifier.EXTRA_OPEN_OCC, occ),
            )
            ActionReceiver.DONE, ActionReceiver.LATER, ActionReceiver.SKIP, ActionReceiver.NOW -> sendBroadcast(
                Intent(this, ActionReceiver::class.java).setAction(ActionReceiver.ACTION)
                    .putExtra(ActionReceiver.EXTRA_OCC, occ)
                    .putExtra(ActionReceiver.EXTRA_VERSION, intent.getLongExtra(EXTRA_VERSION, -1))
                    .putExtra(ActionReceiver.EXTRA_KIND, kind),
            )
        }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}
