// SPDX-License-Identifier: GPL-2.0-or-later
// A small preview player for files and links, with its own subtitle line.
package com.krish.subextractor

import com.krish.subextractor.ui.components.FilledTonalButton
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.krish.subextractor.core.Cue
import com.krish.subextractor.model.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

class Playing(val url: String, val headers: Map<String, String>, val cues: List<Cue>)

object Player {
    val state = MutableStateFlow<Playing?>(null)

    fun open(url: String, headers: Map<String, String>, cues: List<Cue>?) {
        state.value = Playing(url, headers, cues.orEmpty())
    }

    fun close() {
        state.value = null
    }
}

@Composable
fun PlayerDialog() {
    val playing by Player.state.collectAsState()
    val current = playing ?: return
    FullPage("Player", onClose = Player::close) {
        key(current) {
            var view by remember { mutableStateOf<VideoView?>(null) }
            var position by remember { mutableStateOf(0) }
            var length by remember { mutableStateOf(0) }
            var failed by remember { mutableStateOf(false) }
            var paused by remember { mutableStateOf(false) }
            LaunchedEffect(view) {
                while (true) {
                    view?.let {
                        position = it.currentPosition
                        length = it.duration.coerceAtLeast(0)
                    }
                    delay(150)
                }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                AndroidView(
                    factory = { context ->
                        VideoView(context).apply {
                            setOnErrorListener { _, _, _ ->
                                failed = true
                                true
                            }
                            setVideoURI(Uri.parse(current.url), current.headers)
                            start()
                            view = this
                        }
                    },
                    onRelease = { it.stopPlayback() },
                    modifier = Modifier.fillMaxWidth(),
                )
                current.cues.lastOrNull { it.startMs <= position && position < it.endMs }?.let {
                    Text(
                        it.text, color = Color.White, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(8.dp).background(Color(0x99000000)).padding(horizontal = 6.dp),
                    )
                }
            }
            if (failed) Text("This phone cannot play this video.", color = MaterialTheme.colorScheme.error)
            Slider(
                value = if (length > 0) position.toFloat() / length else 0f,
                onValueChange = {
                    position = (it * length).toInt()
                    view?.seekTo(position)
                },
                enabled = length > 0,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = {
                    paused = !paused
                    if (paused) view?.pause() else view?.start()
                }) { Text(if (paused) "Play" else "Pause") }
                Text("${formatDuration(position.toLong())} / ${formatDuration(length.toLong())}")
            }
        }
    }
}
