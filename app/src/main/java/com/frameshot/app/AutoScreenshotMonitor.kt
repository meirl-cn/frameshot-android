package com.frameshot.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AutoScreenshotMode(val label: String) {
    PREVIEW_FIRST("预览优先"),
    AUTO_SAVE("自动保存"),
}

data class AutoScreenshotState(
    val enabled: Boolean = false,
    val processing: Boolean = false,
    val message: String? = null,
)

object AutoScreenshotMonitor {
    private val current = MutableStateFlow(AutoScreenshotState())
    val state = current.asStateFlow()
    internal var running = false
    private var starting = false
    private var startingAt = 0L

    internal val isStarting: Boolean
        get() = starting

    val permissionName: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    internal fun isEnabled(context: Context): Boolean =
        preferences(context).getBoolean("enabled", false)

    fun hasReadPermission(context: Context): Boolean =
        context.checkSelfPermission(permissionName) == PackageManager.PERMISSION_GRANTED

    internal fun saveMode(context: Context): AutoScreenshotMode =
        preferences(context).getString(SaveModeKey, null)
            ?.let { stored -> AutoScreenshotMode.entries.firstOrNull { it.name == stored } }
            ?: AutoScreenshotMode.AUTO_SAVE

    internal fun setSaveMode(context: Context, mode: AutoScreenshotMode) {
        if (saveMode(context) == mode) return
        preferences(context).edit().putString(SaveModeKey, mode.name).apply()
        if (current.value.enabled && !current.value.processing) {
            current.value = current.value.copy(message = mode.waitingMessage())
        }
        notifyServiceConfigurationChanged(context)
    }

    internal fun onlyKeepFramed(context: Context): Boolean =
        preferences(context).getBoolean(OnlyKeepFramedKey, false)

    internal fun setOnlyKeepFramed(context: Context, enabled: Boolean) {
        if (onlyKeepFramed(context) == enabled) return
        preferences(context).edit().putBoolean(OnlyKeepFramedKey, enabled).apply()
        notifyServiceConfigurationChanged(context)
    }

    internal fun canDeleteOriginalScreenshots(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
            Environment.isExternalStorageManager()
        else -> context.checkSelfPermission(
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun start(context: Context): Boolean {
        if (!hasReadPermission(context)) {
            current.value = AutoScreenshotState(message = "允许访问所有照片后，可监听新截图")
            return false
        }
        val preferences = preferences(context)
        val wasEnabled = preferences.getBoolean("enabled", false)
        if (!wasEnabled) {
            preferences.edit()
                .putLong("startedAt", System.currentTimeMillis())
                .putBoolean("enabled", true)
                .apply()
        }
        val started = launchService(context)
        if (!started && !wasEnabled) preferences.edit().putBoolean("enabled", false).apply()
        if (started) ScreenshotHealth.scheduleWatchdog(context)
        return started
    }

    private fun launchService(context: Context): Boolean {
        if (running || isStartingFresh()) return true
        starting = true
        startingAt = System.currentTimeMillis()
        current.value = AutoScreenshotState(enabled = true, message = "正在启动监听")
        return try {
            context.startForegroundService(Intent(context, AutoScreenshotService::class.java))
            true
        } catch (_: RuntimeException) {
            starting = false
            startingAt = 0L
            current.value = AutoScreenshotState(message = "监听未能启动，请回到应用后重新开启")
            false
        }
    }

    fun stop(context: Context, reason: String = "自动监听已关闭") {
        preferences(context).edit().putBoolean("enabled", false).apply()
        context.stopService(Intent(context, AutoScreenshotService::class.java))
        starting = false
        startingAt = 0L
        running = false
        current.value = AutoScreenshotState()
        ScreenshotHealth.cancelWatchdog(context)
        ScreenshotHealth.recordStopped(context, reason)
    }

    fun refresh(context: Context) {
        if (!hasReadPermission(context)) {
            if (running || isEnabled(context)) {
                stop(context, "照片读取权限已收回")
                current.value = AutoScreenshotState(message = "照片权限已收回，监听已停止")
            }
        } else if (isEnabled(context)) {
            if (!running && !isStartingFresh()) {
                recoverIfStopped(context, "应用回到前台时检测到监听服务已停止")
            } else {
                ScreenshotHealth.scheduleWatchdog(context)
            }
        }
        if (context is Activity && hasReadPermission(context)) {
            deliverPendingPreviewToActivity(context)
        }
    }

    internal fun recoverIfStopped(context: Context, reason: String): Boolean {
        if (!isEnabled(context) || !hasReadPermission(context)) return false
        if (running || isStartingFresh()) {
            ScreenshotHealth.scheduleWatchdog(context)
            return true
        }
        val started = launchService(context)
        ScreenshotHealth.recordRecovery(context, reason, started)
        if (started) ScreenshotHealth.scheduleWatchdog(context)
        return started
    }

    internal fun onUserPresent(context: Context) {
        if (!isEnabled(context) || !hasReadPermission(context)) return
        recoverIfStopped(context, "设备解锁后发现监听服务未运行")
        AutoScreenshotService.requestRescan()
    }

    internal fun markSourceCompleted(context: Context, sourceKey: String): Boolean =
        synchronized(PendingScreenshotPreviews) {
            val completed = preferences(context)
                .getStringSet("completed", emptySet())
                .orEmpty()
                .toMutableSet()
            completed += sourceKey
            PendingScreenshotPreviews.markResolved(
                context = context,
                sourceKey = sourceKey,
                completedKeys = completed.trimmedCompletedScreenshotKeys(),
            )
        }

    private fun notifyServiceConfigurationChanged(context: Context) {
        if (!running || !isEnabled(context)) return
        runCatching {
            context.startService(
                Intent(context, AutoScreenshotService::class.java)
                    .setAction(ACTION_SCREENSHOT_CONFIG_CHANGED),
            )
        }
    }

    internal fun update(value: AutoScreenshotState) { current.value = value }

    internal fun serviceStarted() {
        starting = false
        startingAt = 0L
        running = true
        current.value = AutoScreenshotState(enabled = true, message = "正在等待新截图")
    }

    internal fun serviceStopped() {
        running = false
        starting = false
        startingAt = 0L
        current.value = current.value.copy(enabled = false, processing = false)
    }

    internal fun startsOnBoot(context: Context): Boolean =
        preferences(context).getBoolean("startOnBoot", false)

    internal fun setStartOnBoot(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean("startOnBoot", enabled).apply()
    }

    internal fun restoreAfterBootOrUpdate(context: Context, rebooted: Boolean) {
        val preferences = preferences(context)
        if (!preferences.getBoolean("enabled", false) || !hasReadPermission(context) ||
            (rebooted && !startsOnBoot(context)) || running || isStartingFresh()
        ) return
        if (rebooted) preferences.edit().putLong("startedAt", System.currentTimeMillis()).apply()
        recoverIfStopped(
            context,
            if (rebooted) "开机解锁后恢复监听服务" else "应用更新后恢复监听服务",
        )
    }

    internal fun preferences(context: Context) =
        context.getSharedPreferences("frameshot_screenshot_monitor", Context.MODE_PRIVATE)

    private fun isStartingFresh(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!starting) return false
        if (nowMillis - startingAt <= START_TIMEOUT_MILLIS) return true
        starting = false
        startingAt = 0L
        return false
    }
}

internal fun AutoScreenshotMode.waitingMessage(): String = when (this) {
    AutoScreenshotMode.PREVIEW_FIRST ->
        "预览优先：新截图只生成待确认预览，不会自动写入相册"
    AutoScreenshotMode.AUTO_SAVE ->
        "自动保存：新截图自动加壳并保存到相册"
}

internal const val ACTION_SCREENSHOT_CONFIG_CHANGED =
    "com.frameshot.app.action.SCREENSHOT_CONFIG_CHANGED"
private const val SaveModeKey = "saveMode"
private const val OnlyKeepFramedKey = "onlyKeepFramed"
private const val START_TIMEOUT_MILLIS = 15_000L

class ScreenshotBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> AutoScreenshotMonitor.restoreAfterBootOrUpdate(context, rebooted = true)
            Intent.ACTION_MY_PACKAGE_REPLACED -> AutoScreenshotMonitor.restoreAfterBootOrUpdate(context, rebooted = false)
            Intent.ACTION_USER_PRESENT -> AutoScreenshotMonitor.onUserPresent(context)
        }
    }
}
