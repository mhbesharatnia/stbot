package com.stbot.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.stbot.MainViewModel
import com.stbot.media.ImportExport
import com.stbot.media.MediaKind
import com.stbot.stt.PackStatus
import com.stbot.stt.SttLanguage
import com.stbot.util.Fmt
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemScreen(vm: MainViewModel, itemId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val items by vm.items.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val packStatuses by vm.packStatuses.collectAsState()
    val clipboard = LocalClipboardManager.current

    val item = remember(items, itemId) { items.firstOrNull { it.id == itemId } }
    val job = jobs[itemId] ?: com.stbot.JobState()

    var showLangDialog by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(itemId) { if (items.isEmpty()) vm.refreshLibrary() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(item?.title ?: "فایل", maxLines = 1)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "بازگشت")
                    }
                },
                actions = {
                    IconButton(onClick = { showRename = true }) { Icon(Icons.Filled.Edit, "تغییر نام") }
                    IconButton(onClick = { showDelete = true }) { Icon(Icons.Filled.Delete, "حذف") }
                }
            )
        }
    ) { padding ->
        if (item == null) {
            Column(
                Modifier.fillMaxSize().padding(padding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) { Text("این فایل پیدا نشد (شاید حذف شده باشد)") }
            return@Scaffold
        }

        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            AudioPlayerCard(item.file, item.durationMs)

            Text(
                buildString {
                    append(Fmt.date(item.createdAtMs))
                    append(" • ")
                    append(Fmt.bytes(item.sizeBytes))
                    if (item.durationMs > 0) {
                        append(" • ")
                        append(Fmt.duration(item.durationMs))
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp)
            )

            if (toast != null) {
                Text(toast!!, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(vertical = 4.dp))
            }

            Spacer(Modifier.height(8.dp))

            // Actions
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showLangDialog = true }, enabled = !job.running) {
                    Icon(Icons.Filled.Subtitles, null)
                    Spacer(Modifier.size(6.dp))
                    Text("تبدیل به متن")
                }
                if (item.kind == MediaKind.VIDEO) {
                    OutlinedButton(onClick = { vm.extractAudio(item) }, enabled = !job.running) {
                        Icon(Icons.Filled.GraphicEq, null)
                        Spacer(Modifier.size(6.dp))
                        Text("ویدئو → صدا")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val text = item.transcript?.text ?: item.summary?.text
                        if (text != null) {
                            clipboard.setText(AnnotatedString(text))
                            toast = "در حافظه موقت کپی شد"
                        }
                    },
                    enabled = item.transcript != null || item.summary != null
                ) {
                    Icon(Icons.Filled.ContentCopy, null)
                    Spacer(Modifier.size(6.dp))
                    Text("کپی متن")
                }
                OutlinedButton(
                    onClick = {
                        val mime = if (item.kind == MediaKind.VIDEO) "video/*" else "audio/*"
                        try {
                            context.startActivity(
                                Intent.createChooser(
                                    ImportExport.shareIntent(context, item.file, mime),
                                    "اشتراک‌گذاری فایل"
                                )
                            )
                        } catch (t: Throwable) {
                            toast = "اشتراک‌گذاری ممکن نشد"
                        }
                    }
                ) {
                    Icon(Icons.Filled.Share, null)
                    Spacer(Modifier.size(6.dp))
                    Text("اشتراک")
                }
                OutlinedButton(
                    onClick = {
                        val mime = if (item.kind == MediaKind.VIDEO) "video/mp4" else "audio/mp4"
                        val uri = ImportExport.exportToDownloads(context, item.file, mime)
                        toast = if (uri != null) "در Music/STBot ذخیره شد" else "ذخیره ممکن نشد"
                    }
                ) {
                    Icon(Icons.Filled.Save, null)
                    Spacer(Modifier.size(6.dp))
                    Text("ذخیره")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val md = ImportExport.buildMarkdown(
                            title = item.title,
                            dateStr = Fmt.date(item.createdAtMs),
                            durationStr = if (item.durationMs > 0) Fmt.duration(item.durationMs) else "",
                            langDisplay = item.transcript?.let {
                                SttLanguage.byCode(it.lang)?.display ?: it.lang
                            },
                            transcript = item.transcript?.text,
                            summary = item.summary?.text,
                            summaryModel = item.summary?.model,
                        )
                        val uri = ImportExport.writeTextToDownloads(
                            context, "${item.title}.md", md
                        )
                        toast = if (uri != null) "فایل Markdown در Downloads/STBot ذخیره شد" else "ذخیره ممکن نشد"
                    },
                    enabled = item.transcript != null || item.summary != null
                ) {
                    Icon(Icons.Filled.Description, null)
                    Spacer(Modifier.size(6.dp))
                    Text("ذخیره Markdown")
                }
            }

            if (job.running) {
                Spacer(Modifier.height(16.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(10.dp))
                            Text(job.phase ?: "در حال انجام…", fontWeight = FontWeight.Medium)
                            Spacer(Modifier.weight(1f))
                            Text("${(job.progress * 100).toInt()}٪")
                        }
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { job.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        job.partial?.let { partial ->
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "متن تا اینجا",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            SelectionContainer {
                                Text(
                                    partial,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier
                                        .heightIn(max = 260.dp)
                                        .verticalScroll(rememberScrollState())
                                )
                            }
                        }
                    }
                }
            }
            job.error?.let {
                Spacer(Modifier.height(10.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }

            // Transcript
            item.transcript?.let { t ->
                Spacer(Modifier.height(20.dp))
                Text("متن پیاده‌شده", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "زبان: ${SttLanguage.byCode(t.lang)?.display ?: t.lang} • ${Fmt.date(t.createdAtMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Card(Modifier.fillMaxWidth()) {
                    SelectionContainer {
                        Text(
                            t.text,
                            Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Default
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.summarize(item) }, enabled = !job.running) {
                        Icon(Icons.Filled.SmartToy, null)
                        Spacer(Modifier.size(6.dp))
                        Text("خلاصه‌سازی با AI")
                    }
                }
            }

            // Summary
            item.summary?.let { s ->
                Spacer(Modifier.height(20.dp))
                Text("خلاصه", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "مدل: ${s.model} • ${Fmt.date(s.createdAtMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SelectionContainer {
                        Text(s.text, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = {
                    val uri = ImportExport.writeTextToDownloads(context, "${item.title} (خلاصه).txt", s.text)
                    toast = if (uri != null) "در Downloads/STBot ذخیره شد" else "ذخیره ممکن نشد"
                }) {
                    Icon(Icons.Filled.Save, null)
                    Spacer(Modifier.size(6.dp))
                    Text("ذخیره خلاصه")
                }
            }

            Spacer(Modifier.height(40.dp))
        }
    }

    if (showLangDialog) {
        LanguagePickerDialog(
            packStatuses = packStatuses,
            mixedReady = vm.mixedReady(),
            defaultLang = vm.defaultLanguage(),
            onDismiss = { showLangDialog = false },
            onPick = { lang ->
                showLangDialog = false
                val currentItem = item!!
                if (lang == SttLanguage.FA_AR_MIXED) {
                    if (!vm.mixedReady()) {
                        toast = "دانلود مدل‌های فارسی و عربی…"
                        vm.downloadMixed { result ->
                            result.onSuccess {
                                toast = "مدل‌ها آماده شد؛ تبدیل شروع می‌شود"
                                vm.library.find(itemId)?.let { vm.transcribe(it, lang) }
                            }.onFailure {
                                toast = "دانلود مدل ناموفق بود: ${it.message}"
                            }
                        }
                    } else {
                        vm.transcribe(currentItem, lang)
                    }
                } else {
                    val packStatus = packStatuses[lang.packId]
                    if (packStatus != null && !packStatus.downloaded && !packStatus.downloading) {
                        vm.downloadPack(lang.packId) { result ->
                            result.onSuccess {
                                toast = "مدل دانلود شد؛ تبدیل شروع می‌شود"
                                vm.library.find(itemId)?.let { vm.transcribe(it, lang) }
                            }.onFailure {
                                toast = "دانلود مدل ناموفق بود: ${it.message}"
                            }
                        }
                    } else if (packStatus?.downloading == true) {
                        toast = "مدل در حال دانلود است…"
                    } else {
                        vm.transcribe(currentItem, lang)
                    }
                }
            }
        )
    }

    if (showRename) {
        var name by remember { mutableStateOf(item?.title ?: "") }
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("تغییر نام") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    showRename = false
                    vm.rename(item!!, name.trim()) { toast = "نام تغییر کرد" }
                }) { Text("ذخیره") }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text("انصراف") } }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("حذف فایل؟") },
            text = { Text("«${item?.title}» برای همیشه حذف می‌شود (شامل متن و خلاصه).") },
            confirmButton = {
                TextButton(onClick = {
                    showDelete = false
                    vm.delete(item!!)
                    onBack()
                }) { Text("حذف", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text("انصراف") } }
        )
    }
}

@Composable
fun LanguagePickerDialog(
    packStatuses: Map<String, PackStatus>,
    mixedReady: Boolean,
    defaultLang: SttLanguage?,
    onDismiss: () -> Unit,
    onPick: (SttLanguage) -> Unit,
) {
    var picked by remember { mutableStateOf(defaultLang ?: SttLanguage.PERSIAN) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("زبان گفتار را انتخاب کن") },
        text = {
            Column {
                SttLanguage.entries.forEach { lang ->
                    val needsDownload = when (lang) {
                        SttLanguage.FA_AR_MIXED -> !mixedReady
                        else -> packStatuses[lang.packId]?.let { !it.downloaded } ?: true
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = picked == lang, onClick = { picked = lang })
                        Column(Modifier.padding(start = 4.dp)) {
                            Text(lang.display, fontWeight = FontWeight.Medium)
                            if (needsDownload) {
                                Text(
                                    if (lang == SttLanguage.FA_AR_MIXED) "نیاز به دانلود دو مدل (~۶۵ مگابایت)"
                                    else "نیاز به دانلود مدل (~۳۰ مگابایت)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(picked) }) { Text("شروع") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("انصراف") } }
    )
}
