package com.stbot.media

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream

object ImportExport {

    /** Copies a SAF-picked file into the library. Returns the created file. */
    fun import(context: Context, uri: Uri, targetDir: File, onProgress: (Float) -> Unit = {}): File {
        val resolver = context.contentResolver
        var name = "file"
        var ext = "bin"
        resolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                for (col in c.columnNames) {
                    when (col.lowercase()) {
                        "_display_name" -> name = c.getString(c.getColumnIndexOrThrow(col)) ?: name
                    }
                }
            }
        }
        name = name.substringAfterLast('/').ifBlank { "file" }
        ext = name.substringAfterLast('.', "bin").lowercase()
        val size = try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        } catch (_: Exception) {
            0L
        }
        val target = File(targetDir, "${System.currentTimeMillis()}_${sanitize(name)}")
        target.parentFile?.mkdirs()
        resolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { out ->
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
        } ?: throw IllegalArgumentException("فایل قابل خواندن نیست")
        return target
    }

    /** Saves a library file into the public Downloads (or Music) collection. */
    fun exportToDownloads(context: Context, file: File, mimeType: String): Uri? {
        val displayName = file.name
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/STBot")
            }
            val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = context.contentResolver.insert(collection, values) ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            return uri
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val target = File(dir, displayName)
            try {
                dir.mkdirs()
                file.copyTo(target, overwrite = true)
                @Suppress("DEPRECATION")
                MediaScannerConnectionScan(context, target)
                return Uri.fromFile(target)
            } catch (_: Exception) {
                return null
            }
        }
    }

    private fun MediaScannerConnectionScan(context: Context, file: File) {
        try {
            val conn = Class.forName("android.media.MediaScannerConnection")
            val method = conn.getMethod("scanFile", Context::class.java, String::class.java, String::class.java, Any::class.java)
            method.invoke(null, context, file.path, null, null)
        } catch (_: Exception) {
        }
    }

    fun shareIntent(context: Context, file: File, mimeType: String): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildMarkdown(
        title: String,
        dateStr: String,
        durationStr: String,
        langDisplay: String?,
        transcript: String?,
        summary: String?,
        summaryModel: String?,
    ): String = buildString {
        append("# ").appendLine(title)
        appendLine()
        append("**تاریخ:** ").append(dateStr)
        if (durationStr.isNotBlank()) {
            append(" | **مدت:** ").append(durationStr)
        }
        appendLine()
        if (!langDisplay.isNullOrBlank()) {
            append("**زبان گفتار:** ").append(langDisplay).appendLine()
        }
        appendLine()
        if (!transcript.isNullOrBlank()) {
            appendLine("## پیاده‌سازی متن")
            appendLine()
            appendLine(transcript)
            appendLine()
        }
        if (!summary.isNullOrBlank()) {
            appendLine("## خلاصه")
            appendLine()
            if (!summaryModel.isNullOrBlank()) {
                append("_مدل: ").append(summaryModel).appendLine("_")
                appendLine()
            }
            appendLine(summary)
            appendLine()
        }
    }

    fun writeTextToDownloads(context: Context, name: String, text: String): Uri? {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/STBot")
            }
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = context.contentResolver.insert(collection, values) ?: return null
            context.contentResolver.openOutputStream(uri)?.use { out: OutputStream ->
                out.write(text.toByteArray(Charsets.UTF_8))
            }
            return uri
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val target = File(dir, name)
            try {
                dir.mkdirs()
                target.writeText(text)
                return Uri.fromFile(target)
            } catch (_: Exception) {
                return null
            }
        }
    }

    private fun sanitize(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").take(80)
}
