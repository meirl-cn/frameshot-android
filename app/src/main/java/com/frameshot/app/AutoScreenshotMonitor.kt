package com.frameshot.app

import android.Manifest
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

    val permissionName: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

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
        return started
    }

    private fun launchService(context: Context): Boolean {
        if (running || starting) return true
        starting = true
        current.value = AutoScreenshotState(enabled = true, message = "正在启动监听")
        return try {
            context.startForegroundService(Intent(context, AutoScreenshotService::class.java))
            true
        } catch (_: RuntimeException) {
            starting = false
            current.value = AutoScreenshotState(message = "监听未能启动，请回到应用后重新开启")
            false
        }
    }

    fun stop(context: Context) {
        preferences(context).edit().putBoolean("enabled", false).apply()
        context.stopService(Intent(context, AutoScreenshotService::class.java))
        starting = false
        running = false
        current.value = AutoScreenshotState()
    }

    fun refresh(context: Context) {
        if (!hasReadPermission(context)) {
            if (running || preferences(context).getBoolean("enabled", false)) {
                stop(context)
                current.value = AutoScreenshotState(message = "照片权限已收回，监听已停止")
            }
        } else if (!running && preferences(context).getBoolean("enabled", false)) {
            start(context)
        }
    }

    private fun notifyServiceConfigurationChanged(context: Context) {
        if (!running || !preferences(context).getBoolean("enabled", false)) return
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
        running = true
        current.value = AutoScreenshotState(enabled = true, message = "正在等待新截图")
    }

    internal fun serviceStopped() {
        running = false
        if (!starting) current.value = current.value.copy(enabled = false, processing = false)
    }

    internal fun startsOnBoot(context: Context): Boolean =
        preferences(context).getBoolean("startOnBoot", false)

    internal fun setStartOnBoot(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean("startOnBoot", enabled).apply()
    }

    internal fun restoreAfterBootOrUpdate(context: Context, rebooted: Boolean) {
        val preferences = preferences(context)
        if (!preferences.getBoolean("enabled", false) || !hasReadPermission(context) ||
            (rebooted && !startsOnBoot(context)) || running || starting
        ) return
        if (rebooted) preferences.edit().putLong("startedAt", System.currentTimeMillis()).apply()
        launchService(context)
    }

    internal fun preferences(context: Context) =
        context.getSharedPreferences("frameshot_screenshot_monitor", Context.MODE_PRIVATE)
}

internal fun AutoScreenshotMode.waitingMessage(): String = when (this) {
    AutoScreenshotMode.PREVIEW_FIRST ->
        "预览优先：新截图先显示加壳预览，点保存后写入相册"
    AutoScreenshotMode.AUTO_SAVE ->
        "自动保存：新截图自动加壳并保存到相册"
}

internal const val ACTION_SCREENSHOT_CONFIG_CHANGED =
    "com.frameshot.app.action.SCREENSHOT_CONFIG_CHANGED"
private const val SaveModeKey = "saveMode"
private const val OnlyKeepFramedKey = "onlyKeepFramed"

class ScreenshotBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> AutoScreenshotMonitor.restoreAfterBootOrUpdate(context, rebooted = true)
            Intent.ACTION_MY_PACKAGE_REPLACED -> AutoScreenshotMonitor.restoreAfterBootOrUpdate(context, rebooted = false)
        }
    }
}
