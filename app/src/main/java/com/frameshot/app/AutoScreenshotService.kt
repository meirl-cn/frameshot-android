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
    private val attempts = mutableMapOf<String, Int>()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) { changes.trySend(Unit) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        val notification = notification("新截图会自动加壳并保存到相册")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        AutoScreenshotMonitor.serviceStarted()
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
        val preferences = AutoScreenshotMonitor.preferences(this)
        val completed = preferences.getStringSet("completed", emptySet()).orEmpty().toMutableSet()
        for (candidate in rows) {
            if (!preferences.getBoolean("enabled", false)) return
            val key = "${candidate.id}_${candidate.dateAddedSeconds}"
            if (key in completed || (attempts[key] ?: 0) >= 3) continue
            if (!isNewScreenshot(candidate, startedAt)) {
                if (candidate.pending || candidate.width <= 0 || candidate.size <= 0) needsRetry = true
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
                val artwork = files.exportAutomatic(uri, edit, key)
                store.addArtworks(listOf(artwork))
                completed += key
                val recorded = preferences.edit().putStringSet("completed", completed.newestKeys()).commit()
                if (recorded && candidate.dateAddedSeconds >= System.currentTimeMillis() / 1000L - 30L) {
                    latestPreview = AutomaticScreenshot(uri, edit, artwork)
                }
                attempts.remove(key)
                status("新截图已加壳并保存到 Pictures/FrameShot")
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
        latestPreview?.let(::showPreview)
        incompleteScans = if (needsRetry) incompleteScans + 1 else 0
        if (needsRetry && incompleteScans <= 5) {
            delay(900)
            changes.trySend(Unit)
        }
    }

    private fun showPreview(screenshot: AutomaticScreenshot) {
        if (!canShowScreenshotPreview()) return
        previewJob?.cancel()
        previewJob = scope.launch {
            val thumbnail = files.decodeForDisplay(screenshot.artwork.uri, longEdge = 480)?.bitmap
            withContext(Dispatchers.Main) {
                val overlay = previewOverlay ?: ScreenshotPreviewOverlay(this@AutoScreenshotService, scope) { artwork ->
                    withContext(NonCancellable) {
                        files.deleteArtwork(artwork)
                        store.removeArtwork(artwork.uri)
                    }
                }.also { previewOverlay = it }
                overlay.show(screenshot, thumbnail)
            }
        }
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
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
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
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_frameshot)
            .setContentTitle("壳图 · 截图自动加壳")
            .setContentText(message)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止监听", stop).build())
            .build()
    }

    override fun onDestroy() {
        if (observing) contentResolver.unregisterContentObserver(observer)
        scope.cancel()
        previewOverlay?.dismiss(animated = false)
        changes.close()
        AutoScreenshotMonitor.serviceStopped()
        super.onDestroy()
    }

    private fun Set<String>.newestKeys(): Set<String> = sortedWith(compareBy(
        { it.substringAfter('_').toLongOrNull() }, { it.substringBefore('_').toLongOrNull() },
    )).takeLast(512).toSet()

    private companion object {
        const val CHANNEL_ID = "frameshot_auto_screenshot"
        const val NOTIFICATION_ID = 4200
        const val ACTION_STOP = "com.frameshot.app.action.STOP_AUTO_SCREENSHOT"
        const val TAG = "FrameShotAuto"
    }
}
