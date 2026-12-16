package com.stbot.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Decodes any platform-readable audio or video file into PCM16 blocks at the
 * source sample rate. The sink receives (interleaved) PCM together with the
 * current sample rate and channel count (these can change mid-stream, though
 * that is rare in practice).
 */
object AudioDecoder {

    private const val TAG = "AudioDecoder"

    fun interface PcmSink {
        fun onPcm(pcm: ShortArray, count: Int, sampleRate: Int, channels: Int)
    }

    fun durationOf(file: File): Long {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.path)
            val track = selectAudioTrack(ex) ?: return 0L
            ex.selectTrack(track)
            val dur = ex.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION, 0L)
            dur
        } catch (_: Exception) {
            0L
        } finally {
            ex.release()
        }
    }

    /** Runs the decode loop synchronously on the calling thread. */
    fun decode(file: File, sink: PcmSink, onProgress: (Float) -> Unit = {}) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var outBlocks = 0
        var outShorts = 0L
        try {
            extractor.setDataSource(file.path)
            val trackIndex = selectAudioTrack(extractor)
                ?: throw IllegalArgumentException("این فایل مسیر صوتی ندارد یا پشتیبانی نمی‌شود")
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = format.getLong(MediaFormat.KEY_DURATION, 0L)
            Log.i(TAG, "decoding ${file.name}: mime=$mime rate=${format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)} ch=${format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)} dur=${durationUs / 1000}ms")

            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW || mime == "audio/g711-alaw" || mime == "audio/g711-mlaw") {
                decodeRaw(extractor, format, sink, onProgress, durationUs)
                return
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastReport = -1L
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf: ByteBuffer = codec.getInputBuffer(inIdx)!!
                        buf.clear()
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, size, pts, 0)
                            extractor.advance()
                            if (durationUs > 0 && pts / 500_000 != lastReport) {
                                lastReport = pts / 500_000
                                onProgress((pts.toFloat() / durationUs).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                when (val outIdx = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        val rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sink.onPcm(ShortArray(0), 0, rate, ch) // announce format
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outIdx >= 0) {
                        val buf: ByteBuffer = codec.getOutputBuffer(outIdx)!!
                        if (info.size > 0) {
                            val nShorts = info.size / 2
                            val pcm = ShortArray(nShorts)
                            // Decoded PCM16 is native (little-endian) byte order;
                            // read it explicitly so the shorts are never swapped.
                            buf.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            buf.position(info.offset)
                            buf.asShortBuffer().get(pcm, 0, nShorts)
                            val of = codec.outputFormat
                            val rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            val ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            outBlocks++
                            outShorts += nShorts
                            sink.onPcm(pcm, nShorts, rate, ch)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            onProgress(1f)
            Log.i(TAG, "decode done: blocks=$outBlocks shorts=$outShorts")
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            extractor.release()
        }
    }

    private fun decodeRaw(
        extractor: MediaExtractor,
        format: MediaFormat,
        sink: PcmSink,
        onProgress: (Float) -> Unit,
        durationUs: Long,
    ) {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val ch = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        sink.onPcm(ShortArray(0), 0, rate, ch)
        val buf = ByteBuffer.allocateDirect(64 * 1024)
        val info = MediaCodec.BufferInfo()
        var lastReport = -1L
        while (true) {
            val size = extractor.readSampleData(buf, 0)
            if (size < 0) break
            val pts = extractor.sampleTime
            val nShorts = size / 2
            val pcm = ShortArray(nShorts)
            buf.position(0)
            buf.asShortBuffer().get(pcm, 0, nShorts)
            sink.onPcm(pcm, nShorts, rate, ch)
            extractor.advance()
            if (durationUs > 0 && pts / 500_000 != lastReport) {
                lastReport = pts / 500_000
                onProgress((pts.toFloat() / durationUs).coerceIn(0f, 1f))
            }
        }
        onProgress(1f)
    }

    private fun selectAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }
}
