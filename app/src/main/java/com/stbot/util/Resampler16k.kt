package com.stbot.util

/**
 * Converts interleaved PCM16 at an arbitrary sample rate / channel count into
 * mono float PCM at 16 kHz for the ASR engine. Channel mixdown is a plain
 * average; the rate conversion integrates (trapezoid) over each output sample
 * interval, which acts as a cheap anti-aliasing low-pass. Unconsumed input
 * samples stay in a rolling buffer so block boundaries do not matter.
 */
class Resampler16k(val srcRate: Int, val channels: Int) {
    private val ratio = srcRate / 16000.0
    private val buf = ShortArray(8192) // rolling mono buffer
    private var len = 0
    private var pos = 0.0

    init {
        require(srcRate > 0 && channels > 0)
    }

    fun process(pcm: ShortArray, count: Int): FloatArray {
        var out = FloatArray(0)
        var outLen = 0
        var inIdx = 0
        while (inIdx < count) {
            val space = buf.size - len
            val frames = minOf((count - inIdx) / channels, space)
            if (frames <= 0) {
                // Buffer full: must consume first.
                val produced = consume()
                if (produced.isNotEmpty()) {
                    out = merge(out, outLen, produced)
                    outLen += produced.size
                } else if (len >= buf.size && ratio > 1.0) {
                    // Cannot make progress (ratio huge); drop oldest data.
                    compact()
                } else break
            }
            for (f in 0 until frames) {
                var acc = 0
                for (c in 0 until channels) acc += pcm[inIdx + f * channels + c].toInt()
                buf[len + f] = (acc / channels).toShort()
            }
            len += frames
            inIdx += frames * channels
            val produced = consume()
            if (produced.isNotEmpty()) {
                out = merge(out, outLen, produced)
                outLen += produced.size
            }
        }
        return if (outLen == out.size) out else out.copyOf(outLen)
    }

    fun finish(): FloatArray {
        val produced = consume()
        if (len == 0 || pos >= len) return produced
        val tail: Float = if (ratio >= 1.0) {
            integrate(pos, len.toDouble()).toFloat()
        } else {
            (buf[len - 1] / 32768.0).toFloat()
        }
        return produced + floatArrayOf(tail)
    }

    private fun consume(): FloatArray {
        if (len == 0) return FloatArray(0)
        val out: FloatArray
        if (ratio >= 1.0) {
            var needed = 0
            var p = pos
            while (p + ratio <= len) {
                needed++
                p += ratio
            }
            if (needed == 0) return FloatArray(0)
            out = FloatArray(needed)
            var idx = 0
            p = pos
            while (p + ratio <= len) {
                out[idx++] = integrate(p, p + ratio).toFloat()
                p += ratio
            }
            pos = p
            compact()
        } else {
            // Upsampling: linear interpolation; keep one sample of history.
            val maxOut = ((len - pos) / ratio).toInt() + 1
            if (maxOut <= 0) return FloatArray(0)
            val tmp = FloatArrayList(maxOut)
            var p = pos
            while (p < len - 1) {
                tmp.add(lerp(p).toFloat())
                p += ratio
            }
            pos = p
            out = tmp.toArray()
            compact()
        }
        return out
    }

    private fun integrate(from: Double, to: Double): Double {
        var area = 0.0
        var x = from
        while (x < to - 1e-9) {
            val x1 = minOf(to, (x.toInt() + 1).toDouble())
            if (x1 <= x) break
            val v0 = lerp(x)
            val v1 = lerp(x1)
            area += (v0 + v1) * 0.5 * (x1 - x)
            x = x1
        }
        return (area / (to - from)).coerceIn(-1.0, 1.0)
    }

    private fun lerp(x: Double): Double {
        val i = x.toInt().coerceIn(0, len - 1)
        val frac = (x - i).coerceIn(0.0, 1.0)
        val a = buf[i].toDouble() / 32768.0
        val b = if (i + 1 < len) buf[i + 1].toDouble() / 32768.0 else a
        return a + (b - a) * frac
    }

    /** Drops the consumed prefix, keeping unconsumed samples at the start. */
    private fun compact() {
        val drop = pos.toInt()
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, len - drop)
            len -= drop
            pos -= drop
        }
        if (pos < 0) pos = 0.0
    }

    private fun merge(a: FloatArray, aLen: Int, b: FloatArray): FloatArray {
        if (aLen + b.size > a.size) {
            val grown = FloatArray(maxOf(a.size * 2, aLen + b.size))
            System.arraycopy(a, 0, grown, 0, aLen)
            System.arraycopy(b, 0, grown, aLen, b.size)
            return grown
        }
        System.arraycopy(b, 0, a, aLen, b.size)
        return a
    }

    private class FloatArrayList(cap: Int) {
        private var data = FloatArray(cap.coerceAtLeast(16))
        private var size = 0

        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }

        fun toArray(): FloatArray = if (size == data.size) data else data.copyOf(size)
    }
}
