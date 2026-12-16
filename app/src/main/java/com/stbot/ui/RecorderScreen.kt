package com.stbot.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SettingsInputComponent
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.stbot.media.MediaItem
import com.stbot.record.RecState
import com.stbot.record.RecordMode
import com.stbot.record.RecordingService
import com.stbot.util.Fmt
import java.io.File

@Composable
fun RecorderScreen(
    onOpenItem: (String) -> Unit,
    recentItems: List<MediaItem>,
) {
    val context = LocalContext.current
    var selectedMode by remember { mutableStateOf(RecordMode.MIC) }
    val recState by RecordingService.state.collectAsState()
    val recording = recState as? RecState.Recording
    val error = (recState as? RecState.Error)?.message

    var missingPerms by remember { mutableStateOf(false) }

    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            RecordingService.start(context, selectedMode, result.resultCode, result.data)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            startWithMode(context, selectedMode, projectionLauncher)
        } else {
            missingPerms = true
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("ضبط صدا", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "میکروفون، صدای دستگاه (وبینار و پخش) یا هر دو",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))

        if (error != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) { Text(error, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer) }
            Spacer(Modifier.height(12.dp))
        }
        if (missingPerms) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "دسترسی به میکروفون داده نشد. بدون این اجازه ضبط ممکن نیست.",
                    Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        if (recording == null) {
            ModeCard(
                selected = selectedMode,
                onSelect = {
                    if (Build.VERSION.SDK_INT < 29 && it != RecordMode.MIC) return@ModeCard
                    selectedMode = it
                },
            )
            Spacer(Modifier.height(24.dp))

            Button(
                onClick = {
                    val micGranted = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!micGranted) {
                        val perms = buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        permLauncher.launch(perms.toTypedArray())
                    } else {
                        startWithMode(context, selectedMode, projectionLauncher)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.size(width = 220.dp, height = 64.dp)
            ) {
                Icon(Icons.Filled.FiberManualRecord, null)
                Spacer(Modifier.size(10.dp))
                Text("شروع ضبط", style = MaterialTheme.typography.titleMedium)
            }

            Spacer(Modifier.height(20.dp))
            LimitationsNote()
        } else {
            RecordInProgress(recording)
        }

        if (recentItems.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            Text(
                "آخرین فایل‌ها",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(Modifier.height(8.dp))
            recentItems.take(5).forEach { item ->
                RecentRow(item) { onOpenItem(item.id) }
                Spacer(Modifier.height(6.dp))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun startWithMode(
    context: android.content.Context,
    mode: RecordMode,
    projectionLauncher: androidx.activity.result.ActivityResultLauncher<android.content.Intent>? = null,
) {
    if (mode == RecordMode.MIC) {
        RecordingService.start(context, mode, 0, null)
    } else {
        val mpm = context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        val launcher = projectionLauncher ?: run {
            // Called from the permission callback path: fall back to mic-only
            // is not acceptable; instead record device mode needs projection.
            // This path is only hit when permissions were just granted.
            return
        }
        launcher.launch(mpm.createScreenCaptureIntent())
    }
}

@Composable
private fun ModeCard(selected: RecordMode, onSelect: (RecordMode) -> Unit) {
    val deviceSupported = Build.VERSION.SDK_INT >= 29
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            listOf(
                Triple(RecordMode.MIC, "فقط میکروفون", "صدای محیط و خودتان"),
                Triple(
                    RecordMode.DEVICE,
                    "فقط صدای دستگاه",
                    if (deviceSupported) "وبینار، پخش رسانه و صدای برنامه‌ها"
                    else "نیازمند اندروید ۱۰ به بالا"
                ),
                Triple(
                    RecordMode.BOTH,
                    "میکروفون + صدای دستگاه",
                    if (deviceSupported) "مثلاً برای وبینار + صحبت‌های خودتان"
                    else "نیازمند اندروید ۱۰ به بالا"
                ),
            ).forEach { (mode, title, subtitle) ->
                val enabled = deviceSupported || mode == RecordMode.MIC
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = selected == mode, enabled = enabled, onClick = { onSelect(mode) })
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = selected == mode, enabled = enabled, onClick = { onSelect(mode) })
                    Column(Modifier.padding(start = 4.dp)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordInProgress(rec: RecState.Recording) {
    val context = LocalContext.current
    val liveText by RecordingService.liveText.collectAsState()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(8.dp))
        Text(
            Fmt.duration(recElapsedSafe(rec)),
            style = MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))
        LevelMeter(rec.amplitude)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(
                onClick = { context.startService(android.content.Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_PAUSE)) },
                enabled = !rec.paused
            ) {
                Icon(Icons.Filled.Pause, null)
                Spacer(Modifier.size(6.dp))
                Text("توقف موقت")
            }
            OutlinedButton(
                onClick = { context.startService(android.content.Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_RESUME)) },
                enabled = rec.paused
            ) {
                Icon(Icons.Filled.PlayArrow, null)
                Spacer(Modifier.size(6.dp))
                Text("ادامه")
            }
        }
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = { RecordingService.stop(context) },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.size(width = 220.dp, height = 64.dp)
        ) {
            Icon(Icons.Filled.Stop, null)
            Spacer(Modifier.size(10.dp))
            Text("پایان و ذخیره", style = MaterialTheme.typography.titleMedium)
        }
        if (rec.paused) {
            Spacer(Modifier.height(12.dp))
            Text("متوقف — برای ادامه دکمه «ادامه» را بزنید", color = MaterialTheme.colorScheme.tertiary)
        }
        if (liveText.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Subtitles, null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "متن زنده",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer {
                        Text(
                            liveText,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())
                        )
                    }
                }
            }
        } else {
            val liveStatus by RecordingService.liveStatus.collectAsState()
            if (liveStatus.isNotBlank() && liveStatus != "آماده") {
                Spacer(Modifier.height(8.dp))
                Text(
                    "متن زنده: $liveStatus",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }
}

private fun recElapsedSafe(rec: RecState.Recording): Long = rec.elapsedMs

@Composable
private fun LevelMeter(amplitude: Float) {
    Canvas(Modifier.fillMaxWidth(0.7f).height(48.dp)) {
        val bars = 28
        val w = size.width / (bars * 1.6f)
        for (i in 0 until bars) {
            val h = (4 + amplitude * size.height * (0.25f + 0.75f * (i % 5) / 4f))
            drawRoundRect(
                color = if (i < bars * amplitude) Color(0xFF2E9E83) else Color(0xFFCFE0DA),
                topLeft = androidx.compose.ui.geometry.Offset(size.width - (i + 1) * w * 1.6f, (size.height - h) / 2),
                size = androidx.compose.ui.geometry.Size(w, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w / 2)
            )
        }
    }
}

@Composable
private fun LimitationsNote() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("چند نکته مهم", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "• صدای دستگاه فقط از برنامه‌هایی گرفته می‌شود که اجازه‌اش را داده باشند؛ خیلی از برنامه‌های تماس صوتی (مثل تماس‌های VoIP) صدایشان قابل ضبط نیست.\n" +
                    "• هنگام ضبط صدای دستگاه، اندروید یک پنجره تأیید نمایش می‌دهد (یک‌بار برای هر ضبط).\n" +
                    "• برای تماس‌های تلفنی معمولی، اندروید اجازه ضبط به برنامه‌های عادی نمی‌دهد.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RecentRow(item: MediaItem, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (item.kind == com.stbot.media.MediaKind.VIDEO) Icons.Filled.SettingsInputComponent
                else if (item.source == com.stbot.media.RecordSource.DEVICE || item.source == com.stbot.media.RecordSource.BOTH) Icons.Filled.Speaker
                else Icons.Filled.Mic,
                null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(
                    "${Fmt.date(item.createdAtMs)} • ${Fmt.duration(item.durationMs)} • ${Fmt.bytes(item.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (item.transcript != null) {
                Text(
                    "متن ✓",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
