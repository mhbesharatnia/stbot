package com.stbot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.stbot.MainViewModel
import com.stbot.stt.PackStatus
import com.stbot.stt.SttLanguage
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val packStatuses by vm.packStatuses.collectAsState()
    val scope = rememberCoroutineScope()

    var baseUrl by remember { mutableStateOf(vm.prefs.openAiBaseUrl) }
    var apiKey by remember { mutableStateOf(vm.prefs.openAiApiKey) }
    var model by remember { mutableStateOf(vm.prefs.openAiModel) }
    var instructions by remember { mutableStateOf(vm.prefs.summaryInstructions) }
    var defaultLang by remember { mutableStateOf(vm.defaultLanguage() ?: SttLanguage.PERSIAN) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("تنظیمات", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))

        // ---- STT models ----
        SectionTitle("موتور تشخیص گفتار (آفلاین)")
        Text(
            "موتور tinyasr تلگرام روی خود دستگاه اجرا می‌شود؛ بعد از دانلود، بدون اینترنت کار می‌کند.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        vm.models.packs.forEach { pack ->
            val status = packStatuses[pack.id] ?: PackStatus(pack, PackStatus.STATE_MISSING, 0f)
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(pack.display, fontWeight = FontWeight.Medium)
                            Text(
                                pack.languages.joinToString(" + ") { it.display },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        when {
                            status.downloading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            status.downloaded -> IconButton(onClick = { vm.deletePack(pack.id) }) {
                                Icon(Icons.Filled.Delete, "حذف مدل", tint = MaterialTheme.colorScheme.error)
                            }
                            else -> IconButton(onClick = {
                                vm.downloadPack(pack.id) { }
                            }) {
                                Icon(Icons.Filled.Download, "دانلود مدل")
                            }
                        }
                    }
                    if (status.downloading) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(progress = { status.progress }, modifier = Modifier.fillMaxWidth())
                        Text(
                            "در حال دانلود… ${(status.progress * 100).toInt()}٪",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("زبان پیش‌فرض تبدیل به متن:", Modifier.weight(1f))
            DefaultLangDropdown(selected = defaultLang) { lang ->
                defaultLang = lang
                vm.prefs.defaultSttLang = lang.code
            }
        }

        Spacer(Modifier.height(24.dp))

        // ---- AI config ----
        SectionTitle("خلاصه‌سازی (API سازگار با OpenAI)")
        Text(
            "هر سرویسی که API سازگار با OpenAI دارد (OpenAI، OpenRouter، Groq، سرور محلی و…) را می‌توانید استفاده کنید.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = baseUrl, onValueChange = { baseUrl = it },
            label = { Text("Base URL") },
            placeholder = { Text("https://api.openai.com/v1") },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = apiKey, onValueChange = { apiKey = it },
            label = { Text("کلید API") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = model, onValueChange = { model = it },
            label = { Text("نام مدل") },
            placeholder = { Text("gpt-4o-mini") },
            modifier = Modifier.fillMaxWidth(), singleLine = true
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = instructions, onValueChange = { instructions = it },
            label = { Text("دستورالعمل اضافه خلاصه‌سازی (اختیاری)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2
        )
        Spacer(Modifier.height(10.dp))
        Row {
            Button(onClick = {
                vm.prefs.openAiBaseUrl = baseUrl
                vm.prefs.openAiApiKey = apiKey
                vm.prefs.openAiModel = model
                vm.prefs.summaryInstructions = instructions
            }) { Text("ذخیره تنظیمات") }
            Spacer(Modifier.size(8.dp))
            OutlinedButton(
                enabled = !testing,
                onClick = {
                    testing = true
                    testResult = null
                    scope.launch {
                        try {
                            testResult = com.stbot.summarize.Summarizer.testConnection(
                                com.stbot.summarize.AiConfig(baseUrl.trim(), apiKey.trim(), model.trim())
                            )
                        } catch (t: Throwable) {
                            testResult = t.message
                        } finally {
                            testing = false
                        }
                    }
                }
            ) {
                if (testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Text("تست اتصال")
            }
        }
        testResult?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        }

        Spacer(Modifier.height(24.dp))

        // ---- About ----
        SectionTitle("درباره")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("ST Bot • نسخه ۱٫۰٫۰", fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "ضبط، تبدیل گفتار به متن آفلاین و خلاصه‌سازی.\n\n" +
                        "موتور تشخیص گفتار: tinyasr (Telegram) — zipformer2 روی دستگاه.\n" +
                        "مدل‌ها: dkaraush/tinyasr (GPL-3.0)، VAD: Silero (MIT).\n\n" +
                        "این برنامه تحت مجوز GPL-3.0 منتشر می‌شود؛ کد کامل آن آزاد و در دسترس است.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SectionTitle(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Memory, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(8.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DefaultLangDropdown(selected: SttLanguage, onSelect: (SttLanguage) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text(selected.display) }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        SttLanguage.entries.forEach { lang ->
            DropdownMenuItem(
                text = { Text(lang.display) },
                onClick = {
                    onSelect(lang)
                    open = false
                }
            )
        }
    }
}
