package com.stbot.stt

import android.util.Log
import com.stbot.media.AudioDecoder
import com.stbot.media.MediaItem
import com.stbot.media.SttWord
import com.stbot.util.Resampler16k
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class SttResult(val lang: String, val text: String, val words: List<SttWord>)

data class SttProgress(val phase: String, val fraction: Float, val partialText: String? = null)

/**
 * Orchestrates a transcription job: decode the media file to 16 kHz mono
 * float PCM, feed it to tinyasr in ~30 s segments (full-context beam search
 * per segment), and merge the word lists with global time offsets.
 */
class SttEngine(private val modelManager: ModelManager) {

    suspend fun transcribe(
        item: MediaItem,
        lang: SttLanguage?,
        onProgress: (SttProgress) -> Unit,
    ): SttResult = withContext(Dispatchers.IO) {
        val pack = when {
            lang != null -> modelManager.packById(lang.packId)
                ?: throw IllegalArgumentException("بسته زبانی پیدا نشد")
            else -> modelManager.packs.firstOrNull { modelManager.isDownloaded(it) }
                ?: throw IllegalStateException("هیچ بسته زبانی دانلود نشده است")
        }
        val langCode = lang?.code // null = let the recognizer use all pack languages

        val recognizer = modelManager.recognizerFile(pack)
        if (!recognizer.exists()) throw IllegalStateException("مدل زبانی «${pack.display}» دانلود نشده است")

        onProgress(SttProgress("بارگذاری مدل", 0f))
        val handle = TinyAsrNative.load(
            recognizer,
            File(modelManager.modelsDir, "silero_vad.onnx"),
            File(modelManager.modelsDir, "tinypar.tpar").takeIf { it.exists() }
        )
        if (handle == 0L) {
            throw IllegalStateException("بارگذاری مدل ناموفق بود: ${TinyAsrNative.nativeError()}")
        }

        try {
            transcribeFile(handle, item, langCode, onProgress)
        } finally {
            TinyAsrNative.nativeUnload(handle)
        }
    }

    private fun transcribeFile(
        handle: Long,
        item: MediaItem,
        langCode: String?,
        onProgress: (SttProgress) -> Unit,
    ): SttResult {
        val segmentSamples = SEGMENT_SECONDS * 16000
        val segments = mutableListOf<FloatArray>()
        var current = FloatArrayList(segmentSamples + 16384)
        var resampler: Resampler16k? = null
        var totalSamples = 0L

        // Decode: 60% of progress; transcription: 40%.
        AudioDecoder.decode(item.file, { pcm, count, rate, channels ->
            if (resampler == null || resampler!!.srcRate != rate || resampler!!.channels != channels) {
                resampler = Resampler16k(rate, channels)
            }
            val out = resampler!!.process(pcm, count)
            if (out.isNotEmpty()) {
                current.addAll(out)
                totalSamples += out.size
                while (current.size() >= segmentSamples) {
                    segments.add(current.takeArray(segmentSamples))
                }
                val decodedFraction = if (item.durationMs > 0)
                    (totalSamples.toFloat() / 16000f / (item.durationMs / 1000f)).coerceIn(0f, 1f) else 0.5f
                onProgress(
                    SttProgress(
                        "آماده‌سازی صدا",
                        decodedFraction * DECODE_WEIGHT,
                        segments.joinToString("") { seg -> "" }.ifEmpty { null }
                    )
                )
            }
        }) { }

        val tail = resampler?.finish()
        if (tail != null && tail.isNotEmpty()) {
            current.addAll(tail)
            totalSamples += tail.size
        }
        if (current.size() > 0) segments.add(current.toArray())

        val words = mutableListOf<SttWord>()
        var detectedLang: String? = null
        for ((i, seg) in segments.withIndex()) {
            val offsetSec = i * SEGMENT_SECONDS.toDouble()
            val json = TinyAsrNative.nativeTranscribeFile(handle, seg, seg.size, langCode, BEAM)
                ?: throw IllegalStateException("خطای موتور تشخیص گفتار: ${TinyAsrNative.nativeError()}")
            parseWords(json, offsetSec, words)
            detectedLang = detectedLang ?: JSONObject(json).optString("lang").ifBlank { null }
            val frac = DECODE_WEIGHT + (i + 1).toFloat() / segments.size * (1f - DECODE_WEIGHT)
            onProgress(SttProgress("تبدیل به متن", frac.coerceIn(0f, 1f), wordsToText(words)))
        }

        return SttResult(
            lang = detectedLang ?: langCode ?: "?",
            text = wordsToText(words),
            words = words
        )
    }

    companion object {
        private const val TAG = "SttEngine"
        private const val SEGMENT_SECONDS = 30
        private const val BEAM = 4
        private const val DECODE_WEIGHT = 0.6f

        fun wordsToText(words: List<SttWord>): String = buildString {
            var pendingSpace = false
            for (w in words) {
                val t = w.text
                if (t == "\n" || t == "\n\n") {
                    append(if (t == "\n") "\n" else "\n\n")
                    pendingSpace = false
                } else {
                    if (pendingSpace && t.isNotEmpty() && !t.startsWith(" ")) append(' ')
                    append(t)
                    pendingSpace = !t.endsWith(" ")
                }
            }
        }.trim()

        private fun parseWords(json: String, offsetSec: Double, out: MutableList<SttWord>) {
            try {
                val obj = JSONObject(json)
                val arr = obj.optJSONArray("words") ?: return
                for (i in 0 until arr.length()) {
                    val w = arr.getJSONObject(i)
                    val text = w.optString("text")
                    out.add(SttWord(text, w.optDouble("start") + offsetSec, w.optDouble("end") + offsetSec))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "parse words failed", t)
            }
        }
    }

    private class FloatArrayList(cap: Int) {
        private var data = FloatArray(cap.coerceAtLeast(64))
        private var size = 0

        fun addAll(a: FloatArray) {
            ensure(size + a.size)
            System.arraycopy(a, 0, data, size, a.size)
            size += a.size
        }

        fun size(): Int = size

        fun takeArray(n: Int): FloatArray {
            val out = data.copyOf(n)
            System.arraycopy(data, n, data, 0, size - n)
            size -= n
            return out
        }

        fun toArray(): FloatArray = data.copyOf(size)

        private fun ensure(need: Int) {
            if (need > data.size) {
                var cap = data.size
                while (cap < need) cap *= 2
                data = data.copyOf(cap)
            }
        }
    }
}
