package com.example

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/**
 * Full-width resizable Home Screen Widget displaying the daily Tamil Calendar sheet
 * with the same Prev/Today/Next image tap zones and Prev Month / Zoom / Next Month bar
 * as the persistent notification, with zero Android 12-15 notification gutter.
 */
class CalendarWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val date = CalendarRepository.getInstance(context).getViewedDate()
        for (appWidgetId in appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId, date, statusOverride = null)
        }
    }

    companion object {
        private const val REQ_WIDGET_PREV_DAY = 301
        private const val REQ_WIDGET_TODAY = 302
        private const val REQ_WIDGET_NEXT_DAY = 303
        private const val REQ_WIDGET_PREV_MONTH = 304
        private const val REQ_WIDGET_NEXT_MONTH = 305
        private const val REQ_WIDGET_OPEN_ZOOM = 306

        fun hasWidgets(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context) ?: return false
            val ids = manager.getAppWidgetIds(ComponentName(context, CalendarWidgetProvider::class.java))
            return ids.isNotEmpty()
        }

        fun updateAll(
            context: Context,
            date: CalendarDate = CalendarRepository.getInstance(context).getViewedDate(),
            statusOverride: String? = null
        ) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, CalendarWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (appWidgetId in ids) {
                updateSingleWidget(context, manager, appWidgetId, date, statusOverride)
            }
        }

        private fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            date: CalendarDate,
            statusOverride: String?
        ) {
            val repository = CalendarRepository.getInstance(context)
            val cachedFile = repository.getCachedFile(date)

            // Safe downsampled bitmap so AppWidget RemoteViews stay comfortably under Binder limit.
            val bitmap = if (statusOverride == null && cachedFile != null) {
                repository.decodeBitmapForRemoteViews(
                    file = cachedFile,
                    targetWidth = 720,
                    targetHeight = 720,
                    maxBytes = 680_000
                )
            } else {
                null
            }

            val zoomPendingIntent = createZoomPendingIntent(context, date)

            val views = RemoteViews(context.packageName, R.layout.widget_calendar).apply {
                if (bitmap != null) {
                    setImageViewBitmap(R.id.iv_widget_sheet, bitmap)
                    setViewVisibility(R.id.iv_widget_sheet, View.VISIBLE)
                    setViewVisibility(R.id.tv_widget_status, View.GONE)
                } else {
                    val message = statusOverride ?: context.getString(
                        R.string.notif_offline_missing,
                        date.formatDisplay()
                    )
                    setImageViewBitmap(R.id.iv_widget_sheet, null)
                    setViewVisibility(R.id.iv_widget_sheet, View.INVISIBLE)
                    setTextViewText(R.id.tv_widget_status, message)
                    setViewVisibility(R.id.tv_widget_status, View.VISIBLE)
                }

                // Three invisible tap zones overlaying the sheet
                setOnClickPendingIntent(
                    R.id.widget_zone_prev_day,
                    createActionPendingIntent(context, CalendarActionReceiver.ACTION_PREV_DAY, REQ_WIDGET_PREV_DAY)
                )
                setOnClickPendingIntent(
                    R.id.widget_zone_today,
                    createActionPendingIntent(context, CalendarActionReceiver.ACTION_TODAY, REQ_WIDGET_TODAY)
                )
                setOnClickPendingIntent(
                    R.id.widget_zone_next_day,
                    createActionPendingIntent(context, CalendarActionReceiver.ACTION_NEXT_DAY, REQ_WIDGET_NEXT_DAY)
                )

                // Compact bottom navigation bar matching the notification
                setOnClickPendingIntent(
                    R.id.widget_btn_prev_month,
                    createActionPendingIntent(context, CalendarActionReceiver.ACTION_PREV_MONTH, REQ_WIDGET_PREV_MONTH)
                )
                setOnClickPendingIntent(R.id.widget_btn_zoom, zoomPendingIntent)
                setOnClickPendingIntent(
                    R.id.widget_btn_next_month,
                    createActionPendingIntent(context, CalendarActionReceiver.ACTION_NEXT_MONTH, REQ_WIDGET_NEXT_MONTH)
                )
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        private fun createActionPendingIntent(
            context: Context,
            action: String,
            requestCode: Int
        ): PendingIntent {
            val intent = Intent(context, CalendarActionReceiver::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createZoomPendingIntent(context: Context, date: CalendarDate): PendingIntent {
            val intent = Intent(context, FullScreenCalendarActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(FullScreenCalendarActivity.EXTRA_DATE_KEY, date.toKey())
            }
            return PendingIntent.getActivity(
                context,
                REQ_WIDGET_OPEN_ZOOM,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
