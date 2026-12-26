package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

data class CachedMonthInfo(
    val year: Int,
    val month: Int,
    val sheetCount: Int
) {
    fun monthName(): String = CalendarDate(year, month, 1).monthName()
}

sealed class MonthCacheResult {
    data class Success(val downloadedCount: Int, val totalCached: Int) : MonthCacheResult()
    data class Failure(val reason: String) : MonthCacheResult()
}

class CalendarRepository private constructor(private val appContext: Context) {

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Per-month lock so parallel requests (e.g. notification tap + MainActivity) do not collide.
    private val monthLocks = ConcurrentHashMap<String, Mutex>()

    private fun monthLock(year: Int, month: Int): Mutex {
        val key = String.format(Locale.US, "%04d-%02d", year, month)
        return monthLocks.getOrPut(key) { Mutex() }
    }

    fun isNotificationEnabled(): Boolean = prefs.getBoolean(KEY_NOTIFICATION_ENABLED, false)

    fun setNotificationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATION_ENABLED, enabled).apply()
    }

    fun getViewedDate(): CalendarDate {
        val stored = prefs.getString(KEY_VIEWED_DATE, null)
        return CalendarDate.parseKey(stored) ?: CalendarDate.today()
    }

    fun setViewedDate(date: CalendarDate) {
        prefs.edit().putString(KEY_VIEWED_DATE, date.toKey()).apply()
    }

    fun resetViewedDateToToday(): CalendarDate {
        val today = CalendarDate.today()
        setViewedDate(today)
        return today
    }

    fun getMonthDirectory(year: Int, month: Int): File {
        val mm = String.format(Locale.US, "%02d", month)
        return File(appContext.filesDir, "calendar/$year/$mm")
    }

    fun getCachedFile(date: CalendarDate): File? {
        val file = File(getMonthDirectory(date.year, date.month), "${date.dayTwoDigits()}.jpg")
        return if (file.exists() && file.length() > MIN_VALID_IMAGE_BYTES) file else null
    }

    fun isMonthCached(year: Int, month: Int): Boolean {
        val dir = getMonthDirectory(year, month)
        if (!dir.exists() || !dir.isDirectory) return false
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") && f.length() > MIN_VALID_IMAGE_BYTES }
        return !files.isNullOrEmpty()
    }

    fun getCachedMonthsSummary(): List<CachedMonthInfo> {
        val root = File(appContext.filesDir, "calendar")
        if (!root.exists() || !root.isDirectory) return emptyList()

        val result = mutableListOf<CachedMonthInfo>()
        val yearDirs = root.listFiles { f -> f.isDirectory } ?: return emptyList()
        for (yearDir in yearDirs) {
            val year = yearDir.name.toIntOrNull() ?: continue
            val monthDirs = yearDir.listFiles { f -> f.isDirectory } ?: continue
            for (monthDir in monthDirs) {
                val month = monthDir.name.toIntOrNull() ?: continue
                if (month !in 1..12) continue
                val count = monthDir.listFiles { f ->
                    f.isFile && f.name.endsWith(".jpg") && f.length() > MIN_VALID_IMAGE_BYTES
                }?.size ?: 0
                if (count > 0) {
                    result.add(CachedMonthInfo(year, month, count))
                }
            }
        }
        return result.sortedWith(compareBy<CachedMonthInfo> { it.year }.thenBy { it.month })
    }

    fun buildMonthlyUrl(year: Int, month: Int): String {
        val mm = String.format(Locale.US, "%02d", month)
        return "https://www.tamildailycalendar.com/tamil_monthly_calendar.php?month=$mm&year=$year&Submit=Submit"
    }

    suspend fun ensureMonthCached(
        year: Int,
        month: Int,
        forceRefresh: Boolean = false,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): MonthCacheResult = withContext(Dispatchers.IO) {
        monthLock(year, month).withLock {
            val monthDir = getMonthDirectory(year, month)
            if (!forceRefresh && isMonthCached(year, month)) {
                val existingCount = monthDir.listFiles { f ->
                    f.isFile && f.name.endsWith(".jpg") && f.length() > MIN_VALID_IMAGE_BYTES
                }?.size ?: 0
                return@withLock MonthCacheResult.Success(0, existingCount)
            }

            if (!monthDir.exists() && !monthDir.mkdirs()) {
                return@withLock MonthCacheResult.Failure("Unable to create cache folder")
            }

            val monthlyUrl = buildMonthlyUrl(year, month)
            val mm = String.format(Locale.US, "%02d", month)

            val imageLinks: Map<Int, String> = try {
                scrapeMonthlyImageUrls(monthlyUrl, year, mm)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to scrape $monthlyUrl", e)
                return@withLock MonthCacheResult.Failure(e.message ?: "Network error")
            }

            if (imageLinks.isEmpty()) {
                return@withLock MonthCacheResult.Failure("No calendar sheets found for $mm/$year")
            }

            var downloaded = 0
            var processed = 0
            val total = imageLinks.size

            for ((day, imageUrl) in imageLinks.toSortedMap()) {
                val dd = String.format(Locale.US, "%02d", day)
                val targetFile = File(monthDir, "$dd.jpg")
                if (forceRefresh || !targetFile.exists() || targetFile.length() <= MIN_VALID_IMAGE_BYTES) {
                    val saved = downloadImageFile(imageUrl, targetFile, monthlyUrl)
                    if (saved) downloaded++
                }
                processed++
                onProgress?.invoke(processed, total)
            }

            val cachedCount = monthDir.listFiles { f ->
                f.isFile && f.name.endsWith(".jpg") && f.length() > MIN_VALID_IMAGE_BYTES
            }?.size ?: 0

            if (cachedCount == 0) {
                MonthCacheResult.Failure("Could not download sheets for $mm/$year")
            } else {
                MonthCacheResult.Success(downloaded, cachedCount)
            }
        }
    }

    suspend fun downloadFullYear(
        year: Int,
        onProgress: (monthIndex: Int, monthName: String, dayDone: Int, dayTotal: Int) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        var successMonths = 0
        for (month in 1..12) {
            val monthName = CalendarDate(year, month, 1).monthName()
            onProgress(month, monthName, 0, 30)
            val result = ensureMonthCached(
                year = year,
                month = month,
                forceRefresh = false,
                onProgress = { done, total ->
                    onProgress(month, monthName, done, total)
                }
            )
            if (result is MonthCacheResult.Success) {
                successMonths++
            }
        }
        successMonths
    }

    private fun scrapeMonthlyImageUrls(monthlyUrl: String, year: Int, mm: String): Map<Int, String> {
        val doc = Jsoup.connect(monthlyUrl)
            .userAgent(MOBILE_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9,ta;q=0.8")
            .timeout(20_000)
            .get()

        // Matches https://www.tamildailycalendar.com/{YYYY}/{D or DD}{MM}{YYYY}.jpg
        val strictPattern = Pattern.compile(
            "^https?://(?:www\\.)?tamildailycalendar\\.com/$year/(\\d{1,2})$mm$year\\.(?:jpg|jpeg)$",
            Pattern.CASE_INSENSITIVE
        )

        val result = linkedMapOf<Int, String>()
        val imgElements = doc.select("img[src]")
        for (img in imgElements) {
            var absSrc = img.absUrl("src").trim()
            if (absSrc.isEmpty()) continue
            if (absSrc.startsWith("http://", ignoreCase = true)) {
                absSrc = "https://" + absSrc.substring(7)
            }
            val matcher = strictPattern.matcher(absSrc)
            if (matcher.matches()) {
                val day = matcher.group(1)?.toIntOrNull() ?: continue
                if (day in 1..31 && !result.containsKey(day)) {
                    result[day] = absSrc
                }
            }
        }
        return result
    }

    private fun downloadImageFile(url: String, targetFile: File, referer: String): Boolean {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_USER_AGENT)
                .header("Referer", referer)
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val body = response.body ?: return false
                FileOutputStream(tempFile).use { output ->
                    body.byteStream().copyTo(output)
                }
            }

            if (tempFile.exists() && tempFile.length() > MIN_VALID_IMAGE_BYTES) {
                if (targetFile.exists()) targetFile.delete()
                tempFile.renameTo(targetFile)
            } else {
                tempFile.delete()
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed downloading image: $url", e)
            tempFile.delete()
            false
        }
    }

    /**
     * Decodes a downsampled RGB_565 Bitmap guaranteed to stay safely under Android's
     * RemoteViews Binder transaction limit (~1 MB) to avoid TransactionTooLargeException.
     */
    fun decodeBitmapForRemoteViews(
        file: File,
        targetWidth: Int = 560,
        targetHeight: Int = 560,
        maxBytes: Int = 650_000
    ): Bitmap? {
        if (!file.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, targetWidth, targetHeight)
            var bitmap: Bitmap? = null

            while (sampleSize <= 16) {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val candidate = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
                if (candidate.allocationByteCount <= maxBytes) {
                    bitmap = candidate
                    break
                } else {
                    candidate.recycle()
                    sampleSize *= 2
                }
            }
            bitmap
        } catch (e: Exception) {
            Log.w(TAG, "RemoteViews bitmap decode failed: ${file.name}", e)
            null
        }
    }

    /**
     * Decodes a high-clarity Bitmap suitable for pinch-to-zoom viewing inside FullScreenCalendarActivity.
     */
    fun decodeBitmapForDisplay(
        file: File,
        maxWidth: Int = 1800,
        maxHeight: Int = 1800
    ): Bitmap? {
        if (!file.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (e: Exception) {
            Log.w(TAG, "Display bitmap decode failed: ${file.name}", e)
            null
        }
    }

    private fun calculateInSampleSize(rawW: Int, rawH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (rawH > reqH || rawW > reqW) {
            val halfH = rawH / 2
            val halfW = rawW / 2
            while ((halfH / inSampleSize) >= reqH && (halfW / inSampleSize) >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    companion object {
        private const val TAG = "CalendarRepository"
        private const val PREFS_NAME = "tamil_calendar_prefs"
        private const val KEY_NOTIFICATION_ENABLED = "notification_enabled"
        private const val KEY_VIEWED_DATE = "viewed_date"
        private const val MIN_VALID_IMAGE_BYTES = 1024L

        const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        @Volatile
        private var instance: CalendarRepository? = null

        fun getInstance(context: Context): CalendarRepository {
            return instance ?: synchronized(this) {
                instance ?: CalendarRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
