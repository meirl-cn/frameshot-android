package com.frameshot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentUris
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AutoScreenshotService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val files by lazy { ImageFiles(this) }
    private val store by lazy { ProjectStore(this) }
    private var previewOverlay: ScreenshotPreviewOverlay? = null
    private var previewJob: Job? = null
    private var observing = false
    private var startedAt = 0L
    private var incompleteScans = 0
    @Volatile private var previewVisible = false
    @Volatile private var notificationDismissed = false
    private val attempts = mutableMapOf<String, Int>()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) { changes.trySend(Unit) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        rescanRequester = { changes.trySend(Unit) }
        if (intent?.action == ACTION_NOTIFICATION_DISMISSED) {
            notificationDismissed = true
            if (!observing) {
                stopSelf()
                return START_NOT_STICKY
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            AutoScreenshotMonitor.stop(this)
            return START_NOT_STICKY
        }
        val preferences = AutoScreenshotMonitor.preferences(this)
        if (!preferences.getBoolean("enabled", false) || !AutoScreenshotMonitor.hasReadPermission(this)) {
            AutoScreenshotMonitor.stop(this)
            return START_NOT_STICKY
        }
        createChannel()
        val mode = AutoScreenshotMonitor.saveMode(this)
        val configRefresh = intent?.action == ACTION_SCREENSHOT_CONFIG_CHANGED && observing
        if (configRefresh) {
            // Keep the live processing state; only refresh the idle message.
            if (!AutoScreenshotMonitor.state.value.processing) {
                AutoScreenshotMonitor.update(
                    AutoScreenshotState(enabled = true, message = mode.waitingMessage()),
                )
                pushNotification(mode.waitingMessage())
            }
            return START_STICKY
        }
        val notification = notification(mode.waitingMessage())
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        AutoScreenshotMonitor.serviceStarted()
        AutoScreenshotMonitor.update(
            AutoScreenshotState(enabled = true, message = mode.waitingMessage()),
        )
        if (!observing) {
            startedAt = preferences.getLong("startedAt", System.currentTimeMillis())
            contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            observing = true
            scope.launch {
                while (isActive) {
                    changes.receive()
                    delay(350)
                    try {
                        scanRecent()
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: SecurityException) {
                        AutoScreenshotMonitor.stop(this@AutoScreenshotService)
                        AutoScreenshotMonitor.update(AutoScreenshotState(message = "照片权限已收回，监听已停止"))
                    } catch (failure: Exception) {
                        Log.w(TAG, "Screenshot scan failed", failure)
                        status("读取截图失败，将在下一张截图时重试")
                    }
                }
            }
            changes.trySend(Unit)
        }
        return START_STICKY
    }

    private suspend fun scanRecent() {
        if (!AutoScreenshotMonitor.hasReadPermission(this)) throw SecurityException("Photo access revoked")
        val rows = recentImages()
        var needsRetry = false
        var latestPreview: AutomaticScreenshot? = null
        var latestPreviewBitmap: Bitmap? = null
        val preferences = AutoScreenshotMonitor.preferences(this)
        val completed = preferences.getStringSet("completed", emptySet()).orEmpty().toMutableSet()
        val configuredMode = AutoScreenshotMonitor.saveMode(this)
        val onlyKeepFramed = AutoScreenshotMonitor.onlyKeepFramed(this)
        for (candidate in rows.asReversed()) {
            if (!preferences.getBoolean("enabled", false)) return
            val key = "${candidate.id}_${candidate.dateAddedSeconds}"
            if (key in completed || (attempts[key] ?: 0) >= 3) continue
            if (!isNewScreenshot(candidate, startedAt)) {
                if (candidate.pending || candidate.width <= 0 || candidate.size <= 0) needsRetry = true
                continue
            }
            if (configuredMode == AutoScreenshotMode.PREVIEW_FIRST && previewVisible && canShowScreenshotPreview()) {
                // A draft is already waiting for the user. Keep newer captures queued
                // and surface them after that draft is resolved or closed.
                break
            }
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, candidate.id)
            AutoScreenshotMonitor.update(AutoScreenshotState(enabled = true, processing = true, message = "正在为新截图加壳"))
            try {
                val match = recognizeScreenshot(
                    candidate.width, candidate.height, localDevice(), CaptureMetadata(displayName = candidate.name),
                )
                val edit = (store.lastEdit.first() ?: EditorState()).usingTemplate(match.template).copy(
                    offsetX = 0f, offsetY = 0f, scale = 1f, rotation = 0f, tiltX = 0f, tiltY = 0f,
                    ratio = CanvasRatio.AUTO,
                )
                val previewAvailable = canShowScreenshotPreview()
                val effectiveMode = if (configuredMode == AutoScreenshotMode.PREVIEW_FIRST && previewAvailable) {
                    AutoScreenshotMode.PREVIEW_FIRST
                } else {
                    AutoScreenshotMode.AUTO_SAVE
                }
                val latest = effectiveMode == AutoScreenshotMode.PREVIEW_FIRST ||
                    candidate.dateAddedSeconds >= System.currentTimeMillis() / 1000L - 30L
                var statusMessage: String
                var previewFirstProcessed = false
                if (effectiveMode == AutoScreenshotMode.PREVIEW_FIRST) {
                    val thumbnail = files.renderAutomaticPreview(uri, edit)
                        ?: throw IllegalStateException("Preview rendering returned no image")
                    completed += key
                    val recorded = preferences.edit()
                        .putStringSet("completed", completed.newestKeys())
                        .commit()
                    if (!recorded) {
                        completed -= key
                        thumbnail.recycle()
                        throw IllegalStateException("Could not persist automatic preview state")
                    }
                    latestPreview = AutomaticScreenshot(
                        source = uri,
                        edit = edit,
                        artwork = null,
                        sourceKey = key,
                        mode = AutoScreenshotMode.PREVIEW_FIRST,
                    )
                    latestPreviewBitmap = thumbnail
                    previewFirstProcessed = true
                    statusMessage = "新截图已生成加壳预览，尚未写入相册"
                } else {
                    val artwork = files.exportAutomatic(uri, edit, key)
                    runCatching { store.addArtworks(listOf(artwork)) }
                        .onFailure { Log.w(TAG, "Could not record automatic artwork", it) }
                    var editSource = uri
                    var cleanup = SourceCleanupResult.NOT_ATTEMPTED
                    if (onlyKeepFramed) {
                        if (!AutoScreenshotMonitor.canDeleteOriginalScreenshots(this@AutoScreenshotService)) {
                            cleanup = SourceCleanupResult.RETAINED_NO_PERMISSION
                        } else {
                            val cachedSource = files.cacheAutomaticEditSource(uri, key)
                            if (cachedSource != null) {
                                cleanup = files.deleteOriginalScreenshot(uri)
                                if (cleanup == SourceCleanupResult.DELETED) {
                                    editSource = cachedSource
                                } else {
                                    files.deleteCachedEditSource(key)
                                }
                            } else {
                                cleanup = SourceCleanupResult.RETAINED_FAILED
                            }
                        }
                    }
                    completed += key
                    val recorded = preferences.edit()
                        .putStringSet("completed", completed.newestKeys())
                        .commit()
                    if (recorded && latest && latestPreview == null) {
                        latestPreview = AutomaticScreenshot(
                            source = uri,
                            edit = edit,
                            artwork = artwork,
                            sourceKey = key,
                            mode = AutoScreenshotMode.AUTO_SAVE,
                            editSource = editSource,
                            sourceCleanup = cleanup,
                        )
                    }
                    statusMessage = when {
                        configuredMode == AutoScreenshotMode.PREVIEW_FIRST ->
                            "无法显示悬浮预览，已自动保存到相册"
                        cleanup == SourceCleanupResult.DELETED ->
                            "新截图已加壳并保存，系统原截图已清理"
                        cleanup == SourceCleanupResult.RETAINED_NO_PERMISSION ->
                            "已加壳并保存，原截图保留（需文件管理权限）"
                        cleanup == SourceCleanupResult.RETAINED_FAILED ->
                            "已加壳并保存，原截图未能删除，已保留"
                        else -> "新截图已加壳并保存到 Pictures/FrameShot"
                    }
                }
                attempts.remove(key)
                status(statusMessage)
                // Keep at most one preview-first draft open; older captures stay unprocessed
                // and are surfaced after this overlay closes instead of being silently lost.
                if (previewFirstProcessed) break
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: SecurityException) {
                throw failure
            } catch (failure: Exception) {
                val count = (attempts[key] ?: 0) + 1
                attempts[key] = count
                needsRetry = needsRetry || count < 3
                status("这张截图保存失败，可在应用中重新选择")
                Log.w(TAG, "Automatic screenshot export failed for ${candidate.id}", failure)
            }
        }
        latestPreview?.let { showPreview(it, latestPreviewBitmap) }
        incompleteScans = if (needsRetry) incompleteScans + 1 else 0
        if (needsRetry && incompleteScans <= 5) {
            delay(900)
            changes.trySend(Unit)
        }
    }

    private fun showPreview(screenshot: AutomaticScreenshot, thumbnailOverride: Bitmap? = null) {
        previewJob?.cancel()
        previewVisible = true
        previewJob = scope.launch {
            val thumbnail = thumbnailOverride ?: screenshot.artwork?.let {
                files.decodeForDisplay(it.uri, longEdge = 480)?.bitmap
            }
            var attached = false
            withContext(Dispatchers.Main) {
                val overlay = previewOverlay ?: ScreenshotPreviewOverlay(
                    context = this@AutoScreenshotService,
                    scope = scope,
                    onSave = { draft -> saveDraft(draft) },
                    onDeleteOutput = { saved ->
                        withContext(NonCancellable) {
                            saved.artwork?.let { artwork ->
                                files.deleteArtwork(artwork)
                                store.removeArtwork(artwork.uri)
                            }
                            files.deleteCachedEditSource(saved.sourceKey)
                        }
                    },
                    onDiscardDraft = { draft ->
                        files.deleteCachedEditSource(draft.sourceKey)
                        status("已丢弃加壳预览，系统原截图已保留")
                    },
                    onDismissed = { rescan ->
                        previewVisible = false
                        if (rescan) changes.trySend(Unit)
                    },
                ).also { previewOverlay = it }
                attached = overlay.show(screenshot, thumbnail)
                previewVisible = overlay.isShowing
            }
            if (!attached) {
                previewVisible = false
                if (screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST) {
                    runCatching { saveDraft(screenshot) }
                        .onSuccess { status("无法显示悬浮预览，已自动保存到相册") }
                        .onFailure { Log.w(TAG, "Fallback save of preview draft failed", it) }
                } else {
                    thumbnail?.takeIf { !it.isRecycled }?.recycle()
                }
            }
        }
    }

    private suspend fun saveDraft(screenshot: AutomaticScreenshot): AutomaticSaveResult {
        val artwork = files.exportAutomatic(screenshot.source, screenshot.edit, screenshot.sourceKey)
        runCatching { store.addArtworks(listOf(artwork)) }
            .onFailure { Log.w(TAG, "Could not record saved preview", it) }
        val cleanup = if (AutoScreenshotMonitor.onlyKeepFramed(this)) {
            files.deleteOriginalScreenshot(screenshot.source)
        } else {
            SourceCleanupResult.NOT_ATTEMPTED
        }
        status(
            when (cleanup) {
                SourceCleanupResult.DELETED -> "加壳成品已保存，系统原截图已清理"
                SourceCleanupResult.RETAINED_NO_PERMISSION ->
                    "加壳成品已保存，原截图保留（需文件管理权限）"
                SourceCleanupResult.RETAINED_FAILED ->
                    "加壳成品已保存，原截图未能删除，已保留"
                SourceCleanupResult.NOT_ATTEMPTED ->
                    "加壳成品已保存到 Pictures/FrameShot"
            },
        )
        return AutomaticSaveResult(artwork, cleanup)
    }

    private fun recentImages(): List<ScreenshotCandidate> {
        val columns = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.IS_PENDING,
        )
        val query = Bundle().apply {
            putString(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Images.Media.DATE_ADDED}>=?",
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf((startedAt / 1000L - 1L).toString()),
            )
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media._ID))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 128)
        }
        return contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, query, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ScreenshotCandidate(
                            id = cursor.getLong(0), name = cursor.getString(1).orEmpty(),
                            relativePath = cursor.getString(2).orEmpty(), dateAddedSeconds = cursor.getLong(3),
                            dateTakenMillis = cursor.getLong(4), width = cursor.getInt(5), height = cursor.getInt(6),
                            size = cursor.getLong(7), pending = cursor.getInt(8) != 0,
                        ),
                    )
                }
            }.asReversed()
        }.orEmpty()
    }

    private fun status(message: String) {
        AutoScreenshotMonitor.update(AutoScreenshotState(enabled = true, message = message))
        pushNotification(message)
    }

    private fun pushNotification(message: String) {
        // On Android 13+ the monitoring notice can be swiped away. Once dismissed, keep the
        // service running quietly instead of popping the notice back on every status update.
        if (notificationDismissed) return
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            manager.activeNotifications.none { it.id == NOTIFICATION_ID && it.packageName == packageName }
        ) {
            return
        }
        manager.notify(NOTIFICATION_ID, notification(message))
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "截图自动加壳", NotificationManager.IMPORTANCE_LOW).apply {
            description = "显示截图监听状态，可随时停止"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(
            this, 4201, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 4202, Intent(this, AutoScreenshotService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissed = PendingIntent.getService(
            this, 4203,
            Intent(this, AutoScreenshotService::class.java).setAction(ACTION_NOTIFICATION_DISMISSED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_frameshot)
            .setContentTitle("壳图 · 截图自动加壳")
            .setContentText(message)
            .setContentIntent(open)
            .setDeleteIntent(dismissed)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止监听", stop).build())
            .build()
    }

    override fun onDestroy() {
        rescanRequester = null
        if (observing) contentResolver.unregisterContentObserver(observer)
        scope.cancel()
        previewOverlay?.dismiss(animated = false, rescan = false)
        changes.close()
        AutoScreenshotMonitor.serviceStopped()
        super.onDestroy()
    }

    private fun Set<String>.newestKeys(): Set<String> = sortedWith(compareBy(
        { it.substringAfter('_').toLongOrNull() }, { it.substringBefore('_').toLongOrNull() },
    )).takeLast(512).toSet()

    companion object {
        @Volatile private var rescanRequester: (() -> Unit)? = null

        internal fun requestRescan() {
            rescanRequester?.invoke()
        }

        const val CHANNEL_ID = "frameshot_auto_screenshot"
        const val NOTIFICATION_ID = 4200
        const val ACTION_STOP = "com.frameshot.app.action.STOP_AUTO_SCREENSHOT"
        const val ACTION_NOTIFICATION_DISMISSED =
            "com.frameshot.app.action.NOTIFICATION_DISMISSED"
        const val TAG = "FrameShotAuto"
    }
}
