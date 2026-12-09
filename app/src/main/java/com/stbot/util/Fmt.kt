package com.stbot.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

object Fmt {
    private const val faDigits = "۰۱۲۳۴۵۶۷۸۹"

    fun fa(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in '0'..'9') faDigits[c - '0'] else c)
    }

    fun duration(ms: Long): String {
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        val core = if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        return fa(core)
    }

    fun duration(seconds: Float): String = duration((seconds * 1000).toLong())

    fun bytes(n: Long): String {
        if (n < 1024) return fa("$n") + " بایت"
        val units = listOf("کیلوبایت", "مگابایت", "گیگابایت")
        var value = n.toDouble()
        var u = -1
        val pow = 1024.0
        do {
            value /= pow
            u++
        } while (value >= 1024 && u < units.size - 1)
        return fa(String.format(Locale.US, if (value >= 100) "%.0f" else "%.1f", value)) + " " + units[u]
    }

    fun date(ms: Long): String = fa(
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(ms))
    )

    fun pcm16ToFloatRms(pcm: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0.0
        for (i in 0 until count) {
            val d = pcm[i] / 32768.0
            sum += d * d
        }
        val rms = kotlin.math.sqrt(sum / count)
        // Convert to a rough perceptual 0..1 level.
        val db = if (rms <= 1e-5) 0.0 else 20.0 * log10(rms)
        return ((db + 50.0) / 50.0).coerceIn(0.0, 1.0).toFloat()
    }
}
