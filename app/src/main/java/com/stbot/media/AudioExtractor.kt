package com.stbot.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.stbot.record.AacEncoder
import java.io.File
import java.nio.ByteBuffer

/**
 * Extracts the audio track of a video file into a standalone .m4a.
 * Fast path: raw AAC track copy (no re-encode). Fallback: decode + re-encode
 * to AAC, which works for any decodable input (VP9 video in WebM with Opus
 * audio, Matroska, etc.).
 */
object AudioExtractor {

    fun extract(input: File, output: File, onProgress: (Float) -> Unit = {}) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.path)
            val track = (0 until extractor.trackCount).firstOrNull { i ->
                (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")
            } ?: throw IllegalArgumentException("در این ویدئو مسیر صدا پیدا نشد")

            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val durationUs = format.getLong(MediaFormat.KEY_DURATION, 0L)

            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                try {
                    copyTrack(extractor, format, output, durationUs, onProgress)
                    return
                } catch (_: Exception) {
                    // Fall through to transcode.
                }
            }
            transcode(extractor, mime, durationUs, output, onProgress)
        } finally {
            extractor.release()
        }
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        format: MediaFormat,
        output: File,
        durationUs: Long,
        onProgress: (Float) -> Unit,
    ) {
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val trackIndex = muxer.addTrack(format)
            muxer.start()
            val buf = ByteBuffer.allocateDirect(256 * 1024)
            val info = MediaCodec.BufferInfo()
            var lastReport = -1L
            while (true) {
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(trackIndex, buf, info)
                extractor.advance()
                if (durationUs > 0) {
                    val p = (info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f)
                    if ((p * 200).toLong() != lastReport) {
                        lastReport = (p * 200).toLong()
                        onProgress(p)
                    }
                }
            }
            muxer.stop()
            onProgress(1f)
        } finally {
            muxer.release()
        }
    }

    private fun transcode(
        extractor: MediaExtractor,
        mime: String,
        durationUs: Long,
        output: File,
        onProgress: (Float) -> Unit,
    ) {
        val codec = MediaCodec.createDecoderByType(mime)
        var encoder: AacEncoder? = null
        var encRate = 0
        var mix = ShortArray(0)
        try {
            val format = extractor.getTrackFormat(trackOf(extractor))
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
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                            if (durationUs > 0) {
                                val p = (extractor.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f)
                                if ((p * 200).toLong() != lastReport) {
                                    lastReport = (p * 200).toLong()
                                    onProgress(p)
                                }
                            }
                        }
                    }
                }
                when (val outIdx = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outIdx >= 0) {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        if (info.size > 0) {
                            val n = info.size / 2
                            val pcm = ShortArray(n)
                            buf.position(info.offset)
                            buf.asShortBuffer().get(pcm, 0, n)
                            val of = codec.outputFormat
                            val rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            val ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (encoder == null) {
                                encRate = if (rate in intArrayOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)) rate else 44100
                                encoder = AacEncoder(output, encRate)
                                mix = ShortArray(8192)
                            }
                            val enc = encoder!!
                            // Mono mixdown at the encoder rate.
                            var mixLen = 0
                            var i = 0
                            val step = if (rate == encRate) ch else ch * maxOf(1L, Math.round(rate.toDouble() / encRate.toDouble())).toInt()
                            while (i + step <= n) {
                                if (mixLen == mix.size) {
                                    enc.encode(mix, mixLen)
                                    mixLen = 0
                                }
                                var acc = 0
                                for (c in 0 until step) acc += pcm[i + c]
                                mix[mixLen++] = (acc / step).toShort()
                                i += step
                            }
                            if (mixLen > 0) enc.encode(mix, mixLen)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            encoder?.finish()
            onProgress(1f)
        } finally {
            try {
                codec.stop()
                codec.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun trackOf(extractor: MediaExtractor): Int =
        (0 until extractor.trackCount).first { i ->
            (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")
        }
}
