package com.stbot.ui

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.stbot.util.Fmt
import kotlinx.coroutines.delay
import java.io.File

/** Simple inline audio player card for one media file. */
@Composable
fun AudioPlayerCard(file: File, durationMs: Long, modifier: Modifier = Modifier) {
    var prepared by remember(file) { mutableStateOf(false) }
    var playing by remember(file) { mutableStateOf(false) }
    var posMs by remember(file) { mutableLongStateOf(0L) }
    var durMs by remember(file) { mutableLongStateOf(durationMs) }
    var error by remember(file) { mutableStateOf<String?>(null) }

    val player = remember(file.path) {
        try {
            MediaPlayer().apply {
                setDataSource(file.path)
                setOnPreparedListener {
                    prepared = true
                    durMs = it.duration.toLong().coerceAtLeast(0)
                }
                setOnCompletionListener { playing = false; posMs = 0 }
                setOnErrorListener { _, what, extra ->
                    error = "پخش ناموفق بود ($what/$extra)"
                    true
                }
                prepareAsync()
            }
        } catch (t: Throwable) {
            error = "این فایل روی دستگاه پخش نمی‌شود"
            null
        }
    }

    DisposableEffect(file.path) {
        onDispose { player?.release() }
    }

    LaunchedEffect(playing, prepared) {
        while (playing && prepared) {
            player?.let { posMs = it.currentPosition.toLong() }
            delay(200)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
            } ?: Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                IconButton(
                    enabled = prepared,
                    onClick = {
                        player?.let {
                            if (playing) {
                                it.pause()
                                playing = false
                            } else {
                                it.start()
                                playing = true
                            }
                        }
                    }
                ) {
                    Icon(
                        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playing) "توقف" else "پخش",
                        modifier = Modifier.size(32.dp)
                    )
                }
                Column(Modifier.padding(start = 4.dp)) {
                    Slider(
                        value = if (durMs > 0) posMs.toFloat() / durMs else 0f,
                        onValueChange = { f ->
                            player?.seekTo((f * durMs).toInt())
                            posMs = (f * durMs).toLong()
                        },
                        enabled = prepared
                    )
                    Text(
                        "${Fmt.duration(posMs)} / ${Fmt.duration(durMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
