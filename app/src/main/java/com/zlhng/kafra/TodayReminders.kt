package com.zlhng.kafra

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

private const val TODAY_CHANNEL = "today.private"
private const val SLOT = "slot"

internal fun remindersAllowed(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(TODAY_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

fun scheduleToday(context: Context) {
    val app = context.applicationContext
    CoroutineScope(Dispatchers.IO).launch { enqueueNext(app) }
}

// Only queue the nearest deadline. All reminders at the same time use a single private alert.
// If the plan changes, any old work will re-check its slot against the current plan before posting.
private fun enqueueNext(context: Context) {
    if (!remindersAllowed(context)) return
    val now = LocalDateTime.now(Malaysia)
    val vault = Vault.get(context)
    val next = nextAlert(vault.read(PLANNER_KEY, DayPlanner()), vault.read(PLAN_KEY, MoneyPlan()), now) ?: return
    val request = OneTimeWorkRequestBuilder<TodayReminderWorker>()
        .setInputData(workDataOf(SLOT to next.toString()))
        .setInitialDelay(Duration.between(now, next).toMillis() + 1, TimeUnit.MILLISECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork("kafra.today.$next", ExistingWorkPolicy.KEEP, request)
}

class TodayReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val slot = inputData.getString(SLOT)?.let { LocalDateTime.parse(it) }
            ?: return@withContext Result.failure()
        val now = LocalDateTime.now(Malaysia)
        if (now < slot) return@withContext Result.retry()
        val context = applicationContext
        val planner = Vault.get(context).read(PLANNER_KEY, DayPlanner())
        val money = Vault.get(context).read(PLAN_KEY, MoneyPlan())
        val before = slot.minusSeconds(1)
        // Android can delay work during Doze. Never surface yesterday's alert, or a deleted task or bill.
        if (now.toLocalDate() == slot.toLocalDate() && nextAlert(planner, money, before) == slot &&
            remindersAllowed(context)
        ) {
            val morning = planner.morningEnabled && planner.morningTime == slot.toLocalTime().toString()
            val task = planner.nextReminder(before) == slot
            val bill = money.nextReminder(before) == slot
            try {
                showPrivateAlert(context, morning, when {
                    morning -> "Open your daily briefing and agenda."
                    task && bill -> "You have a task due and a bill to pay."
                    bill -> "You have a bill to pay."
                    else -> "You have a task due."
                })
            } catch (_: SecurityException) {
                // Notification permission may have been revoked while the worker was running.
            }
        }
        enqueueNext(context)
        Result.success()
    }

    @SuppressLint("MissingPermission")
    private fun showPrivateAlert(context: Context, morning: Boolean, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(TODAY_CHANNEL, "Briefing and tasks", NotificationManager.IMPORTANCE_DEFAULT)
        channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        manager.createNotificationChannel(channel)
        val openToday = Intent(context, MainActivity::class.java)
            .putExtra("today", true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context, 107, openToday, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alert = Notification.Builder(context, TODAY_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Kafra")
            .setContentText(text)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        manager.notify(if (morning) 7001 else 7002, alert)
    }
}
