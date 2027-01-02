// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui

import com.krish.subextractor.WorkflowDialog
import com.krish.subextractor.WifiDropDialog
import com.krish.subextractor.BatchDialog
import com.krish.subextractor.EditorDialog
import com.krish.subextractor.PlayerDialog
import com.krish.subextractor.TasksScreen
import com.krish.subextractor.ToolsScreen
import com.krish.subextractor.ToolsPlace
import com.krish.subextractor.PresetsScreen
import com.krish.subextractor.SearchDialog
import com.krish.subextractor.AppDrawer
import com.krish.subextractor.RunningStrip
import com.krish.subextractor.UpdateStrip
import com.krish.subextractor.Job
import com.krish.subextractor.Jobs
import com.krish.subextractor.ui.theme.Accent
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.HourglassEmpty
import com.krish.subextractor.listedTools
import com.krish.subextractor.runningCount
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.krish.subextractor.StudioDialogs
import com.krish.subextractor.PairDialog
import com.krish.subextractor.ToolJobs
import com.krish.subextractor.ToolsDialog
import com.krish.subextractor.Batch
import com.krish.subextractor.LinkAction
import com.krish.subextractor.LinkDialog
import com.krish.subextractor.Links
import com.krish.subextractor.core.LinkFile
import android.Manifest
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import com.krish.subextractor.ui.components.LocalOpenSettings
import com.krish.subextractor.ui.theme.MuxenTheme
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Subtitles
import com.krish.subextractor.AboutScreen
import com.krish.subextractor.HomeScreen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.krish.subextractor.SubtitleScreen
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.krish.subextractor.data.FileBrowser
import com.krish.subextractor.job.JobManager
import com.krish.subextractor.job.JobStatus
import com.krish.subextractor.log.CrashLogger
import com.krish.subextractor.ui.components.AppBackground
import com.krish.subextractor.ui.components.FilePickerDialog
import com.krish.subextractor.ui.components.PickerMode
import com.krish.subextractor.ui.screens.InspectScreen
import com.krish.subextractor.ui.screens.JobLiveLogScreen
import com.krish.subextractor.ui.screens.JobResultScreen
import com.krish.subextractor.ui.screens.LabScreen
import com.krish.subextractor.ui.screens.SettingsScreen
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One open request for the built-in file picker. */
private data class PickerRequest(
    val title: String,
    val mode: PickerMode,
    val systemLaunch: (() -> Unit)? = null,
    val onFiles: (List<Uri>) -> Unit = {},
    val onFolderPath: ((String) -> Unit)? = null,
)

private fun destinationIcon(destination: AppDestination): ImageVector = when (destination) {
    AppDestination.Home -> Icons.Rounded.Home
    AppDestination.Tools -> Icons.Rounded.Build
    AppDestination.Tasks -> Icons.Rounded.HourglassEmpty
    AppDestination.Presets -> Icons.Rounded.Bookmarks
    AppDestination.Subtitles -> Icons.Rounded.Subtitles
    AppDestination.Lab -> Icons.Rounded.Tune
    AppDestination.Inspect -> Icons.Rounded.Search
    AppDestination.Settings -> Icons.Rounded.Settings
    AppDestination.About -> Icons.Rounded.Info
}

private val TABS = AppDestination.entries.filter { it.inBar }

@Composable
fun MkvAppRoot(viewModel: AppViewModel) {
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val context = LocalContext.current
    remember { Accent.also { it.load(context) } }
    MuxenTheme(themeMode) { AppShell(viewModel) }
}

@Composable
private fun AppShell(viewModel: AppViewModel) {
    val context = LocalContext.current
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    // Only collect finished jobs here so job progress does not recompose the whole app shell.
    val terminalFlow = remember {
        JobManager.status
            .map<JobStatus, JobStatus?> { status ->
                when (status) {
                    is JobStatus.Succeeded, is JobStatus.Failed, is JobStatus.Cancelled -> status
                    else -> null
                }
            }
            .distinctUntilChanged()
    }
    val terminalStatus by terminalFlow.collectAsStateWithLifecycle(initialValue = null)
    val snackbarHostState = remember { SnackbarHostState() }
    var dismissedJobId by remember { mutableStateOf<String?>(null) }
    var pendingSaveLogText by remember { mutableStateOf<String?>(null) }
    var pendingSaveLogName by remember { mutableStateOf("") }
    var crashLog by remember { mutableStateOf(CrashLogger.pendingCrash(context)) }
    var pickerRequest by remember { mutableStateOf<PickerRequest?>(null) }
    var storageAccess by remember { mutableStateOf(FileBrowser.hasStorageAccess(context)) }
    var hiddenLiveJobId by rememberSaveable { mutableStateOf<String?>(null) }
    // Only the running job id is read here, so progress updates do not redraw the app shell.
    val runningJobId by remember {
        JobManager.status
            .map<JobStatus, String?> { (it as? JobStatus.Running)?.id }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = (JobManager.status.value as? JobStatus.Running)?.id)

    // Read permissions and battery state again every time the app comes back.
    var notificationsGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var batteryOptimized by remember { mutableStateOf(isBatteryOptimized(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsGranted = hasNotificationPermission(context)
                batteryOptimized = isBatteryOptimized(context)
                storageAccess = FileBrowser.hasStorageAccess(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsGranted = hasNotificationPermission(context)
    }
    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission(context)) {
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
    fun openNotificationSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
        }
    }
    fun disableBatteryOptimization() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
            )
        }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    val legacyStoragePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        storageAccess = FileBrowser.hasStorageAccess(context)
    }
    fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            FileBrowser.openStorageAccessSettings(context)
        } else {
            runCatching {
                legacyStoragePermission.launch(
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                )
            }
        }
    }

    val pickInspect = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.inspectUri(uri)
    }
    val pickLabSources = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        viewModel.addMuxSources(uris)
    }
    val pickLabSingleSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.addMuxSources(listOf(uri))
    }
    val pickLabChapter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.addMuxChapter(uri)
    }
    val pickLabTags = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.addMuxTags(uri)
    }
    val pickLabAttachments = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        viewModel.addMuxAttachments(uris)
    }
    var pendingAfterDestination by remember { mutableStateOf<(() -> Unit)?>(null) }
    val pickDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            viewModel.onDestinationPicked(uri)
            val action = pendingAfterDestination
            pendingAfterDestination = null
            action?.invoke()
        } else {
            pendingAfterDestination = null
        }
    }
    fun chooseDestination(action: (() -> Unit)? = null) {
        pendingAfterDestination = action
        storageAccess = FileBrowser.hasStorageAccess(context)
        pickerRequest = PickerRequest(
            title = "Choose an output folder",
            mode = PickerMode.Folder,
            systemLaunch = { runCatching { pickDestination.launch(null) } },
            onFolderPath = { path ->
                viewModel.onDestinationPathPicked(path)
                val pending = pendingAfterDestination
                pendingAfterDestination = null
                pending?.invoke()
            },
        )
    }
    fun openFilePicker(
        title: String,
        mode: PickerMode,
        systemLaunch: () -> Unit,
        onFiles: (List<Uri>) -> Unit,
    ) {
        storageAccess = FileBrowser.hasStorageAccess(context)
        pickerRequest = PickerRequest(
            title = title,
            mode = mode,
            systemLaunch = systemLaunch,
            onFiles = onFiles,
        )
    }
    fun startWithDestinationCheck(block: () -> Unit) {
        val useDefault = viewModel.defaultFolderEnabled.value && !viewModel.destinationUri.value.isNullOrBlank()
        if (useDefault) {
            askNotifications()
            block()
        } else {
            chooseDestination {
                askNotifications()
                block()
            }
        }
    }

    // Logs save into a real folder picked with the built-in file picker, not the stock file manager.
    fun launchSaveLog(text: String) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        pendingSaveLogText = text
        pendingSaveLogName = "muxen-log-$stamp.txt"
        storageAccess = FileBrowser.hasStorageAccess(context)
        pickerRequest = PickerRequest(
            title = "Choose a folder to save the log",
            mode = PickerMode.Folder,
            onFolderPath = { path ->
                val logText = pendingSaveLogText
                val fileName = pendingSaveLogName
                pendingSaveLogText = null
                if (logText != null && fileName.isNotBlank()) {
                    viewModel.saveLogFile(File(path, fileName), logText)
                }
            },
        )
    }

    val link by Links.state.collectAsStateWithLifecycle()
    LaunchedEffect(link.result) {
        link.result?.let {
            Links.consumeResult()
            viewModel.openLinkResult(it, link.message)
        }
    }
    val startLink: (LinkFile, LinkAction) -> Unit = { file, action ->
        askNotifications()
        if (action == LinkAction.EXTRACT) {
            Links.loadTracks(context, file)
        } else {
            Links.start(context, listOf(file), action)
        }
    }
    LinkDialog(askNotifications = { askNotifications() })
    BatchDialog(askNotifications = { askNotifications() })
    EditorDialog()
    WifiDropDialog()
    // Before the tool page, so a tool opened from a workflow step sits on top of it.
    WorkflowDialog(askNotifications = { askNotifications() })
    ToolsDialog(askNotifications = { askNotifications() })
    PlayerDialog()
    var searching by remember { mutableStateOf<String?>(null) }
    searching?.let { SearchDialog(it, onClose = { searching = null }) }
    StudioDialogs()
    PairDialog()

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    var lastTab by rememberSaveable { mutableStateOf(AppDestination.Home) }
    LaunchedEffect(destination) { if (destination.isTab) lastTab = destination }
    val tab = if (destination.isTab) destination else lastTab
    // Keeps scroll positions and open sections of each tab while another one is shown.
    val tabStates = rememberSaveableStateHolder()

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = drawer,
        // No swipe to open; the menu button does that.
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            AppDrawer(
                open = drawer.isOpen,
                onPurge = viewModel::clearCache,
                onSettings = { viewModel.navigate(AppDestination.Settings) },
                onAbout = { viewModel.navigate(AppDestination.About) },
                onClose = { scope.launch { drawer.close() } },
            )
        },
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
        AppBackground {
            CompositionLocalProvider(LocalOpenSettings provides { viewModel.navigate(AppDestination.Settings) }) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.navigationBars)) {
                        tabStates.SaveableStateProvider(tab.name) {
                            when (tab) {
                                AppDestination.Home -> HomeScreen(
                                    onMenu = { scope.launch { drawer.open() } },
                                    onSearch = { searching = it },
                                    onSettings = { viewModel.navigate(AppDestination.Settings) },
                                    onOcr = { viewModel.navigate(AppDestination.Subtitles) },
                                    onHub = { hub ->
                                        ToolsPlace.hub = hub
                                        scope.launch { ToolsPlace.list.scrollToItem(0) }
                                        viewModel.navigate(AppDestination.Tools)
                                    },
                                    onPasteLink = Links::show,
                                    onBatch = Batch::show,
                                    onInspect = viewModel::inspectUri,
                                    onMux = { uri ->
                                        viewModel.addMuxSources(listOf(uri))
                                        viewModel.navigate(AppDestination.Lab)
                                    },
                                    onSubtitles = { uri, name ->
                                        Jobs.list.update { it + Job(System.currentTimeMillis(), uri, name) }
                                        viewModel.navigate(AppDestination.Subtitles)
                                    },
                                )
                                AppDestination.Tools -> ToolsScreen()
                                AppDestination.Tasks -> TasksScreen()
                                AppDestination.Presets -> PresetsScreen()
                                AppDestination.Lab -> LabRoute(
                                    viewModel = viewModel,
                                    onShowLog = { hiddenLiveJobId = null },
                                    onPasteLink = Links::show,
                                    onAddSingleSource = {
                                        openFilePicker(
                                            title = "Add a source file",
                                            mode = PickerMode.File,
                                            systemLaunch = { runCatching { pickLabSingleSource.launch(arrayOf("*/*")) } },
                                        ) { viewModel.addMuxSources(it) }
                                    },
                                    onAddSources = {
                                        openFilePicker(
                                            title = "Add source files",
                                            mode = PickerMode.Files,
                                            systemLaunch = { runCatching { pickLabSources.launch(arrayOf("*/*")) } },
                                        ) { viewModel.addMuxSources(it) }
                                    },
                                    onAddChapter = {
                                        openFilePicker(
                                            title = "Choose a chapter file",
                                            mode = PickerMode.File,
                                            systemLaunch = { runCatching { pickLabChapter.launch(arrayOf("*/*")) } },
                                        ) { uris -> uris.firstOrNull()?.let(viewModel::addMuxChapter) }
                                    },
                                    onAddTags = {
                                        openFilePicker(
                                            title = "Choose a tags file",
                                            mode = PickerMode.File,
                                            systemLaunch = { runCatching { pickLabTags.launch(arrayOf("*/*")) } },
                                        ) { uris -> uris.firstOrNull()?.let(viewModel::addMuxTags) }
                                    },
                                    onAddAttachments = {
                                        openFilePicker(
                                            title = "Choose attachment files",
                                            mode = PickerMode.Files,
                                            systemLaunch = { runCatching { pickLabAttachments.launch(arrayOf("*/*")) } },
                                        ) { viewModel.addMuxAttachments(it) }
                                    },
                                    onChooseDestination = { chooseDestination() },
                                    onStartMux = { startWithDestinationCheck { viewModel.startMux() } },
                                    onStartExtract = { startWithDestinationCheck { viewModel.startExtract() } },
                                )
                                AppDestination.Inspect -> InspectRoute(
                                    viewModel = viewModel,
                                    onRemote = startLink,
                                    onPickFile = {
                                        openFilePicker(
                                            title = "Choose a file to inspect",
                                            mode = PickerMode.File,
                                            systemLaunch = { runCatching { pickInspect.launch(arrayOf("*/*")) } },
                                        ) { uris -> uris.firstOrNull()?.let(viewModel::inspectUri) }
                                    },
                                )
                                AppDestination.Subtitles -> SubtitleScreen()
                                else -> Unit
                            }
                        }
                    }
                    if (tab != AppDestination.Tasks) RunningStrip { viewModel.navigate(AppDestination.Tasks) }
                    UpdateStrip()
                    NavigationBar {
                        TABS.forEach { item ->
                            NavigationBarItem(
                                // Mux, Inspect and Subtitles are opened from Home, so Home stays lit.
                                selected = item == if (tab.inBar) tab else AppDestination.Home,
                                onClick = { viewModel.navigate(item) },
                                icon = { Icon(destinationIcon(item), contentDescription = null) },
                                label = {
                                    val count = when (item) {
                                        AppDestination.Tools -> listedTools().size
                                        AppDestination.Tasks -> runningCount()
                                        else -> 0
                                    }
                                    Text(if (count > 0) "${item.label} ($count)" else item.label, maxLines = 1)
                                },
                            )
                        }
                    }
                }
            }
            if (!destination.isTab) {
                val close = {
                    viewModel.navigate(if (destination == AppDestination.About) AppDestination.Settings else lastTab)
                }
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.statusBarsPadding().navigationBarsPadding()) {
                        if (destination == AppDestination.About) {
                            AboutScreen(close)
                        } else {
                            SettingsRoute(
                                viewModel = viewModel,
                                onBack = close,
                                notificationsAllowed = notificationsGranted,
                                batteryOptimized = batteryOptimized,
                                onOpenNotificationSettings = { openNotificationSettings() },
                                onDisableBatteryOptimization = { disableBatteryOptimization() },
                                onChooseDestination = { chooseDestination() },
                            )
                        }
                    }
                }
                BackHandler(onBack = close)
            }
            BackHandler(destination.isTab && destination != AppDestination.Home) {
                viewModel.navigate(AppDestination.Home)
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 88.dp),
        )

        BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }

        val liveJobId = runningJobId
        if (liveJobId != null && liveJobId != hiddenLiveJobId) {
            LiveJobWindow(jobId = liveJobId, onHide = { hiddenLiveJobId = liveJobId })
        }

        val terminal: JobStatus? = terminalStatus
        val terminalId = when (terminal) {
            is JobStatus.Succeeded -> terminal.id
            is JobStatus.Failed -> terminal.id
            is JobStatus.Cancelled -> terminal.id
            else -> null
        }
        if (terminal != null && terminalId != null && terminalId != dismissedJobId) {
            JobResultScreen(
                status = terminal,
                onDismiss = {
                    dismissedJobId = terminalId
                    JobManager.clearFinished()
                },
                onSaveLog = { text -> launchSaveLog(text) },
            )
        }

        val request = pickerRequest
        if (request != null) {
            val roots = FileBrowser.roots(context)
            FilePickerDialog(
                title = request.title,
                mode = request.mode,
                hasAccess = storageAccess,
                roots = roots,
                initialPath = if (request.mode == PickerMode.Folder) null else viewModel.lastImportFolder(),
                onRequestAccess = { requestStorageAccess() },
                onOpenSystemPicker = request.systemLaunch?.let { launch ->
                    {
                        pickerRequest = null
                        launch()
                    }
                },
                onPickFiles = { paths ->
                    pickerRequest = null
                    paths.firstOrNull()?.let { File(it).parentFile?.absolutePath }?.let(viewModel::rememberImportFolder)
                    request.onFiles(paths.map { Uri.fromFile(File(it)) })
                },
                onPickFolder = { path ->
                    pickerRequest = null
                    request.onFolderPath?.invoke(path)
                },
                onDismiss = {
                    pickerRequest = null
                    pendingAfterDestination = null
                    pendingSaveLogText = null
                },
            )
        }

        val lastCrash = crashLog
        if (lastCrash != null) {
            CrashDialog(
                logText = lastCrash,
                onCopy = {
                    copyToClipboard(context, "Muxen crash log", lastCrash)
                    viewModel.notify("Crash log copied.")
                },
                onSaveTxt = { launchSaveLog(lastCrash) },
                onDismiss = {
                    CrashLogger.clear(context)
                    crashLog = null
                },
            )
        }
    }
    }
}

/** Live log window for the running job. It reads the job state here so the app shell stays still. */
@Composable
private fun LiveJobWindow(jobId: String, onHide: () -> Unit) {
    val jobStatus by JobManager.status.collectAsStateWithLifecycle()
    val log by JobManager.liveLog.collectAsStateWithLifecycle()
    val job = jobStatus as? JobStatus.Running ?: return
    if (job.id != jobId) return
    JobLiveLogScreen(
        job = job,
        log = log,
        onCancel = JobManager::cancel,
        onHide = onHide,
    )
}

@Composable
private fun LabRoute(
    viewModel: AppViewModel,
    onShowLog: () -> Unit,
    onAddSingleSource: () -> Unit,
    onAddSources: () -> Unit,
    onAddChapter: () -> Unit,
    onAddTags: () -> Unit,
    onAddAttachments: () -> Unit,
    onChooseDestination: () -> Unit,
    onStartMux: () -> Unit,
    onStartExtract: () -> Unit,
    onPasteLink: () -> Unit,
) {
    val muxState by viewModel.mux.collectAsStateWithLifecycle()
    val engine by viewModel.engine.collectAsStateWithLifecycle()
    val extractState by viewModel.extract.collectAsStateWithLifecycle()
    val destinationUri by viewModel.destinationUri.collectAsStateWithLifecycle()
    val destinationLabel by viewModel.destinationLabel.collectAsStateWithLifecycle()
    val jobStatus by JobManager.status.collectAsStateWithLifecycle()
    val extractPlan = remember(extractState) { viewModel.currentExtractPlan() }
    val extractPreview = remember(extractState, destinationLabel) { viewModel.previewExtractCommand() }
    LabScreen(
        state = muxState,
        engine = engine,
        extract = extractState,
        extractPlan = extractPlan,
        extractPreview = extractPreview,
        destinationUri = destinationUri,
        destinationLabel = destinationLabel,
        runningJob = jobStatus as? JobStatus.Running,
        onSetTab = viewModel::setLabTab,
        onAddSingleSource = onAddSingleSource,
        onAddSources = onAddSources,
        onRemoveSource = viewModel::removeMuxSource,
        onUpdateDraft = viewModel::updateMuxDraft,
        onUpdateTrack = viewModel::updateTrack,
        onSetAllTracks = viewModel::setAllTracks,
        onSetAllLabTracks = viewModel::setAllLabTracks,
        onMoveTrack = viewModel::moveLabTrack,
        onAddChapterFile = onAddChapter,
        onRemoveChapterFile = viewModel::removeMuxChapter,
        onAddTags = onAddTags,
        onRemoveTags = viewModel::removeMuxTags,
        onAddAttachments = onAddAttachments,
        onRemoveAttachment = viewModel::removeMuxAttachment,
        onUpdateChapter = viewModel::updateLabChapter,
        onAddChapter = viewModel::addLabChapter,
        onRemoveChapter = viewModel::removeLabChapter,
        onResetChapters = viewModel::resetLabChapters,
        onChooseDestination = onChooseDestination,
        onStartMux = onStartMux,
        onStartExtract = onStartExtract,
        onCancelJob = JobManager::cancel,
        onShowLog = onShowLog,
        onPasteLink = onPasteLink,
        onClearWorkspace = viewModel::clearMuxWorkspace,
        onCopyCommand = { viewModel.notify("Command copied to clipboard.") },
        onSelectExtractSource = viewModel::selectExtractSource,
        onToggleExtractTrack = viewModel::toggleExtractTrack,
        onSetAllExtractTracks = viewModel::setAllExtractTracks,
        onToggleExtractTimestamps = viewModel::toggleExtractTimestamps,
        onToggleExtractAttachment = viewModel::toggleExtractAttachment,
        onSetExtractChapters = viewModel::setExtractChapters,
        onSetExtractTags = viewModel::setExtractTags,
    )
}

@Composable
private fun InspectRoute(
    viewModel: AppViewModel,
    onPickFile: () -> Unit,
    onRemote: (LinkFile, LinkAction) -> Unit,
) {
    val context = LocalContext.current
    val inspectState by viewModel.inspect.collectAsStateWithLifecycle()
    val engine by viewModel.engine.collectAsStateWithLifecycle()
    InspectScreen(
        state = inspectState,
        engine = engine,
        onPickFile = onPickFile,
        onSetTab = viewModel::setInspectTab,
        onToLab = viewModel::inspectToLab,
        onToExtract = viewModel::inspectToExtract,
        onCopyTree = {
            inspectState.tree?.let { copyToClipboard(context, "mkvinfo tree", it) }
            viewModel.notify("mkvinfo element tree copied.")
        },
        onPasteLink = Links::show,
        onRemote = onRemote,
    )
}

@Composable
private fun SettingsRoute(
    viewModel: AppViewModel,
    onBack: () -> Unit,
    notificationsAllowed: Boolean,
    batteryOptimized: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onChooseDestination: () -> Unit,
) {
    val engine by viewModel.engine.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val destinationUri by viewModel.destinationUri.collectAsStateWithLifecycle()
    val destinationLabel by viewModel.destinationLabel.collectAsStateWithLifecycle()
    val defaultFolderEnabled by viewModel.defaultFolderEnabled.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    val storage by viewModel.storage.collectAsStateWithLifecycle()
    SettingsScreen(
        onBack = onBack,
        themeMode = themeMode,
        onSetTheme = viewModel::setTheme,
        destinationSet = !destinationUri.isNullOrBlank(),
        destinationLabel = destinationLabel,
        defaultFolderEnabled = defaultFolderEnabled,
        onSetDefaultFolder = viewModel::setDefaultFolderEnabled,
        onChooseDestination = onChooseDestination,
        storage = storage,
        onRefreshStorage = viewModel::refreshStorageInfo,
        onClearStaging = viewModel::clearStagingAndHistory,
        onClearCache = viewModel::clearCache,
        notificationsAllowed = notificationsAllowed,
        notificationsEnabled = notificationsEnabled,
        onSetNotificationsEnabled = viewModel::setNotificationsEnabled,
        onOpenNotificationSettings = onOpenNotificationSettings,
        batteryOptimized = batteryOptimized,
        onDisableBatteryOptimization = onDisableBatteryOptimization,
        engine = engine,
        onRefreshEngine = viewModel::refreshEngine,
        onOpenAbout = { viewModel.navigate(AppDestination.About) },
    )
}

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun isBatteryOptimized(context: Context): Boolean {
    val result = runCatching {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        power.isIgnoringBatteryOptimizations(context.packageName).not()
    }
    return result.getOrDefault(false)
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** Popup shown at startup when the last run ended in a crash. */
@Composable
private fun CrashDialog(
    logText: String,
    onCopy: () -> Unit,
    onSaveTxt: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().heightIn(max = 580.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    "The app crashed last time",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "This log shows what went wrong. Copy it or save it as a text file to report the problem.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = logText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCopy) { Text("Copy log") }
                    TextButton(onClick = onSaveTxt) { Text("Save as TXT") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}
