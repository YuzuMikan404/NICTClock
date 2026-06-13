package com.github.nictclock

import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var ntpOffset: Long = 0L
    @Volatile private var lastSyncAt: Long = 0L
    @Volatile private var syncSource: String = "未同期"
    // Anchor for drift-free ticking: corrected wall-clock time at the instant
    // elapsedRealtimeAnchor was sampled. now = timeAnchorMillis + (elapsedRealtime() - elapsedRealtimeAnchor)
    @Volatile private var timeAnchorMillis: Long = 0L
    @Volatile private var elapsedRealtimeAnchor: Long = 0L
    private var is24Hour = true
    private var showDate = true
    private var clockSizeSp = 120f
    private var fontIndex = 0

    private val fonts = listOf(
        "標準" to null,
        "M+ 1p" to R.font.mplus1p_bold,
        "機械彫刻" to R.font.fk_kikai_chokoku,
        "ぼそゴシック" to R.font.chogoku_boso_gothic,
        "ポップキュート" to R.font.pop_rum_cute
    )

    // Pre-allocated formats and objects for performance
    private val jst = TimeZone.getTimeZone("Asia/Tokyo")
    private val timeFmt24 = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).apply { timeZone = jst }
    private val timeFmt12 = SimpleDateFormat("hh:mm:ss", Locale.JAPAN).apply { timeZone = jst }
    private val apFmt = SimpleDateFormat("a", Locale.ENGLISH).apply { timeZone = jst }
    private val dateFmt = SimpleDateFormat("yyyy年MM月dd日 (E)", Locale.JAPAN).apply { timeZone = jst }

    // Views
    private lateinit var tvTime: TextView
    private lateinit var tvAmPm: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvNtpStatus: TextView
    private lateinit var tvJstLabel: TextView
    private lateinit var btnFormat: Button
    private lateinit var btnDate: Button
    private lateinit var btnFont: Button
    private lateinit var btnSizeUp: Button
    private lateinit var btnSizeDown: Button
    private lateinit var controls: LinearLayout
    private lateinit var clockArea: ConstraintLayout

    private val clockRunnable = object : Runnable {
        override fun run() {
            updateClock()
            // Update more frequently (approx 60fps) to catch second transitions precisely
            handler.postDelayed(this, 16L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvTime      = findViewById(R.id.tvTime)
        tvAmPm      = findViewById(R.id.tvAmPm)
        tvDate      = findViewById(R.id.tvDate)
        tvNtpStatus = findViewById(R.id.tvNtpStatus)
        tvJstLabel  = findViewById(R.id.tvJstLabel)
        btnFormat   = findViewById(R.id.btnFormat)
        btnDate     = findViewById(R.id.btnDate)
        btnFont     = findViewById(R.id.btnFont)
        btnSizeUp   = findViewById(R.id.btnSizeUp)
        btnSizeDown = findViewById(R.id.btnSizeDown)
        controls    = findViewById(R.id.controls)
        clockArea   = findViewById(R.id.clockArea)

        prefs    = getSharedPreferences("nictclock_prefs", MODE_PRIVATE)
        is24Hour = prefs.getBoolean("is24Hour", true)
        showDate = prefs.getBoolean("showDate", true)
        clockSizeSp = prefs.getFloat("clockSizeSp", 120f)
        fontIndex = prefs.getInt("fontIndex", 0).coerceIn(0, fonts.size - 1)
        ntpOffset = prefs.getLong("ntpOffset", 0L)
        lastSyncAt = prefs.getLong("lastSyncAt", 0L)
        if (lastSyncAt > 0L) syncSource = "前回同期"

        // Provisional anchor using device clock + last known offset, until
        // a fresh sync completes.
        elapsedRealtimeAnchor = SystemClock.elapsedRealtime()
        timeAnchorMillis = System.currentTimeMillis() + ntpOffset

        setupFullscreen()

        btnFormat.setOnClickListener {
            is24Hour = !is24Hour
            prefs.edit().putBoolean("is24Hour", is24Hour).apply()
            updateFormatButton()
            updateClock()
        }

        btnDate.setOnClickListener {
            showDate = !showDate
            prefs.edit().putBoolean("showDate", showDate).apply()
            updateDateButton()
            applyDateVisibility()
        }

        btnFont.setOnClickListener {
            fontIndex = (fontIndex + 1) % fonts.size
            prefs.edit().putInt("fontIndex", fontIndex).apply()
            applyFont()
            updateFontButton()
        }

        btnSizeUp.setOnClickListener {
            clockSizeSp = (clockSizeSp + 10f).coerceAtMost(220f)
            prefs.edit().putFloat("clockSizeSp", clockSizeSp).apply()
            applyClockSize()
        }

        btnSizeDown.setOnClickListener {
            clockSizeSp = (clockSizeSp - 10f).coerceAtLeast(40f)
            prefs.edit().putFloat("clockSizeSp", clockSizeSp).apply()
            applyClockSize()
        }

        clockArea.setOnClickListener {
            val showControls = controls.visibility != View.VISIBLE
            controls.visibility = if (showControls) View.VISIBLE else View.GONE
            tvNtpStatus.visibility = if (showControls) View.VISIBLE else View.GONE
        }

        updateFormatButton()
        updateDateButton()
        applyDateVisibility()
        applyClockSize()
        applyFont()
        updateFontButton()

        // NTP/HTTP sync on background thread (retries faster until first success)
        Thread { syncTime() }.start()
    }

    private fun setupFullscreen() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun updateFormatButton() {
        btnFormat.text = if (is24Hour) "24H → 12H" else "12H → 24H"
    }

    private fun updateDateButton() {
        btnDate.text = if (showDate) "日付を隠す" else "日付を表示"
    }

    private fun applyDateVisibility() {
        tvDate.visibility = if (showDate) View.VISIBLE else View.GONE
    }

    private fun applyClockSize() {
        tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, clockSizeSp)
    }

    private fun applyFont() {
        val (_, fontRes) = fonts[fontIndex]
        tvTime.typeface = if (fontRes != null) {
            ResourcesCompat.getFont(this, fontRes)
        } else {
            Typeface.create("sans-serif-rounded", Typeface.NORMAL)
        }
    }

    private fun updateFontButton() {
        btnFont.text = "Aa ${fonts[fontIndex].first}"
    }

    private fun nowMillis(): Long =
        timeAnchorMillis + (SystemClock.elapsedRealtime() - elapsedRealtimeAnchor)

    private fun updateClock() {
        val nowMillis = nowMillis()
        val now = Date(nowMillis)

        tvTime.text = if (is24Hour) timeFmt24.format(now) else timeFmt12.format(now)

        if (!is24Hour) {
            tvAmPm.text = apFmt.format(now)
            tvAmPm.visibility = View.VISIBLE
        } else {
            tvAmPm.visibility = View.GONE
        }

        if (showDate) {
            tvDate.text = dateFmt.format(now)
        }

        // Update status text less frequently to save resources
        if (nowMillis % 1000 < 100) {
            tvNtpStatus.text = when {
                lastSyncAt == 0L -> "時刻同期: 未同期(端末時計を使用中)"
                else -> {
                    val elapsedSec = (System.currentTimeMillis() - lastSyncAt) / 1000
                    "時刻同期: $syncSource (${elapsedSec}秒前, Δ${String.format("%.2f", ntpOffset / 1000.0)}s)"
                }
            }
        }
    }

    /**
     * Synchronizes the clock against an external time source so the display
     * does not rely on the device's own wall clock.
     *
     * - Takes several SNTP samples against NICT's NTP server and keeps the
     *   one with the lowest round-trip time (most accurate), which reduces
     *   the effect of a single noisy/slow sample.
     * - Falls back to an HTTPS "Date" header (port 443) if UDP/123 is blocked.
     * - The result is anchored to SystemClock.elapsedRealtime(), a monotonic
     *   clock that keeps ticking at a steady rate regardless of the device's
     *   wall-clock setting, so the displayed time can't drift due to the
     *   system clock between syncs.
     */
    private fun syncTime() {
        var success = false
        var bestSample: SntpClient? = null

        repeat(NTP_SAMPLE_COUNT) {
            try {
                val sntp = SntpClient()
                if (sntp.requestTime("ntp.nict.jp", 3000)) {
                    if (bestSample == null || sntp.roundTripTime < bestSample.roundTripTime) {
                        bestSample = sntp
                    }
                }
            } catch (_: Exception) {}
        }

        bestSample?.let { sntp ->
            timeAnchorMillis = sntp.ntpTime
            elapsedRealtimeAnchor = sntp.elapsedRealtimeAtResponse
            ntpOffset = sntp.ntpTime - System.currentTimeMillis()
            syncSource = "NTP(NICT) RTT${sntp.roundTripTime}ms"
            success = true
        }

        if (!success) {
            try {
                val http = HttpTimeClient()
                if (http.requestTime("https://www.nict.go.jp/", 5000)) {
                    timeAnchorMillis = http.serverTime
                    elapsedRealtimeAnchor = http.elapsedRealtimeAtResponse
                    ntpOffset = http.serverTime - System.currentTimeMillis()
                    syncSource = "HTTP(NICT)"
                    success = true
                }
            } catch (_: Exception) {}
        }

        if (success) {
            lastSyncAt = System.currentTimeMillis()
            prefs.edit()
                .putLong("ntpOffset", ntpOffset)
                .putLong("lastSyncAt", lastSyncAt)
                .apply()
            handler.post { updateClock() }
            handler.postDelayed({ Thread { syncTime() }.start() }, RESYNC_INTERVAL_MS)
        } else {
            handler.post { updateClock() }
            handler.postDelayed({ Thread { syncTime() }.start() }, RETRY_INTERVAL_MS)
        }
    }

    override fun onResume() {
        super.onResume()
        setupFullscreen()
        handler.post(clockRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(clockRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        // Number of NTP samples to take to find the best one
        private const val NTP_SAMPLE_COUNT = 3
        // Re-sync interval after a successful time sync
        private const val RESYNC_INTERVAL_MS = 5 * 60_000L
        // Retry interval after a failed sync attempt
        private const val RETRY_INTERVAL_MS = 10_000L
    }
}