package com.stbot.stt

import android.util.Log
import com.stbot.media.SttWord
import com.stbot.util.Resampler16k
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real-time transcription of an ongoing recording using tinyasr's streaming
 * session API. The recording engine feeds raw PCM (interleaved PCM16, any
 * rate); audio is resampled to 16 kHz float and pushed into a live session on
 * a worker coroutine. Committed words accumulate; partial words surface in
 * [liveText] for on-screen display. When the stream ends, the worker runs the
 * session's full-context finish pass (best quality) and delivers the final
 * transcript through [onFinalResult].
 */
class LiveTranscriber(
    private val modelManager: ModelManager,
    lang: SttLanguage?,
    private val onFinalResult: ((TranscriptResult) -> Unit)? = null,
) {
    private val langCode: String? = lang?.code
    private val pack: ModelPack? = when {
        lang != null && lang != SttLanguage.FA_AR_MIXED -> modelManager.packById(lang.packId)
        else -> modelManager.packs.firstOrNull { modelManager.isDownloaded(it) }
    }

    private val _liveText = MutableStateFlow("")
    val liveText: StateFlow<String> = _liveText.asStateFlow()

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.Default)
    private val channel = Channel<Block>(capacity = 240) // ~2 min backlog max, then newest drops
    private val started = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private var worker: Job? = null

    @Volatile
    private var session: Long = 0

    @Volatile
    private var modelHandle: Long = 0

    private var resampler: Resampler16k? = null
    private val pending16k = FloatArrayList(16384)

    private val committed = mutableListOf<SttWord>()

    @Volatile
    private var lastLang: String? = null

    private class Block(val pcm: ShortArray, val sampleRate: Int, val channels: Int)

    /** Starts loading models and the streaming session. Non-blocking. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        worker = scope.launch {
            try {
                val pack = pack ?: run {
                    val msg = "بسته زبانی دانلود نشده"
                    Log.e(TAG, "live disabled: $msg")
                    _status.value = "غیرفعال: $msg"
                    return@launch
                }
                val recognizer = modelManager.recognizerFile(pack)
                if (!recognizer.exists()) {
                    val msg = "فایل مدل ${pack.display} موجود نیست"
                    Log.e(TAG, "live disabled: $msg")
                    _status.value = "غیرفعال: $msg"
                    return@launch
                }
                modelHandle = TinyAsrNative.load(
                    recognizer,
                    File(modelManager.modelsDir, "silero_vad.onnx"),
                    File(modelManager.modelsDir, "tinypar.tpar").takeIf { it.exists() }
                )
                if (modelHandle == 0L) {
                    val msg = "بارگذاری مدل ناموفق: ${TinyAsrNative.nativeError()}"
                    Log.e(TAG, "live disabled: $msg")
                    _status.value = "غیرفعال: $msg"
                    return@launch
                }
                session = TinyAsrNative.nativeSessionNew(modelHandle, langCode, null, SESSION_BEAM, 0)
                if (session == 0L) {
                    val msg = "سشن ساخته نشد: ${TinyAsrNative.nativeError()}"
                    Log.e(TAG, "live disabled: $msg")
                    _status.value = "غیرفعال: $msg"
                    return@launch
                }
                Log.i(TAG, "live session ready (pack=${pack.id}, lang=${langCode ?: "auto"})")
                _status.value = "آماده"
                pushLoop()
            } catch (t: Throwable) {
                if (stopping.get()) return@launch
                Log.e(TAG, "live transcriber crashed", t)
                _status.value = "خطا: ${t.message}"
            }
        }
    }

    /** Called from the recording engine thread — only a non-blocking enqueue. */
    fun feed(pcm: ShortArray, count: Int, sampleRate: Int, channels: Int) {
        if (!started.get() || stopping.get() || count <= 0) return
        val queued = channel.trySend(Block(pcm, sampleRate, channels))
        if (queued.isFailure) {
            Log.w(TAG, "live queue full; dropping a block")
        }
    }

    private suspend fun pushLoop() {
        while (kotlin.coroutines.coroutineContext.isActive) {
            val block = channel.receive()
            if (block.pcm.isEmpty()) break // sentinel: drain + finish
            ingest(block)
        }
        // Drain the backlog so the finish pass sees all audio, then finish.
        var drained = 0
        while (drained < 5000) {
            val b = channel.tryReceive().getOrNull() ?: break
            if (b.pcm.isEmpty()) break
            ingest(b)
            drained++
        }
        val events = TinyAsrNative.nativeSessionFinish(session)
        handleEvents(events)
        val result = TranscriptResult(
            lang = lastLang ?: langCode ?: "?",
            text = SttEngine.wordsToText(committed),
            words = committed.toList()
        )
        Log.i(TAG, "live finish: ${committed.size} words, ${result.text.length} chars, drained=$drained")
        if (result.text.isNotBlank()) onFinalResult?.invoke(result)
        release()
    }

    /** Resamples one block to 16 kHz mono and pushes full 0.5 s chunks to the session. */
    private fun ingest(block: Block) {
        if (session == 0L) return
        if (resampler == null || resampler!!.srcRate != block.sampleRate || resampler!!.channels != block.channels) {
            resampler = Resampler16k(block.sampleRate, block.channels)
        }
        val out = resampler!!.process(block.pcm, block.pcm.size)
        pending16k.addAll(out)
        while (pending16k.size() >= PUSH_SAMPLES) {
            val chunk = pending16k.takeArray(PUSH_SAMPLES)
            handleEvents(TinyAsrNative.nativeSessionPush(session, chunk, chunk.size))
        }
    }

    /** Signals the worker to drain, finish the session and deliver the result. */
    fun finish() {
        if (!started.get()) {
            release()
            return
        }
        stopping.set(true)
        channel.trySend(Block(ShortArray(0), 48000, 1)) // sentinel
        // The worker processes the sentinel after everything queued before it.
    }

    private fun release() {
        if (session != 0L) TinyAsrNative.nativeSessionFree(session)
        session = 0
        if (modelHandle != 0L) TinyAsrNative.nativeUnload(modelHandle)
        modelHandle = 0
    }

    private fun handleEvents(eventsJson: String?) {
        if (eventsJson.isNullOrBlank()) return
        try {
            val arr = JSONArray(eventsJson)
            for (i in 0 until arr.length()) {
                val ev = arr.getJSONObject(i)
                when (ev.optString("type")) {
                    "commit" -> {
                        addWords(ev.optJSONArray("words"))
                        _liveText.value = SttEngine.wordsToText(committed)
                    }
                    "replace" -> {
                        // Full-context pass (tinypar): replaces everything.
                        committed.clear()
                        addWords(ev.optJSONArray("words"))
                        _liveText.value = SttEngine.wordsToText(committed)
                    }
                    "partial" -> {
                        val sb = StringBuilder()
                        appendWordsText(sb, ev.optJSONArray("open"))
                        appendWordsText(sb, ev.optJSONArray("tail"))
                        val tail = sb.toString().trim()
                        _liveText.value = if (tail.isBlank()) SttEngine.wordsToText(committed)
                        else SttEngine.wordsToText(committed) + (if (tail.isNotEmpty()) " " + tail else "")
                    }
                    "language" -> lastLang = ev.optString("lang").ifBlank { lastLang }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "event parse failed", t)
        }
    }

    private fun addWords(arr: JSONArray?) {
        if (arr == null) return
        for (j in 0 until arr.length()) {
            val w = arr.optJSONObject(j) ?: continue
            committed.add(SttWord(w.optString("text"), w.optDouble("start"), w.optDouble("end")))
        }
    }

    private fun appendWordsText(sb: StringBuilder, arr: JSONArray?) {
        if (arr == null) return
        for (j in 0 until arr.length()) {
            val w = arr.optJSONObject(j) ?: continue
            val t = w.optString("text")
            if (t == "\n" || t == "\n\n") {
                sb.append(if (t == "\n") "\n" else "\n\n")
            } else {
                if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append(' ')
                sb.append(t)
            }
        }
    }

    data class TranscriptResult(val lang: String, val text: String, val words: List<SttWord>)

    private class FloatArrayList(cap: Int) {
        private var data = FloatArray(cap.coerceAtLeast(64))
        private var size = 0

        fun addAll(a: FloatArray) {
            if (size + a.size > data.size) {
                var cap = data.size
                while (cap < size + a.size) cap *= 2
                data = data.copyOf(cap)
            }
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
    }

    companion object {
        private const val TAG = "LiveTranscriber"
        private const val SESSION_BEAM = 4
        private const val PUSH_SAMPLES = 8000 // 0.5 s at 16 kHz
    }
}
