package com.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class CalendarActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appContext = context.applicationContext
        val repository = CalendarRepository.getInstance(appContext)

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_DATE_CHANGED,
            ACTION_MIDNIGHT_RESET -> {
                val pendingResult = goAsync()
                scope.launch {
                    try {
                        val today = repository.resetViewedDateToToday()
                        MidnightScheduler.scheduleNextMidnight(appContext)
                        if (repository.isNotificationEnabled()) {
                            showDateWithAutoFetch(appContext, repository, today)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_PREV_DAY,
            ACTION_TODAY,
            ACTION_NEXT_DAY,
            ACTION_PREV_MONTH,
            ACTION_NEXT_MONTH -> {
                val pendingResult = goAsync()
                scope.launch {
                    try {
                        val current = repository.getViewedDate()
                        val updated = when (action) {
                            ACTION_PREV_DAY -> current.addDays(-1)
                            ACTION_NEXT_DAY -> current.addDays(1)
                            ACTION_PREV_MONTH -> current.addMonths(-1)
                            ACTION_NEXT_MONTH -> current.addMonths(1)
                            ACTION_TODAY -> CalendarDate.today()
                            else -> current
                        }
                        repository.setViewedDate(updated)
                        showDateWithAutoFetch(appContext, repository, updated)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    private suspend fun showDateWithAutoFetch(
        context: Context,
        repository: CalendarRepository,
        date: CalendarDate
    ) {
        val notifEnabled = repository.isNotificationEnabled()
        val cached = repository.getCachedFile(date)
        if (cached != null) {
            CalendarWidgetProvider.updateAll(context, date)
            if (notifEnabled) {
                CalendarNotificationManager.showOrUpdate(context, date)
            }
            return
        }

        // Immediately reflect date change while fetching the missing month
        val loadingMsg = context.getString(R.string.notif_loading_sheet, date.formatMonthYear())
        CalendarWidgetProvider.updateAll(context, date, statusOverride = loadingMsg)
        if (notifEnabled) {
            CalendarNotificationManager.showOrUpdate(context, date, statusOverride = loadingMsg)
        }

        val result = repository.ensureMonthCached(date.year, date.month)
        val activeDate = repository.getViewedDate()
        if (activeDate == date) {
            when (result) {
                is MonthCacheResult.Success -> {
                    CalendarWidgetProvider.updateAll(context, date)
                    if (notifEnabled) {
                        CalendarNotificationManager.showOrUpdate(context, date)
                    }
                }

                is MonthCacheResult.Failure -> {
                    val missingMsg = context.getString(R.string.notif_offline_missing, date.formatDisplay())
                    CalendarWidgetProvider.updateAll(context, date, statusOverride = missingMsg)
                    if (notifEnabled) {
                        CalendarNotificationManager.showOrUpdate(context, date, statusOverride = missingMsg)
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_PREV_DAY = "com.example.action.PREV_DAY"
        const val ACTION_TODAY = "com.example.action.TODAY"
        const val ACTION_NEXT_DAY = "com.example.action.NEXT_DAY"
        const val ACTION_PREV_MONTH = "com.example.action.PREV_MONTH"
        const val ACTION_NEXT_MONTH = "com.example.action.NEXT_MONTH"
        const val ACTION_MIDNIGHT_RESET = "com.example.action.MIDNIGHT_RESET"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
