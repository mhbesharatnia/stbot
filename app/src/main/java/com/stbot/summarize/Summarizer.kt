package com.stbot.summarize

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class SummarizeException(message: String) : Exception(message)

data class AiConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val extraInstructions: String = "",
)

/**
 * Minimal client for any OpenAI-compatible chat-completions endpoint
 * (api.openai.com, OpenRouter, local LLM servers, ...). Long transcripts are
 * summarized map-reduce style.
 */
object Summarizer {

    private const val SYSTEM_PROMPT = """تو یک دستیار خلاصه‌سازی حرفه‌ای هستی. متن ارائه‌شده پیاده‌سازیِ یک فایل صوتی/ویدئویی است.
خروجی را دقیقاً به همان زبانی بنویس که متن اصلی به آن است (فارسی، انگلیسی، عربی، ترکی و ...).
ساختار پاسخ:
## خلاصه
(۲ تا ۴ پاراگراف روایت کلی)
## نکات کلیدی
(فهرست گلوله‌ای مهم‌ترین مطالب)
## اقدام‌ها و تصمیم‌ها
(اگر کاری، تصمیم یا موعدی مطرح شده؛ در غیر این صورت این بخش را حذف کن)
فقط بر اساس متن عمل کن؛ اطلاعات جدید اضافه نکن."""

    /** Quick connectivity + credentials check. Returns a short success message. */
    suspend fun testConnection(config: AiConfig): String = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) throw SummarizeException("کلید API تنظیم نشده است")
        val body = JSONObject()
            .put("model", config.model)
            .put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", "پینگ")
            ))
            .put("max_tokens", 8)
        val text = post(config, body.toString())
        "اتصال برقرار است ✓ (مدل: ${config.model})"
    }

    suspend fun summarize(
        transcript: String,
        config: AiConfig,
        onProgress: (Float) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) throw SummarizeException("کلید API تنظیم نشده است")
        val text = transcript.trim()
        if (text.isEmpty()) throw SummarizeException("متنی برای خلاصه‌سازی وجود ندارد")

        if (text.length <= CHUNK_CHARS) {
            onProgress(0.4f)
            val result = requestSummary(text, config)
            onProgress(1f)
            return@withContext result
        }

        // Map-reduce: summarize each chunk, then combine.
        val chunks = splitChunks(text, CHUNK_CHARS)
        val partials = mutableListOf<String>()
        chunks.forEachIndexed { i, chunk ->
            onProgress(i.toFloat() / chunks.size * 0.8f)
            partials += requestSummary(
                "بخش ${i + 1} از ${chunks.size} از یک متن بلند:\n\n$chunk",
                config,
                mapReduce = true
            )
        }
        onProgress(0.9f)
        val combined = partials.joinToString("\n\n")
        val final = if (combined.length <= CHUNK_CHARS) {
            requestSummary(
                "خلاصه‌های بخش‌های مختلف یک متن بلند:\n\n$combined",
                config
            )
        } else combined
        onProgress(1f)
        final
    }

    private fun requestSummary(text: String, config: AiConfig, mapReduce: Boolean = false): String {
        val system = buildString {
            append(SYSTEM_PROMPT)
            if (config.extraInstructions.isNotBlank()) {
                append("\n\nدستورالعمل‌های اضافه کاربر:\n")
                append(config.extraInstructions)
            }
        }
        val user = if (mapReduce)
            "این بخش را فشرده و دقیق خلاصه کن (خودت ساختار بندی نکن، فقط نکات):"
        else
            "متن زیر را طبق ساختار خواسته‌شده خلاصه کن:"
        val body = JSONObject()
            .put("model", config.model)
            .put("temperature", 0.3)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", "$user\n\n$text"))
            )
        return post(config, body.toString())
    }

    private fun post(config: AiConfig, jsonBody: String): String {
        val url = config.baseUrl.trim().trimEnd('/') + "/chat/completions"
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 180_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw SummarizeException(friendlyError(code, response))
            val parsed = JSONObject(response)
            val choices = parsed.optJSONArray("choices")
                ?: throw SummarizeException("پاسخ سرور ساختار معتبر ندارد")
            val content = choices.optJSONObject(0)?.optJSONObject("message")?.optString("content")
            ?: throw SummarizeException("پاسخ مدل خالی بود")
            return content.trim()
        } catch (e: SummarizeException) {
            throw e
        } catch (e: Exception) {
            throw SummarizeException("اتصال به سرور ناموفق بود: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun friendlyError(code: Int, body: String): String {
        val detail = try {
            JSONObject(body).optJSONObject("error")?.optString("message")?.take(300)
        } catch (_: Exception) {
            null
        } ?: body.take(200)
        return when (code) {
            401 -> "کلید API نامعتبر است (۴۰۱)"
            403 -> "دسترسی به این مدل مجاز نیست (۴۰۳)"
            404 -> "آدرس یا مدل پیدا نشد (۴۰۴) — Base URL را بررسی کنید"
            429 -> "محدودیت تعداد درخواست‌ها (۴۲۹) — کمی بعد دوباره امتحان کنید"
            in 500..599 -> "خطای سرور مدل ($code)"
            else -> "خطای $code"
        } + (if (detail.isNullOrBlank()) "" else "\n$detail")
    }

    private fun splitChunks(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + maxChars, text.length)
            if (end < text.length) {
                // Try to cut at a sentence/paragraph boundary.
                val window = text.substring(start, end)
                val cut = maxOf(
                    window.lastIndexOf("\n\n"),
                    window.lastIndexOf(". "),
                    window.lastIndexOf("۔"),
                    window.lastIndexOf("؟ "),
                    window.lastIndexOf("! ")
                )
                if (cut > maxChars / 2) end = start + cut + 1
            }
            chunks += text.substring(start, end).trim()
            start = end
        }
        return chunks.filter { it.isNotBlank() }
    }

    private const val CHUNK_CHARS = 12000
}
