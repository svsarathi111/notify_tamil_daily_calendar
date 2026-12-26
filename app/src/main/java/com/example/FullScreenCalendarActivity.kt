package com.example

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FullScreenCalendarActivity : AppCompatActivity() {

    private lateinit var repository: CalendarRepository
    private lateinit var zoomImageView: ZoomableImageView
    private lateinit var overlayTopBar: LinearLayout
    private lateinit var overlayBottomBar: LinearLayout
    private lateinit var tvDate: TextView
    private lateinit var layoutState: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStateMessage: TextView
    private lateinit var btnRetry: MaterialButton

    private var currentDate: CalendarDate = CalendarDate.today()
    private var overlaysVisible = true
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_fullscreen)

        repository = CalendarRepository.getInstance(this)
        zoomImageView = findViewById(R.id.zoom_image_view)
        overlayTopBar = findViewById(R.id.overlay_top_bar)
        overlayBottomBar = findViewById(R.id.overlay_bottom_bar)
        tvDate = findViewById(R.id.tv_fullscreen_date)
        layoutState = findViewById(R.id.layout_fullscreen_state)
        progressBar = findViewById(R.id.progress_fullscreen)
        tvStateMessage = findViewById(R.id.tv_fullscreen_message)
        btnRetry = findViewById(R.id.btn_fullscreen_retry)

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        ViewCompat.setOnApplyWindowInsetsListener(overlayTopBar) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(top = bars.top + dp(8), left = bars.left + dp(8), right = bars.right + dp(8))
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(overlayBottomBar) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(bottom = bars.bottom + dp(8), left = bars.left + dp(12), right = bars.right + dp(12))
            insets
        }

        findViewById<ImageButton>(R.id.btn_fullscreen_close).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btn_fullscreen_reset_zoom).setOnClickListener {
            zoomImageView.resetZoom()
        }
        findViewById<MaterialButton>(R.id.btn_fullscreen_prev).setOnClickListener {
            navigateTo(currentDate.addDays(-1))
        }
        findViewById<MaterialButton>(R.id.btn_fullscreen_today).setOnClickListener {
            navigateTo(CalendarDate.today())
        }
        findViewById<MaterialButton>(R.id.btn_fullscreen_next).setOnClickListener {
            navigateTo(currentDate.addDays(1))
        }
        btnRetry.setOnClickListener {
            loadDate(currentDate, allowDownload = true)
        }

        zoomImageView.onSingleTapListener = {
            overlaysVisible = !overlaysVisible
            val visibility = if (overlaysVisible) View.VISIBLE else View.GONE
            overlayTopBar.visibility = visibility
            overlayBottomBar.visibility = visibility
        }

        currentDate = resolveDateFromIntent(intent)
        loadDate(currentDate, allowDownload = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentDate = resolveDateFromIntent(intent)
        loadDate(currentDate, allowDownload = true)
    }

    private fun resolveDateFromIntent(intent: Intent?): CalendarDate {
        val key = intent?.getStringExtra(EXTRA_DATE_KEY)
        return CalendarDate.parseKey(key) ?: repository.getViewedDate()
    }

    private fun navigateTo(date: CalendarDate) {
        currentDate = date
        repository.setViewedDate(date)
        CalendarWidgetProvider.updateAll(this, date)
        if (repository.isNotificationEnabled()) {
            CalendarNotificationManager.showOrUpdate(this, date)
        }
        loadDate(date, allowDownload = true)
    }

    private fun loadDate(date: CalendarDate, allowDownload: Boolean) {
        tvDate.text = date.formatDisplay()
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) { repository.getCachedFile(date) }
            if (cached != null) {
                val bitmap = withContext(Dispatchers.IO) {
                    repository.decodeBitmapForDisplay(cached)
                }
                if (bitmap != null) {
                    zoomImageView.setImageBitmap(bitmap)
                    zoomImageView.visibility = View.VISIBLE
                    layoutState.visibility = View.GONE
                    return@launch
                }
            }

            if (!allowDownload) {
                showMissing(date)
                return@launch
            }

            zoomImageView.visibility = View.INVISIBLE
            layoutState.visibility = View.VISIBLE
            progressBar.visibility = View.VISIBLE
            btnRetry.visibility = View.GONE
            tvStateMessage.text = getString(R.string.notif_loading_sheet, date.formatMonthYear())

            val result = repository.ensureMonthCached(date.year, date.month)
            if (result is MonthCacheResult.Success) {
                val file = withContext(Dispatchers.IO) { repository.getCachedFile(date) }
                val bitmap = if (file != null) {
                    withContext(Dispatchers.IO) { repository.decodeBitmapForDisplay(file) }
                } else null

                if (bitmap != null) {
                    zoomImageView.setImageBitmap(bitmap)
                    zoomImageView.visibility = View.VISIBLE
                    layoutState.visibility = View.GONE
                    CalendarWidgetProvider.updateAll(this@FullScreenCalendarActivity, date)
                    if (repository.isNotificationEnabled()) {
                        CalendarNotificationManager.showOrUpdate(this@FullScreenCalendarActivity, date)
                    }
                    return@launch
                }
            }

            showMissing(date)
        }
    }

    private fun showMissing(date: CalendarDate) {
        zoomImageView.visibility = View.INVISIBLE
        layoutState.visibility = View.VISIBLE
        progressBar.visibility = View.GONE
        tvStateMessage.text = getString(R.string.fullscreen_missing, date.formatDisplay())
        btnRetry.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_DATE_KEY = "extra_date_key"
    }
}
