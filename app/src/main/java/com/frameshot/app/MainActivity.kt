package com.frameshot.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: FrameShotViewModel by viewModels()
    private val tilePickerRequest = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    private val tilePhotoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.openPhotos(listOf(uri))
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        if (savedInstanceState == null) handleEntryIntent(intent)
        setContent { FrameShotApp(model, window) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEntryIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        applyRecentTaskVisibility(this)
        AutoScreenshotMonitor.refresh(this)
        model.reconcileArtworks()
        // Resume also wakes queued preview-first drafts after unlock or when returning to the app.
        AutoScreenshotService.requestRescan()
    }

    override fun onStop() {
        super.onStop()
        // Re-evaluate queued drafts and keep background preview delivery responsive.
        AutoScreenshotService.requestRescan()
    }

    private fun handleEntryIntent(entry: Intent) {
        when (entry.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val images = sharedImageUris(entry)
                if (images.isNotEmpty()) model.openPhotos(images, PhotoEntry.SHARE)
                consumeEntryIntent(entry)
            }
            ACTION_PICK_IMAGE_FROM_TILE -> {
                consumeEntryIntent(entry)
                if (model.exportProgress.value == null) {
                    tilePhotoPicker.launch(tilePickerRequest)
                }
            }
            ACTION_OPEN_PENDING_SCREENSHOT -> {
                consumeEntryIntent(entry)
                deliverPendingPreviewToActivity(this)
            }
        }
    }

    private fun consumeEntryIntent(entry: Intent) {
        setIntent(Intent(entry).setAction(Intent.ACTION_MAIN))
    }

    @Suppress("DEPRECATION")
    private fun sharedImageUris(entry: Intent): List<Uri> {
        return buildList {
            if (entry.action == Intent.ACTION_SEND) {
                val uri = if (Build.VERSION.SDK_INT >= 33) {
                    entry.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else entry.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) add(uri)
            } else {
                val uris = if (Build.VERSION.SDK_INT >= 33) {
                    entry.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else entry.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (uris != null) addAll(uris)
            }
            entry.clipData?.let { clip ->
                for (index in 0 until minOf(clip.itemCount, 20)) clip.getItemAt(index).uri?.let(::add)
            }
        }.filter { it.scheme == "content" }.distinct().take(20)
    }

    companion object {
        const val ACTION_PICK_IMAGE_FROM_TILE = "com.frameshot.app.action.PICK_IMAGE_FROM_TILE"
    }
}

private sealed class AppPage(val depth: Int) {
    data object Main : AppPage(0)
    data object Settings : AppPage(1)
    data class Editor(val session: EditSession) : AppPage(2)
}

@Composable
private fun FrameShotApp(model: FrameShotViewModel, window: Window) {
    val settings by model.store.settings.collectAsStateWithLifecycle(UserSettings())
    FrameShotTheme(settings) {
        val context = LocalContext.current
        val session by model.session.collectAsStateWithLifecycle()
        val artworks by model.store.artworks.collectAsStateWithLifecycle(emptyList())
        val presets by model.store.presets.collectAsStateWithLifecycle(emptyList())
        val exportProgress by model.exportProgress.collectAsStateWithLifecycle()
        val exportResult by model.exportResult.collectAsStateWithLifecycle()
        val updateState by model.updateState.collectAsStateWithLifecycle()
        val previewRequest by ScreenshotPreviewNavigation.request.collectAsStateWithLifecycle(
            minActiveState = Lifecycle.State.RESUMED,
        )
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        // Keep the first frame free of full-screen backdrop capture and AGSL compilation.
        var liveGlass by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            liveGlass = true
        }
        var mainPage by rememberSaveable { mutableStateOf(MainPage.HOME) }
        val pageStates = rememberSaveableStateHolder()
        var settingsOpen by rememberSaveable { mutableStateOf(false) }
        var exportOpen by rememberSaveable { mutableStateOf(false) }
        var artwork by remember { mutableStateOf<Artwork?>(null) }
        var onboardingVisible by remember { mutableStateOf(false) }
        var progressSnapshot by remember { mutableStateOf<ExportProgress?>(null) }
        var progressOpen by remember { mutableStateOf(false) }
        var sponsorOpen by rememberSaveable { mutableStateOf(false) }
        val demo = remember { Uri.parse("android.resource://" + context.packageName + "/" + R.drawable.demo_wallpaper) }
        val imageRequest = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly) }
        val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) model.openPhotos(listOf(uri))
        }
        val batchPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) {
            if (it.isNotEmpty()) model.openPhotos(it)
        }
        val replacePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) model.replacePhoto(uri)
        }
        val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) model.chooseBackground(uri)
        }
        val framePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) model.chooseFrame(uri)
        }
        FrameShotWindowSystemBars(window)
        LaunchedEffect(model) { model.notices.collect { snackbar.showSnackbar(it) } }
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(model, lifecycleOwner) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    // Check immediately on every entry to the foreground, then keep polling while visible.
                    model.checkForUpdates(manual = false)
                    delay(AutomaticUpdateCheckIntervalMs)
                }
            }
        }
        LaunchedEffect(previewRequest, exportProgress == null) {
            val request = previewRequest ?: return@LaunchedEffect
            if (exportProgress != null || !ScreenshotPreviewNavigation.consume(request)) return@LaunchedEffect
            exportOpen = false
            model.dismissResult()
            if (request.edit) {
                artwork = null
                settingsOpen = false
                mainPage = MainPage.HOME
                model.openAutomaticScreenshot(request.screenshot)
            } else {
                artwork = request.screenshot.artwork
            }
        }
        LaunchedEffect(exportProgress) {
            if (exportProgress != null) {
                progressSnapshot = exportProgress
                progressOpen = true
            } else if (progressOpen) {
                progressOpen = false
            }
        }
        BackHandler(
            enabled = (session != null || settingsOpen || mainPage != MainPage.HOME) &&
                exportProgress == null && !sponsorOpen,
        ) {
            when {
                settingsOpen -> settingsOpen = false
                session != null -> {
                    exportOpen = false
                    model.closeEditor()
                }
                else -> mainPage = MainPage.HOME
            }
        }
        val shareArtworks: (List<Artwork>) -> Unit = {
            try {
                share(context, it)
            } catch (_: RuntimeException) {
                scope.launch { snackbar.showSnackbar("系统分享暂不可用") }
            }
        }
        val deleteArtwork: (Artwork) -> Unit = { item ->
            scope.launch {
                val fileResult = runCatching { model.files.deleteArtwork(item) }
                if (fileResult.getOrDefault(false)) {
                    val storeResult = runCatching { model.store.removeArtwork(item.uri) }
                    invalidateArtworkThumbnail(item.uri)
                    snackbar.showSnackbar(
                        if (storeResult.isSuccess) "作品已删除" else "已从相册删除，记录将自动同步",
                    )
                } else {
                    snackbar.showSnackbar("删除失败，请检查相册权限后重试")
                }
            }
        }

        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val editing = session
            val page = when {
                settingsOpen -> AppPage.Settings
                editing != null -> AppPage.Editor(editing)
                else -> AppPage.Main
            }
            AnimatedContent(
                targetState = page,
                modifier = Modifier.fillMaxSize(),
                contentKey = { it.depth },
                transitionSpec = {
                    val direction = if (targetState.depth > initialState.depth) 1 else -1
                    val enter = fadeIn(tween(180, delayMillis = 35)) +
                        slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { direction * it / 10 }
                    val exit = fadeOut(tween(155)) +
                        slideOutHorizontally(tween(215, easing = FastOutSlowInEasing)) { -direction * it / 18 }
                    enter togetherWith exit
                },
                label = "FrameShot pages",
            ) { target ->
                when (target) {
                    is AppPage.Editor -> EditorScreen(
                        session = target.session, model = model, presets = presets,
                        liveGlass = liveGlass,
                        onReplacePhoto = { replacePicker.launch(imageRequest) },
                        onPickBackground = { backgroundPicker.launch(imageRequest) },
                        onPickFrame = { framePicker.launch(arrayOf("image/png")) },
                        onExport = { exportOpen = true },
                        onClose = model::closeEditor,
                        onSaveDefaultPng = { model.startExport(ExportOptions(format = ExportFormat.PNG)) },
                        onSettings = { settingsOpen = true }
                    )
                    AppPage.Settings -> SettingsScreen(
                        settings = settings, onChange = model::saveSettings,
                        onBack = { settingsOpen = false },
                    )
                    AppPage.Main -> MainPages(
                        selected = mainPage,
                        onSelect = { mainPage = it },
                        liveGlass = liveGlass,
                    ) { tab, contentPadding, listState ->
                        pageStates.SaveableStateProvider(tab.name) {
                            when (tab) {
                                MainPage.HOME -> HomeScreen(
                                    artworks = artworks,
                                    onPick = { photoPicker.launch(imageRequest) },
                                    onBatch = { batchPicker.launch(imageRequest) },
                                    onDemo = { model.openPhotos(listOf(demo), PhotoEntry.DEMO) },
                                    onSettings = { settingsOpen = true },
                                    onArtwork = { artwork = it },
                                    onDeleteArtwork = deleteArtwork,
                                    hero = { modifier -> DemoHero(demo, model.files, modifier) },
                                    contentPadding = contentPadding,
                                    listState = listState,
                                )
                                MainPage.ABOUT -> AboutScreen(
                                    contentPadding = contentPadding,
                                    onSettings = { settingsOpen = true },
                                    updateState = updateState,
                                    onCheckUpdate = { model.checkForUpdates(manual = true) },
                                    onOpenSponsor = { sponsorOpen = true },
                                    listState = listState,
                                )
                            }
                        }
                    }
                }
            }
            SnackbarHost(
                snackbar, Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
                    .padding(bottom = if (settingsOpen && editing == null) 8.dp else mainNavigationClearance)
            ) { data ->
                Box(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        .liquidGlass(CircleShape, elevated = true)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (exportOpen && editing != null) {
                ExportDialog(editing, onDismiss = { exportOpen = false }) { options ->
                    model.startExport(options)
                }
            }
            if (sponsorOpen) {
                // Drawn inside the activity window so the scrim reaches behind both system bars.
                SponsorOverlayDialog(onDismiss = { sponsorOpen = false })
            }
        }

        progressSnapshot?.let { progress ->
            ExportProgressDialog(
                progress = progress,
                visible = progressOpen,
                onHidden = {
                    progressSnapshot = null
                    progressOpen = false
                },
            )
        }
        if (progressSnapshot == null) exportResult?.let { result ->
            ExportResultDialog(
                result = result,
                onDismiss = model::dismissResult,
                onShare = { shareArtworks(result.artworks) },
                onView = { artwork = result.artworks.firstOrNull() },
                onCleanupOriginal = { uri ->
                    val confirmation = ScreenshotCleanup.deleteConfirmationIntent(context, uri)
                    if (confirmation != null) {
                        runCatching { confirmation.send() }.onFailure {
                            scope.launch { snackbar.showSnackbar("无法打开系统删除确认") }
                        }
                    } else {
                        scope.launch { snackbar.showSnackbar("当前系统不支持授权清理，请手动删除原图") }
                    }
                },
            )
        }
        artwork?.let { item ->
            ArtworkDialog(
                artwork = item,
                files = model.files,
                onClose = { artwork = null },
                onShare = { shareArtworks(listOf(item)) },
                onDelete = {
                    artwork = null
                    deleteArtwork(item)
                },
            )
        }
        if (!onboardingVisible) {
            updateState.available?.let { release ->
                UpdateAvailableDialog(
                    release = release,
                    onDismiss = model::dismissUpdate,
                    onOpenDownload = {
                        val opened = openUpdateDownloadLink(context, release.downloadUrl)
                        if (!opened) {
                            scope.launch { snackbar.showSnackbar("未找到可用浏览器") }
                        }
                    },
                )
            }
        }
        PermissionOnboardingHost(
            enabled = session == null &&
                !settingsOpen &&
                updateState.available == null &&
                exportProgress == null &&
                progressSnapshot == null &&
                exportResult == null &&
                artwork == null &&
                !exportOpen &&
                !sponsorOpen,
            onVisibilityChanged = { onboardingVisible = it },
        )
    }
}

@Composable
private fun DemoHero(uri: Uri, files: ImageFiles, modifier: Modifier) {
    var input by remember(uri, files) { mutableStateOf<RenderInput?>(null) }
    LaunchedEffect(uri, files) {
        val photo = files.decodeForDisplay(uri, longEdge = 1040)
        if (photo != null) input = RenderInput(photo.bitmap, deviceFrames = files.loadDeviceFrames())
    }
    val demoStyle = remember {
        EditorState(
            padding = 0.20f,
            offsetY = -0.012f,
            rotation = 8f,
            shadowOpacity = 0.40f,
            shadowBlur = 0.36f,
            shadowX = 0f,
            shadowY = 0.012f,
            background = Backdrop.TRANSPARENT
        )
    }
    input?.let { images ->
        FrameCanvas(demoStyle, images, modifier, showChecker = false)
    }
}

@Composable
private fun ArtworkDialog(
    artwork: Artwork,
    files: ImageFiles,
    onClose: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    var loaded by remember(artwork.uri) { mutableStateOf(false) }
    var image by remember(artwork.uri) { mutableStateOf<DecodedImage?>(null) }
    var confirmingDelete by remember(artwork.uri) { mutableStateOf(false) }
    LaunchedEffect(artwork.uri) {
        image = files.decodeForDisplay(artwork.uri, longEdge = 1040)
        loaded = true
    }
    FrameShotGlassDialog(onDismissRequest = onClose) {
        val dialog = LocalGlassDialogController.current
        Text(
            "${artwork.width} × ${artwork.height} px",
            style = MaterialTheme.typography.titleLarge,
        )
        if (confirmingDelete) {
            Text(
                "确认从设备相册删除这张作品？此操作不可恢复。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DialogButtonRow {
                GlassButton(
                    onClick = { confirmingDelete = false },
                    modifier = Modifier.weight(1f),
                    tone = GlassTone.CLEAR,
                ) {
                    Text("取消")
                }
                GlassButton(
                    onClick = { dialog.dismiss { onDelete() } },
                    modifier = Modifier.weight(1f),
                    tone = GlassTone.ACCENT,
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            }
        } else {
            val preview = image
            Box(
                Modifier.fillMaxWidth().heightIn(min = 88.dp, max = 430.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    preview != null -> Image(
                        preview.bitmap.asImageBitmap(), contentDescription = artwork.title,
                        modifier = Modifier.fillMaxWidth(), contentScale = ContentScale.Fit,
                    )
                    loaded -> Text("图片暂不可用")
                    else -> CircularProgressIndicator()
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton(
                    onClick = { dialog.dismiss() },
                    modifier = Modifier.weight(1f),
                    tone = GlassTone.CLEAR,
                ) {
                    Text("关闭")
                }
                GlassButton(
                    onClick = { confirmingDelete = true },
                    modifier = Modifier.weight(1f),
                    tone = GlassTone.CLEAR,
                    enabled = image != null,
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
                GlassButton(
                    onClick = { dialog.dismiss { onShare() } },
                    modifier = Modifier.weight(1f),
                    enabled = image != null,
                ) {
                    Text("分享")
                }
            }
        }
    }
}
