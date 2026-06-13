package com.github.nictclock

import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fallback time source using the HTTP "Date" response header.
 * Useful when SNTP (UDP/123) is blocked by the network (common on
 * mobile carriers / public Wi-Fi), since HTTPS (443) almost always works.
 *
 * Note: the HTTP Date header only has 1-second resolution, so this source
 * is inherently less precise (~up to several hundred ms) than NTP.
 */
class HttpTimeClient {

    var serverTime: Long = 0L
        private set

    /** SystemClock.elapsedRealtime() captured at the moment [serverTime] was estimated. */
    var elapsedRealtimeAtResponse: Long = 0L
        private set

    /** Measured round-trip delay in ms. */
    var roundTripTime: Long = 0L
        private set

    /**
     * @return true if a server time was obtained
     */
    fun requestTime(urlString: String, timeoutMs: Int): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Cache-Control", "no-cache")
                instanceFollowRedirects = true
            }

            val t0 = System.currentTimeMillis()
            conn.connect()
            val dateHeader = conn.getHeaderFieldDate("Date", 0L)
            val t1 = System.currentTimeMillis()
            val elapsedAtT1 = SystemClock.elapsedRealtime()

            if (dateHeader == 0L) return false

            // Date header has 1-second resolution; compensate for
            // the round trip by assuming the response was generated
            // roughly halfway through the request.
            val roundTrip = t1 - t0
            serverTime = dateHeader + roundTrip / 2
            elapsedRealtimeAtResponse = elapsedAtT1
            roundTripTime = roundTrip
            true
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }
}