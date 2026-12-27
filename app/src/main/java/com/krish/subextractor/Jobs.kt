package com.krish.subextractor

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class Job(
    val id: Long,
    val uri: Uri,
    val name: String,
    val top: Float = 0.70f,
    val bottom: Float = 1.0f,
    val progress: Float = 0f,
    val status: String = "Ready",
    val done: Boolean = false,
    val active: Boolean = false,
)

enum class Speed(val label: String, val stepMs: Long) {
    ACCURATE("Accurate", 67),
    BALANCED("Balanced", 125),
    FAST("Fast", 250),
}

/** State shared by the screen and the background service. */
object Jobs {
    val list = MutableStateFlow<List<Job>>(emptyList())
    val running = MutableStateFlow(false)

    fun change(id: Long, edit: (Job) -> Job) = list.update { jobs -> jobs.map { if (it.id == id) edit(it) else it } }
}
