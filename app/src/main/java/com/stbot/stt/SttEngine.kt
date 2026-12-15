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
 * float PCM and feed it to tinyasr in ~30 s segments (full-context beam
 * search per segment). Segments are transcribed as soon as they are decoded,
 * so memory stays bounded no matter how long the file is.
 */
class SttEngine(private val modelManager: ModelManager) {

    suspend fun transcribe(
        item: MediaItem,
        lang: SttLanguage?,
        onProgress: (SttProgress) -> Unit,
    ): SttResult = withContext(Dispatchers.IO) {
        if (lang == SttLanguage.FA_AR_MIXED) {
            return@withContext transcribeMixed(item, onProgress)
        }
        val pack = when {
            lang != null -> modelManager.packById(lang.packId)
                ?: throw IllegalArgumentException("بسته زبانی پیدا نشد")
            else -> modelManager.packs.firstOrNull { modelManager.isDownloaded(it) }
                ?: throw IllegalStateException("هیچ بسته زبانی دانلود نشده است")
        }
        val langCode = lang?.code

        val recognizer = modelManager.recognizerFile(pack)
        if (!recognizer.exists()) throw IllegalStateException("مدل زبانی «${pack.display}» دانلود نشده است")

        onProgress(SttProgress("بارگذاری مدل", 0f))
        val handle = loadModels(recognizer)
        if (handle == 0L) {
            throw IllegalStateException("بارگذاری مدل ناموفق بود: ${TinyAsrNative.nativeError()}")
        }

        try {
            transcribeFile(handle, item, langCode, onProgress)
        } finally {
            TinyAsrNative.nativeUnload(handle)
        }
    }

    private fun loadModels(recognizer: File): Long = TinyAsrNative.load(
        recognizer,
        File(modelManager.modelsDir, "silero_vad.onnx"),
        File(modelManager.modelsDir, "tinypar.tpar").takeIf { it.exists() }
    )

    /**
     * Persian + Arabic mixed: transcribe every segment with both the fa and
     * ar models and keep whichever covers the speech better. tinyasr itself
     * uses the same "surest wins" idea for the languages inside one pack.
     */
    private suspend fun transcribeMixed(
        item: MediaItem,
        onProgress: (SttProgress) -> Unit,
    ): SttResult = withContext(Dispatchers.IO) {
        val (faPack, arPack) = modelManager.mixedPacks()
        val faFile = modelManager.recognizerFile(faPack)
        val arFile = modelManager.recognizerFile(arPack)
        if (!faFile.exists() || !arFile.exists()) {
            throw IllegalStateException("مدل‌های «فارسی» و «عربی» باید دانلود شده باشند")
        }
        onProgress(SttProgress("بارگذاری مدل‌ها (فارسی + عربی)", 0f))
        val faHandle = loadModels(faFile)
        if (faHandle == 0L) throw IllegalStateException("بارگذاری مدل فارسی ناموفق بود: ${TinyAsrNative.nativeError()}")
        val arHandle = loadModels(arFile)
        if (arHandle == 0L) {
            TinyAsrNative.nativeUnload(faHandle)
            throw IllegalStateException("بارگذاری مدل عربی ناموفق بود: ${TinyAsrNative.nativeError()}")
        }

        try {
            val segmentSamples = SEGMENT_SECONDS * 16000
            val current = FloatArrayList(segmentSamples + 16384)
            val words = mutableListOf<SttWord>()
            var resampler: Resampler16k? = null
            var segmentsDone = 0
            var faSegments = 0
            var arSegments = 0
            val estSegments = if (item.durationMs > 0)
                ((item.durationMs / 1000.0) / SEGMENT_SECONDS).toInt().coerceAtLeast(1) else 1

            fun flushMixedSegment() {
                val seg = current.takeArray(segmentSamples)
                if (seg.isEmpty()) return
                val offsetSec = segmentsDone * SEGMENT_SECONDS.toDouble()
                val faJson = TinyAsrNative.nativeTranscribeFile(faHandle, seg, seg.size, "fa", BEAM)
                    ?: throw IllegalStateException("خطای موتور (فارسی): ${TinyAsrNative.nativeError()}")
                val arJson = TinyAsrNative.nativeTranscribeFile(arHandle, seg, seg.size, "ar", BEAM)
                    ?: throw IllegalStateException("خطای موتور (عربی): ${TinyAsrNative.nativeError()}")
                val faSeg = parseWordsToNewList(faJson, offsetSec)
                val arSeg = parseWordsToNewList(arJson, offsetSec)
                val faCoverage = coverage(faSeg, seg.size / 16000.0)
                val arCoverage = coverage(arSeg, seg.size / 16000.0)
                if (faCoverage >= arCoverage) {
                    words.addAll(faSeg)
                    if (faSeg.isNotEmpty()) faSegments++
                } else {
                    words.addAll(arSeg)
                    if (arSeg.isNotEmpty()) arSegments++
                }
                segmentsDone++
                val frac = (segmentsDone.toFloat() / (estSegments + 1)).coerceAtMost(0.99f)
                onProgress(SttProgress("تبدیل به متن (فارسی + عربی)", frac, wordsToText(words)))
            }

            AudioDecoder.decode(
                item.file,
                sink = { pcm, count, rate, channels ->
                    if (resampler == null || resampler!!.srcRate != rate || resampler!!.channels != channels) {
                        resampler = Resampler16k(rate, channels)
                    }
                    val out = resampler!!.process(pcm, count)
                    if (out.isNotEmpty()) {
                        current.addAll(out)
                        while (current.size() >= segmentSamples) flushMixedSegment()
                    }
                },
                onProgress = { p ->
                    onProgress(SttProgress("آماده‌سازی صدا", p * 0.3f))
                }
            )
            val tail = resampler?.finish()
            if (tail != null && tail.isNotEmpty()) current.addAll(tail)
            while (current.size() > 0) flushMixedSegment()

            Log.i(TAG, "mixed done: segments=$segmentsDone fa=$faSegments ar=$arSegments")
            val lang = when {
                faSegments > 0 && arSegments == 0 -> "fa"
                arSegments > 0 && faSegments == 0 -> "ar"
                else -> "fa+ar"
            }
            onProgress(SttProgress("تبدیل به متن", 1f))
            SttResult(lang = lang, text = wordsToText(words), words = words)
        } finally {
            TinyAsrNative.nativeUnload(faHandle)
            TinyAsrNative.nativeUnload(arHandle)
        }
    }

    private fun coverage(words: List<SttWord>, segmentSec: Double): Double {
        if (words.isEmpty()) return 0.0
        val spoken = words.sumOf { w -> (w.end - w.start).coerceAtLeast(0.0) }.coerceAtMost(segmentSec)
        return spoken / segmentSec
    }

    private fun parseWordsToNewList(json: String, offsetSec: Double): List<SttWord> {
        val out = mutableListOf<SttWord>()
        parseWords(json, offsetSec, out)
        return out
    }

    private fun transcribeFile(
        handle: Long,
        item: MediaItem,
        langCode: String?,
        onProgress: (SttProgress) -> Unit,
    ): SttResult {
        val segmentSamples = SEGMENT_SECONDS * 16000
        val current = FloatArrayList(segmentSamples + 16384)
        val words = mutableListOf<SttWord>()
        var resampler: Resampler16k? = null
        var totalSamples = 0L
        var detectedLang: String? = null
        var segmentsDone = 0
        // Estimate the number of segments from the probed duration for the
        // progress bar; not exact for VFR files but close enough.
        val estSegments = if (item.durationMs > 0)
            ((item.durationMs / 1000.0) / SEGMENT_SECONDS).toInt().coerceAtLeast(1) else 1

        fun flushSegment() {
            val seg = current.takeArray(segmentSamples)
            if (seg.isEmpty()) return
            val offsetSec = segmentsDone * SEGMENT_SECONDS.toDouble()
            val json = TinyAsrNative.nativeTranscribeFile(handle, seg, seg.size, langCode, BEAM)
                ?: throw IllegalStateException("خطای موتور تشخیص گفتار: ${TinyAsrNative.nativeError()}")
            Log.i(TAG, "seg#$segmentsDone (${seg.size} samples, first=${seg.take(4)}) json=${json.take(400)}")
            parseWords(json, offsetSec, words)
            if (detectedLang == null) detectedLang = JSONObject(json).optString("lang").ifBlank { null }
            segmentsDone++
            val frac = (segmentsDone.toFloat() / (estSegments + 1)).coerceAtMost(0.99f)
            onProgress(SttProgress("تبدیل به متن", frac, wordsToText(words)))
        }

        AudioDecoder.decode(
            item.file,
            sink = { pcm, count, rate, channels ->
                if (resampler == null || resampler!!.srcRate != rate || resampler!!.channels != channels) {
                    resampler = Resampler16k(rate, channels)
                }
                val out = resampler!!.process(pcm, count)
                if (out.isNotEmpty()) {
                    current.addAll(out)
                    totalSamples += out.size
                    while (current.size() >= segmentSamples) flushSegment()
                }
            },
            onProgress = { p ->
                // Decode is interleaved with transcription now; report a
                // blended value.
                onProgress(SttProgress("آماده‌سازی صدا", p * 0.3f))
            }
        )

        val tail = resampler?.finish()
        if (tail != null && tail.isNotEmpty()) {
            current.addAll(tail)
            totalSamples += tail.size
        }
        while (current.size() > 0) flushSegment()
        if (words.isEmpty()) Log.w(TAG, "no words produced (totalSamples=$totalSamples, segments=$segmentsDone)")

        onProgress(SttProgress("تبدیل به متن", 1f))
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
                    val el = arr.opt(i)
                    if (el is org.json.JSONArray) {
                        // Nested shape: element is itself an array of words.
                        for (j in 0 until el.length()) addWord(el.getJSONObject(j), offsetSec, out)
                    } else if (el is JSONObject) {
                        addWord(el, offsetSec, out)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "parse words failed", t)
            }
        }

        private fun addWord(w: JSONObject, offsetSec: Double, out: MutableList<SttWord>) {
            val text = w.optString("text")
            out.add(SttWord(text, w.optDouble("start") + offsetSec, w.optDouble("end") + offsetSec))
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
            val take = minOf(n, size)
            if (take <= 0) return FloatArray(0)
            val out = data.copyOf(take)
            System.arraycopy(data, take, data, 0, size - take)
            size -= take
            return out
        }

        private fun ensure(need: Int) {
            if (need > data.size) {
                var cap = data.size
                while (cap < need) cap *= 2
                data = data.copyOf(cap)
            }
        }
    }
}
