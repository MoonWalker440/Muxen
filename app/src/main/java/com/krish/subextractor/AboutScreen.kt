package com.krish.subextractor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val CREDITS = listOf(
    "MKV Forge" to "by AnantoArafin: muxing, editing, extraction and inspection (GPL)",
    "MKVToolNix" to "by Moritz Bunkus and contributors: the Matroska tools",
    "FFmpeg and MediaInfo" to "container conversion and file details",
    "VideOCR and PaddleOCR" to "subtitle extraction approach and models",
    "subtitle-translator" to "by rockbenben: context-aware translation design",
    "ONNX Runtime" to "runs the models on the phone",
    "DeepFilterNet3" to "by Hendrik Schröter: speech noise removal (MIT / Apache-2.0)",
    "nextgenUp" to "by Ripon Chandra Malo: upscaling and noise removal approach (MIT)",
)

/** Big logo behind a plain list of details and credits. */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val colors = MaterialTheme.colorScheme
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    val details = listOf(
        Triple("Created by", "MoonWalker440", "https://github.com/MoonWalker440/"),
        Triple("GitHub", "MoonWalker440/Muxen", "https://github.com/MoonWalker440/Muxen"),
        Triple("Made with", "Kotlin & love", null),
        Triple("Version", version, null),
        Triple("Language", "Kotlin", null),
        Triple("Platform", "Android", null),
    )
    Box(Modifier.fillMaxSize().background(colors.background)) {
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = 120.dp, y = 30.dp).size(430.dp)
                .clip(RoundedCornerShape(120.dp)).alpha(0.55f).background(Color(0xFF0B1014)),
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize().scale(1.3f))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = colors.onBackground)
            }
            Spacer(Modifier.height(190.dp))
            Text(
                "Muxen", color = colors.onBackground, fontSize = 56.sp, lineHeight = 62.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp),
            )
            Text(
                "MASTER YOUR MEDIA. OWN EVERY DETAIL", color = colors.onSurfaceVariant, fontSize = 18.sp,
                modifier = Modifier.padding(start = 20.dp, top = 4.dp),
            )
            Spacer(Modifier.height(44.dp))
            Heading("Details")
            details.forEach { (key, value, link) ->
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (link != null) Modifier.clickable { runCatching { links.openUri(link) } } else Modifier)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Text(key, color = colors.onSurfaceVariant, fontSize = 17.sp)
                    Text(
                        value, color = if (link != null) colors.primary else colors.onBackground, fontSize = 17.sp,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f).padding(start = 16.dp),
                    )
                }
            }
            HorizontalDivider()
            Spacer(Modifier.height(30.dp))
            Heading("Credits")
            CREDITS.forEachIndexed { i, (name, what) ->
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text("0${i + 1}", color = colors.onSurfaceVariant, fontSize = 14.sp, modifier = Modifier.width(36.dp).padding(top = 3.dp))
                    Column {
                        Text(name, color = colors.onBackground, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(what, color = colors.onSurfaceVariant, fontSize = 14.sp)
                    }
                }
            }
            HorizontalDivider()
            Text(
                "Muxen is free software under the GNU GPL, version 2 or later, with no warranty. Licences are in Settings. Subtitle text leaves the phone only if you turn translation on.",
                color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(20.dp),
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text, color = MaterialTheme.colorScheme.onBackground, fontSize = 22.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    )
}
