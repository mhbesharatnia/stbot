package com.stbot.stt

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

enum class SttLanguage(val code: String, val display: String, val packId: String) {
    PERSIAN("fa", "فارسی", "fa_en"),
    ENGLISH("en", "انگلیسی", "fa_en"),
    ARABIC("ar", "عربی", "ar"),
    TURKISH("tr", "ترکی استانبولی", "tr_az"),
    AZERI("az", "ترکی آذربایجانی", "tr_az"),
    /**
     * Persian + Arabic in one recording (e.g. religious lectures that mix
     * Quran recitation with Persian speech). tinyasr has no fa+ar pack, so
     * the engine loads the dedicated fa and ar models and transcribes every
     * segment with both, keeping the result with better speech coverage.
     */
    FA_AR_MIXED("fa+ar", "فارسی + عربی (قاطی)", "fa_ar");

    companion object {
        fun byCode(code: String): SttLanguage? = entries.firstOrNull { it.code == code }
    }
}

data class ModelPack(
    val id: String,
    val display: String,
    val languages: List<SttLanguage>,
    val recognizerFile: String, // inside the tinyasr repo models/ dir, gzipped
)

data class PackStatus(val pack: ModelPack, val state: String, val progress: Float) {
    val downloaded: Boolean get() = state == STATE_READY
    val downloading: Boolean get() = state == STATE_DOWNLOADING

    companion object {
        const val STATE_MISSING = "missing"
        const val STATE_DOWNLOADING = "downloading"
        const val STATE_READY = "ready"
    }
}

class ModelManager(private val context: Context) {
    val modelsDir: File = File(context.filesDir, "stt").apply { mkdirs() }

    val packs = listOf(
        ModelPack("fa_en", "فارسی + انگلیسی", listOf(SttLanguage.PERSIAN, SttLanguage.ENGLISH), "en-fa.tzf.gz"),
        ModelPack("fa", "فارسی (مدل اختصاصی، دقیق‌تر)", listOf(SttLanguage.PERSIAN, SttLanguage.FA_AR_MIXED), "fa.tzf.gz"),
        ModelPack("ar", "عربی", listOf(SttLanguage.ARABIC, SttLanguage.FA_AR_MIXED), "ar.tzf.gz"),
        ModelPack("tr_az", "ترکی استانبولی + ترکی آذربایجانی", listOf(SttLanguage.TURKISH, SttLanguage.AZERI), "tr-az.tzf.gz"),
    )

    /** The pseudo pack behind the Persian+Arabic mixed mode: the dedicated fa and ar models. */
    fun mixedPacks(): List<ModelPack> = listOf(
        packById("fa")!!,
        packById("ar")!!,
    )

    fun isMixedDownloaded(): Boolean = mixedPacks().all { isDownloaded(it) }

    suspend fun downloadMixed() {
        mixedPacks().forEach { if (!isDownloaded(it)) download(it) }
    }

    private val _statuses = MutableStateFlow(packs.associate { it.id to PackStatus(it, PackStatus.STATE_MISSING, 0f) })
    val statuses: StateFlow<Map<String, PackStatus>> = _statuses

    private val activeDownloads = mutableSetOf<String>()

    private val baseUrl = "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models/"
    private val mirrorUrl = "https://cdn.jsdelivr.net/gh/dkaraush/tinyasr@main/models/"

    init {
        refreshStatuses()
    }

    fun packById(id: String): ModelPack? = packs.firstOrNull { it.id == id }

    fun recognizerFile(pack: ModelPack): File = File(modelsDir, pack.recognizerFile.removeSuffix(".gz"))
    private fun vadFile(): File = File(modelsDir, "silero_vad.onnx")
    private fun paraFile(): File = File(modelsDir, "tinypar.tpar")

    fun isDownloaded(pack: ModelPack): Boolean = recognizerFile(pack).exists() && vadFile().exists()

    fun refreshStatuses() {
        _statuses.value = packs.associate { p ->
            val cur = _statuses.value[p.id]
            val state = when {
                activeDownloads.contains(p.id) -> PackStatus.STATE_DOWNLOADING
                isDownloaded(p) -> PackStatus.STATE_READY
                else -> PackStatus.STATE_MISSING
            }
            p.id to PackStatus(p, state, cur?.progress ?: 0f)
        }
    }

    /** Downloads the pack's recognizer plus the shared VAD/paragraph models. */
    suspend fun download(pack: ModelPack): Unit = withContext(Dispatchers.IO) {
        if (activeDownloads.contains(pack.id)) return@withContext
        activeDownloads.add(pack.id)
        setProgress(pack, PackStatus.STATE_DOWNLOADING, 0f)
        try {
            val vadNeeded = !vadFile().exists()
            val wanted = buildList {
                add(pack.recognizerFile to 1.0f)
                if (vadNeeded) {
                    add("silero_vad.onnx.gz" to 0.06f)
                    add("tinypar.tpar.gz" to 0.02f)
                }
            }
            var done = 0f
            val totalWeight = wanted.sumOf { it.second.toDouble() }.toFloat()
            for ((file, weight) in wanted) {
                downloadGunzip(file) { p ->
                    setProgress(pack, PackStatus.STATE_DOWNLOADING, ((done + p * weight) / totalWeight).coerceIn(0f, 1f))
                }
                done += weight
            }
            setProgress(pack, PackStatus.STATE_READY, 1f)
        } catch (t: Throwable) {
            // Clean partial recognizer so a retry starts over.
            recognizerFile(pack).delete()
            setProgress(pack, PackStatus.STATE_MISSING, 0f)
            throw t
        } finally {
            activeDownloads.remove(pack.id)
            refreshStatuses()
        }
    }

    fun delete(pack: ModelPack) {
        recognizerFile(pack).delete()
        if (packs.none { it != pack && isDownloaded(it) }) {
            vadFile().delete()
            paraFile().delete()
        }
        refreshStatuses()
    }

    private fun setProgress(pack: ModelPack, state: String, p: Float) {
        _statuses.value = _statuses.value + (pack.id to PackStatus(pack, state, p))
    }

    private fun downloadGunzip(remoteName: String, onProgress: (Float) -> Unit) {
        val localName = remoteName.removeSuffix(".gz")
        val target = File(modelsDir, localName)
        val tmp = File(modelsDir, "$localName.part")
        val sources = listOf(baseUrl + remoteName, mirrorUrl + remoteName)
        var lastException: Exception? = null
        for (src in sources) {
            try {
                downloadOne(src, tmp, onProgress)
                gunzip(tmp, target)
                tmp.delete()
                return
            } catch (e: Exception) {
                lastException = e
                tmp.delete()
                target.delete()
            }
        }
        throw lastException ?: IllegalStateException("دانلود ناموفق بود")
    }

    private fun downloadOne(src: String, tmp: File, onProgress: (Float) -> Unit) {
        val conn = URL(src).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            val size = conn.contentLengthLong
            tmp.outputStream().use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        if (size > 0) onProgress((copied.toFloat() / size).coerceIn(0f, 1f))
                    }
                }
            }
            if (size > 0 && tmp.length() < size) throw java.io.IOException("دانلود ناقص بود")
        } finally {
            conn.disconnect()
        }
    }

    private fun gunzip(gz: File, target: File) {
        GZIPInputStream(gz.inputStream(), 64 * 1024).use { input ->
            target.outputStream().use { out ->
                input.copyTo(out, 64 * 1024)
            }
        }
    }
}
