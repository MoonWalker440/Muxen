// SPDX-License-Identifier: GPL-2.0-or-later
// Wi-Fi drop: the page is served only while this screen is open.
package com.krish.subextractor

import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.LanDrop
import com.krish.subextractor.ui.components.OutlinedButton
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.net.NetworkInterface

object WifiDrop {
    val open = MutableStateFlow(false)
}

private fun localAddress(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("tun") }
        .sortedByDescending { it.name.startsWith("wlan") }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { LanDrop.isLocal(it) }?.hostAddress
}.getOrNull()

@Composable
fun WifiDropDialog() {
    val open by WifiDrop.open.collectAsState()
    if (!open) return
    val context = LocalContext.current
    val view = LocalView.current
    val got = remember { mutableStateListOf<String>() }
    var link by remember { mutableStateOf<String?>(null) }
    var address by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val app = context.applicationContext
        val host = localAddress()
        val server = if (host == null) null else runCatching {
            LanDrop(
                file = { name, body, length ->
                    if (length > app.cacheDir.usableSpace - (200L shl 20)) throw IOException("Not enough free storage on the phone.")
                    val dir = File(app.cacheDir, "drop/${System.nanoTime()}").apply { mkdirs() }
                    try {
                        val temp = File(dir, "upload")
                        temp.outputStream().use { body.copyTo(it, 1 shl 18) }
                        val saved = publishFile(app, temp, name)
                        main.post { got.add("$name → ${saved.place}") }
                        "Saved $name to ${saved.place}"
                    } finally {
                        dir.deleteRecursively()
                    }
                },
                link = { url ->
                    main.post { link = url }
                    "Sent. Confirm it on the phone."
                },
            )
        }.getOrNull()
        if (server != null) address = "http://$host:${server.port}/${server.code}"
        else error = if (host == null) "Connect the phone to Wi-Fi or turn on its hotspot." else "Could not start."
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            server?.close()
        }
    }

    FullPage("Wi-Fi drop", onClose = { WifiDrop.open.value = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("On a computer or phone on the same Wi-Fi, open this address in a browser:")
            address?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.titleLarge) } }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text(
                "It works only while this page is open. Anyone with the address can send files, and the transfer " +
                    "is not encrypted, so use it on a network you trust.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            link?.let { url ->
                Text("Link received: $url")
                OutlinedButton(onClick = {
                    WifiDrop.open.value = false
                    Links.back()
                    Links.setUrl(url)
                    Links.show()
                }) { Text("Open link") }
            }
            got.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
