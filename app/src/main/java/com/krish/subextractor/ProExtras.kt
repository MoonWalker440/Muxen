// SPDX-License-Identifier: GPL-2.0-or-later
// Home screen shortcuts, Telegram messages, translation memory and the side-by-side editor.
package com.krish.subextractor

import com.krish.subextractor.ui.components.Button
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.Cue
import com.krish.subextractor.core.toSrt
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

object Shortcuts {
    const val ACTION = "com.krish.subextractor.TOOL"

    /** A preset to apply when the tool's page next appears. */
    var preset by mutableStateOf<String?>(null)

    fun pin(context: Context, tool: Tool, presetName: String?): Boolean {
        val manager = context.getSystemService(ShortcutManager::class.java)
        if (!manager.isRequestPinShortcutSupported) return false
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION)
            .putExtra("tool", tool.id).putExtra("preset", presetName)
        val info = ShortcutInfo.Builder(context, "${tool.id}:${presetName.orEmpty()}")
            .setShortLabel(presetName ?: tool.title)
            .setIcon(Icon.createWithResource(context, context.applicationInfo.icon))
            .setIntent(intent)
            .build()
        return manager.requestPinShortcut(info, null)
    }

    fun open(intent: Intent) {
        val id = intent.getStringExtra("tool") ?: return
        if (TOOLS.none { it.id == id && !it.hidden }) return
        preset = intent.getStringExtra("preset")
        ToolJobs.openTool(id)
    }
}

/** Sends a Telegram message when a job ends, if a bot and chat are set. */
object Notify {
    fun finished(context: Context, record: TaskRecord) {
        val prefs = context.getSharedPreferences("settings", 0)
        val token = prefs.getString("botToken", "")!!
        val chat = prefs.getString("notifyChat", "")!!
        if (token.isEmpty() || chat.isEmpty()) return
        val text = "Muxen: ${record.title} ${if (record.ok) "finished" else "failed"}\n${record.message.take(500)}"
        thread {
            runCatching {
                val connection = URL("https://api.telegram.org/bot$token/sendMessage").openConnection() as HttpURLConnection
                connection.doOutput = true
                connection.connectTimeout = 15_000
                connection.outputStream.use {
                    it.write("chat_id=${URLEncoder.encode(chat, "UTF-8")}&text=${URLEncoder.encode(text, "UTF-8")}".toByteArray())
                }
                connection.responseCode
                connection.disconnect()
            }
        }
    }
}

@Composable
fun NotifySettings() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", 0) }
    var chat by remember { mutableStateOf(prefs.getString("notifyChat", "")!!) }
    var token by remember { mutableStateOf(prefs.getString("botToken", "")!!) }
    Text("Telegram message when a job ends (leave empty for none)")
    OutlinedTextField(
        token, { token = it; prefs.edit().putString("botToken", it.trim()).apply() },
        label = { Text("Bot token") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        chat, { chat = it; prefs.edit().putString("notifyChat", it.trim()).apply() },
        label = { Text("Your chat id") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
}

/** Corrections you made to translations, reused the next time the same line comes up. */
object TranslationMemory {
    private val entries = HashMap<String, String>()
    private var file: File? = null

    private fun key(target: String, line: String) = "$target\u0001${line.trim()}"

    @Synchronized
    fun load(context: Context) {
        if (file != null) return
        val store = File(context.filesDir, "memory.json")
        file = store
        runCatching {
            val json = JSONObject(store.readText())
            json.keys().forEach { entries[it] = json.getString(it) }
        }
    }

    @Synchronized
    fun find(target: String, line: String): String? = entries[key(target, line)]

    @Synchronized
    fun remember(target: String, pairs: List<Pair<String, String>>) {
        pairs.forEach { (original, fixed) -> entries[key(target, original)] = fixed }
        file?.writeText(JSONObject(entries as Map<*, *>).toString())
    }
}

class PairData(val name: String, val original: List<String>, val cues: List<Cue>)

object PairEditor {
    val state = MutableStateFlow<PairData?>(null)

    fun open(name: String, original: List<String>, cues: List<Cue>) {
        state.value = PairData(name, original, cues)
    }
}

private fun save(context: Context, target: Uri, data: PairData, texts: List<String>) {
    val result = runCatching {
        val fixed = data.cues.mapIndexed { i, cue -> cue.copy(text = texts[i]) }
        context.contentResolver.openOutputStream(target, "wt")!!.use { it.write(toSrt(fixed).toByteArray()) }
        val changed = data.cues.indices
            .filter { texts[it] != data.cues[it].text && data.original[it].isNotBlank() }
            .map { data.original[it] to texts[it] }
        TranslationMemory.load(context)
        TranslationMemory.remember(TranslateSettings.load(context.getSharedPreferences("settings", 0)).target, changed)
        "Saved. ${changed.size} corrections remembered."
    }.getOrDefault("Could not save")
    Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
}

@Composable
fun PairDialog() {
    val current by PairEditor.state.collectAsState()
    val data = current ?: return
    val context = LocalContext.current
    FullPage("Original and translation", onClose = { PairEditor.state.value = null }) {
        key(data) {
            var texts by remember { mutableStateOf(data.cues.map { it.text }) }
            val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
                if (uri != null) save(context, uri, data, texts)
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(data.cues) { i, _ ->
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.padding(12.dp)) {
                            Text(data.original[i].ifEmpty { "—" }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(
                                texts[i], { value -> texts = texts.toMutableList().also { it[i] = value } },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            Button(onClick = { create.launch("${data.name}.fixed.srt") }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("Save .srt") }
            TextButton(onClick = { texts = data.cues.map { it.text } }) { Text("Undo all changes") }
        }
    }
}
