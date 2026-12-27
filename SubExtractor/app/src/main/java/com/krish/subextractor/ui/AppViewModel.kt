// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.krish.subextractor.LinkAction
import com.krish.subextractor.LinkResult
import com.krish.subextractor.core.LinkFile
import com.krish.subextractor.data.AppPreferences
import com.krish.subextractor.data.FileBrowser
import com.krish.subextractor.data.FileStager
import com.krish.subextractor.engine.CommandBuilder
import com.krish.subextractor.engine.EngineStatus
import com.krish.subextractor.engine.Identification
import com.krish.subextractor.engine.Inspection
import com.krish.subextractor.engine.MediaInfoProbe
import com.krish.subextractor.engine.MediaInfoReport
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.job.CopyItem
import com.krish.subextractor.job.JobKind
import com.krish.subextractor.job.JobManager
import com.krish.subextractor.job.JobStatus
import com.krish.subextractor.job.JobRequest
import com.krish.subextractor.log.AppLog
import com.krish.subextractor.model.AttachmentDraft
import com.krish.subextractor.model.ChapterDraft
import com.krish.subextractor.model.ExtraFileDraft
import com.krish.subextractor.model.MuxDraft
import com.krish.subextractor.model.RecentFile
import com.krish.subextractor.model.SourceDraft
import com.krish.subextractor.model.ThemeMode
import com.krish.subextractor.model.TrackDraft
import com.krish.subextractor.model.TrackRef
import com.krish.subextractor.model.buildChaptersXml
import com.krish.subextractor.model.buildTrackDrafts
import com.krish.subextractor.model.sanitizeFileName
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@Immutable
data class MuxUiState(
    val draft: MuxDraft = MuxDraft(),
    val tab: Int = 0,
    val chapters: List<ChapterDraft> = emptyList(),
)

@Immutable
data class InspectUiState(
    val loading: Boolean = false,
    val loadingName: String? = null,
    val info: Identification? = null,
    val mediaInfo: MediaInfoReport? = null,
    val tree: String? = null,
    val treeError: String? = null,
    val error: String? = null,
    val tab: Int = 0,
    val localPath: String? = null,
    val sourceName: String? = null,
    val convertedWithFfmpeg: Boolean = false,
    val conversionError: String? = null,
    /** Set when only parts of a linked file were read. Nothing is stored on the device. */
    val remote: LinkFile? = null,
    val note: String? = null,
)

@Immutable
data class ExtractUiState(
    val loading: Boolean = false,
    val loadingName: String? = null,
    val error: String? = null,
    val info: Identification? = null,
    val sourceId: String? = null,
    val sourcePath: String? = null,
    val sourceName: String? = null,
    val selectedTrackIds: Set<Int> = emptySet(),
    val selectedTimestampIds: Set<Int> = emptySet(),
    val selectedAttachmentIds: Set<Int> = emptySet(),
    val wantChapters: Boolean = false,
    val wantTags: Boolean = false,
)

@Immutable
data class StorageUiState(
    val loading: Boolean = false,
    val stagedBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val otherBytes: Long = 0L,
    val totalBytes: Long = 0L,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = AppPreferences(application)
    private val stager = FileStager(application)

    /** A Matroska working copy of the file open in Inspect, made by FFmpeg when needed. */
    private var inspectWorkingCopy: Prepared? = null

    private data class Prepared(
        val path: String,
        val info: Identification,
        val converted: Boolean,
        val convertError: String?,
    )

    private val _destination = MutableStateFlow<AppDestination>(AppDestination.Home)
    val destination: StateFlow<AppDestination> = _destination.asStateFlow()

    private val _themeMode = MutableStateFlow(prefs.themeMode)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _notificationsEnabled = MutableStateFlow(prefs.notificationsEnabled)
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled.asStateFlow()

    private val _defaultFolderEnabled = MutableStateFlow(prefs.defaultFolderEnabled)
    val defaultFolderEnabled: StateFlow<Boolean> = _defaultFolderEnabled.asStateFlow()

    private val _engine = MutableStateFlow(EngineStatus())
    val engine: StateFlow<EngineStatus> = _engine.asStateFlow()

    private val _mux = MutableStateFlow(MuxUiState())
    val mux: StateFlow<MuxUiState> = _mux.asStateFlow()

    private val _inspect = MutableStateFlow(InspectUiState())
    val inspect: StateFlow<InspectUiState> = _inspect.asStateFlow()

    private val _extract = MutableStateFlow(ExtractUiState())
    val extract: StateFlow<ExtractUiState> = _extract.asStateFlow()

    private val _recents = MutableStateFlow(prefs.getRecents())
    val recents: StateFlow<List<RecentFile>> = _recents.asStateFlow()

    private val _destinationUri = MutableStateFlow(prefs.destinationTreeUri)
    val destinationUri: StateFlow<String?> = _destinationUri.asStateFlow()

    private val _destinationLabel = MutableStateFlow(prefs.destinationLabel ?: "No folder selected")
    val destinationLabel: StateFlow<String> = _destinationLabel.asStateFlow()

    private val _storage = MutableStateFlow(StorageUiState())
    val storage: StateFlow<StorageUiState> = _storage.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _engine.value = ToolEngine.probe()
        }
        if (JobManager.isRunning) {
            restoreLastFile()
        } else {
            // Working copies are temporary. Remove what an earlier session left behind.
            clearPrivateTempFiles()
        }
        viewModelScope.launch {
            JobManager.status.collect { status ->
                if (status is JobStatus.Succeeded) clearLabTempFiles(status.id)
            }
        }
    }

    private var lastClearedJobId: String? = null

    /** Deletes the app-private working copies. They act as temporary files for one session. */
    private fun clearPrivateTempFiles() {
        prefs.clearLastFile()
        prefs.clearRecents()
        _recents.value = emptyList()
        inspectWorkingCopy = null
        _inspect.value = InspectUiState()
        _mux.value = MuxUiState()
        _extract.value = ExtractUiState()
        viewModelScope.launch(Dispatchers.IO) { stager.cleanup(emptySet()) }
    }

    /**
     * Deletes the working copies after a job is saved. Output settings stay, so a new import
     * keeps the chosen format, split and file name. A running job is never touched.
     */
    private fun clearLabTempFiles(jobId: String) {
        if (jobId == lastClearedJobId) return
        lastClearedJobId = jobId
        if (JobManager.isRunning) return
        prefs.clearLastFile()
        prefs.clearRecents()
        _recents.value = emptyList()
        inspectWorkingCopy = null
        _inspect.value = InspectUiState()
        val draft = _mux.value.draft
        _mux.value = MuxUiState(
            draft = draft.copy(
                sources = emptyList(),
                trackOrder = emptyList(),
                attachments = emptyList(),
                chapterFile = null,
                tagsFile = null,
                chaptersDirty = false,
            ),
        )
        _extract.value = ExtractUiState()
        viewModelScope.launch(Dispatchers.IO) {
            stager.cleanup(emptySet())
            notify("Temporary working files deleted.")
        }
    }

    override fun onCleared() {
        super.onCleared()
        // Session ended. Remove the private working copies when no job still needs them.
        // File deletion runs on its own thread because onCleared runs on the main thread.
        if (!JobManager.isRunning) {
            prefs.clearLastFile()
            prefs.clearRecents()
            val stager = stager
            Thread({ stager.cleanup(emptySet()) }, "temp-cleanup").apply { isDaemon = true }.start()
        }
    }

    /**
     * Reloads the last opened file after the app process was recreated, for example when a job
     * kept running in the background. Without this, Inspect and Extract would ask for the file again.
     */
    private fun restoreLastFile() {
        val path = prefs.lastFilePath ?: return
        if (!File(path).isFile) {
            prefs.clearLastFile()
            return
        }
        val name = prefs.lastFileName ?: File(path).name
        _inspect.value = InspectUiState(loading = true, loadingName = name, localPath = path, sourceName = name)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                loadSharedFile(path, name, File(path).length(), action = "Inspected")
                AppLog.log("Import", "Restored the last file after a restart: $path")
            } catch (e: Exception) {
                AppLog.log("Import", "Restore of the last file failed: ${e.message}")
                _inspect.value = InspectUiState(
                    error = e.message ?: "Could not reopen the last file.",
                    localPath = path,
                    sourceName = name,
                )
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Navigation, theme, engine
    // ---------------------------------------------------------------------------------------

    fun navigate(target: AppDestination) {
        _destination.value = target
        if (target == AppDestination.Inspect) inspectLabSourceIfNeeded()
    }

    /** Shows the first ready Lab source in Inspect when Inspect has no file yet. */
    private fun inspectLabSourceIfNeeded() {
        val current = _inspect.value
        if (current.info != null || current.loading || current.error != null) return
        val source = _mux.value.draft.sources.firstOrNull { it.isReady && it.info != null } ?: return
        if (!File(source.path).isFile) return
        prefs.lastFilePath = source.path
        prefs.lastFileName = source.name
        _inspect.value = InspectUiState(loading = true, loadingName = source.name, localPath = source.path, sourceName = source.name)
        viewModelScope.launch(Dispatchers.IO) {
            val engine = ensureEngine()
            if (!engine.ready) {
                _inspect.value = InspectUiState(
                    error = engine.message ?: "The native engine is not ready.",
                    localPath = source.path,
                    sourceName = source.name,
                )
                return@launch
            }
            val result = runCatching { ToolEngine.inspect(source.path, source.name, source.sizeBytes) }.getOrNull()
            if (result == null) {
                _inspect.value = InspectUiState(
                    error = "Could not inspect this file.",
                    localPath = source.path,
                    sourceName = source.name,
                )
                return@launch
            }
            inspectWorkingCopy = Prepared(source.path, source.info ?: result.info, false, null)
            _inspect.value = InspectUiState(
                loading = false,
                info = result.info,
                mediaInfo = MediaInfoProbe.read(source.path, source.name) ?: MediaInfoProbe.fromIdentification(result.info),
                tree = result.tree,
                treeError = result.treeError,
                localPath = source.path,
                sourceName = source.name,
            )
        }
    }

    fun lastImportFolder(): String? = prefs.lastImportFolder

    fun rememberImportFolder(path: String) {
        if (path.isNotBlank()) prefs.lastImportFolder = path
    }

    fun notify(text: String) {
        AppLog.log("UI", text)
        _messages.tryEmit(text)
    }

    fun refreshEngine() {
        _engine.value = _engine.value.copy(checked = false, message = "Checking the native engine…")
        viewModelScope.launch(Dispatchers.IO) {
            _engine.value = ToolEngine.probe()
            notify(
                if (_engine.value.ready) {
                    "Engine is ready: ${_engine.value.toolCount} tools" + if (_engine.value.ffmpegReady) " + FFmpeg." else "."
                } else {
                    _engine.value.message ?: "Engine check failed."
                },
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Appearance and app settings
    // ---------------------------------------------------------------------------------------

    fun setTheme(mode: ThemeMode) {
        _themeMode.value = mode
        prefs.themeMode = mode
    }

    fun setNotificationsEnabled(value: Boolean) {
        _notificationsEnabled.value = value
        prefs.notificationsEnabled = value
    }

    fun setDefaultFolderEnabled(value: Boolean) {
        _defaultFolderEnabled.value = value
        prefs.defaultFolderEnabled = value
    }

    private fun ensureEngine(): EngineStatus {
        val current = _engine.value
        if (current.checked) return current
        val probed = ToolEngine.probe()
        _engine.value = probed
        return probed
    }

    // ---------------------------------------------------------------------------------------
    // Destination folder, staging and recents
    // ---------------------------------------------------------------------------------------

    fun onDestinationPicked(uri: Uri) {
        runCatching {
            getApplication<Application>().contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val label = runCatching { DocumentFile.fromTreeUri(getApplication(), uri)?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Selected folder"
        prefs.setDestination(uri.toString(), label)
        _destinationUri.value = uri.toString()
        _destinationLabel.value = label
        notify("Output folder: $label")
    }

    /** Sets the output folder from the built-in file picker. [path] is a real folder path. */
    fun onDestinationPathPicked(path: String) {
        val dir = File(path)
        if (!dir.isDirectory) {
            notify("That folder is not available.")
            return
        }
        if (!dir.canWrite()) {
            notify("That folder is read-only. Choose another folder.")
            return
        }
        val label = FileBrowser.folderLabel(path, FileBrowser.roots(getApplication()))
        prefs.setDestination(path, label)
        _destinationUri.value = path
        _destinationLabel.value = label
        notify("Output folder: $label")
    }

    private fun addRecentInternal(info: Identification, path: String, sizeBytes: Long, action: String) {
        val recent = RecentFile(
            name = info.fileName,
            path = path,
            sizeBytes = info.sizeBytes ?: sizeBytes,
            durationMs = info.durationMs,
            trackCount = info.tracks.size,
            containerType = info.containerType,
            lastUsedMillis = System.currentTimeMillis(),
            lastAction = action,
        )
        _recents.value = prefs.addRecent(recent)
    }

    fun clearStagingAndHistory() {
        prefs.clearLastFile()
        _recents.value = prefs.clearRecents()
        _mux.value = MuxUiState()
        _inspect.value = InspectUiState()
        _extract.value = ExtractUiState()
        viewModelScope.launch(Dispatchers.IO) {
            stager.cleanup(emptySet())
            refreshStorageInfo()
            notify("Staged files and history cleared.")
        }
    }

    private fun sizeOf(target: File): Long {
        if (!target.exists()) return 0L
        if (target.isFile) return target.length()
        return runCatching {
            target.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    /** Measures the app storage: staged working copies, cache and the rest of the app data. */
    fun refreshStorageInfo() {
        _storage.update { it.copy(loading = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val dataDir = app.applicationInfo.dataDir?.let(::File) ?: app.filesDir
            val stagingDir = File(app.filesDir, "staging")
            val staged = sizeOf(stagingDir)
            val cache = sizeOf(app.cacheDir)
            val total = sizeOf(dataDir)
            val other = (total - staged - cache).coerceAtLeast(0L)
            _storage.value = StorageUiState(
                loading = false,
                stagedBytes = staged,
                cacheBytes = cache,
                otherBytes = other,
                totalBytes = total,
            )
            AppLog.log("Storage", "App storage: total=$total staged=$staged cache=$cache other=$other")
        }
    }

    /** Deletes the app cache folders (temporary job files and downloaded updates). */
    fun clearCache() {
        if (JobManager.isRunning) {
            notify("Wait for the running job to finish before clearing the cache.")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val cacheDir = getApplication<Application>().cacheDir
            var removed = 0L
            cacheDir.listFiles()?.forEach { child ->
                removed += sizeOf(child)
                runCatching { child.deleteRecursively() }
            }
            AppLog.log("Storage", "Cleared app cache: $removed bytes")
            refreshStorageInfo()
            notify("App cache cleared.")
        }
    }

    // ---------------------------------------------------------------------------------------
    // File preparation (import, optional FFmpeg conversion to Matroska)
    // ---------------------------------------------------------------------------------------

    /**
     * Builds a Matroska working copy of [path] with FFmpeg when the file is not Matroska.
     * mkvmerge can read many containers, but Lab editing, track flags and extraction need Matroska.
     */
    private fun prepareMatroska(path: String, name: String, size: Long): Prepared {
        val original = ToolEngine.inspect(path, name, size).info
        if (original.isMatroska) return Prepared(path, original, false, null)
        if (!ToolEngine.hasTool(CommandBuilder.FFMPEG)) {
            return Prepared(path, original, false, "The bundled FFmpeg tool is not available, so this ${original.containerType} file cannot be converted to Matroska.")
        }
        val base = sanitizeFileName(name.substringBeforeLast('.', name)).ifBlank { "converted" }
        val outPath = File(File(path).parentFile, "conv_${UUID.randomUUID().toString().take(6)}_$base.mkv").absolutePath
        val error = ToolEngine.convertToMatroska(path, outPath)
        if (error != null) {
            runCatching { File(outPath).delete() }
            return Prepared(path, original, false, "FFmpeg could not convert ${original.containerType} to Matroska. $error")
        }
        val convertedInfo = runCatching { ToolEngine.inspect(outPath, name, null).info }.getOrNull()
        if (convertedInfo == null || convertedInfo.tracks.isEmpty()) {
            runCatching { File(outPath).delete() }
            return Prepared(path, original, false, "The converted Matroska file could not be read.")
        }
        AppLog.log("Import", "Converted $name (${original.containerType}) to Matroska with FFmpeg: $outPath")
        return Prepared(outPath, convertedInfo.copy(fileName = name), true, null)
    }

    // ---------------------------------------------------------------------------------------
    // Lab (mux, edit, extract in one workspace)
    // ---------------------------------------------------------------------------------------

    private fun updateSource(id: String, transform: (SourceDraft) -> SourceDraft) {
        _mux.update { state ->
            val updated = state.draft.sources.map { if (it.id == id) transform(it) else it }
            state.copy(draft = state.draft.copy(sources = updated))
        }
    }

    private fun baseNameOf(name: String): String = name.substringBeforeLast('.', name).ifBlank { name }

    fun addMuxSources(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val engine = ensureEngine()
            for (uri in uris) {
                val id = UUID.randomUUID().toString()
                val meta = stager.queryMeta(uri)
                val displayName = meta.name
                val size = meta.sizeBytes ?: 0L
                _mux.update { state ->
                    val draft = state.draft
                    val first = draft.sources.isEmpty()
                    draft.copy(
                        sources = draft.sources + SourceDraft(
                            id = id,
                            path = "",
                            name = displayName,
                            sizeBytes = size,
                            preparing = true,
                        ),
                        outputName = if (first && draft.outputName.isBlank()) sanitizeFileName(baseNameOf(displayName)) else draft.outputName,
                    ).let { state.copy(draft = it) }
                }
                try {
                    val staged = stager.stage(uri, meta) { progress ->
                        updateSource(id) { it.copy(copyProgress = progress) }
                    }
                    if (_mux.value.draft.sources.none { it.id == id }) {
                        stager.deleteQuietly(staged.path)
                        continue
                    }
                    updateSource(id) {
                        it.copy(path = staged.path, name = staged.name, sizeBytes = staged.sizeBytes, preparing = true, copyProgress = 1f)
                    }
                    if (!engine.ready) {
                        updateSource(id) {
                            it.copy(preparing = false, error = "The native engine is not ready: ${engine.message ?: "unavailable"}")
                        }
                        continue
                    }
                    updateSource(id) { it.copy(preparing = true) }
                    val prepared = try {
                        prepareMatroska(staged.path, staged.name, staged.sizeBytes)
                    } catch (e: Exception) {
                        updateSource(id) {
                            it.copy(preparing = false, error = e.message ?: "Could not read this file.")
                        }
                        continue
                    }
                    val info = prepared.info
                    if (info.tracks.isEmpty()) {
                        updateSource(id) {
                            it.copy(
                                preparing = false,
                                info = info,
                                error = prepared.convertError ?: info.errors.firstOrNull() ?: "No media tracks were found in this file.",
                            )
                        }
                        continue
                    }
                    val usePath = if (prepared.converted) prepared.path else staged.path
                    updateSource(id) {
                        it.copy(
                            preparing = false,
                            error = null,
                            path = usePath,
                            info = info,
                            tracks = buildTrackDrafts(info.tracks),
                        )
                    }
                    // Fill the chapter editor from the first file that has chapters.
                    _mux.update { state ->
                        if (state.chapters.isEmpty() && !state.draft.chaptersDirty && info.chapters.isNotEmpty()) {
                            state.copy(chapters = info.chapters.map { ChapterDraft(it.startMs, it.endMs, it.title) })
                        } else state
                    }
                    addRecentInternal(info, staged.path, staged.sizeBytes, "Added to Mux")
                } catch (e: Exception) {
                    updateSource(id) {
                        it.copy(preparing = false, error = e.message ?: "Could not read this file.")
                    }
                } finally {
                    syncExtract()
                }
            }
        }
    }

    /** Adds an already prepared file (from Inspect) to the Lab as a new source. */
    private fun addPreparedSource(prepared: Prepared, name: String, sizeBytes: Long) {
        if (_mux.value.draft.sources.any { it.path == prepared.path }) return
        val id = UUID.randomUUID().toString()
        val info = prepared.info
        _mux.update { state ->
            val draft = state.draft
            val first = draft.sources.isEmpty()
            val source = SourceDraft(
                id = id,
                path = prepared.path,
                name = name,
                sizeBytes = sizeBytes,
                info = info,
                tracks = buildTrackDrafts(info.tracks),
                preparing = false,
                error = if (info.tracks.isEmpty()) "No media tracks were found in this file." else null,
            )
            val updated = draft.copy(
                sources = draft.sources + source,
                outputName = if (first && draft.outputName.isBlank()) sanitizeFileName(baseNameOf(name)) else draft.outputName,
            )
            if (state.chapters.isEmpty() && !draft.chaptersDirty && info.chapters.isNotEmpty()) {
                state.copy(draft = updated, chapters = info.chapters.map { ChapterDraft(it.startMs, it.endMs, it.title) })
            } else {
                state.copy(draft = updated)
            }
        }
        syncExtract()
    }

    fun removeMuxSource(id: String) {
        val removed = _mux.value.draft.sources.firstOrNull { it.id == id }
        _mux.update { state ->
            val draft = state.draft
            state.copy(
                draft = draft.copy(
                    sources = draft.sources.filterNot { it.id == id },
                    trackOrder = draft.trackOrder.filterNot { it.sourceId == id },
                ),
            )
        }
        removed?.path?.takeIf { it.isNotBlank() }?.let { releaseSourceFile(it) }
        syncExtract()
    }

    /**
     * Drops a Lab working copy that is no longer used. Inspect, Extract and the recent list share
     * the same file, so they let go of it too. The file is then deleted from staging.
     */
    private fun releaseSourceFile(path: String) {
        if (_mux.value.draft.sources.any { it.path == path }) return
        val inspectState = _inspect.value
        if (inspectState.localPath == path || inspectWorkingCopy?.path == path) {
            inspectWorkingCopy = null
            _inspect.value = InspectUiState()
            if (prefs.lastFilePath == path) prefs.clearLastFile()
        }
        if (_recents.value.any { it.path == path }) {
            _recents.value = prefs.removeRecent(path)
        }
        stager.deleteQuietly(path)
    }

    private fun deleteIfUnused(path: String) {
        val used = prefs.getRecents().any { it.path == path }
        if (!used) stager.deleteQuietly(path)
    }

    private fun stageAuxFile(uri: Uri): ExtraFileDraft {
        val staged = stager.stage(uri)
        return ExtraFileDraft(staged.path, staged.name)
    }

    fun addMuxChapter(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = stageAuxFile(uri)
                _mux.update { state -> state.copy(draft = state.draft.copy(chapterFile = file, chaptersDirty = false)) }
            } catch (e: Exception) {
                notify(e.message ?: "Could not read the chapter file.")
            }
        }
    }

    fun addMuxTags(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = stageAuxFile(uri)
                _mux.update { state -> state.copy(draft = state.draft.copy(tagsFile = file)) }
            } catch (e: Exception) {
                notify(e.message ?: "Could not read the tags file.")
            }
        }
    }

    fun addMuxAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            for (uri in uris) {
                try {
                    val staged = stager.stage(uri)
                    val draft = AttachmentDraft(UUID.randomUUID().toString(), staged.path, staged.name, staged.sizeBytes)
                    _mux.update { state -> state.copy(draft = state.draft.copy(attachments = state.draft.attachments + draft)) }
                } catch (e: Exception) {
                    notify(e.message ?: "Could not read the attachment.")
                }
            }
        }
    }

    fun removeMuxChapter() {
        _mux.value.draft.chapterFile?.path?.let { stager.deleteQuietly(it) }
        _mux.update { state -> state.copy(draft = state.draft.copy(chapterFile = null)) }
    }

    fun removeMuxTags() {
        _mux.value.draft.tagsFile?.path?.let { stager.deleteQuietly(it) }
        _mux.update { state -> state.copy(draft = state.draft.copy(tagsFile = null)) }
    }

    fun removeMuxAttachment(id: String) {
        val target = _mux.value.draft.attachments.firstOrNull { it.id == id }
        _mux.update { state -> state.copy(draft = state.draft.copy(attachments = state.draft.attachments.filterNot { it.id == id })) }
        target?.path?.let { stager.deleteQuietly(it) }
    }

    fun setLabTab(index: Int) {
        _mux.update { it.copy(tab = index) }
        if (index == 4) syncExtract()
    }

    private fun extractStateFor(source: SourceDraft): ExtractUiState {
        val info = source.info ?: return ExtractUiState()
        return ExtractUiState(
            info = info,
            sourceId = source.id,
            sourcePath = source.path,
            sourceName = source.name,
            selectedTrackIds = info.tracks.map { it.id }.toSet(),
            selectedTimestampIds = emptySet(),
            selectedAttachmentIds = info.attachments.map { it.id }.toSet(),
            wantChapters = info.chapters.isNotEmpty(),
            wantTags = info.tracks.isNotEmpty() || info.attachments.isNotEmpty(),
        )
    }

    /** Extract uses the Lab sources. Rebuild its state when the selected source is new or removed. */
    private fun syncExtract() {
        val sources = _mux.value.draft.sources
        val ready = sources.filter { it.isReady && it.info != null }
        val current = _extract.value
        val keep = ready.firstOrNull { it.id == current.sourceId }
        if (keep != null) {
            if (current.info === keep.info) return
            _extract.value = extractStateFor(keep)
            return
        }
        val next = ready.firstOrNull()
        if (next != null) {
            _extract.value = extractStateFor(next)
            return
        }
        val firstError = sources.firstOrNull { it.error != null }
        if (current.info != null || current.sourceId != null || current.loading || firstError != null) {
            _extract.value = ExtractUiState(
                loading = false,
                error = firstError?.let { "${it.name}: ${it.error}" },
                sourceName = sources.firstOrNull()?.name,
            )
        }
    }

    fun selectExtractSource(id: String) {
        val source = _mux.value.draft.sources.firstOrNull { it.id == id && it.isReady && it.info != null } ?: return
        _extract.value = extractStateFor(source)
    }

    fun updateMuxDraft(transform: (MuxDraft) -> MuxDraft) {
        _mux.update { state -> state.copy(draft = transform(state.draft)) }
    }

    fun updateTrack(sourceId: String, trackId: Int, transform: (TrackDraft) -> TrackDraft) {
        _mux.update { state ->
            val sources = state.draft.sources.map { source ->
                if (source.id != sourceId) source else source.copy(
                    tracks = source.tracks.map { track -> if (track.trackId == trackId) transform(track) else track },
                )
            }
            state.copy(draft = state.draft.copy(sources = sources))
        }
    }

    fun setAllTracks(sourceId: String, included: Boolean) {
        _mux.update { state ->
            val sources = state.draft.sources.map { source ->
                if (source.id != sourceId) source else source.copy(tracks = source.tracks.map { it.copy(included = included) })
            }
            state.copy(draft = state.draft.copy(sources = sources))
        }
    }

    fun setAllLabTracks(included: Boolean) {
        _mux.update { state ->
            val sources = state.draft.sources.map { source ->
                source.copy(tracks = source.tracks.map { it.copy(included = included) })
            }
            state.copy(draft = state.draft.copy(sources = sources))
        }
    }

    /** Moves a track in the output order. [from] and [to] are indexes in the full ordered list. */
    fun moveLabTrack(from: Int, to: Int) {
        _mux.update { state ->
            val order = state.draft.orderedTracks.map { TrackRef(it.first.id, it.second.trackId) }.toMutableList()
            if (from !in order.indices || to !in order.indices || from == to) return@update state
            val moved = order.removeAt(from)
            order.add(to, moved)
            state.copy(draft = state.draft.copy(trackOrder = order))
        }
    }

    // ---- Chapter editor in the Lab ----

    fun updateLabChapter(index: Int, transform: (ChapterDraft) -> ChapterDraft) {
        _mux.update { state ->
            if (index !in state.chapters.indices) state else state.copy(
                chapters = state.chapters.mapIndexed { i, chapter -> if (i == index) transform(chapter) else chapter },
                draft = state.draft.copy(chaptersDirty = true),
            )
        }
    }

    fun addLabChapter() {
        _mux.update { state ->
            val last = state.chapters.lastOrNull()
            val start = last?.let { it.endMs ?: (it.startMs + 60_000L) } ?: 0L
            state.copy(
                chapters = state.chapters + ChapterDraft(start, start + 60_000L, "Chapter ${state.chapters.size + 1}"),
                draft = state.draft.copy(chaptersDirty = true),
            )
        }
    }

    fun removeLabChapter(index: Int) {
        _mux.update { state ->
            if (index !in state.chapters.indices) state else state.copy(
                chapters = state.chapters.filterIndexed { i, _ -> i != index },
                draft = state.draft.copy(chaptersDirty = true),
            )
        }
    }

    fun resetLabChapters() {
        _mux.update { state ->
            val info = state.draft.sources.firstOrNull { it.isReady && it.info != null }?.info
            state.copy(
                chapters = info?.chapters?.map { ChapterDraft(it.startMs, it.endMs, it.title) }.orEmpty(),
                draft = state.draft.copy(chaptersDirty = false),
            )
        }
    }

    fun previewLabCommand(): String {
        val state = _mux.value
        val base = CommandBuilder.previewMuxCommand(state.draft, _destinationLabel.value)
        return if (state.draft.needsFfmpeg) {
            base + "\n" + CommandBuilder.previewFfmpegCommand(state.draft, _destinationLabel.value)
        } else base
    }

    fun startMux() {
        val state = _mux.value
        val draft = state.draft
        val engine = _engine.value
        val treeUri = _destinationUri.value
        val error = when {
            !engine.ready -> "The native engine is not ready. Open Settings → Engine."
            draft.needsFfmpeg && !engine.ffmpegReady -> "FFmpeg is not available, so ${draft.finalExportFormat.label} output cannot be written. Choose a Matroska format."
            else -> draft.validationError()
        }
        if (error != null) {
            notify(error)
            return
        }
        if (treeUri.isNullOrBlank()) {
            notify("Choose an output folder first.")
            return
        }

        val finalName = draft.outputFileName
        val needsFfmpeg = draft.needsFfmpeg
        val muxedName = if (needsFfmpeg) "muxed.mkv" else finalName

        val chaptersXml: String?
        val chaptersToken: String?
        val dropChapters: Boolean
        when {
            !draft.chaptersDirty -> {
                chaptersXml = null
                chaptersToken = null
                dropChapters = false
            }
            state.chapters.isEmpty() -> {
                chaptersXml = null
                chaptersToken = null
                dropChapters = true
            }
            else -> {
                chaptersXml = buildChaptersXml(state.chapters)
                chaptersToken = "__CHAPTERS_XML__"
                dropChapters = false
            }
        }

        val args = CommandBuilder.buildMuxCommand(
            draft = draft,
            outputPath = "__OUTPUT__",
            chaptersXmlToken = chaptersToken,
            dropChapters = dropChapters,
        )
        val convertArgs = if (needsFfmpeg) {
            CommandBuilder.buildFfmpegArgs(
                inputPath = "__MUXED__",
                outputPath = "__JOB_DIR__/$finalName",
                format = draft.finalExportFormat,
                hasSubtitles = CommandBuilder.hasIncludedSubtitles(draft),
            )
        } else null

        val request = JobRequest(
            kind = JobKind.Mux,
            tool = CommandBuilder.MKVMERGE,
            args = args,
            displayCommand = previewLabCommand(),
            outputTreeUri = treeUri,
            copyPlan = if (needsFfmpeg) {
                listOf(CopyItem("__JOB_DIR__/$finalName", finalName, mimeForName(finalName)))
            } else emptyList(),
            chaptersXml = chaptersXml,
            outputFileName = muxedName,
            title = finalName,
            convertTool = if (needsFfmpeg) CommandBuilder.FFMPEG else null,
            convertArgs = convertArgs,
        )
        if (JobManager.start(request)) {
            setLabTab(4)
        } else {
            notify("Another job is still running. Wait for it to finish or cancel it.")
        }
    }

    fun clearMuxWorkspace() {
        val draft = _mux.value.draft
        val paths = draft.sources.map { it.path }.filter { it.isNotBlank() }
        draft.attachments.forEach { stager.deleteQuietly(it.path) }
        draft.chapterFile?.let { stager.deleteQuietly(it.path) }
        draft.tagsFile?.let { stager.deleteQuietly(it.path) }
        _mux.value = MuxUiState()
        _extract.value = ExtractUiState()
        // Inspect shares the Lab working copies, so it is emptied together with the Lab.
        val inspectState = _inspect.value
        if (inspectState.info != null || inspectState.localPath != null || inspectWorkingCopy != null || inspectState.loading) {
            inspectWorkingCopy = null
            _inspect.value = InspectUiState()
            prefs.clearLastFile()
        }
        paths.forEach { path ->
            if (_recents.value.any { it.path == path }) _recents.value = prefs.removeRecent(path)
            stager.deleteQuietly(path)
        }
        notify("Mux files cleared.")
    }

    // ---------------------------------------------------------------------------------------
    // Inspect
    // ---------------------------------------------------------------------------------------

    fun inspectUri(uri: Uri) {
        _destination.value = AppDestination.Inspect
        _inspect.value = InspectUiState(loading = true)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val meta = stager.queryMeta(uri)
                _inspect.update { if (it.loading) it.copy(loadingName = meta.name) else it }
                val engine = ensureEngine()
                if (!engine.ready) throw IllegalStateException(engine.message ?: "The native engine is not ready.")
                val staged = stager.stage(uri, meta)
                AppLog.log("Import", "Staged ${staged.name} from Inspect")
                loadSharedFile(staged.path, staged.name, staged.sizeBytes, action = "Inspected")
            } catch (e: Exception) {
                AppLog.log("Import", "Inspect import failed: ${e.message}")
                _inspect.value = InspectUiState(error = e.message ?: "Could not inspect this file.")
            }
        }
    }

    /** Opens what the link screen produced: a partial copy to inspect, or a downloaded file. */
    fun openLinkResult(result: LinkResult, note: String?) {
        _destination.value = AppDestination.Inspect
        _inspect.value = InspectUiState(loading = true, loadingName = result.name)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val engine = ensureEngine()
                if (!engine.ready) throw IllegalStateException(engine.message ?: "The native engine is not ready.")
                if (result.action == LinkAction.INSPECT) {
                    val sample = File(result.path)
                    try {
                        val info = ToolEngine.inspect(result.path, result.name, sample.length(), withTree = false)
                        val media = MediaInfoProbe.read(result.path, result.name)
                        inspectWorkingCopy = null
                        _inspect.value = InspectUiState(
                            info = info.info.copy(fileName = result.name),
                            mediaInfo = media ?: MediaInfoProbe.fromIdentification(info.info),
                            treeError = info.treeError,
                            sourceName = result.name,
                            remote = result.source,
                            note = note,
                        )
                    } finally {
                        sample.delete()
                    }
                } else {
                    val staged = stager.adopt(result.path, result.name)
                    loadSharedFile(staged.path, staged.name, staged.sizeBytes, action = "Downloaded")
                    if (result.action == LinkAction.EXTRACT) inspectToExtract() else inspectToLab()
                }
            } catch (e: Exception) {
                AppLog.log("Link", "Could not open ${result.name}: ${e.message}")
                _inspect.value = InspectUiState(error = e.message ?: "Could not read this file.")
            }
        }
    }

    /** Opens a file from the Lab: adds it to the Lab workspace, then shows it in Inspect. */
    fun openInLab(uri: Uri) {
        _destination.value = AppDestination.Lab
        viewModelScope.launch(Dispatchers.IO) {
            addMuxSources(listOf(uri))
            _mux.update { it.copy(tab = 0) }
        }
    }

    /**
     * Loads one file into Inspect. Nothing is added to Mux here: that happens only when the
     * user taps a button. Non-Matroska files get a Matroska working copy first.
     */
    private fun loadSharedFile(path: String, name: String, size: Long, action: String) {
        prefs.lastFilePath = path
        prefs.lastFileName = name
        val result: Inspection = ToolEngine.inspect(path, name, size)
        val info = result.info
        val preparedBase = runCatching { prepareMatroska(path, name, size) }.getOrElse { e ->
            Prepared(path, info, false, e.message ?: "Could not prepare the file.")
        }
        val existing = _mux.value.draft.sources.firstOrNull { it.path == preparedBase.path }
            ?: _mux.value.draft.sources.firstOrNull { it.isReady && it.name == name && it.sizeBytes == size }
        val prepared: Prepared
        if (existing != null) {
            if (preparedBase.path != existing.path) deleteIfUnused(preparedBase.path)
            prepared = Prepared(
                path = existing.path,
                info = existing.info ?: preparedBase.info,
                converted = preparedBase.converted,
                convertError = preparedBase.convertError,
            )
        } else {
            prepared = preparedBase
        }
        inspectWorkingCopy = prepared
        val mediaInfo = MediaInfoProbe.read(path, name) ?: MediaInfoProbe.fromIdentification(info)

        _inspect.value = InspectUiState(
            loading = false,
            info = info,
            mediaInfo = mediaInfo,
            tree = result.tree,
            treeError = result.treeError,
            localPath = path,
            sourceName = name,
            convertedWithFfmpeg = prepared.converted,
            conversionError = if (info.isMatroska) null else prepared.convertError,
        )
        if (existing != null) _extract.value = extractStateFor(existing)
        if (info.tracks.isNotEmpty() || info.containerType != "Unknown container") {
            addRecentInternal(info, path, size, action)
        }
        AppLog.log(
            "Import",
            "Loaded $name (${size} bytes) container=${info.containerType} tracks=${info.tracks.size} attachments=${info.attachments.size} converted=${prepared.converted} path=$path",
        )
    }

    fun setInspectTab(index: Int) {
        _inspect.update { it.copy(tab = index) }
    }

    /** Adds the inspected file (or its Matroska working copy) to Mux, once. */
    private fun addInspectedToMux(): SourceDraft? {
        val state = _inspect.value
        val info = state.info ?: return null
        val path = state.localPath ?: return null
        val prepared = inspectWorkingCopy ?: Prepared(path, info, false, null)
        if (_mux.value.draft.sources.none { it.path == prepared.path }) {
            addPreparedSource(prepared, state.sourceName ?: info.fileName, info.sizeBytes ?: File(path).length())
        }
        return _mux.value.draft.sources.firstOrNull { it.path == prepared.path }
    }

    fun inspectToLab() {
        addInspectedToMux() ?: return
        _mux.update { it.copy(tab = 0) }
        _destination.value = AppDestination.Lab
    }

    fun inspectToExtract() {
        val source = addInspectedToMux() ?: return
        if (source.info != null) _extract.value = extractStateFor(source)
        _destination.value = AppDestination.Lab
        _mux.update { it.copy(tab = 4) }
    }

    /** Writes a log file into a folder picked with the built-in file picker. */
    fun saveLogFile(file: File, text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val parent = file.parentFile ?: error("The folder is not available.")
                if (!parent.isDirectory) error("The folder is not available.")
                if (!parent.canWrite()) error("The folder is read-only.")
                val bytes = text.toByteArray(Charsets.UTF_8)
                FileOutputStream(file).use { out ->
                    out.write(bytes)
                    out.flush()
                    runCatching { out.fd.sync() }
                }
                file.length()
            }
            result.onSuccess { size ->
                AppLog.log("Log", "Saved log ${file.absolutePath} ($size bytes)")
                notify("Log saved: ${file.name}")
            }.onFailure { e ->
                AppLog.log("Log", "Could not save log ${file.absolutePath}: ${e.message}")
                notify("Could not save the log file: ${e.message}")
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Extract
    // ---------------------------------------------------------------------------------------

    fun toggleExtractTrack(id: Int) {
        _extract.update { it.copy(selectedTrackIds = it.selectedTrackIds.toggle(id)) }
    }

    fun toggleExtractTimestamps(id: Int) {
        _extract.update { it.copy(selectedTimestampIds = it.selectedTimestampIds.toggle(id)) }
    }

    fun toggleExtractAttachment(id: Int) {
        _extract.update { it.copy(selectedAttachmentIds = it.selectedAttachmentIds.toggle(id)) }
    }

    fun setExtractChapters(value: Boolean) {
        _extract.update { it.copy(wantChapters = value) }
    }

    fun setExtractTags(value: Boolean) {
        _extract.update { it.copy(wantTags = value) }
    }

    fun setAllExtractTracks(selected: Boolean) {
        _extract.update { state ->
            val ids = state.info?.tracks?.map { it.id }?.toSet().orEmpty()
            state.copy(selectedTrackIds = if (selected) ids else emptySet())
        }
    }

    private fun Set<Int>.toggle(id: Int): Set<Int> = if (id in this) this - id else this + id

    fun currentExtractPlan(): List<CommandBuilder.ExtractOutput> {
        val state = _extract.value
        val info = state.info ?: return emptyList()
        return CommandBuilder.planExtraction(
            info = info,
            baseName = state.sourceName ?: info.fileName,
            selectedTrackIds = state.selectedTrackIds,
            selectedTimestampIds = state.selectedTimestampIds,
            selectedAttachmentIds = state.selectedAttachmentIds,
            wantChapters = state.wantChapters,
            wantTags = state.wantTags,
        )
    }

    fun previewExtractCommand(): String {
        val state = _extract.value
        val sourcePath = state.sourcePath ?: return ""
        return CommandBuilder.previewExtractCommand(
            sourcePath = sourcePath,
            sourceName = state.sourceName ?: "source.mkv",
            outputs = currentExtractPlan(),
            destinationLabel = _destinationLabel.value,
        )
    }

    fun startExtract() {
        val state = _extract.value
        val info = state.info
        val sourcePath = state.sourcePath
        val treeUri = _destinationUri.value
        when {
            !_engine.value.ready -> notify("The native engine is not ready.")
            info == null || sourcePath == null -> notify("Choose a file first.")
            treeUri.isNullOrBlank() -> notify("Choose an output folder first.")
            else -> {
                val plan = currentExtractPlan()
                if (plan.isEmpty()) {
                    notify("Select at least one track, attachment, chapter or tag set.")
                    return
                }
                val args = CommandBuilder.buildExtractCommand(sourcePath, plan, outputDir = "__JOB_DIR__")
                val request = JobRequest(
                    kind = JobKind.Extract,
                    tool = CommandBuilder.MKVEXTRACT,
                    args = args,
                    displayCommand = previewExtractCommand(),
                    outputTreeUri = treeUri,
                    copyPlan = plan.map { CopyItem("__JOB_DIR__/${it.displayName}", it.displayName, it.mimeType) },
                    title = state.sourceName ?: info.fileName,
                )
                if (!JobManager.start(request)) {
                    notify("Another job is still running. Wait for it to finish or cancel it.")
                }
            }
        }
    }

    private fun mimeForName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mka" -> "audio/x-matroska"
        "mks" -> "application/x-matroska"
        "mk3d" -> "video/x-matroska-3d"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "ts" -> "video/mp2t"
        "m4a" -> "audio/mp4"
        "avi" -> "video/x-msvideo"
        "flv" -> "video/x-flv"
        "ogg" -> "audio/ogg"
        else -> "application/octet-stream"
    }
}
