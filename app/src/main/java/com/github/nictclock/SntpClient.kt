package com.github.nictclock

import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Lightweight SNTP client.
 * Sends a single NTP request to the given server and parses the response.
 * Based on Android's internal SntpClient (AOSP).
 */
class SntpClient {

    /** Estimated true time (UTC millis) at the moment [elapsedRealtimeAtResponse] was captured. */
    var ntpTime: Long = 0L
        private set

    /** SystemClock.elapsedRealtime() captured right when the response arrived (monotonic, not affected by clock changes). */
    var elapsedRealtimeAtResponse: Long = 0L
        private set

    /** Measured round-trip delay in ms. Lower is generally more accurate. */
    var roundTripTime: Long = 0L
        private set

    /**
     * @return true if sync succeeded
     */
    fun requestTime(host: String, timeoutMs: Int): Boolean {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            socket.soTimeout = timeoutMs

            val address = InetAddress.getByName(host)
            val buffer = ByteArray(NTP_PACKET_SIZE)
            val request = DatagramPacket(buffer, buffer.size, address, NTP_PORT)

            // Set NTP mode=3 (client), version=3
            buffer[0] = (NTP_MODE_CLIENT or (NTP_VERSION shl 3)).toByte()

            // T1: Transmit timestamp (client)
            val t1Elapsed = SystemClock.elapsedRealtime()
            val t1Wall = System.currentTimeMillis()
            writeTimestamp(buffer, TRANSMIT_TIME_OFFSET, t1Wall)

            socket.send(request)

            // Receive response
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            
            // T4: Receive timestamp (client)
            val t4Elapsed = SystemClock.elapsedRealtime()
            // Use elapsed duration to calculate T4 wall clock to avoid system clock jitter
            val t4Wall = t1Wall + (t4Elapsed - t1Elapsed)

            // Parse server timestamps
            val t2Server = readTimestamp(buffer, RECEIVE_TIME_OFFSET)  // T2: Receive (server)
            val t3Server = readTimestamp(buffer, TRANSMIT_TIME_OFFSET) // T3: Transmit (server)

            // Round-trip delay: (T4 - T1) - (T3 - T2)
            val roundTrip = (t4Wall - t1Wall) - (t3Server - t2Server)
            
            // Clock offset: ((T2 - T1) + (T3 - T4)) / 2
            val clockOffset = ((t2Server - t1Wall) + (t3Server - t4Wall)) / 2L

            ntpTime = t4Wall + clockOffset
            elapsedRealtimeAtResponse = t4Elapsed
            roundTripTime = roundTrip
            true
        } catch (e: Exception) {
            false
        } finally {
            socket?.close()
        }
    }

    private fun readTimestamp(buffer: ByteArray, offset: Int): Long {
        val seconds = read32(buffer, offset)
        val fraction = read32(buffer, offset + 4)
        return (seconds - OFFSET_1900_TO_1970) * 1000L + fraction * 1000L / 0x100000000L
    }

    private fun writeTimestamp(buffer: ByteArray, offset: Int, timeMillis: Long) {
        val seconds = timeMillis / 1000L
        val fraction = (timeMillis % 1000L) * 0x100000000L / 1000L
        write32(buffer, offset, seconds + OFFSET_1900_TO_1970)
        write32(buffer, offset + 4, fraction)
    }

    private fun read32(buffer: ByteArray, offset: Int): Long {
        val b0 = buffer[offset].toInt() and 0xFF
        val b1 = buffer[offset + 1].toInt() and 0xFF
        val b2 = buffer[offset + 2].toInt() and 0xFF
        val b3 = buffer[offset + 3].toInt() and 0xFF
        return ((b0.toLong() shl 24) or (b1.toLong() shl 16) or
                (b2.toLong() shl 8) or b3.toLong())
    }

    private fun write32(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset]     = ((value shr 24) and 0xFF).toByte()
        buffer[offset + 1] = ((value shr 16) and 0xFF).toByte()
        buffer[offset + 2] = ((value shr  8) and 0xFF).toByte()
        buffer[offset + 3] = (value and 0xFF).toByte()
    }

    companion object {
        private const val NTP_PORT = 123
        private const val NTP_PACKET_SIZE = 48
        private const val NTP_MODE_CLIENT = 3
        private const val NTP_VERSION = 3
        private const val RECEIVE_TIME_OFFSET = 32
        private const val TRANSMIT_TIME_OFFSET = 40
        // Seconds between Jan 1, 1900 and Jan 1, 1970
        private const val OFFSET_1900_TO_1970 = 2208988800L
    }
}