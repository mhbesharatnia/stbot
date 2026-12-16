package com.stbot.record

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Streaming AAC-LC encoder that writes an .m4a file via MediaMuxer.
 * Feed mono PCM16 blocks with [encode]; call [finish] at the end.
 */
class AacEncoder(output: File, private val sampleRate: Int = 48000, bitrate: Int = 128_000) {
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private var trackIndex = -1
    private var muxerStarted = false
    private val bufferInfo = MediaCodec.BufferInfo()
    private var totalSamples = 0L

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    private fun pts(): Long = totalSamples * 1_000_000L / sampleRate

    /** Encodes one block of PCM16 mono samples. */
    fun encode(pcm: ShortArray, count: Int) {
        if (count <= 0) return
        var offset = 0
        while (offset < count) {
            val inIdx = codec.dequeueInputBuffer(10_000)
            if (inIdx >= 0) {
                val buf: ByteBuffer = codec.getInputBuffer(inIdx)!!
                // MediaCodec PCM16 is native byte order (little-endian on ARM);
                // the framework-provided buffer is not guaranteed to be ordered.
                buf.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                buf.clear()
                val chunk = minOf(count - offset, buf.remaining() / 2)
                for (i in 0 until chunk) {
                    buf.putShort(pcm[offset + i])
                }
                codec.queueInputBuffer(inIdx, 0, chunk * 2, pts(), 0)
                totalSamples += chunk
                offset += chunk
                drain()
            }
        }
    }

    fun finish() {
        val inIdx = codec.dequeueInputBuffer(100_000)
        if (inIdx >= 0) {
            codec.queueInputBuffer(inIdx, 0, 0, pts(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        drain(end = true)
        try {
            if (muxerStarted) muxer.stop()
        } catch (_: Exception) {
        }
        muxer.release()
        codec.stop()
        codec.release()
    }

    private fun drain(end: Boolean = false) {
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (end) 100_000 else 0)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                trackIndex = muxer.addTrack(codec.outputFormat)
                muxer.start()
                muxerStarted = true
            } else if (outIdx >= 0) {
                val buf = codec.getOutputBuffer(outIdx)!!
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    // Codec config already applied via output format.
                } else if (bufferInfo.size > 0 && muxerStarted) {
                    muxer.writeSampleData(trackIndex, buf, bufferInfo)
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end) break
            }
        }
    }
}
