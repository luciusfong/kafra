package com.zlhng.kafra

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

internal const val QUICK = "quick"
internal const val QUICK_SPEND = "spend"
internal const val QUICK_TASK = "task"

internal fun quickIntent(context: Context, kind: String): Intent = Intent(context, MainActivity::class.java)
    .setAction("com.zlhng.kafra.quick.$kind").putExtra(QUICK, kind)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

/** Two shortcuts only. The widget never reads or shows stored data. */
internal fun quickViews(context: Context): RemoteViews = RemoteViews(context.packageName, R.layout.widget_quick_add).apply {
    fun open(kind: String, code: Int) = PendingIntent.getActivity(context, code, quickIntent(context, kind),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    setOnClickPendingIntent(R.id.quick_spend, open(QUICK_SPEND, 71))
    setOnClickPendingIntent(R.id.quick_task, open(QUICK_TASK, 72))
}

class QuickAddWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, quickViews(context))
    }
}

/** Shown over any page, and only while Kafra is unlocked. */
@Composable
internal fun QuickAdd(vault: Vault, kind: String, close: () -> Unit) {
    val remind = rememberReminders()
    if (kind == QUICK_SPEND) {
        val ledger = vault.observe("ledger", Ledger())
        val accounts = remember(ledger) { ledger.activityAccounts() }
        // Start with the account used last.
        val last = accounts.firstOrNull { it.id == ledger.entries.lastOrNull()?.accountId }
        EntryForm(vault, accounts, null, last, close)
    } else {
        val task = remember { PlannerTask("", today().toString()) }
        TaskSheet(task, false, close) { result ->
            if (result != null) {
                vault.update(PLANNER_KEY, DayPlanner()) { it.copy(tasks = it.tasks + result) }
                remind(result.remind)
            }
            close()
        }
    }
}
