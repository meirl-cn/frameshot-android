package com.frameshot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class AutoScreenshotService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val previewMutex = Mutex()
    private val files by lazy { ImageFiles(this) }
    private val store by lazy { ProjectStore(this) }
    private var previewOverlay: ScreenshotPreviewOverlay? = null
    private var observing = false
    private var startedAt = 0L
    private var incompleteScans = 0
    private var heartbeatStarted = false
    @Volatile private var previewVisible = false
    @Volatile private var notificationDismissed = false
    @Volatile private var repostPendingNotification = false
    @Volatile private var activePreviewSourceKey: String? = null
    private val suppressedPreviewKeys = ConcurrentHashMap.newKeySet<String>()
    private val attempts = mutableMapOf<String, Int>()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) { changes.trySend(Unit) }
    }
    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_USER_PRESENT) return
            scope.launch { resumePendingAfterUnlock() }
        }
    }
    private var userPresentReceiverRegistered = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        registerUserPresentReceiver()
    }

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
            AutoScreenshotMonitor.stop(this, "用户手动停止监听")
            return START_NOT_STICKY
        }
        val preferences = AutoScreenshotMonitor.preferences(this)
        if (!preferences.getBoolean("enabled", false) || !AutoScreenshotMonitor.hasReadPermission(this)) {
            AutoScreenshotMonitor.stop(this, "监听条件不再满足")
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
                pushNotification(mode.waitingMessage(), cleanupUri = null)
            }
            changes.trySend(Unit)
            return START_STICKY
        }
        val notification = notification(mode.waitingMessage(), cleanupUri = null)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        AutoScreenshotMonitor.serviceStarted()
        ScreenshotHealth.markServiceStarted(this)
        ScreenshotHealth.scheduleWatchdog(this)
        AutoScreenshotMonitor.update(
            AutoScreenshotState(enabled = true, message = mode.waitingMessage()),
        )
        startHeartbeat()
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
                        AutoScreenshotMonitor.stop(this@AutoScreenshotService, "照片权限已收回")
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
        val diagnosticRecords = mutableListOf<ScreenshotDiagnosticRecord>()
        try {
            for (candidate in rows.asReversed()) {
                if (!preferences.getBoolean("enabled", false)) break
                val decision = evaluateScreenshotCandidate(candidate, startedAt)
                if (!decision.accepted) {
                    diagnosticRecords += diagnosticRecord(candidate, accepted = false, reason = decision.reason)
                    if (decision.retryable) needsRetry = true
                    continue
                }
                val key = "${candidate.id}_${candidate.dateAddedSeconds}"
                if (key in completed) {
                    diagnosticRecords += diagnosticRecord(candidate, accepted = true, reason = "${decision.reason}；已处理")
                    continue
                }
                if (PendingScreenshotPreviews.contains(this, key)) {
                    diagnosticRecords += diagnosticRecord(candidate, accepted = true, reason = "${decision.reason}；等待用户确认")
                    continue
                }
                if ((attempts[key] ?: 0) >= 3) {
                    diagnosticRecords += diagnosticRecord(candidate, accepted = true, reason = "${decision.reason}；多次处理失败，等待重试")
                    continue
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
                    if (configuredMode == AutoScreenshotMode.PREVIEW_FIRST) {
                        val draft = PendingScreenshotPreview(
                            source = uri,
                            sourceKey = key,
                            capturedAtMillis = candidate.dateTakenMillis.takeIf { it > 0L }
                                ?: candidate.dateAddedSeconds * 1_000L,
                            queuedAtMillis = System.currentTimeMillis(),
                            width = candidate.width,
                            height = candidate.height,
                            displayName = candidate.name,
                            edit = edit,
                        )
                        if (PendingScreenshotPreviews.enqueue(this, draft)) {
                            attempts.remove(key)
                            // An actionable pending draft is allowed to surface once even after
                            // the quiet monitoring notice was dismissed.
                            notificationDismissed = false
                            repostPendingNotification = true
                            diagnosticRecords += diagnosticRecord(
                                candidate,
                                accepted = true,
                                reason = "${decision.reason}；已加入待确认队列，尚未写入相册",
                            )
                        } else {
                            needsRetry = true
                            diagnosticRecords += diagnosticRecord(
                                candidate,
                                accepted = true,
                                reason = "${decision.reason}；待确认队列已满，稍后重试",
                            )
                        }
                    } else {
                        val artwork = files.exportAutomatic(uri, edit, key)
                        runCatching { store.addArtworks(listOf(artwork)) }
                            .onFailure { Log.w(TAG, "Could not record automatic artwork", it) }
                        var editSource = uri
                        var cleanup = SourceCleanupResult.NOT_ATTEMPTED
                        if (onlyKeepFramed) {
                            val cachedSource = files.cacheAutomaticEditSource(uri, key)
                            if (cachedSource != null) {
                                cleanup = files.deleteOriginalScreenshot(uri)
                                // The cache stays usable for follow-up editing even when the
                                // original needs a later system cleanup confirmation.
                                editSource = cachedSource
                            } else {
                                cleanup = SourceCleanupResult.RETAINED_FAILED
                            }
                        }
                        completed += key
                        val recorded = AutoScreenshotMonitor.markSourceCompleted(this, key)
                        val recentEnough = candidate.dateAddedSeconds >= System.currentTimeMillis() / 1000L - 30L
                        if (recorded && recentEnough && latestPreview == null) {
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
                        val statusMessage = when (cleanup) {
                            SourceCleanupResult.DELETED ->
                                "新截图已加壳并保存，系统原截图已清理"
                            SourceCleanupResult.RETAINED_NO_PERMISSION ->
                                "已加壳并保存，原截图保留（需文件管理权限）"
                            SourceCleanupResult.RETAINED_FAILED ->
                                "已加壳并保存，原截图未能删除，已保留"
                            SourceCleanupResult.NOT_ATTEMPTED ->
                                "新截图已加壳并保存到 Pictures/FrameShot"
                        }
                        val cleanupFallbackUri = uri.takeIf {
                            onlyKeepFramed && cleanup == SourceCleanupResult.RETAINED_NO_PERMISSION
                        }
                        attempts.remove(key)
                        status(statusMessage, cleanupFallbackUri)
                        diagnosticRecords += diagnosticRecord(
                            candidate,
                            accepted = true,
                            reason = "${decision.reason}；$statusMessage",
                        )
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: SecurityException) {
                    throw failure
                } catch (failure: Exception) {
                    val count = (attempts[key] ?: 0) + 1
                    attempts[key] = count
                    needsRetry = needsRetry || count < 3
                    status("这张截图处理失败，系统原图仍保留")
                    diagnosticRecords += diagnosticRecord(
                        candidate,
                        accepted = true,
                        reason = "${decision.reason}；处理失败：${failure.message ?: failure.javaClass.simpleName}",
                    )
                    Log.w(TAG, "Automatic screenshot processing failed for ${candidate.id}", failure)
                } finally {
                    ScreenshotHealth.markProcessed(this)
                }
            }
        } finally {
            ScreenshotDiagnostics.recordScan(this, diagnosticRecords)
        }
        if (configuredMode == AutoScreenshotMode.PREVIEW_FIRST) {
            val pendingCount = PendingScreenshotPreviews.count(this)
            if (pendingCount > 0) {
                val message = if (pendingCount == 1) {
                    "新截图已生成加壳预览，尚未写入相册"
                } else {
                    "有 $pendingCount 张截图等待确认，尚未写入相册"
                }
                val attached = if (previewVisible) false else deliverNextPendingPreview()
                status(if (attached) message else "$message · 点通知查看预览", cleanupUri = null)
            }
        } else {
            latestPreview?.let { showPreviewNow(it, latestPreviewBitmap) }
        }
        incompleteScans = if (needsRetry) incompleteScans + 1 else 0
        if (needsRetry && incompleteScans <= 5) {
            delay(900)
            changes.trySend(Unit)
        }
    }

    private fun diagnosticRecord(
        candidate: ScreenshotCandidate,
        accepted: Boolean,
        reason: String,
    ) = ScreenshotDiagnosticRecord(
        timestampMillis = System.currentTimeMillis(),
        candidateId = candidate.id,
        fileName = candidate.name,
        relativePath = candidate.relativePath,
        accepted = accepted,
        reason = reason,
    )

    private suspend fun showPreviewNow(
        screenshot: AutomaticScreenshot,
        thumbnail: Bitmap?,
    ): Boolean = previewMutex.withLock {
        if (previewVisible || !canShowScreenshotPreview()) {
            thumbnail?.takeIf { !it.isRecycled }?.recycle()
            return@withLock false
        }
        val image = thumbnail ?: screenshot.artwork?.let {
            files.decodeForDisplay(it.uri, longEdge = 480)?.bitmap
        }
        if (image == null) return@withLock false
        attachPreviewOverlay(screenshot, image)
    }

    private suspend fun deliverNextPendingPreview(): Boolean = previewMutex.withLock {
        if (previewVisible || !canShowScreenshotPreview()) {
            return@withLock false
        }
        val pending = PendingScreenshotPreviews.peekOldestExcluding(this, suppressedPreviewKeys)
            ?: return@withLock false
        val thumbnail = try {
            files.renderAutomaticPreview(pending.source, pending.edit)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Log.w(TAG, "Could not render queued screenshot preview", failure)
            null
        }
        if (thumbnail == null) return@withLock false
        attachPreviewOverlay(pending.toAutomaticScreenshot(), thumbnail)
    }

    private suspend fun attachPreviewOverlay(
        screenshot: AutomaticScreenshot,
        thumbnail: Bitmap,
    ): Boolean {
        val glassSettings = runCatching {
            store.settings.first().previewGlass
        }.getOrDefault(PreviewGlassSettings()).normalized()
        val screenBackdrop = runCatching {
            files.decodeForDisplay(screenshot.editSource, longEdge = 1440)?.bitmap
        }.getOrNull()
        previewVisible = true
        activePreviewSourceKey = screenshot.sourceKey
        overlaySourceKey = screenshot.sourceKey
        var attached = false
        var backdropOwnedByOverlay = false
        try {
            withContext(Dispatchers.Main) {
                val overlay = previewOverlay ?: ScreenshotPreviewOverlay(
                    context = this@AutoScreenshotService,
                    scope = scope,
                    onSave = { draft -> saveDraft(draft) },
                    onDeleteOutput = { saved ->
                        withContext(NonCancellable) {
                            saved.artwork?.let { artwork ->
                                check(files.deleteArtwork(artwork)) {
                                    "Could not remove exported artwork from gallery"
                                }
                                store.removeArtwork(artwork.uri)
                            }
                            files.deleteCachedEditSource(saved.sourceKey)
                        }
                    },
                    onDiscardDraft = { draft ->
                        suppressedPreviewKeys.remove(draft.sourceKey)
                        files.deleteCachedEditSource(draft.sourceKey)
                        if (draft.mode == AutoScreenshotMode.PREVIEW_FIRST) {
                            AutoScreenshotMonitor.markSourceCompleted(
                                this@AutoScreenshotService,
                                draft.sourceKey,
                            )
                        }
                        status("已丢弃加壳预览，系统原截图已保留")
                    },
                    onDeferDraft = { draft ->
                        suppressedPreviewKeys += draft.sourceKey
                        status("待确认截图已保留，点通知查看预览")
                    },
                    onHandoffDraft = { draft ->
                        suppressedPreviewKeys.remove(draft.sourceKey)
                        AutoScreenshotMonitor.markSourceCompleted(
                            this@AutoScreenshotService,
                            draft.sourceKey,
                        )
                    },
                    onDismissed = { rescan ->
                        previewVisible = false
                        val dismissedKey = activePreviewSourceKey
                        activePreviewSourceKey = null
                        if (dismissedKey != null && overlaySourceKey == dismissedKey) {
                            overlaySourceKey = null
                        }
                        if (rescan) changes.trySend(Unit)
                    },
                ).also { previewOverlay = it }
                attached = overlay.show(screenshot, thumbnail, glassSettings, screenBackdrop)
                backdropOwnedByOverlay = attached
                previewVisible = overlay.isShowing && attached
            }
        } catch (failure: CancellationException) {
            if (!backdropOwnedByOverlay && screenBackdrop != null && !screenBackdrop.isRecycled) {
                screenBackdrop.recycle()
            }
            previewVisible = false
            throw failure
        } catch (failure: Exception) {
            if (!backdropOwnedByOverlay && screenBackdrop != null && !screenBackdrop.isRecycled) {
                screenBackdrop.recycle()
            }
            Log.w(TAG, "Could not show screenshot preview overlay", failure)
            previewVisible = false
        }
        if (!attached) {
            previewVisible = false
            if (activePreviewSourceKey == screenshot.sourceKey) activePreviewSourceKey = null
            if (overlaySourceKey == screenshot.sourceKey) overlaySourceKey = null
            if (!thumbnail.isRecycled) thumbnail.recycle()
        }
        return attached
    }

    private suspend fun resumePendingAfterUnlock() {
        if (!AutoScreenshotMonitor.hasReadPermission(this)) return
        suppressedPreviewKeys.clear()
        changes.trySend(Unit)
        val attached = deliverNextPendingPreview()
        if (attached) {
            status("新截图已生成加壳预览，尚未写入相册", cleanupUri = null)
        } else if (PendingScreenshotPreviews.count(this) > 0) {
            status("待确认截图仍保留，点此查看预览", cleanupUri = null)
        }
    }

    private suspend fun saveDraft(screenshot: AutomaticScreenshot): AutomaticSaveResult {
        val artwork = files.exportAutomatic(screenshot.source, screenshot.edit, screenshot.sourceKey)
        runCatching { store.addArtworks(listOf(artwork)) }
            .onFailure { Log.w(TAG, "Could not record saved preview", it) }
        if (screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST) {
            suppressedPreviewKeys.remove(screenshot.sourceKey)
            AutoScreenshotMonitor.markSourceCompleted(this, screenshot.sourceKey)
        }
        val cleanup = if (AutoScreenshotMonitor.onlyKeepFramed(this)) {
            files.deleteOriginalScreenshot(screenshot.source)
        } else {
            SourceCleanupResult.NOT_ATTEMPTED
        }
        val cleanupMessage = when (cleanup) {
            SourceCleanupResult.DELETED -> "加壳成品已保存，系统原截图已清理"
            SourceCleanupResult.RETAINED_NO_PERMISSION ->
                "加壳成品已保存，原截图保留（缺少文件管理权限）"
            SourceCleanupResult.RETAINED_FAILED ->
                "加壳成品已保存，原截图未能删除，已保留"
            SourceCleanupResult.NOT_ATTEMPTED ->
                "加壳成品已保存到 Pictures/FrameShot"
        }
        val cleanupFallbackUri = screenshot.source.takeIf {
            AutoScreenshotMonitor.onlyKeepFramed(this) &&
                cleanup == SourceCleanupResult.RETAINED_NO_PERMISSION
        }
        status(cleanupMessage, cleanupFallbackUri)
        ScreenshotHealth.markProcessed(this)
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

    private fun status(message: String, cleanupUri: Uri? = null) {
        AutoScreenshotMonitor.update(AutoScreenshotState(enabled = true, message = message))
        if (cleanupUri != null) {
            // An explicit cleanup action is actionable, so surface it once even if the quiet
            // monitoring notice had been swiped away earlier.
            notificationDismissed = false
            repostPendingNotification = true
        }
        pushNotification(message, cleanupUri)
    }

    private fun pushNotification(message: String, cleanupUri: Uri? = null) {
        // On Android 13+ the monitoring notice can be swiped away. Once dismissed, keep the
        // service running quietly instead of popping the notice back on every status update.
        if (notificationDismissed) return
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            manager.activeNotifications.none { it.id == NOTIFICATION_ID && it.packageName == packageName } &&
            !repostPendingNotification
        ) {
            return
        }
        repostPendingNotification = false
        manager.notify(NOTIFICATION_ID, notification(message, cleanupUri))
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "截图自动加壳", NotificationManager.IMPORTANCE_LOW).apply {
            description = "显示截图监听状态，可随时停止"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(message: String, cleanupUri: Uri?): Notification {
        val pendingCount = PendingScreenshotPreviews.count(this)
        val hasPendingPreview = pendingCount > 0
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            if (hasPendingPreview) action = ACTION_OPEN_PENDING_SCREENSHOT
        }
        val open = PendingIntent.getActivity(
            this,
            if (hasPendingPreview) 4204 else 4201,
            openIntent,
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
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_frameshot)
            .setContentTitle(if (hasPendingPreview) "壳图 · 截图预览待确认" else "壳图 · 截图自动加壳")
            .setContentText(message)
            .setContentIntent(open)
            .setDeleteIntent(dismissed)
            .setOnlyAlertOnce(true)
        if (hasPendingPreview) {
            builder.addAction(Notification.Action.Builder(null, "查看预览", open).build())
        }
        if (cleanupUri != null && AutoScreenshotMonitor.onlyKeepFramed(this)) {
            val cleanupIntent = runCatching {
                ScreenshotCleanup.deleteConfirmationIntent(this, cleanupUri)
            }.getOrNull()
            if (cleanupIntent != null) {
                builder.addAction(Notification.Action.Builder(null, "清理原截图", cleanupIntent).build())
            }
        }
        builder.addAction(Notification.Action.Builder(null, "停止监听", stop).build())
        return builder.build()
    }

    private fun startHeartbeat() {
        if (heartbeatStarted) return
        heartbeatStarted = true
        scope.launch {
            while (isActive) {
                ScreenshotHealth.heartbeat(this@AutoScreenshotService)
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    private fun registerUserPresentReceiver() {
        if (userPresentReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(userPresentReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(userPresentReceiver, filter)
            }
            userPresentReceiverRegistered = true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Could not register unlock receiver", failure)
        }
    }

    private fun unregisterUserPresentReceiver() {
        if (!userPresentReceiverRegistered) return
        userPresentReceiverRegistered = false
        runCatching { unregisterReceiver(userPresentReceiver) }
    }

    override fun onDestroy() {
        rescanRequester = null
        unregisterUserPresentReceiver()
        if (observing) contentResolver.unregisterContentObserver(observer)
        val stillEnabled = AutoScreenshotMonitor.isEnabled(this)
        activePreviewSourceKey = null
        overlaySourceKey = null
        previewOverlay?.dismiss(animated = false, rescan = false)
        previewOverlay = null
        scope.cancel()
        changes.close()
        AutoScreenshotMonitor.serviceStopped()
        if (stillEnabled) {
            ScreenshotHealth.recordStopped(this, "监听服务异常停止")
        }
        super.onDestroy()
    }

    companion object {
        @Volatile private var rescanRequester: (() -> Unit)? = null
        @Volatile private var overlaySourceKey: String? = null

        internal fun requestRescan() {
            rescanRequester?.invoke()
        }

        internal fun isOverlayPresenting(sourceKey: String): Boolean = overlaySourceKey == sourceKey

        const val CHANNEL_ID = "frameshot_auto_screenshot"
        const val NOTIFICATION_ID = 4200
        const val ACTION_STOP = "com.frameshot.app.action.STOP_AUTO_SCREENSHOT"
        const val ACTION_NOTIFICATION_DISMISSED =
            "com.frameshot.app.action.NOTIFICATION_DISMISSED"
        const val TAG = "FrameShotAuto"
        private const val HEARTBEAT_INTERVAL_MS = 30_000L
    }
}
