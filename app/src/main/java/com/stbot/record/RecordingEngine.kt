package com.stbot.record

import android.annotation.SuppressLint
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

enum class RecordMode { MIC, DEVICE, BOTH }

/**
 * Records microphone audio, device playback audio, or both (mixed) into an
 * AAC .m4a file. Two capture threads feed a mixer thread that drives the
 * encoder; pause simply drops incoming samples on both inputs.
 */
class RecordingEngine(
    private val outputFile: File,
    private val mode: RecordMode,
    private val projection: MediaProjection?,
    private val onAmplitude: (Float) -> Unit,
    private val onPcm16k: ((ShortArray, Int, Int, Int) -> Unit)?,
    private val onFinished: (Result<File>) -> Unit,
) {
    private val paused = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)

    companion object {
        private const val TAG = "RecordingEngine"
        private const val SAMPLE_RATE = 48000
        private const val CHUNK = 2048 // samples per producer block
        private const val MIC_GAIN = 1.0f
        private const val DEVICE_GAIN = 0.7f
    }

    private class Source(
        val record: AudioRecord,
        val gain: Float,
        val queue: ArrayBlockingQueue<ShortArray>,
        val sampleRate: Int,
        val channels: Int,
    )

    private var micSource: Source? = null
    private var deviceSource: Source? = null
    private var thread: Thread? = null
    private var debugPcm: java.io.FileOutputStream? = null

    @Volatile
    var recordedMs: Long = 0
        private set

    fun start() {
        thread = Thread({ run() }, "rec-engine")
        thread?.start()
    }

    fun pause() = paused.set(true)
    fun resume() = paused.set(false)

    fun stop() {
        stopping.set(true)
    }

    @SuppressLint("MissingPermission")
    private fun run() {
        var encoder: AacEncoder? = null
        try {
            if (mode == RecordMode.DEVICE || mode == RecordMode.BOTH) {
                deviceSource = createDeviceSource()
            }
            if (mode == RecordMode.MIC || mode == RecordMode.BOTH) {
                micSource = createMicSource()
            }
            encoder = AacEncoder(outputFile)

            val readers = listOfNotNull(micSource, deviceSource).map { src ->
                Thread({
                    val buf = ShortArray(CHUNK * src.channels)
                    while (!stopping.get()) {
                        val n = try {
                            src.record.read(buf, 0, CHUNK * src.channels)
                        } catch (e: Exception) {
                            Log.w(TAG, "source read failed: ${e.message}")
                            break
                        }
                        if (n > 0 && !paused.get()) {
                            // Downmix interleaved multi-channel to mono before queueing.
                            val copy: ShortArray = if (src.channels > 1 && n >= src.channels) {
                                val frames = n / src.channels
                                ShortArray(frames).also { mono ->
                                    for (f in 0 until frames) {
                                        var acc = 0
                                        for (c in 0 until src.channels) acc += buf[f * src.channels + c]
                                        mono[f] = (acc / src.channels).toShort()
                                    }
                                }
                            } else {
                                buf.copyOf(n)
                            }
                            while (!stopping.get()) {
                                if (src.queue.offer(copy, 100, java.util.concurrent.TimeUnit.MILLISECONDS)) break
                            }
                        } else if (n < 0) break
                    }
                    try {
                        src.record.stop()
                    } catch (_: Exception) {
                    }
                    src.record.release()
                }, "rec-src-${if (src === micSource) "mic" else "dev"}")
            }
            readers.forEach { it.start() }

            val mix = ShortArray(CHUNK)
            val device = ShortArray(CHUNK)
            val ampBuf = ShortArray(2048)
            var ampLen = 0
            var lastAmpMs = 0L
            var mixedSamples = 0L

            while (!stopping.get()) {
                // Mic is the pacing source when present.
                val micBlock = micSource?.let { pollBlock(it) }
                val devBlock = deviceSource?.let { pollBlock(it) }
                if (micBlock == null && devBlock == null) continue

                val n = when {
                    micBlock != null && devBlock != null -> {
                        val len = maxOf(micBlock.size, devBlock.size)
                        for (i in 0 until len) {
                            // Normalize shorts to [-1, 1] BEFORE mixing/limiting;
                            // comparing raw short values against 1.0 clamps
                            // every sample to the rails (square-wave noise).
                            val m = if (i < micBlock.size) micBlock[i] / 32768f * MIC_GAIN else 0f
                            val d = if (i < devBlock.size) devBlock[i] / 32768f * DEVICE_GAIN else 0f
                            mix[i] = softClip(m + d)
                        }
                        len
                    }
                    micBlock != null -> {
                        val len = micBlock.size
                        for (i in 0 until len) mix[i] = softClip(micBlock[i] / 32768f * MIC_GAIN)
                        len
                    }
                    else -> {
                        val len = devBlock!!.size
                        for (i in 0 until len) mix[i] = softClip(devBlock[i] / 32768f * DEVICE_GAIN)
                        len
                    }
                }
                encoder.encode(mix, n)
                mixedSamples += n
                recordedMs = mixedSamples * 1000L / SAMPLE_RATE

                // DEBUG: dump raw pre-encode PCM to compare with the encoded file.
                if (debugPcm != null) {
                    try {
                        val bb = java.nio.ByteBuffer.allocate(n * 2)
                        bb.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until n) bb.putShort(mix[i])
                        debugPcm!!.write(bb.array(), 0, n * 2)
                    } catch (_: Exception) {
                    }
                }

                // Live transcription tap: same audio that gets encoded.
                onPcm16k?.invoke(mix, n, SAMPLE_RATE, 1)

                // Amplitude meter, throttled to ~10 Hz.
                if (ampLen + n <= ampBuf.size) {
                    System.arraycopy(mix, 0, ampBuf, ampLen, n)
                    ampLen += n
                }
                if (ampLen >= ampBuf.size / 2 && recordedMs - lastAmpMs >= 100) {
                    onAmplitude(com.stbot.util.Fmt.pcm16ToFloatRms(ampBuf, ampLen))
                    lastAmpMs = recordedMs
                    ampLen = 0
                }
            }
            encoder.finish()
            releaseProjection()
            onFinished(Result.success(outputFile))
        } catch (t: Throwable) {
            Log.e(TAG, "recording failed", t)
            try {
                encoder?.finish()
            } catch (_: Exception) {
            }
            releaseProjection()
            onFinished(Result.failure(t))
        }
    }

    private fun pollBlock(s: Source): ShortArray? {
        // Blocking wait for the mic (continuous), a medium wait in device-only
        // mode (playback can legitimately be silent), short otherwise.
        val timeout = when {
            s === micSource -> 500L
            micSource == null -> 250L
            else -> 5L
        }
        return s.queue.poll(timeout, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun softClip(v: Float): Short {
        val c = if (v > 1f) 1f else if (v < -1f) -1f else v
        return (c * 32767f).toInt().toShort()
    }

    @SuppressLint("MissingPermission")
    private fun createMicSource(): Source? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) throw IllegalStateException("میکروفون در دسترس نیست")
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, 65536)
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("میکروفون آماده نشد (شاید در اختیار برنامه دیگری است)")
        }
        record.startRecording()
        return Source(record, MIC_GAIN, ArrayBlockingQueue(32), SAMPLE_RATE, 1)
    }

    @SuppressLint("MissingPermission")
    private fun createDeviceSource(): Source? {
        val proj = projection ?: throw IllegalStateException("مجوز ضبط صدای دستگاه داده نشد")
        val config = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        // Some devices (e.g. several Xiaomi builds) refuse mono playback
        // capture; try mono first, then stereo. Both run at 48 kHz so every
        // source shares one sample rate.
        val candidates = listOf(
            Pair(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO),
            Pair(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO),
        )
        var lastError: Exception? = null
        for ((rate, mask) in candidates) {
            val label = if (mask == AudioFormat.CHANNEL_IN_MONO) "48kHz mono" else "48kHz stereo"
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(mask)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) {
                lastError = IllegalStateException("minBufferSize=$minBuf for $label")
                Log.w(TAG, "device capture: $label unusable ($lastError)")
                continue
            }
            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf, CHUNK * mask.countOneBits() * 4 * 2))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                Log.i(TAG, "device capture initialized: $label")
                record.startRecording()
                return Source(record, DEVICE_GAIN, ArrayBlockingQueue(64), rate, mask.countOneBits())
            }
            lastError = IllegalStateException("init failed for $label (state=${record.state})")
            Log.w(TAG, "device capture: $lastError")
            record.release()
        }
        throw IllegalStateException("ضبط صدای دستگاه روی این گوشی راه نیفتاد: ${lastError?.message}")
    }

    private fun releaseProjection() {
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
    }
}
