// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.krish.subextractor.ui.AppViewModel
import com.krish.subextractor.ui.MkvAppRoot

class MainActivity : ComponentActivity() {

    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val coldStart = savedInstanceState == null
        if (coldStart) Updater.checkInBackground(this)
        setContent {
            var splash by rememberSaveable { mutableStateOf(coldStart) }
            Box {
                MkvAppRoot(viewModel)
                if (splash) SplashScreen { splash = false }
            }
        }
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    /** Opens a file shared from another app or a tapped MKV/WebM document straight in Inspect. */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Shortcuts.ACTION) {
            Shortcuts.open(intent)
            return
        }
        if (intent.action == "com.krish.muxen.QUEUE") {
            // Other apps may hand over a link; the user still chooses what to do with it.
            val url = intent.getStringExtra("url").orEmpty()
            if (url.startsWith("http")) {
                Links.back()
                Links.setUrl(url)
                Links.show()
            }
            return
        }
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
        if (uri != null) {
            viewModel.inspectUri(uri)
        } else if (intent.action == Intent.ACTION_SEND) {
            // A link shared from a browser or a chat app.
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
            val links = Regex("""https?://\S+""").findAll(text).map { it.value }.toList()
            if (links.isNotEmpty()) {
                Links.back()
                Links.setUrl(links.joinToString("\n"))
                Links.show()
                Links.openLink()
            }
        }
    }
}
