package com.stbot.media

import android.content.Context
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MediaKind { AUDIO, VIDEO }

enum class RecordSource { MIC, DEVICE, BOTH, IMPORT, EXTRACT }

data class SttWord(val text: String, val start: Double, val end: Double)

data class TranscriptInfo(
    val lang: String,
    val text: String,
    val words: List<SttWord>,
    val createdAtMs: Long,
)

data class SummaryInfo(
    val text: String,
    val model: String,
    val createdAtMs: Long,
)

data class MediaItem(
    val file: File,
    val title: String,
    val kind: MediaKind,
    val createdAtMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val source: RecordSource,
    val transcript: TranscriptInfo?,
    val summary: SummaryInfo?,
) {
    val id: String get() = file.nameWithoutExtension
}

class MediaLibrary(private val context: Context) {
    val recordingsDir = File(context.filesDir, "recordings").apply { mkdirs() }
    val importsDir = File(context.filesDir, "imports").apply { mkdirs() }
    val extractedDir = File(context.filesDir, "extracted").apply { mkdirs() }

    private val _items = MutableStateFlow<List<MediaItem>>(emptyList())
    val items: StateFlow<List<MediaItem>> = _items

    private val listeners = mutableListOf<(MediaItem) -> Unit>()

    /** Notified whenever an item's sidecar changes (transcript/summary written). */
    fun onItemChanged(listener: (MediaItem) -> Unit) {
        listeners.add(listener)
    }

    private fun notifyChange(item: MediaItem) {
        listeners.forEach { it(item) }
    }

    private val mediaExtensions = setOf(
        "m4a", "mp3", "mp4", "wav", "ogg", "oga", "opus", "mka", "flac",
        "aac", "3gp", "amr", "webm", "mkv", "mov", "avi",
    )

    fun refresh() {
        val list = mutableListOf<MediaItem>()
        for (dir in listOf(recordingsDir, importsDir, extractedDir)) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                val n = f.name.lowercase(Locale.US)
                if (n.substringAfterLast('.', "") !in mediaExtensions) continue
                list += loadItem(f)
            }
        }
        _items.value = list.sortedByDescending { it.createdAtMs }
    }

    fun find(id: String): MediaItem? = _items.value.firstOrNull { it.id == id }
        ?: _items.value.firstOrNull { it.file.nameWithoutExtension == id }
        ?: run { refresh(); _items.value.firstOrNull { it.id == id } }

    fun loadItem(f: File): MediaItem {
        val sidecar = sidecarFile(f)
        val meta: JSONObject = if (sidecar.exists()) {
            try {
                JSONObject(sidecar.readText())
            } catch (_: Exception) {
                JSONObject()
            }
        } else JSONObject()

        if (!meta.has("createdAtMs")) {
            meta.put("createdAtMs", f.lastModified())
            meta.put("title", f.nameWithoutExtension)
        }
        val name = f.name.lowercase(Locale.US)
        val kind = if (name.endsWith(".mp4") || name.endsWith(".mkv") || name.endsWith(".webm") ||
            name.endsWith(".avi") || name.endsWith(".3gp") || name.endsWith(".mov") || name.endsWith(".flv")
        ) MediaKind.VIDEO else MediaKind.AUDIO
        var durationMs = meta.optLong("durationMs", 0L)
        if (durationMs <= 0L) {
            durationMs = probeDuration(f)
            meta.put("durationMs", durationMs)
        }
        val source = try {
            RecordSource.valueOf(meta.optString("source", "IMPORT"))
        } catch (_: Exception) {
            RecordSource.IMPORT
        }
        val transcript = meta.optJSONObject("transcript")?.let { t ->
            val words = mutableListOf<SttWord>()
            val arr = t.optJSONArray("words")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val w = arr.getJSONObject(i)
                    words.add(SttWord(w.optString("text"), w.optDouble("start"), w.optDouble("end")))
                }
            }
            TranscriptInfo(t.optString("lang"), t.optString("text"), words, t.optLong("createdAtMs"))
        }
        val summary = meta.optJSONObject("summary")?.let {
            SummaryInfo(it.optString("text"), it.optString("model"), it.optLong("createdAtMs"))
        }
        writeSidecar(f, meta)
        return MediaItem(
            file = f,
            title = meta.optString("title", f.nameWithoutExtension),
            kind = if (meta.has("kind")) try {
                MediaKind.valueOf(meta.getString("kind"))
            } catch (_: Exception) {
                kind
            } else kind,
            createdAtMs = meta.getLong("createdAtMs"),
            durationMs = durationMs,
            sizeBytes = f.length(),
            source = source,
            transcript = transcript,
            summary = summary,
        )
    }

    fun probeDuration(f: File): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.path)
            val d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            d?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }

    /** Creates a new output file name in [dir] and registers initial metadata. */
    fun newFile(dir: File, baseName: String, ext: String, source: RecordSource, kind: MediaKind): File {
        val titleBase = sanitize(baseName).ifBlank {
            if (source == RecordSource.EXTRACT) "صدا" else "ضبط"
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var name = "${stamp}_${titleBase}.$ext"
        var file = File(dir, name)
        var n = 1
        while (file.exists()) {
            name = "${stamp}_${titleBase}_$n.$ext"
            file = File(dir, name)
            n++
        }
        val meta = JSONObject()
            .put("title", titleBase)
            .put("createdAtMs", System.currentTimeMillis())
            .put("source", source.name)
            .put("kind", kind.name)
            .put("durationMs", 0L)
        writeSidecar(file, meta)
        file.createNewFile()
        refresh()
        return file
    }

    fun updateDuration(item: MediaItem, durationMs: Long) {
        mutate(item.file) { it.put("durationMs", durationMs) }
    }

    fun setTranscript(item: MediaItem, lang: String, text: String, words: List<SttWord>) {
        val t = JSONObject()
            .put("lang", lang)
            .put("text", text)
            .put("createdAtMs", System.currentTimeMillis())
            .put("words", JSONArray().apply { words.forEach { put(JSONObject().put("text", it.text).put("start", it.start).put("end", it.end)) } })
        mutate(item.file) { it.put("transcript", t) }
        // Also export a plain .txt next to the media file for easy access.
        try {
            File(item.file.parentFile, item.file.nameWithoutExtension + ".txt").writeText(text)
        } catch (_: Exception) {
        }
    }

    fun setSummary(item: MediaItem, text: String, model: String) {
        val s = JSONObject()
            .put("text", text)
            .put("model", model)
            .put("createdAtMs", System.currentTimeMillis())
        mutate(item.file) { it.put("summary", s) }
    }

    fun rename(item: MediaItem, newTitle: String): MediaItem? {
        val clean = sanitize(newTitle).ifBlank { return null }
        val dir = item.file.parentFile ?: return null
        val newFile = File(dir, "$clean.${item.file.extension}")
        if (newFile == item.file || newFile.exists()) return null
        if (!item.file.renameTo(newFile)) return null
        val oldSidecar = sidecarFile(item.file)
        if (oldSidecar.exists()) oldSidecar.renameTo(sidecarFile(newFile))
        val oldTxt = File(dir, item.file.nameWithoutExtension + ".txt")
        if (oldTxt.exists()) oldTxt.renameTo(File(dir, "$clean.txt"))
        mutate(newFile) { it.put("title", clean) }
        refresh()
        return find(newFile.nameWithoutExtension)
    }

    fun delete(item: MediaItem): Boolean {
        val sidecar = sidecarFile(item.file)
        val txt = File(item.file.parentFile, item.file.nameWithoutExtension + ".txt")
        var ok = item.file.delete()
        if (sidecar.exists()) sidecar.delete()
        if (txt.exists()) txt.delete()
        refresh()
        return ok
    }

    private fun mutate(file: File, block: (JSONObject) -> JSONObject) {
        val meta = readMeta(file)
        writeSidecar(file, block(meta))
        refresh()
        notifyChange(loadItem(file))
    }

    private fun readMeta(file: File): JSONObject = try {
        val s = sidecarFile(file)
        if (s.exists()) JSONObject(s.readText()) else JSONObject()
    } catch (_: Exception) {
        JSONObject()
    }

    private fun writeSidecar(file: File, meta: JSONObject) {
        try {
            sidecarFile(file).writeText(meta.toString())
        } catch (_: Exception) {
        }
    }

    private fun sidecarFile(f: File) = File(f.parentFile, f.name + ".json")

    private fun titleFromFile(name: String): String {
        // Strip the "yyyyMMdd_HHmmss_" prefix used for generated names.
        return if (name.length > 20 && name.get(8) == '_' && name.subSequence(0, 8).all { it.isDigit() })
            name.substring(17).removeSuffix(".${fext(name)}")
        else name.removeSuffix(".${fext(name)}")
    }

    private fun fext(name: String): String = name.substringAfterLast('.', "")

    private fun sanitize(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim().take(60)
}
