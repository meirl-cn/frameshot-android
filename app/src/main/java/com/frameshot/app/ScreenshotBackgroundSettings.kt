package com.frameshot.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

private const val HideFromRecentsKey = "hideFromRecents"

internal fun applyRecentTaskVisibility(context: Context) {
    val preferences = AutoScreenshotMonitor.preferences(context)
    if (!preferences.contains(HideFromRecentsKey)) return
    val hidden = preferences.getBoolean(HideFromRecentsKey, false)
    context.getSystemService(ActivityManager::class.java).appTasks.forEach { task ->
        // A task may disappear between enumerating it and updating its flags.
        runCatching { task.setExcludeFromRecents(hidden) }
    }
}

internal fun openScreenshotOverlaySettings(context: Context) = openSystemSettings(context, Intent(
    Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", context.packageName, null),
))

internal fun isBackgroundWhitelisted(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)
        .isIgnoringBatteryOptimizations(context.packageName)

@SuppressLint("BatteryLife")
internal fun requestBackgroundWhitelist(context: Context) {
    val request = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.fromParts("package", context.packageName, null),
    )
    if (runCatching { context.startActivity(request) }.isFailure) {
        openBatteryOptimizationSettings(context)
    }
}

internal fun openBatteryOptimizationSettings(context: Context) {
    openSystemSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
}

internal fun openFileAccessSettings(context: Context) {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
        openBackgroundAppDetails(context)
        return
    }
    val packageUri = Uri.fromParts("package", context.packageName, null)
    val appAccess = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri)
    if (runCatching { context.startActivity(appAccess) }.isSuccess) return
    val allFiles = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
    if (runCatching { context.startActivity(allFiles) }.isFailure) {
        openBackgroundAppDetails(context)
    }
}

private fun openSystemSettings(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        openBackgroundAppDetails(context)
    } catch (_: SecurityException) {
        openBackgroundAppDetails(context)
    }
}

internal fun openBackgroundAppDetails(context: Context) {
    val appDetails = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null),
    )
    if (runCatching { context.startActivity(appDetails) }.isFailure) {
        Toast.makeText(context, "请在系统设置中找到壳图并调整权限", Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun ScreenshotBackgroundSettings(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val preferences = remember(context) { AutoScreenshotMonitor.preferences(context) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var overlayAllowed by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var ignoresBattery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    var startOnBoot by remember { mutableStateOf(AutoScreenshotMonitor.startsOnBoot(context)) }
    var hideFromRecents by remember { mutableStateOf(preferences.getBoolean(HideFromRecentsKey, false)) }
    val rowShape = RoundedCornerShape(18.dp)
    val overlayInteraction = remember { MutableInteractionSource() }
    val startOnBootInteraction = remember { MutableInteractionSource() }
    val batteryInteraction = remember { MutableInteractionSource() }
    val hideFromRecentsInteraction = remember { MutableInteractionSource() }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlayAllowed = Settings.canDrawOverlays(context)
        ignoresBattery = power.isIgnoringBatteryOptimizations(context.packageName)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(24.dp),
                tone = GlassTone.PANEL,
            )
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BackgroundSettingRow(
            title = "截图悬浮预览",
            description = "在屏幕左下角预览、保存、编辑或删除加壳结果",
            modifier = Modifier
                .liquidGlass(
                    shape = rowShape,
                    tone = if (overlayAllowed) GlassTone.SELECTED else GlassTone.CLEAR,
                    interactionSource = overlayInteraction,
                )
                .clickable(
                    interactionSource = overlayInteraction,
                    indication = null,
                    role = Role.Button,
                ) { openScreenshotOverlaySettings(context) },
        ) { SettingStatus(if (overlayAllowed) "已授权" else "去授权") }
        BackgroundSettingRow(
            title = "开机启动",
            description = "已开启自动加壳时，开机解锁后恢复监听",
            modifier = Modifier
                .liquidGlass(
                    shape = rowShape,
                    tone = if (startOnBoot) GlassTone.SELECTED else GlassTone.CLEAR,
                    interactionSource = startOnBootInteraction,
                )
                .toggleable(
                    value = startOnBoot,
                    interactionSource = startOnBootInteraction,
                    indication = null,
                    role = Role.Switch,
                ) { enabled ->
                    AutoScreenshotMonitor.setStartOnBoot(context, enabled)
                    startOnBoot = enabled
                },
        ) { GlassSwitch(checked = startOnBoot, onCheckedChange = null) }
        BackgroundSettingRow(
            title = "后台白名单",
            description = if (ignoresBattery) {
                "已加入系统电池白名单，可继续在后台运行"
            } else {
                "允许壳图忽略电池优化，避免自动加壳被系统暂停"
            },
            modifier = Modifier
                .liquidGlass(
                    shape = rowShape,
                    tone = if (ignoresBattery) GlassTone.SELECTED else GlassTone.CLEAR,
                    interactionSource = batteryInteraction,
                )
                .clickable(
                    interactionSource = batteryInteraction,
                    indication = null,
                    role = Role.Button,
                ) {
                    if (ignoresBattery) {
                        openBatteryOptimizationSettings(context)
                    } else {
                        requestBackgroundWhitelist(context)
                    }
                },
        ) { SettingStatus(if (ignoresBattery) "已加入" else "去添加") }
        BackgroundSettingRow(
            title = "在最近任务列表中隐藏",
            description = "隐藏任务卡片，仍可从桌面图标打开壳图",
            modifier = Modifier
                .liquidGlass(
                    shape = rowShape,
                    tone = if (hideFromRecents) GlassTone.SELECTED else GlassTone.CLEAR,
                    interactionSource = hideFromRecentsInteraction,
                )
                .toggleable(
                    value = hideFromRecents,
                    interactionSource = hideFromRecentsInteraction,
                    indication = null,
                    role = Role.Switch,
                ) { enabled ->
                    preferences.edit().putBoolean(HideFromRecentsKey, enabled).apply()
                    hideFromRecents = enabled
                    applyRecentTaskVisibility(context)
                },
        ) { GlassSwitch(checked = hideFromRecents, onCheckedChange = null) }
    }
}

@Composable
internal fun BackgroundSettingRow(
    title: String,
    description: String,
    modifier: Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(modifier)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        trailing()
    }
}

@Composable
private fun SettingStatus(value: String) {
    Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}
