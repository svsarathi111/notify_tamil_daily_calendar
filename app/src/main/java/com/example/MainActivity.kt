package com.example

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var repository: CalendarRepository

    private lateinit var cardPermissionBanner: MaterialCardView
    private lateinit var btnGrantPermission: MaterialButton
    private lateinit var switchNotification: MaterialSwitch
    private lateinit var tvNotificationStatus: TextView
    private lateinit var tvPreviewDate: TextView
    private lateinit var ivPreviewSheet: ImageView
    private lateinit var tvPreviewPlaceholder: TextView
    private lateinit var framePreview: FrameLayout
    private lateinit var btnOpenFullscreen: MaterialButton
    private lateinit var btnRefreshMonth: MaterialButton
    private lateinit var btnPinWidget: MaterialButton
    private lateinit var tvCacheStatus: TextView
    private lateinit var progressCache: LinearProgressIndicator
    private lateinit var btnDownloadYear: MaterialButton
    private lateinit var btnCancelDownload: MaterialButton
    private lateinit var tvCachedMonthsHeader: TextView
    private lateinit var tvCachedMonthsEmpty: TextView
    private lateinit var layoutCachedMonths: LinearLayout

    private var downloadJob: Job? = null
    private var suppressSwitchCallback = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        updatePermissionBanner()
        if (granted && switchNotification.isChecked) {
            activatePersistentNotification()
        } else if (!granted) {
            repository.setNotificationEnabled(false)
            setSwitchSilently(false)
            updateNotificationStatusText()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        repository = CalendarRepository.getInstance(this)
        CalendarNotificationManager.ensureChannel(this)

        val rootContainer = findViewById<LinearLayout>(R.id.main_content_container)
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(
                left = bars.left + dp(16),
                top = bars.top + dp(12),
                right = bars.right + dp(16),
                bottom = bars.bottom + dp(28)
            )
            insets
        }

        bindViews()
        setupListeners()

        // Ensure midnight auto-reset is always armed
        MidnightScheduler.scheduleNextMidnight(this)

        // Sync initial UI state
        val enabled = repository.isNotificationEnabled() && CalendarNotificationManager.hasNotificationPermission(this)
        setSwitchSilently(enabled)
        updatePermissionBanner()
        updateNotificationStatusText()
        refreshCachedMonthsUi()
        refreshTodayPreview()

        // Request POST_NOTIFICATIONS early on Android 13+ if not yet granted
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !CalendarNotificationManager.hasNotificationPermission(this)
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Pre-fetch the current month automatically on launch
        prefetchCurrentMonthIfNeeded(forceRefresh = false)
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBanner()
        val enabled = repository.isNotificationEnabled() && CalendarNotificationManager.hasNotificationPermission(this)
        setSwitchSilently(enabled)
        updateNotificationStatusText()
        refreshCachedMonthsUi()
        refreshTodayPreview()
    }

    private fun bindViews() {
        cardPermissionBanner = findViewById(R.id.card_permission_banner)
        btnGrantPermission = findViewById(R.id.btn_grant_permission)
        switchNotification = findViewById(R.id.switch_notification)
        tvNotificationStatus = findViewById(R.id.tv_notification_status)
        tvPreviewDate = findViewById(R.id.tv_preview_date)
        ivPreviewSheet = findViewById(R.id.iv_preview_sheet)
        tvPreviewPlaceholder = findViewById(R.id.tv_preview_placeholder)
        framePreview = findViewById(R.id.frame_preview)
        btnOpenFullscreen = findViewById(R.id.btn_open_fullscreen)
        btnRefreshMonth = findViewById(R.id.btn_refresh_month)
        btnPinWidget = findViewById(R.id.btn_pin_widget)
        tvCacheStatus = findViewById(R.id.tv_cache_status)
        progressCache = findViewById(R.id.progress_cache)
        btnDownloadYear = findViewById(R.id.btn_download_year)
        btnCancelDownload = findViewById(R.id.btn_cancel_download)
        tvCachedMonthsHeader = findViewById(R.id.tv_cached_months_header)
        tvCachedMonthsEmpty = findViewById(R.id.tv_cached_months_empty)
        layoutCachedMonths = findViewById(R.id.layout_cached_months)
    }

    private fun setupListeners() {
        btnGrantPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        switchNotification.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallback) return@setOnCheckedChangeListener
            if (isChecked) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !CalendarNotificationManager.hasNotificationPermission(this)
                ) {
                    repository.setNotificationEnabled(true)
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    return@setOnCheckedChangeListener
                }
                activatePersistentNotification()
            } else {
                repository.setNotificationEnabled(false)
                CalendarNotificationManager.cancel(this)
                updateNotificationStatusText()
            }
        }

        val openFullscreenAction = View.OnClickListener {
            val today = CalendarDate.today()
            val intent = Intent(this, FullScreenCalendarActivity::class.java).apply {
                putExtra(FullScreenCalendarActivity.EXTRA_DATE_KEY, today.toKey())
            }
            startActivity(intent)
        }
        framePreview.setOnClickListener(openFullscreenAction)
        btnOpenFullscreen.setOnClickListener(openFullscreenAction)

        btnRefreshMonth.setOnClickListener {
            prefetchCurrentMonthIfNeeded(forceRefresh = true)
        }

        btnDownloadYear.setOnClickListener {
            startFullYearDownload()
        }

        btnCancelDownload.setOnClickListener {
            downloadJob?.cancel()
        }

        btnPinWidget.setOnClickListener {
            requestPinCalendarWidget()
        }
    }

    private fun requestPinCalendarWidget() {
        val manager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, CalendarWidgetProvider::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null && manager.isRequestPinAppWidgetSupported) {
            val requested = manager.requestPinAppWidget(provider, null, null)
            Toast.makeText(
                this,
                if (requested) R.string.widget_pin_requested else R.string.widget_pin_unsupported,
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(this, R.string.widget_pin_unsupported, Toast.LENGTH_LONG).show()
        }
    }

    private fun activatePersistentNotification() {
        repository.setNotificationEnabled(true)
        val viewed = repository.resetViewedDateToToday()
        MidnightScheduler.scheduleNextMidnight(this)
        updateNotificationStatusText()

        val cached = repository.getCachedFile(viewed)
        if (cached != null) {
            CalendarNotificationManager.showOrUpdate(this, viewed)
        } else {
            CalendarNotificationManager.showOrUpdate(
                context = this,
                date = viewed,
                statusOverride = getString(R.string.notif_loading_sheet, viewed.formatMonthYear())
            )
            prefetchCurrentMonthIfNeeded(forceRefresh = false)
        }
    }

    private fun prefetchCurrentMonthIfNeeded(forceRefresh: Boolean) {
        if (downloadJob?.isActive == true) return
        val today = CalendarDate.today()
        if (!forceRefresh && repository.isMonthCached(today.year, today.month)) {
            refreshTodayPreview()
            if (repository.isNotificationEnabled()) {
                CalendarNotificationManager.showOrUpdate(this, repository.getViewedDate())
            }
            return
        }

        downloadJob = lifecycleScope.launch {
            setDownloadingUi(active = true, indeterminate = false)
            progressCache.progress = 0
            tvCacheStatus.text = getString(R.string.cache_status_downloading, today.monthName(), 0, 31)

            try {
                val result = repository.ensureMonthCached(
                    year = today.year,
                    month = today.month,
                    forceRefresh = forceRefresh,
                    onProgress = { done, total ->
                        runOnUiThread {
                            progressCache.max = total.coerceAtLeast(1)
                            progressCache.progress = done
                            tvCacheStatus.text = getString(
                                R.string.cache_status_downloading,
                                today.monthName(),
                                done,
                                total
                            )
                        }
                    }
                )

                when (result) {
                    is MonthCacheResult.Success -> {
                        refreshTodayPreview()
                        refreshCachedMonthsUi()
                        CalendarWidgetProvider.updateAll(this@MainActivity, repository.getViewedDate())
                        if (repository.isNotificationEnabled()) {
                            CalendarNotificationManager.showOrUpdate(
                                this@MainActivity,
                                repository.getViewedDate()
                            )
                        }
                    }

                    is MonthCacheResult.Failure -> {
                        tvCacheStatus.text = getString(R.string.cache_status_error)
                    }
                }
            } catch (_: CancellationException) {
                refreshCachedMonthsUi()
            } finally {
                setDownloadingUi(active = false, indeterminate = false)
            }
        }
    }

    private fun startFullYearDownload() {
        if (downloadJob?.isActive == true) return
        val year = CalendarDate.today().year

        downloadJob = lifecycleScope.launch {
            setDownloadingUi(active = true, indeterminate = false)
            progressCache.max = 12
            progressCache.progress = 0
            tvCacheStatus.text = getString(R.string.cache_status_year_downloading, year)

            try {
                repository.downloadFullYear(year) { monthIndex, monthName, done, total ->
                    runOnUiThread {
                        val percent = (((monthIndex - 1) + (done.toFloat() / total.coerceAtLeast(1))) / 12f * 100).toInt()
                        progressCache.max = 100
                        progressCache.progress = percent.coerceIn(0, 100)
                        tvCacheStatus.text = getString(
                            R.string.cache_status_downloading,
                            "$monthName $year",
                            done,
                            total
                        )
                    }
                }

                refreshTodayPreview()
                refreshCachedMonthsUi()
                CalendarWidgetProvider.updateAll(this@MainActivity, repository.getViewedDate())
                if (repository.isNotificationEnabled()) {
                    CalendarNotificationManager.showOrUpdate(this@MainActivity, repository.getViewedDate())
                }
            } catch (_: CancellationException) {
                refreshCachedMonthsUi()
            } finally {
                setDownloadingUi(active = false, indeterminate = false)
            }
        }
    }

    private fun setDownloadingUi(active: Boolean, indeterminate: Boolean) {
        progressCache.visibility = if (active) View.VISIBLE else View.GONE
        progressCache.isIndeterminate = indeterminate
        btnDownloadYear.isEnabled = !active
        btnRefreshMonth.isEnabled = !active
        btnCancelDownload.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun refreshTodayPreview() {
        val today = CalendarDate.today()
        tvPreviewDate.text = today.formatDisplay()

        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { repository.getCachedFile(today) }
            val bitmap = if (file != null) {
                withContext(Dispatchers.IO) { repository.decodeBitmapForDisplay(file, 960, 960) }
            } else null

            if (bitmap != null) {
                ivPreviewSheet.setImageBitmap(bitmap)
                ivPreviewSheet.visibility = View.VISIBLE
                tvPreviewPlaceholder.visibility = View.GONE
            } else {
                ivPreviewSheet.setImageDrawable(null)
                ivPreviewSheet.visibility = View.INVISIBLE
                tvPreviewPlaceholder.visibility = View.VISIBLE
            }
        }
    }

    private fun refreshCachedMonthsUi() {
        lifecycleScope.launch {
            val months = withContext(Dispatchers.IO) { repository.getCachedMonthsSummary() }
            val totalDays = months.sumOf { it.sheetCount }

            tvCachedMonthsHeader.text = getString(R.string.cached_months_header, months.size)
            if (downloadJob?.isActive != true) {
                tvCacheStatus.text = if (months.isEmpty()) {
                    getString(R.string.cache_status_idle)
                } else {
                    getString(R.string.cache_status_complete, totalDays, months.size)
                }
            }

            layoutCachedMonths.removeAllViews()
            if (months.isEmpty()) {
                tvCachedMonthsEmpty.visibility = View.VISIBLE
                return@launch
            }

            tvCachedMonthsEmpty.visibility = View.GONE
            val inflater = LayoutInflater.from(this@MainActivity)
            for (info in months) {
                val row = inflater.inflate(R.layout.item_cached_month, layoutCachedMonths, false)
                row.findViewById<TextView>(R.id.tv_month_label).text =
                    getString(R.string.month_entry_format, info.monthName(), info.year, info.sheetCount)
                row.findViewById<TextView>(R.id.tv_month_badge).text = "${info.sheetCount}d"
                layoutCachedMonths.addView(row)
            }
        }
    }

    private fun updatePermissionBanner() {
        val show = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !CalendarNotificationManager.hasNotificationPermission(this)
        cardPermissionBanner.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun updateNotificationStatusText() {
        val active = repository.isNotificationEnabled() && CalendarNotificationManager.hasNotificationPermission(this)
        tvNotificationStatus.setText(
            if (active) R.string.notification_toggle_subtitle_on
            else R.string.notification_toggle_subtitle_off
        )
    }

    private fun setSwitchSilently(checked: Boolean) {
        suppressSwitchCallback = true
        switchNotification.isChecked = checked
        suppressSwitchCallback = false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
