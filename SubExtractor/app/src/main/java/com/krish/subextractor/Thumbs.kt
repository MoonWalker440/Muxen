package com.krish.subextractor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache

/** Small pictures of videos, so each one can be recognised at a glance. */
object Thumbs {
    private val cache = LruCache<Uri, Bitmap>(40)

    fun cached(uri: Uri): Bitmap? = cache.get(uri)

    /** Slow; call from a background thread. */
    fun load(context: Context, uri: Uri): Bitmap? = cache.get(uri) ?: runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            retriever.getFrameAtTime(ms / 5 * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let {
                val scale = 320f / maxOf(it.width, it.height)
                if (scale >= 1f) it
                else Bitmap.createScaledBitmap(it, (it.width * scale).toInt(), (it.height * scale).toInt(), true)
            }
        } finally {
            retriever.release()
        }
    }.getOrNull()?.also { cache.put(uri, it) }
}
