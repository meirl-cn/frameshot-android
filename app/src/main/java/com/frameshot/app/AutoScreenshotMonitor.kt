package com.frameshot.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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

class ScreenshotBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> AutoScreenshotMonitor.restoreAfterBootOrUpdate(context, rebooted = true)
            Intent.ACTION_MY_PACKAGE_REPLACED -> AutoScreenshotMonitor.restoreAfterBootOrUpdate(context, rebooted = false)
        }
    }
}
