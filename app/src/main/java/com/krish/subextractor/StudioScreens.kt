// SPDX-License-Identifier: GPL-2.0-or-later
// Screens opened by the studio tools: track table, subtitle studio, style editor, delay preview, comparison.
package com.krish.subextractor

import com.krish.subextractor.ui.components.OutlinedButton
import com.krish.subextractor.ui.components.Button
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.krish.subextractor.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

private fun write(context: Context, target: Uri, text: String) = toast(
    context,
    runCatching {
        context.contentResolver.openOutputStream(target, "wt")!!.use { it.write(text.toByteArray()) }
        "Saved"
    }.getOrDefault("Could not save"),
)

private fun hidden(id: String) = TOOLS.first { it.id == id }

/** Runs a follow-up job and shows its progress on the tools page. */
private fun follow(context: Context, id: String, values: Map<String, String>, files: Map<String, List<Uri>>) {
    if (ToolJobs.state.value.running != null) {
        toast(context, "Another tool is running")
        return
    }
    ToolJobs.openTool(id)
    ToolJobs.start(context, hidden(id), values, files)
}

@Composable
private fun Chips(options: List<String>, selected: String?, onPick: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { FilterChip(selected = it == selected, onClick = { onPick(it) }, label = { Text(it) }) }
    }
}

// ---- track table ----

class TableData(val files: List<Uri>, val perFile: List<List<TrackRow>>)

object TrackTable {
    val state = MutableStateFlow<TableData?>(null)

    fun open(files: List<Uri>, perFile: List<List<TrackRow>>) {
        state.value = TableData(files, perFile)
    }
}

@Composable
private fun ColumnScope.TrackTablePage(data: TableData) {
    val context = LocalContext.current
    // One row for each track position found in any of the files.
    var rows by remember {
        mutableStateOf(
            data.perFile.flatten().distinctBy { it.type to it.position }
                .sortedWith(compareBy({ listOf("video", "audio", "subtitles").indexOf(it.type) }, { it.position })),
        )
    }
    fun change(index: Int, row: TrackRow) {
        rows = rows.mapIndexed { i, old -> if (i == index) row else old }
    }
    Text("${data.files.size} files. A change applies to that track in every file.")
    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(rows) { i, row ->
            val present = data.perFile.count { file -> file.any { it.type == row.type && it.position == row.position } }
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(12.dp)) {
                    Text("${row.type} ${row.position + 1} · ${row.codec} · in $present", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(row.language, { change(i, row.copy(language = it)) }, label = { Text("Lang") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(row.name, { change(i, row.copy(name = it)) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(2f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(row.keep, { change(i, row.copy(keep = !row.keep)) }, label = { Text("Keep") }, enabled = row.type != "video")
                        FilterChip(row.isDefault, { change(i, row.copy(isDefault = !row.isDefault)) }, label = { Text("Default") })
                        FilterChip(row.forced, { change(i, row.copy(forced = !row.forced)) }, label = { Text("Forced") })
                    }
                }
            }
        }
    }
    Button(
        onClick = {
            follow(context, "tableapply", mapOf("plan" to planToJson(rows)), mapOf("files" to data.files))
            TrackTable.state.value = null
        },
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) { Text("Apply to all files") }
}

// ---- subtitle studio ----

class StudioData(val name: String, val video: Uri?, val cues: List<Cue>, val sound: FloatArray)

object Studio {
    val state = MutableStateFlow<StudioData?>(null)

    fun open(name: String, video: Uri?, cues: List<Cue>, sound: FloatArray) {
        state.value = StudioData(name, video, cues, sound)
    }
}

private fun checkSpelling(context: Context, text: String, done: (String) -> Unit) {
    val manager = context.getSystemService(TextServicesManager::class.java)
    var session: SpellCheckerSession? = null
    val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
        override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {}

        override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
            val notes = ArrayList<String>()
            results?.forEach { sentence ->
                for (i in 0 until sentence.suggestionsCount) {
                    val info = sentence.getSuggestionsInfoAt(i)
                    if (info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO == 0) continue
                    val from = sentence.getOffsetAt(i)
                    val word = text.substring(from, minOf(text.length, from + sentence.getLengthAt(i)))
                    val better = (0 until minOf(3, info.suggestionsCount)).map { info.getSuggestionAt(it) }
                    notes.add("$word → ${better.joinToString()}")
                }
            }
            done(if (notes.isEmpty()) "No spelling problems found." else notes.joinToString("\n"))
            session?.close()
        }
    }
    session = manager.newSpellCheckerSession(null, null, listener, true)
    if (session == null) done("Turn on spell checking in your phone's keyboard settings.")
    else session?.getSentenceSuggestions(arrayOf(TextInfo(text)), 3)
}

@Composable
private fun ColumnScope.StudioPage(data: StudioData) {
    val context = LocalContext.current
    var cues by remember { mutableStateOf(data.cues) }
    var selected by remember { mutableStateOf(0) }
    var start by remember { mutableStateOf(0L) }
    var span by remember { mutableStateOf(10_000L) }
    var spelling by remember { mutableStateOf("") }
    var points by remember { mutableStateOf(listOf<Pair<Int, Long>>()) }
    var playhead by remember { mutableStateOf(0L) }
    var playUntil by remember { mutableStateOf(0L) }
    val list = rememberLazyListState()
    val player = remember {
        data.video?.let { uri -> runCatching { MediaPlayer().apply { setDataSource(context, uri); prepare() } }.getOrNull() }
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    LaunchedEffect(playUntil) {
        while (player != null && player.isPlaying) {
            playhead = player.currentPosition.toLong()
            if (playhead >= playUntil) player.pause()
            delay(50)
        }
    }
    fun select(i: Int) {
        selected = i.coerceIn(0, (cues.size - 1).coerceAtLeast(0))
        spelling = ""
        cues.getOrNull(selected)?.let { if (it.startMs < start || it.endMs > start + span) start = (it.startMs - span / 5).coerceAtLeast(0) }
    }
    val current = cues.getOrNull(selected)
    val length = maxOf(data.sound.size * 10L, cues.maxOfOrNull { it.endMs } ?: 0L, span)
    val loudest = remember { data.sound.maxOrNull()?.takeIf { it > 0f } ?: 1f }
    val accent = MaterialTheme.colorScheme.primary
    val wave = MaterialTheme.colorScheme.onSurfaceVariant
    val latest = rememberUpdatedState(cues)

    Canvas(
        Modifier.fillMaxWidth().height(120.dp).clipToBounds().background(MaterialTheme.colorScheme.surfaceContainer)
            .pointerInput(span) {
                detectTapGestures { at ->
                    val time = start + (at.x / size.width * span).toLong()
                    playhead = time
                    val hit = latest.value.indexOfFirst { time in it.startMs..it.endMs }
                    if (hit >= 0) selected = hit
                }
            }
            .pointerInput(span, selected) {
                // 0 moves the whole line, -1 its start, 1 its end, 2 scrolls the wave.
                var part = 2
                var carried = 0f
                detectDragGestures(
                    onDragStart = { at ->
                        val cue = latest.value.getOrNull(selected)
                        val edge = 24.dp.toPx()
                        carried = 0f
                        part = if (cue == null) 2 else {
                            val from = (cue.startMs - start).toFloat() / span * size.width
                            val to = (cue.endMs - start).toFloat() / span * size.width
                            when {
                                kotlin.math.abs(at.x - from) < edge -> -1
                                kotlin.math.abs(at.x - to) < edge -> 1
                                at.x in from..to -> 0
                                else -> 2
                            }
                        }
                    },
                ) { change, amount ->
                    change.consume()
                    carried += amount.x * span / size.width
                    val moved = carried.toLong()
                    carried -= moved
                    if (part == 2) {
                        start = (start - moved).coerceIn(0, length)
                    } else {
                        cues = cues.mapIndexed { i, cue ->
                            if (i != selected) cue else when (part) {
                                -1 -> cue.copy(startMs = (cue.startMs + moved).coerceIn(0, maxOf(0, cue.endMs - 100)))
                                1 -> cue.copy(endMs = maxOf(cue.startMs + 100, cue.endMs + moved))
                                else -> {
                                    val by = maxOf(moved, -cue.startMs)
                                    cue.copy(startMs = cue.startMs + by, endMs = cue.endMs + by)
                                }
                            }
                        }
                    }
                }
            },
    ) {
        val middle = size.height / 2
        var x = 0f
        while (x < size.width) {
            val index = ((start + (x / size.width * span).toLong()) / 10).toInt()
            val step = (span / 10 / size.width).toInt().coerceAtLeast(1)
            var high = 0f
            for (i in index until minOf(index + step, data.sound.size)) high = maxOf(high, data.sound[i])
            val h = (high / loudest).coerceIn(0f, 1f) * middle
            drawLine(wave, Offset(x, middle - h), Offset(x, middle + h + 1f))
            x += 2f
        }
        cues.forEachIndexed { i, cue ->
            val from = (cue.startMs - start).toFloat() / span * size.width
            val to = (cue.endMs - start).toFloat() / span * size.width
            if (to > 0 && from < size.width) {
                drawRect(accent.copy(alpha = if (i == selected) 0.45f else 0.18f), Offset(from, 0f), Size(to - from, size.height))
                drawLine(accent, Offset(from, 0f), Offset(from, size.height), 3f)
                drawLine(accent, Offset(to, 0f), Offset(to, size.height), 3f)
            }
        }
        val head = (playhead - start).toFloat() / span * size.width
        drawLine(Color.Red, Offset(head, 0f), Offset(head, size.height), 3f)
    }
    Chips(listOf("5 s", "10 s", "30 s"), "${span / 1000} s") { span = it.substringBefore(' ').toLong() * 1000 }

    if (current != null) {
        OutlinedTextField(
            current.text, { text -> cues = cues.mapIndexed { i, c -> if (i == selected) c.copy(text = text) else c } },
            label = { Text("Line ${selected + 1} · ${chapterTime(current.startMs)} → ${chapterTime(current.endMs)}") },
            modifier = Modifier.fillMaxWidth(),
        )
        val warnings = cueWarnings(current, cues.getOrNull(selected + 1))
        if (warnings.isNotEmpty()) Text(warnings.joinToString(", "), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (spelling.isNotEmpty()) Text(spelling, style = MaterialTheme.typography.bodySmall)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (player != null && current != null) OutlinedButton(onClick = {
            player.seekTo(current.startMs, MediaPlayer.SEEK_CLOSEST)
            player.start()
            playUntil = current.endMs
        }) { Text("Play line") }
        OutlinedButton(onClick = { cues = splitCue(cues, selected) }, enabled = current != null) { Text("Split") }
        OutlinedButton(onClick = { cues = mergeCues(cues, selected) }, enabled = selected + 1 < cues.size) { Text("Merge next") }
        OutlinedButton(onClick = {
            cues = swapText(cues, selected, selected - 1)
            select(selected - 1)
        }, enabled = selected > 0) { Text("Move up") }
        OutlinedButton(onClick = {
            cues = swapText(cues, selected, selected + 1)
            select(selected + 1)
        }, enabled = selected + 1 < cues.size) { Text("Move down") }
        OutlinedButton(onClick = {
            val at = current?.endMs ?: playhead
            cues = (cues + Cue(at, at + 1500, "New line")).sortedBy { it.startMs }
        }) { Text("Add") }
        OutlinedButton(onClick = {
            cues = cues.filterIndexed { i, _ -> i != selected }
            select(selected)
        }, enabled = current != null) { Text("Delete") }
        OutlinedButton(onClick = {
            val text = current?.text ?: return@OutlinedButton
            spelling = "Checking…"
            checkSpelling(context, text) { spelling = it }
        }) { Text("Spell check") }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
            val cue = cues.getOrNull(selected) ?: return@TextButton
            points = (points + (selected to playhead)).takeLast(2)
            if (points.size < 2) {
                toast(context, "Point 1 set. Choose another line, tap the wave where it starts, and press again.")
            } else {
                val (first, second) = points
                runCatching { twoPoint(cues, cues[first.first].startMs, first.second, cue.startMs, second.second) }
                    .onSuccess { cues = it; toast(context, "All lines synced") }
                    .onFailure { toast(context, it.message ?: "Could not sync") }
                points = emptyList()
            }
        }) { Text(if (points.isEmpty()) "Sync point 1: line starts at red mark" else "Sync point 2 and apply") }
    }
    LazyColumn(Modifier.weight(1f), state = list) {
        itemsIndexed(cues) { i, cue ->
            val bad = cueWarnings(cue, cues.getOrNull(i + 1)).isNotEmpty()
            Surface(
                onClick = { select(i) },
                color = if (i == selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "${i + 1}${if (bad) " ⚠" else ""}  ${cue.text.replace('\n', ' ')}",
                    maxLines = 1, modifier = Modifier.padding(8.dp),
                )
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        if (uri != null) write(context, uri, toSrt(cues.sortedBy { it.startMs }))
    }
    Button(onClick = { save.launch("${data.name}.srt") }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("Save .srt") }
}

// ---- style editor ----

class StyleData(val name: String, val content: String)

object StyleStudio {
    val state = MutableStateFlow<StyleData?>(null)

    fun open(name: String, content: String) {
        state.value = StyleData(name, content)
    }
}

private val COLOURS = listOf("White" to "&H00FFFFFF", "Yellow" to "&H0000FFFF", "Cyan" to "&H00FFFF00", "Green" to "&H0000FF00", "Pink" to "&H00B469FF", "Black" to "&H00000000")

/** ASS colours are written as alpha, blue, green, red. */
private fun assColour(value: String): Int {
    val v = value.removePrefix("&H").removeSuffix("&").toLongOrNull(16) ?: 0xFFFFFF
    return android.graphics.Color.rgb((v and 255).toInt(), (v shr 8 and 255).toInt(), (v shr 16 and 255).toInt())
}

@Composable
private fun ColumnScope.StylePage(data: StyleData) {
    val context = LocalContext.current
    var content by remember { mutableStateOf(data.content) }
    var chosen by remember { mutableStateOf(assStyles(data.content).first().name) }
    var position by remember { mutableStateOf("Keep") }
    var fade by remember { mutableStateOf(false) }
    var karaoke by remember { mutableStateOf(false) }
    val styles = assStyles(content)
    val style = styles.firstOrNull { it.name == chosen } ?: styles.first()
    fun set(key: String, value: String) {
        val fields = LinkedHashMap(style.fields)
        if (key !in fields) return
        fields[key] = value
        content = replaceAssStyle(content, style.name, fields)
    }
    fun value(key: String) = style.fields[key].orEmpty().trim()
    val playHeight = Regex("""PlayResY:\s*(\d+)""").find(content)?.groupValues?.get(1)?.toFloat() ?: 288f
    val sample = remember(content, chosen) {
        assCues(content).firstOrNull()?.text ?: "Sample subtitle line"
    }

    Canvas(Modifier.fillMaxWidth().height(200.dp).background(Color(0xFF305070))) {
        val scale = size.height / playHeight
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (value("Fontsize").toFloatOrNull() ?: 20f) * scale
            isFakeBoldText = value("Bold") == "-1"
            textSkewX = if (value("Italic") == "-1") -0.25f else 0f
        }
        val alignment = value("Alignment").toIntOrNull() ?: 2
        val margin = (value("MarginV").toFloatOrNull() ?: 10f) * scale
        val lines = sample.split('\n')
        val block = paint.textSize * lines.size
        val top = when {
            position == "Top" || (position == "Keep" && alignment >= 7) -> margin
            position == "Middle" || (position == "Keep" && alignment >= 4) -> (size.height - block) / 2
            else -> size.height - margin - block
        }
        lines.forEachIndexed { i, line ->
            val width = paint.measureText(line)
            val x = when (if (position == "Keep") (alignment - 1) % 3 else 1) {
                0 -> 16f
                2 -> size.width - width - 16f
                else -> (size.width - width) / 2
            }
            val y = top + paint.textSize * (i + 0.85f)
            val outline = (value("Outline").toFloatOrNull() ?: 2f) * scale
            val shadow = (value("Shadow").toFloatOrNull() ?: 0f) * scale
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = assColour(value("BackColour"))
            if (shadow > 0) drawContext.canvas.nativeCanvas.drawText(line, x + shadow, y + shadow, paint)
            if (outline > 0) {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = outline * 2
                paint.color = assColour(value("OutlineColour"))
                drawContext.canvas.nativeCanvas.drawText(line, x, y, paint)
            }
            paint.style = android.graphics.Paint.Style.FILL
            paint.color = assColour(value("PrimaryColour"))
            drawContext.canvas.nativeCanvas.drawText(line, x, y, paint)
        }
    }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chips(styles.map { it.name }, style.name) { chosen = it }
        for ((name, label) in listOf("Fontname" to "Font", "Fontsize" to "Size", "Outline" to "Outline", "Shadow" to "Shadow", "MarginV" to "Distance from edge")) {
            key(style.name, name) {
                var text by remember { mutableStateOf(value(name)) }
                OutlinedTextField(text, { text = it; set(name, it) }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }
        for ((key, label) in listOf("PrimaryColour" to "Text colour", "OutlineColour" to "Outline colour")) {
            Text(label)
            Chips(COLOURS.map { it.first }, COLOURS.firstOrNull { it.second == value(key) }?.first) { name -> set(key, COLOURS.first { it.first == name }.second) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(value("Bold") == "-1", { set("Bold", if (value("Bold") == "-1") "0" else "-1") }, label = { Text("Bold") })
            FilterChip(value("Italic") == "-1", { set("Italic", if (value("Italic") == "-1") "0" else "-1") }, label = { Text("Italic") })
        }
        Text("Effects added to this style's lines when saving")
        Chips(listOf("Keep", "Top", "Middle", "Bottom"), position) { position = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(fade, { fade = !fade }, label = { Text("Fade in and out") })
            FilterChip(karaoke, { karaoke = !karaoke }, label = { Text("Karaoke") })
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-ssa")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val tags = when (position) {
            "Top" -> "\\an8"
            "Middle" -> "\\an5"
            "Bottom" -> "\\an2"
            else -> ""
        } + if (fade) "\\fad(250,250)" else ""
        val result = if (tags.isEmpty() && !karaoke) content else assEffect(content, style.name, tags, karaoke)
        write(context, uri, result)
    }
    Button(onClick = { save.launch("${data.name}.styled.ass") }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("Save .ass") }
}

// ---- delay preview ----

class DelayData(val video: Uri, val other: Uri, val isSub: Boolean, val cues: List<Cue>)

object DelayScreen {
    val state = MutableStateFlow<DelayData?>(null)

    fun open(video: Uri, other: Uri, isSub: Boolean, cues: List<Cue>) {
        state.value = DelayData(video, other, isSub, cues)
    }
}

private val STRETCH = listOf("Normal" to 1.0, "25→23.976" to 25.0 / 23.976, "23.976→25" to 23.976 / 25.0, "24→23.976" to 24.0 / 23.976)

@Composable
private fun ColumnScope.DelayPage(data: DelayData) {
    val context = LocalContext.current
    var view by remember { mutableStateOf<VideoView?>(null) }
    var delayMs by remember { mutableStateOf(0L) }
    var stretch by remember { mutableStateOf("Normal") }
    var position by remember { mutableStateOf(0) }
    var length by remember { mutableStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    val factor = STRETCH.first { it.first == stretch }.second
    val sound = remember {
        if (data.isSub) null else runCatching { MediaPlayer().apply { setDataSource(context, data.other); prepare() } }.getOrNull()
    }
    DisposableEffect(sound) { onDispose { sound?.release() } }
    LaunchedEffect(view, delayMs, factor, paused) {
        while (true) {
            val video = view
            if (video != null) {
                position = video.currentPosition
                length = video.duration.coerceAtLeast(0)
                if (sound != null) {
                    // Where the other sound should be for this moment of the video.
                    val wanted = ((position - delayMs) / factor).toInt()
                    if (video.isPlaying && wanted in 0 until sound.duration) {
                        if (!sound.isPlaying) sound.start()
                        if (kotlin.math.abs(sound.currentPosition - wanted) > 150) sound.seekTo(wanted.toLong(), MediaPlayer.SEEK_CLOSEST)
                    } else if (sound.isPlaying) {
                        sound.pause()
                    }
                }
            }
            delay(200)
        }
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        AndroidView(
            factory = {
                VideoView(it).apply {
                    setOnPreparedListener { media -> if (!data.isSub) media.setVolume(0f, 0f) }
                    setVideoURI(data.video)
                    start()
                    view = this
                }
            },
            onRelease = { it.stopPlayback() },
            modifier = Modifier.fillMaxWidth(),
        )
        data.cues.lastOrNull { position >= it.startMs * factor + delayMs && position < it.endMs * factor + delayMs }?.let {
            Text(it.text, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.background(Color(0x99000000)).padding(6.dp))
        }
    }
    Slider(
        value = if (length > 0) position.toFloat() / length else 0f,
        onValueChange = { view?.seekTo((it * length).toInt()) },
    )
    TextButton(onClick = {
        paused = !paused
        if (paused) view?.pause() else view?.start()
    }) { Text(if (paused) "Play" else "Pause") }
    Text("Delay: $delayMs ms", style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(-1000L, -100L, -25L, 25L, 100L, 1000L).forEach { step ->
            OutlinedButton(onClick = { delayMs += step }) { Text(if (step > 0) "+$step" else "$step") }
        }
    }
    Chips(STRETCH.map { it.first }, stretch) { stretch = it }
    Button(
        onClick = {
            follow(
                context, "delayapply", mapOf("delay" to delayMs.toString(), "factor" to factor.toString()),
                mapOf("video" to listOf(data.video), "other" to listOf(data.other)),
            )
            DelayScreen.state.value = null
        },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) { Text("Save with this delay") }
}

// ---- comparison ----

object CompareScreen {
    val state = MutableStateFlow<Pair<Uri, Uri>?>(null)

    fun open(a: Uri, b: Uri) {
        state.value = a to b
    }
}

@Composable
private fun ColumnScope.ComparePage(pair: Pair<Uri, Uri>) {
    val context = LocalContext.current
    val readers = remember {
        listOf(pair.first, pair.second).map { uri ->
            MediaMetadataRetriever().also { runCatching { it.setDataSource(context, uri) } }
        }
    }
    DisposableEffect(readers) { onDispose { readers.forEach { runCatching { it.release() } } } }
    val length = remember { readers[0].extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L }
    var time by remember { mutableStateOf(length / 3) }
    var split by remember { mutableStateOf(0.5f) }
    var frames by remember { mutableStateOf<Pair<Bitmap?, Bitmap?>>(null to null) }
    LaunchedEffect(time) {
        delay(120)
        frames = withContext(Dispatchers.IO) {
            val shots = readers.map { runCatching { it.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST) }.getOrNull() }
            shots[0] to shots[1]
        }
    }
    val (a, b) = frames
    if (a != null && b != null) {
        Box(Modifier.fillMaxWidth()) {
            Image(b.asImageBitmap(), "Release B", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
            val left = a.asImageBitmap()
            // Release A covers the left part, up to the divider.
            Canvas(Modifier.matchParentSize()) {
                val cut = (left.width * split).toInt().coerceAtLeast(1)
                drawImage(
                    left, srcSize = androidx.compose.ui.unit.IntSize(cut, left.height),
                    dstSize = androidx.compose.ui.unit.IntSize((size.width * split).toInt().coerceAtLeast(1), size.height.toInt()),
                )
                drawLine(Color.Red, Offset(size.width * split, 0f), Offset(size.width * split, size.height), 3f)
            }
        }
    } else {
        Text("Reading frames…")
    }
    Text("A | B divider")
    Slider(split, { split = it })
    Text("Time ${chapterTime(time)}")
    Slider(if (length > 0) time.toFloat() / length else 0f, { time = (it * length).toLong() })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { time = (time - 42).coerceAtLeast(0) }) { Text("◀ Frame") }
        OutlinedButton(onClick = { time = (time + 42).coerceAtMost(length) }) { Text("Frame ▶") }
    }
}

// ---- host ----

@Composable
fun StudioDialogs() {
    val table by TrackTable.state.collectAsState()
    table?.let { data -> FullPage("Track table", onClose = { TrackTable.state.value = null }) { key(data) { TrackTablePage(data) } } }
    val studio by Studio.state.collectAsState()
    studio?.let { data -> FullPage("Subtitle studio", onClose = { Studio.state.value = null }) { key(data) { StudioPage(data) } } }
    val style by StyleStudio.state.collectAsState()
    style?.let { data -> FullPage("Style editor", onClose = { StyleStudio.state.value = null }) { key(data) { StylePage(data) } } }
    val delayData by DelayScreen.state.collectAsState()
    delayData?.let { data -> FullPage("Delay and stretch", onClose = { DelayScreen.state.value = null }) { key(data) { DelayPage(data) } } }
    val compare by CompareScreen.state.collectAsState()
    compare?.let { data -> FullPage("Frame comparison", onClose = { CompareScreen.state.value = null }) { key(data) { ComparePage(data) } } }
}
