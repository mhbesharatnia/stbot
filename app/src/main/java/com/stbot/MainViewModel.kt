package com.stbot

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stbot.media.AudioExtractor
import com.stbot.media.ImportExport
import com.stbot.media.MediaItem
import com.stbot.media.MediaLibrary
import com.stbot.record.RecordMode
import com.stbot.stt.ModelManager
import com.stbot.stt.SttEngine
import com.stbot.stt.SttLanguage
import com.stbot.stt.SttProgress
import com.stbot.summarize.AiConfig
import com.stbot.summarize.Summarizer
import com.stbot.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class JobState(
    val running: Boolean = false,
    val phase: String? = null,
    val progress: Float = 0f,
    val partial: String? = null,
    val error: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val library = MediaLibrary(app)
    val models = ModelManager(app)
    val prefs = Prefs(app)
    private val stt = SttEngine(models)

    val items: StateFlow<List<MediaItem>> = library.items
    val packStatuses: StateFlow<Map<String, com.stbot.stt.PackStatus>> = models.statuses

    private val _jobs = MutableStateFlow<Map<String, JobState>>(emptyMap())
    val jobs: StateFlow<Map<String, JobState>> = _jobs.asStateFlow()

    private val runningJobs = mutableMapOf<String, Job>()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { library.refresh() }
    }

    fun refreshLibrary() {
        viewModelScope.launch(Dispatchers.IO) { library.refresh() }
    }

    fun job(itemId: String): JobState = _jobs.value[itemId] ?: JobState()

    private fun setJob(itemId: String, state: JobState) {
        _jobs.value = _jobs.value + (itemId to state)
    }

    fun transcribe(item: MediaItem, lang: SttLanguage?) {
        val id = item.id
        if (job(id).running) return
        runningJobs[id]?.cancel()
        val j = viewModelScope.launch {
            setJob(id, JobState(running = true, phase = "شروع", progress = 0f))
            try {
                val result = stt.transcribe(item, lang) { p: SttProgress ->
                    setJob(id, JobState(running = true, phase = p.phase, progress = p.fraction, partial = p.partialText))
                }
                library.setTranscript(item, result.lang, result.text, result.words)
                setJob(id, JobState(progress = 1f))
            } catch (t: Throwable) {
                setJob(id, JobState(error = t.message ?: "خطای نامشخص در تبدیل به متن"))
            } finally {
                runningJobs.remove(id)
            }
        }
        runningJobs[id] = j
    }

    fun summarize(item: MediaItem) {
        val id = item.id
        val transcript = item.transcript?.text
        if (job(id).running) return
        if (transcript.isNullOrBlank()) {
            setJob(id, JobState(error = "اول متن پیاده‌سازی شده لازم است — دکمه «تبدیل به متن» را بزنید"))
            return
        }
        val config = AiConfig(
            baseUrl = prefs.openAiBaseUrl,
            apiKey = prefs.openAiApiKey,
            model = prefs.openAiModel,
            extraInstructions = prefs.summaryInstructions,
        )
        val j = viewModelScope.launch {
            setJob(id, JobState(running = true, phase = "خلاصه‌سازی", progress = 0.05f))
            try {
                val text = Summarizer.summarize(transcript, config) { p ->
                    setJob(id, JobState(running = true, phase = "خلاصه‌سازی", progress = p))
                }
                library.setSummary(item, text, config.model)
                setJob(id, JobState(progress = 1f))
            } catch (t: Throwable) {
                setJob(id, JobState(error = t.message ?: "خطای خلاصه‌سازی"))
            } finally {
                runningJobs.remove(id)
            }
        }
        runningJobs[id] = j
    }

    fun extractAudio(item: MediaItem) {
        val id = item.id
        if (job(id).running) return
        viewModelScope.launch(Dispatchers.IO) {
            setJob(id, JobState(running = true, phase = "استخراج صدا", progress = 0.02f))
            try {
                val out = library.newFile(
                    library.extractedDir, item.title, "m4a",
                    com.stbot.media.RecordSource.EXTRACT, com.stbot.media.MediaKind.AUDIO
                )
                AudioExtractor.extract(item.file, out) { p ->
                    setJob(id, JobState(running = true, phase = "استخراج صدا", progress = p))
                }
                val dur = library.probeDuration(out)
                library.updateDuration(library.loadItem(out), dur)
                setJob(id, JobState(progress = 1f))
            } catch (t: Throwable) {
                setJob(id, JobState(error = t.message ?: "استخراج صدا ناموفق بود"))
            }
        }
    }

    fun import(uri: Uri, onDone: (Result<MediaItem>) -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = ImportExport.import(getApplication(), uri, library.importsDir) { }
                val dur = library.probeDuration(file)
                library.updateDuration(library.loadItem(file), dur)
                val item = library.find(file.nameWithoutExtension)
                withContext(Dispatchers.Main) { onDone(Result.success(item!!)) }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { onDone(Result.failure(t)) }
            } finally {
                _busy.value = false
            }
        }
    }

    fun delete(item: MediaItem) {
        viewModelScope.launch(Dispatchers.IO) { library.delete(item) }
    }

    fun rename(item: MediaItem, newTitle: String, onDone: (MediaItem?) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val renamed = library.rename(item, newTitle)
            withContext(Dispatchers.Main) { onDone(renamed) }
        }
    }

    fun downloadPack(packId: String, onDone: (Result<Unit>) -> Unit) {
        val pack = models.packById(packId) ?: return
        viewModelScope.launch {
            try {
                models.download(pack)
                onDone(Result.success(Unit))
            } catch (t: Throwable) {
                onDone(Result.failure(t))
            }
        }
    }

    fun mixedReady(): Boolean = models.isMixedDownloaded()

    fun downloadMixed(onDone: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            try {
                models.downloadMixed()
                onDone(Result.success(Unit))
            } catch (t: Throwable) {
                onDone(Result.failure(t))
            }
        }
    }

    fun deletePack(packId: String) {
        models.packById(packId)?.let { models.delete(it) }
    }

    fun defaultLanguage(): SttLanguage? = SttLanguage.byCode(prefs.defaultSttLang)
}
