package com.asazex.player.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {

    // v1.9: no String.format / new SimpleDateFormat on hot paths (list
    // binding and the player's progress updater call these constantly).
    private val dateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("dd MMM yyyy", Locale.US)
    }

    /** "00:21", "03:19", "1:02:03" — leading zeros like the reference. */
    fun duration(ms: Long): String {
        if (ms <= 0) return "00:00"
        val totalSec = ms / 1000
        val hours = totalSec / 3600
        val minutes = (totalSec % 3600) / 60
        val seconds = totalSec % 60
        val sb = StringBuilder(8)
        if (hours > 0) {
            sb.append(hours).append(':')
            appendTwo(sb, minutes)
        } else {
            appendTwo(sb, minutes)
        }
        sb.append(':')
        appendTwo(sb, seconds)
        return sb.toString()
    }

    private fun appendTwo(sb: StringBuilder, value: Long) {
        if (value < 10) sb.append('0')
        sb.append(value)
    }

    fun fileSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return if (unit == 0) {
            "$bytes B"
        } else {
            String.format(Locale.US, "%.1f %s", value, units[unit])
        }
    }

    fun date(epochSec: Long): String {
        if (epochSec <= 0) return ""
        return dateFormat.get()!!.format(Date(epochSec * 1000))
    }
}
