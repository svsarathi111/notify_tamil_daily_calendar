package com.example

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object CalendarNotificationManager {

    const val CHANNEL_ID = "tamil_calendar_daily_channel"
    const val NOTIFICATION_ID = 1001

    private const val REQ_PREV_DAY = 101
    private const val REQ_TODAY = 102
    private const val REQ_NEXT_DAY = 103
    private const val REQ_PREV_MONTH = 104
    private const val REQ_NEXT_MONTH = 105
    private const val REQ_OPEN_ZOOM = 106
    private const val REQ_REPOST = 107

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_description)
                    setShowBadge(false)
                    enableVibration(false)
                    enableLights(false)
                    setSound(null, null)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun showOrUpdate(
        context: Context,
        date: CalendarDate = CalendarRepository.getInstance(context).getViewedDate(),
        statusOverride: String? = null
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context)

        val repository = CalendarRepository.getInstance(context)
        val cachedFile = repository.getCachedFile(date)

        // Downsampled strictly to keep combined RemoteViews bitmaps safely under Android Binder limit.
        val expandedBitmap = if (statusOverride == null && cachedFile != null) {
            repository.decodeBitmapForRemoteViews(
                file = cachedFile,
                targetWidth = 540,
                targetHeight = 540,
                maxBytes = 580_000
            )
        } else {
            null
        }

        val thumbBitmap = if (statusOverride == null && cachedFile != null) {
            repository.decodeBitmapForRemoteViews(
                file = cachedFile,
                targetWidth = 112,
                targetHeight = 112,
                maxBytes = 48_000
            )
        } else {
            null
        }

        val zoomPendingIntent = createZoomPendingIntent(context, date)

        val collapsedView = RemoteViews(context.packageName, R.layout.notification_calendar_collapsed).apply {
            setTextViewText(
                R.id.tv_collapsed_title,
                context.getString(R.string.notif_collapsed_title, date.formatDisplay())
            )
            setTextViewText(
                R.id.tv_collapsed_subtitle,
                statusOverride ?: context.getString(R.string.notif_collapsed_subtitle)
            )
            if (thumbBitmap != null) {
                setImageViewBitmap(R.id.iv_collapsed_thumb, thumbBitmap)
            } else {
                setImageViewResource(R.id.iv_collapsed_thumb, R.drawable.ic_stat_calendar)
            }
            setOnClickPendingIntent(R.id.btn_collapsed_zoom, zoomPendingIntent)
        }

        val expandedView = RemoteViews(context.packageName, R.layout.notification_calendar_expanded).apply {
            if (expandedBitmap != null) {
                setImageViewBitmap(R.id.iv_calendar_sheet, expandedBitmap)
                setViewVisibility(R.id.iv_calendar_sheet, View.VISIBLE)
                setViewVisibility(R.id.tv_notif_status, View.GONE)
            } else {
                val message = statusOverride ?: context.getString(
                    R.string.notif_offline_missing,
                    date.formatDisplay()
                )
                setImageViewBitmap(R.id.iv_calendar_sheet, null)
                setViewVisibility(R.id.iv_calendar_sheet, View.INVISIBLE)
                setTextViewText(R.id.tv_notif_status, message)
                setViewVisibility(R.id.tv_notif_status, View.VISIBLE)
            }

            // Three invisible tap zones overlaying the sheet
            setOnClickPendingIntent(
                R.id.zone_prev_day,
                createActionPendingIntent(context, CalendarActionReceiver.ACTION_PREV_DAY, REQ_PREV_DAY)
            )
            setOnClickPendingIntent(
                R.id.zone_today,
                createActionPendingIntent(context, CalendarActionReceiver.ACTION_TODAY, REQ_TODAY)
            )
            setOnClickPendingIntent(
                R.id.zone_next_day,
                createActionPendingIntent(context, CalendarActionReceiver.ACTION_NEXT_DAY, REQ_NEXT_DAY)
            )

            // Compact bottom navigation bar
            setOnClickPendingIntent(
                R.id.btn_prev_month,
                createActionPendingIntent(context, CalendarActionReceiver.ACTION_PREV_MONTH, REQ_PREV_MONTH)
            )
            setOnClickPendingIntent(R.id.btn_zoom, zoomPendingIntent)
            setOnClickPendingIntent(
                R.id.btn_next_month,
                createActionPendingIntent(context, CalendarActionReceiver.ACTION_NEXT_MONTH, REQ_NEXT_MONTH)
            )
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setDeleteIntent(
    createActionPendingIntent(context, CalendarActionReceiver.ACTION_REPOST, REQ_REPOST)
)
            .setSmallIcon(R.drawable.ic_stat_calendar)
            .setContentTitle(context.getString(R.string.notif_collapsed_title, date.formatDisplay()))
            .setContentText(context.getString(R.string.notif_collapsed_subtitle))
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(collapsedView)
            .setCustomBigContentView(expandedView)
            .setContentIntent(zoomPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Permission revoked at runtime.
        }
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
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
            REQ_OPEN_ZOOM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
