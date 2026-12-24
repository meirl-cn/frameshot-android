package com.frameshot.app

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class PhotoEntry { PICKER, DEMO, SHARE, AUTOMATIC }

data class EditSession(
    val uris: List<Uri>,
    val entry: PhotoEntry = PhotoEntry.PICKER,
    val index: Int = 0,
    val edit: EditorState = EditorState(),
    val automaticSource: Uri? = null,
    val automaticSourceKey: String? = null,
    val automaticWasSaved: Boolean = false,
    val automaticSourceCleanup: SourceCleanupResult = SourceCleanupResult.NOT_ATTEMPTED,
    val photo: DecodedImage? = null,
    val loading: Boolean = true,
    val background: Bitmap? = null,
    val customFrame: Bitmap? = null,
    val blurred: Bitmap? = null,
    val deviceFrames: DeviceFrames? = null,
    val matchedFrame: ScreenshotMatch? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false
) {
    val images: RenderInput?
        get() = photo?.let { RenderInput(it.bitmap, background, customFrame, blurred, deviceFrames) }
}

data class ExportProgress(val completed: Int, val total: Int)

private const val UpdatePreferencesName = "frameshot_updates"
private const val LastUpdateCheckKey = "last_check_at"
private const val DismissedUpdateKey = "dismissed_version_code"
internal const val AutomaticUpdateCheckIntervalMs = 10 * 60 * 1000L

class FrameShotViewModel(application: Application) : AndroidViewModel(application) {
    val files = ImageFiles(application)
    val store = ProjectStore(application)
    private val updatePreferences = application.getSharedPreferences(
        UpdatePreferencesName,
        Context.MODE_PRIVATE,
    )

    private val current = MutableStateFlow<EditSession?>(null)
    val session = current.asStateFlow()

    private val messages = MutableSharedFlow<String>(extraBufferCapacity = 2)
    val notices = messages.asSharedFlow()

    private val progress = MutableStateFlow<ExportProgress?>(null)
    val exportProgress = progress.asStateFlow()

    private val exported = MutableStateFlow<ExportResult?>(null)
    val exportResult = exported.asStateFlow()

    private val update = MutableStateFlow(UpdateUiState())
    val updateState = update.asStateFlow()

    private val undo = ArrayDeque<EditorState>()
    private val redo = ArrayDeque<EditorState>()
    private var continuousStart: EditorState? = null
    private var photoJob: Job? = null
    private var backgroundJob: Job? = null
    private var customFrameJob: Job? = null
    private var blurJob: Job? = null
    private var updateJob: Job? = null

    private val localDevice: LocalDevice
        get() = getApplication<Application>().localDevice()

    fun checkForUpdates(manual: Boolean = true) {
        if (updateJob?.isActive == true) return
        val manifestUrl = BuildConfig.UPDATE_MANIFEST_URL.trim()
        if (manifestUrl.isEmpty()) {
            if (manual) update.value = UpdateUiState(statusMessage = "更新通道尚未配置")
            return
        }
        val now = System.currentTimeMillis()
        val lastCheck = updatePreferences.getLong(LastUpdateCheckKey, 0L)
        if (!manual && now - lastCheck in 0 until AutomaticUpdateCheckIntervalMs) return

        updateJob = viewModelScope.launch {
            update.value = update.value.copy(checking = true, statusMessage = null)
            AppUpdateRepository.fetch(manifestUrl)
                .onSuccess { release ->
                    updatePreferences.edit().putLong(LastUpdateCheckKey, now).apply()
                    val dismissedVersion = updatePreferences.getInt(DismissedUpdateKey, 0)
                    val hasNewerVersion = release.versionCode > BuildConfig.VERSION_CODE
                    val shouldShow = hasNewerVersion &&
                        (manual || release.versionCode > dismissedVersion)
                    update.value = UpdateUiState(
                        available = release.takeIf { shouldShow },
                        statusMessage = if (manual && !hasNewerVersion) {
                            "当前已是最新版本"
                        } else null,
                    )
                }
                .onFailure { failure ->
                    update.value = if (manual) {
                        UpdateUiState(
                            statusMessage = AppUpdateRepository.userMessage(failure),
                        )
                    } else {
                        update.value.copy(checking = false)
                    }
                }
        }
    }

    fun dismissUpdate() {
        val release = update.value.available ?: return
        updatePreferences.edit().putInt(DismissedUpdateKey, release.versionCode).apply()
        update.value = update.value.copy(available = null)
    }

    fun openPhotos(uris: List<Uri>, entry: PhotoEntry = PhotoEntry.PICKER) =
        openPhotos(uris, entry, initialEdit = null)

    internal fun openAutomaticScreenshot(screenshot: AutomaticScreenshot) =
        openPhotos(
            listOf(screenshot.editSource),
            PhotoEntry.AUTOMATIC,
            screenshot.edit,
            automatic = screenshot,
        )

    private fun openPhotos(
        uris: List<Uri>,
        entry: PhotoEntry,
        initialEdit: EditorState?,
        automatic: AutomaticScreenshot? = null,
    ) {
        if (progress.value != null) return
        val input = uris.distinct().take(20)
        if (input.isEmpty()) return
        stopLoading()
        undo.clear()
        redo.clear()
        continuousStart = null
        input.forEach(files::retainAccess)
        current.value = EditSession(
            uris = input,
            entry = entry,
            automaticSource = automatic?.source,
            automaticSourceKey = automatic?.sourceKey,
            automaticWasSaved = automatic?.artwork != null,
            automaticSourceCleanup = automatic?.sourceCleanup
                ?: SourceCleanupResult.NOT_ATTEMPTED,
        )
        loadPhoto(input.first(), PhotoLoad.NEW, initialEdit)
    }

    fun closeEditor() {
        if (progress.value != null) return
        val closing = current.value
        finishEdit()
        stopLoading()
        current.value = null
        if (closing?.entry == PhotoEntry.AUTOMATIC &&
            closing.automaticSourceCleanup == SourceCleanupResult.DELETED &&
            closing.automaticSourceKey != null
        ) {
            viewModelScope.launch { files.deleteCachedEditSource(closing.automaticSourceKey) }
        }
    }

    fun selectPhoto(index: Int) {
        val session = current.value ?: return
        if (index !in session.uris.indices || index == session.index) return
        finishEdit()
        current.value = session.copy(index = index, photo = null, blurred = null, loading = true)
        loadPhoto(session.uris[index])
    }

    fun replacePhoto(uri: Uri) {
        val session = current.value ?: return
        finishEdit()
        files.retainAccess(uri)
        val uris = session.uris.toMutableList().apply { this[session.index] = uri }
        current.value = session.copy(uris = uris, photo = null, blurred = null, loading = true)
        loadPhoto(uri, if (uris.size == 1) PhotoLoad.REPLACE else PhotoLoad.KEEP_SETTINGS)
    }

    fun chooseBackground(uri: Uri) {
        files.retainAccess(uri)
        edit { it.copy(background = Backdrop.PHOTO, backgroundUri = uri.toString()) }
    }

    fun chooseFrame(uri: Uri) {
        files.retainAccess(uri)
        edit {
            it.usingTemplate(DeviceTemplate.CUSTOM).copy(
                customFrameUri = uri.toString(), screenLeft = 0.07f, screenTop = 0.035f,
                screenRight = 0.93f, screenBottom = 0.965f
            )
        }
    }

    fun edit(continuous: Boolean = false, change: (EditorState) -> EditorState) {
        val before = current.value?.edit ?: return
        val after = change(before)
        if (after == before) return
        if (continuous) {
            if (continuousStart == null) continuousStart = before
        } else {
            finishEdit()
            pushUndo(before)
        }
        applyEdit(after)
        if (!continuous) persist(after)
    }

    fun finishEdit() {
        val start = continuousStart ?: return
        continuousStart = null
        val session = current.value ?: return
        if (session.edit == start) return
        pushUndo(start)
        current.value = session.copy(canUndo = true, canRedo = false)
        persist(session.edit)
    }

    fun undoEdit() {
        finishEdit()
        val session = current.value ?: return
        val previous = undo.removeLastOrNull() ?: return
        redo.addLast(session.edit)
        applyEdit(previous)
        persist(previous)
    }

    fun redoEdit() {
        finishEdit()
        val session = current.value ?: return
        val next = redo.removeLastOrNull() ?: return
        undo.addLast(session.edit)
        applyEdit(next)
        persist(next)
    }

    fun reset() {
        val matched = current.value?.matchedFrame
        edit { if (matched == null) EditorState() else EditorState().usingTemplate(matched.template) }
    }

    fun suggestColors() {
        val photo = current.value?.photo ?: return
        viewModelScope.launch {
            val colors = withContext(Dispatchers.Default) { FrameRenderer.extractColors(photo.bitmap) }
            if (current.value?.photo == photo && colors.size >= 2) {
                edit { it.copy(background = Backdrop.GRADIENT, gradientStart = colors[0], gradientEnd = colors[1]) }
            }
        }
    }

    fun savePreset(name: String) {
        val state = current.value?.edit ?: return
        updateStore("模板保存失败") {
            store.savePreset(SavedPreset(UUID.randomUUID().toString(), name.trim(), state))
            messages.emit("已保存模板")
        }
    }

    fun changePreset(preset: SavedPreset) = updateStore("模板更新失败") { store.savePreset(preset) }

    fun deletePreset(preset: SavedPreset) = updateStore("模板删除失败") { store.deletePreset(preset.id) }

    fun saveSettings(settings: UserSettings) = updateStore("设置保存失败") { store.saveSettings(settings) }

    fun startExport(options: ExportOptions) {
        finishEdit()
        val session = current.value ?: return
        if (progress.value != null || session.photo == null) return
        progress.value = ExportProgress(0, session.uris.size)
        viewModelScope.launch {
            try {
                val result = files.export(session.uris, session.edit, options) { done, total ->
                    progress.value = ExportProgress(done, total)
                }
                if (result.artworks.isNotEmpty()) {
                    val app = getApplication<Application>()
                    val wantsCleanup = session.entry == PhotoEntry.AUTOMATIC &&
                        AutoScreenshotMonitor.onlyKeepFramed(app) &&
                        session.automaticSource != null
                    var cleanup = SourceCleanupResult.NOT_ATTEMPTED
                    var nextUris = session.uris
                    if (wantsCleanup) {
                        if (session.automaticSourceCleanup == SourceCleanupResult.DELETED) {
                            // The source was already moved to the edit cache (auto-save mode).
                            cleanup = SourceCleanupResult.DELETED
                        } else {
                            // Keep an editable copy before removing the original so later
                            // exports in this session keep working (preview-first mode).
                            val cacheKey = session.automaticSourceKey
                            val cached = if (cacheKey != null && nextUris.isNotEmpty()) {
                                files.cacheAutomaticEditSource(nextUris.first(), cacheKey)
                            } else {
                                null
                            }
                            if (cached != null) {
                                cleanup = files.deleteOriginalScreenshot(session.automaticSource)
                                if (cleanup == SourceCleanupResult.DELETED) {
                                    nextUris = listOf(cached)
                                } else {
                                    files.deleteCachedEditSource(cacheKey!!)
                                }
                            } else {
                                // Never delete the original without a usable edit copy.
                                cleanup = SourceCleanupResult.RETAINED_FAILED
                            }
                        }
                    }
                    current.value = current.value?.takeIf {
                        it.entry == PhotoEntry.AUTOMATIC &&
                            it.automaticSource == session.automaticSource
                    }?.copy(
                        uris = nextUris,
                        automaticWasSaved = true,
                        automaticSourceCleanup = cleanup,
                    )
                    exported.value = result.copy(originalCleanup = cleanup)
                    updateStore("图片已保存，相册记录更新失败") { store.addArtworks(result.artworks) }
                } else {
                    messages.emit("导出失败，请检查图片访问权限和储存空间")
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                messages.emit("导出失败，请检查图片访问权限和储存空间")
            } finally {
                progress.value = null
            }
        }
    }

    fun dismissResult() { exported.value = null }

    private fun loadPhoto(uri: Uri, reason: PhotoLoad = PhotoLoad.KEEP_SETTINGS, initialEdit: EditorState? = null) {
        photoJob?.cancel()
        blurJob?.cancel()
        photoJob = viewModelScope.launch {
            val photo = loadBitmap(uri, 1600, "无法读取图片，请重新选择")
            val entry = current.value?.entry
            val match = if (photo != null && reason != PhotoLoad.KEEP_SETTINGS &&
                (reason == PhotoLoad.REPLACE || entry != PhotoEntry.DEMO)
            ) {
                recognizeScreenshot(photo.width, photo.height, localDevice, files.captureMetadata(uri))
            } else null
            val previous = if (reason == PhotoLoad.NEW && entry == PhotoEntry.PICKER) {
                lastEdit()?.copy(ratio = CanvasRatio.AUTO)
            } else null
            val deviceFrames = if (photo != null) files.loadDeviceFrames() else null
            val session = current.value ?: return@launch
            val initial = initialEdit ?: match?.let {
                val base = if (reason == PhotoLoad.REPLACE) session.edit else previous ?: EditorState()
                if (base.template == it.template) base else base.usingTemplate(it.template)
            }
            current.value = session.copy(
                photo = photo,
                loading = false,
                deviceFrames = deviceFrames,
                matchedFrame = if (reason == PhotoLoad.KEEP_SETTINGS) session.matchedFrame else match,
            )
            if (initial != null) applyEdit(initial)
            refreshBlur()
        }
    }

    private suspend fun lastEdit(): EditorState? = try {
        store.lastEdit.firstOrNull()
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        null
    }

    private enum class PhotoLoad { NEW, REPLACE, KEEP_SETTINGS }

    private fun applyEdit(edit: EditorState) {
        val session = current.value ?: return
        val before = session.edit
        val backgroundChanged = before.backgroundUri != edit.backgroundUri ||
            (before.background != edit.background && edit.background == Backdrop.PHOTO)
        val customChanged = before.customFrameUri != edit.customFrameUri ||
            (before.template != edit.template && edit.template == DeviceTemplate.CUSTOM)
        val blurChanged = before.blur != edit.blur || before.background != edit.background
        current.value = session.copy(
            edit = edit,
            background = if (backgroundChanged) null else session.background,
            customFrame = if (customChanged) null else session.customFrame,
            canUndo = undo.isNotEmpty(),
            canRedo = redo.isNotEmpty()
        )
        if (backgroundChanged) {
            backgroundJob?.cancel()
            if (edit.background == Backdrop.PHOTO) edit.backgroundUri?.let { path ->
                backgroundJob = viewModelScope.launch {
                    val image = loadBitmap(Uri.parse(path), 1600, "无法读取背景图片")
                    current.value?.let { current.value = it.copy(background = image?.bitmap) }
                }
            }
        }
        if (customChanged) {
            customFrameJob?.cancel()
            if (edit.template == DeviceTemplate.CUSTOM) edit.customFrameUri?.let { path ->
                customFrameJob = viewModelScope.launch {
                    val image = loadBitmap(Uri.parse(path), 1800, "无法读取外框图片")
                    current.value?.let { current.value = it.copy(customFrame = image?.bitmap) }
                }
            }
        }
        if (blurChanged) refreshBlur()
    }

    private fun refreshBlur() {
        blurJob?.cancel()
        val session = current.value ?: return
        val photo = session.photo ?: return
        if (session.edit.background != Backdrop.BLUR) return
        val strength = session.edit.blur
        blurJob = viewModelScope.launch {
            val bitmap = withContext(Dispatchers.Default) { FrameRenderer.blurSource(photo.bitmap, strength) }
            current.value?.let { current.value = it.copy(blurred = bitmap) }
        }
    }

    private suspend fun loadBitmap(uri: Uri, size: Int, message: String): DecodedImage? = try {
        files.decode(uri, longEdge = size)
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        messages.emit(message)
        null
    }

    private fun pushUndo(state: EditorState) {
        if (undo.size >= 60) undo.removeFirst()
        undo.addLast(state)
        redo.clear()
    }

    private fun persist(state: EditorState) = updateStore("编辑设置保存失败") { store.saveLastEdit(state) }

    private fun updateStore(message: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                messages.emit(message)
            }
        }
    }

    private fun stopLoading() {
        photoJob?.cancel()
        backgroundJob?.cancel()
        customFrameJob?.cancel()
        blurJob?.cancel()
    }
}
