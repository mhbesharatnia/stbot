package com.stbot.stt

import java.io.File

/**
 * JNI bridge to the tinyasr native library (Telegram's on-device ASR engine:
 * https://github.com/dkaraush/tinyasr). The native library is prebuilt by
 * scripts/build-native.sh (GitHub Actions) and packaged in jniLibs.
 */
object TinyAsrNative {
    init {
        try {
            System.loadLibrary("tinyasr_jni")
        } catch (t: Throwable) {
            throw IllegalStateException("موتور تشخیص گفتار روی این معماری پشتیبانی نمی‌شود", t)
        }
    }

    external fun nativeVersion(): Int

    /**
     * Loads a recognizer from raw model bytes. [para] (tinypar) is optional.
     * Returns a model handle, or 0 on failure (see [nativeError]).
     */
    external fun nativeLoad(asr: ByteArray, vad: ByteArray, para: ByteArray?): Long

    external fun nativeError(): String?

    external fun nativeUnload(handle: Long)

    external fun nativeLangCount(handle: Long): Int

    external fun nativeLang(handle: Long, index: Int): String?

    /**
     * Transcribes a full PCM segment (mono float 16 kHz, [-1, 1]) with the
     * full-context beam search. Returns JSON:
     * {"lang":"fa","words":[{"text":"...","start":0.0,"end":1.2}, ...]}
     * Word times are seconds relative to the start of this segment.
     */
    external fun nativeTranscribeFile(handle: Long, pcm: FloatArray, length: Int, langs: String?, beam: Int): String?

    /** Opens a live streaming session on loaded models. 0 on failure. */
    external fun nativeSessionNew(handle: Long, langs: String?, startLang: String?, beam: Int, lowCpu: Int): Long

    /** Feeds PCM to the session; returns the JSON events emitted this call (or null). */
    external fun nativeSessionPush(session: Long, pcm: FloatArray, length: Int): String?

    /** Closes the session; returns the final JSON events (or null). */
    external fun nativeSessionFinish(session: Long): String?

    external fun nativeSessionFree(session: Long)

    fun load(recognizerFile: File, vadFile: File, paraFile: File?): Long {
        val asr = recognizerFile.readBytes()
        val vad = vadFile.readBytes()
        val para = paraFile?.takeIf { it.exists() }?.readBytes()
        return nativeLoad(asr, vad, para)
    }
}
