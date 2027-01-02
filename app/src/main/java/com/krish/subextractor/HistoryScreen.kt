@file:OptIn(ExperimentalMaterial3Api::class)

package com.krish.subextractor

import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.OutlinedButton
import android.content.ClipData
import com.krish.subextractor.ui.components.ScreenHeader
import com.krish.subextractor.ui.components.ScreenHorizontalPadding
import com.krish.subextractor.ui.components.EmptyStateCard
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.TextButton
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun share(context: Context, uri: String) {
    val target = Uri.parse(uri)
    runCatching {
        context.contentResolver.openInputStream(target)!!.close() // fails if the file was moved or deleted
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/x-subrip")
            .putExtra(Intent.EXTRA_STREAM, target)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, target)
        context.startActivity(Intent.createChooser(send, "Share subtitle"))
    }.onFailure { Toast.makeText(context, "The file is no longer there", Toast.LENGTH_SHORT).show() }
}

private enum class Filter(val label: String) { ALL("All"), DONE("Done"), FAILED("Failed"), SUBTITLES("Subtitle files") }

@Composable
fun HistoryScreen() {
    val context = LocalContext.current
    val entries by History.list.collectAsState()
    val records by TaskLog.list.collectAsState()
    var filter by remember { mutableStateOf(Filter.ALL) }
    var clear by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            History.load(context)
            TaskLog.load(context)
        }
    }
    val shown = records.filter { filter == Filter.ALL || (filter == Filter.DONE && it.ok) || (filter == Filter.FAILED && !it.ok) }
    val empty = if (filter == Filter.SUBTITLES) entries.isEmpty() else shown.isEmpty()

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            ScreenHeader(
                "Finished",
                modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 12.dp),
                actions = { if (!empty) TextButton(onClick = { clear = true }) { Text("Clear") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Filter.entries.forEach {
                        FilterChip(selected = filter == it, onClick = { filter = it }, label = { Text(it.label) })
                    }
                }
            }
            if (empty) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.DateRange,
                        title = "Nothing here yet",
                        body = "Finished and failed tasks show up here.",
                        compact = true,
                    )
                }
            }
            if (filter == Filter.SUBTITLES) {
                items(entries, key = { it.id }) { entry -> Box(Modifier.animateItem()) { HistoryCard(entry) } }
            } else {
                items(shown, key = { "task${it.id}" }) { record -> Box(Modifier.animateItem()) { RecordCard(record) } }
            }
        }
    }

    if (clear) {
        AlertDialog(
            onDismissRequest = { clear = false },
            title = { Text("Clear ${if (filter == Filter.ALL) "history" else filter.label.lowercase()}?") },
            text = { Text("Your saved files are not deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    when (filter) {
                        Filter.SUBTITLES -> History.remove(context, entries.map { it.id }.toSet())
                        Filter.ALL -> {
                            TaskLog.clear(context)
                            History.remove(context, entries.map { it.id }.toSet())
                        }
                        else -> TaskLog.remove(context, shown.map { it.id }.toSet())
                    }
                    clear = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecordCard(record: TaskRecord) {
    val context = LocalContext.current
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(record.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        (if (record.ok) "Done · " else "Failed · ") + DateUtils.formatDateTime(
                            context, record.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (record.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
                IconButton(onClick = { TaskLog.remove(context, setOf(record.id)) }) { Icon(Icons.Default.Delete, "Remove") }
            }
            Text(record.message, style = MaterialTheme.typography.bodySmall, maxLines = 6, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (TaskLog.canRetry(record)) {
                TextButton(onClick = { TaskLog.retry(context, record) }) { Text(if (record.ok) "Run again" else "Retry") }
            }
        }
    }
}

@Composable
private fun HistoryCard(entry: Entry) {
    val context = LocalContext.current
    val picture by produceState<android.graphics.Bitmap?>(null, entry.id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(History.thumb(context, entry.id).path) }
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Thumbnail(picture, Modifier.fillMaxWidth().height(150.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        DateUtils.formatDateTime(
                            context, entry.time,
                            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = { History.remove(context, setOf(entry.id)) }) { Icon(Icons.Default.Delete, "Remove") }
            }
            Text(entry.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(onClick = { share(context, entry.srt) }) { Text("Share SRT") }
                OutlinedButton(onClick = { Editor.open(context, entry.name, entry.srt, entry.video) }) { Text("Edit") }
                entry.translated?.let { OutlinedButton(onClick = { share(context, it) }) { Text("Share translation") } }
            }
        }
    }
}
