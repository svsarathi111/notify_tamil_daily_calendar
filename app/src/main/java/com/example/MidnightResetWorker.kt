package com.example

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Resets the persistent notification back to today's calendar sheet every midnight
 * and pre-fetches the new month automatically if needed.
 */
class MidnightResetWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repository = CalendarRepository.getInstance(applicationContext)
        val today = repository.resetViewedDateToToday()

        if (!repository.isMonthCached(today.year, today.month)) {
            repository.ensureMonthCached(today.year, today.month)
        }

        CalendarWidgetProvider.updateAll(applicationContext, today)
        if (repository.isNotificationEnabled()) {
            CalendarNotificationManager.showOrUpdate(applicationContext, today)
        }

        // Schedule the next midnight run cleanly
        MidnightScheduler.scheduleNextMidnight(applicationContext)
        return Result.success()
    }
}

object MidnightScheduler {
    private const val UNIQUE_WORK_NAME = "tamil_calendar_midnight_reset"
    private const val ALARM_REQUEST_CODE = 4201

    fun scheduleNextMidnight(context: Context) {
        val delayMillis = millisUntilNextMidnight()

        // 1. Reliable WorkManager OneTimeWorkRequest chained to next local midnight
        val workRequest = OneTimeWorkRequestBuilder<MidnightResetWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            workRequest
        )

        // 2. Non-exact AlarmManager backup (no SCHEDULE_EXACT_ALARM permission required)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, CalendarActionReceiver::class.java).apply {
            action = CalendarActionReceiver.ACTION_MIDNIGHT_RESET
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val triggerAt = System.currentTimeMillis() + delayMillis
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, CalendarActionReceiver::class.java).apply {
            action = CalendarActionReceiver.ACTION_MIDNIGHT_RESET
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
    }

    private fun millisUntilNextMidnight(): Long {
        val now = Calendar.getInstance()
        val next = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 5)
            set(Calendar.MILLISECOND, 0)
        }
        return (next.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)
    }
}
