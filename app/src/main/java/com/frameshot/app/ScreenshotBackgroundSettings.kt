package com.frameshot.app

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val appContext = remember(context) { context.applicationContext ?: context }
    val preferences = remember(context) { AutoScreenshotMonitor.preferences(context) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val haptics = LocalHapticFeedback.current
    var overlayAllowed by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var ignoresBattery by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    var startOnBoot by remember { mutableStateOf(AutoScreenshotMonitor.startsOnBoot(context)) }
    var hideFromRecents by remember { mutableStateOf(preferences.getBoolean(HideFromRecentsKey, false)) }
    var showLockGuide by rememberSaveable { mutableStateOf(false) }
    var showVendorGuide by rememberSaveable { mutableStateOf(false) }
    var diagnosticNotice by remember { mutableStateOf<String?>(null) }
    val healthRevision by ScreenshotHealth.revision.collectAsStateWithLifecycle()
    val diagnosticsRevision by ScreenshotDiagnostics.revision.collectAsStateWithLifecycle()
    val health = remember(appContext, healthRevision) { ScreenshotHealth.snapshot(appContext) }
    val diagnostics = remember(appContext, diagnosticsRevision) {
        ScreenshotDiagnostics.snapshot(appContext)
    }
    val rowShape = RoundedCornerShape(18.dp)
    val overlayInteraction = remember { MutableInteractionSource() }
    val startOnBootInteraction = remember { MutableInteractionSource() }
    val lockGuideInteraction = remember { MutableInteractionSource() }
    val vendorGuideInteraction = remember { MutableInteractionSource() }
    val batteryInteraction = remember { MutableInteractionSource() }
    val hideFromRecentsInteraction = remember { MutableInteractionSource() }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        overlayAllowed = Settings.canDrawOverlays(context)
        ignoresBattery = power.isIgnoringBatteryOptimizations(context.packageName)
        AutoScreenshotMonitor.refresh(appContext)
    }

    CompositionLocalProvider(
        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(28.dp),
                    tone = GlassTone.PANEL,
                    elevated = true,
                )
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
        BackgroundSettingRow(
            title = "截图悬浮预览",
            description = "在屏幕左下角预览、保存、编辑或删除加壳结果",
            modifier = Modifier
                .glassRowSurface(
                    shape = rowShape,
                    selected = overlayAllowed,
                    interactionSource = overlayInteraction,
                )
                .clickable(
                    interactionSource = overlayInteraction,
                    indication = null,
                    role = Role.Button,
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    openScreenshotOverlaySettings(context)
                },
        ) { SettingStatus(if (overlayAllowed) "已授权" else "去授权") }
        BackgroundSettingRow(
            title = "开机启动",
            description = "已开启自动加壳时，开机解锁后恢复监听",
            modifier = Modifier
                .glassRowSurface(
                    shape = rowShape,
                    selected = startOnBoot,
                    interactionSource = startOnBootInteraction,
                )
                .toggleable(
                    value = startOnBoot,
                    interactionSource = startOnBootInteraction,
                    indication = null,
                    role = Role.Switch,
                ) { enabled ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    AutoScreenshotMonitor.setStartOnBoot(context, enabled)
                    startOnBoot = enabled
                },
        ) { GlassSwitch(checked = startOnBoot, onCheckedChange = null) }
        BackgroundSettingRow(
            title = "后台运行加锁",
            description = "在多任务界面锁定壳图，清理后台时保留截图监听",
            modifier = Modifier
                .glassRowSurface(
                    shape = rowShape,
                    interactionSource = lockGuideInteraction,
                )
                .clickable(
                    interactionSource = lockGuideInteraction,
                    indication = null,
                    role = Role.Button,
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showLockGuide = true
                },
        ) { SettingStatus("查看方法") }
        BackgroundSettingRow(
            title = "忽略电池优化",
            description = "在系统电池设置中允许壳图持续在后台运行",
            modifier = Modifier
                .glassRowSurface(
                    shape = rowShape,
                    selected = ignoresBattery,
                    interactionSource = batteryInteraction,
                )
                .clickable(
                    interactionSource = batteryInteraction,
                    indication = null,
                    role = Role.Button,
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    openSystemSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                },
        ) { SettingStatus(if (ignoresBattery) "已允许" else "去设置") }
        BackgroundSettingRow(
            title = "在最近任务列表中隐藏",
            description = "隐藏任务卡片，仍可从桌面图标打开壳图",
            modifier = Modifier
                .glassRowSurface(
                    shape = rowShape,
                    selected = hideFromRecents,
                    interactionSource = hideFromRecentsInteraction,
                )
                .toggleable(
                    value = hideFromRecents,
                    interactionSource = hideFromRecentsInteraction,
                    indication = null,
                    role = Role.Switch,
                ) { enabled ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    preferences.edit().putBoolean(HideFromRecentsKey, enabled).apply()
                    hideFromRecents = enabled
                    applyRecentTaskVisibility(context)
                },
        ) { GlassSwitch(checked = hideFromRecents, onCheckedChange = null) }
        BackgroundSettingRow(
            title = "厂商自启动与后台限制",
            description = "按机型开启自启动、后台高耗电和无限制策略",
            modifier = Modifier
                .glassRowSurface(
                    shape = rowShape,
                    interactionSource = vendorGuideInteraction,
                )
                .clickable(
                    interactionSource = vendorGuideInteraction,
                    indication = null,
                    role = Role.Button,
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showVendorGuide = true
                },
        ) { SettingStatus("查看方法") }
        ScreenshotDiagnosticsPanel(
            health = health,
            diagnostics = diagnostics,
            notice = diagnosticNotice,
            onRescan = {
                val requested = ScreenshotDiagnostics.requestRescan(context)
                diagnosticNotice = if (requested) {
                    "已请求重新扫描，新结果会显示在下方"
                } else {
                    "请先启用自动监听并授予照片读取权限"
                }
            },
            onClear = {
                ScreenshotDiagnostics.clear(appContext)
                diagnosticNotice = "已清空最近候选识别记录"
            },
        )
        }
    }
    if (showLockGuide) {
        BackgroundTaskLockGuideDialog(onDismiss = { showLockGuide = false })
    }
    if (showVendorGuide) {
        VendorBackgroundGuideDialog(
            onDismiss = { showVendorGuide = false },
            onOpenAppSettings = { openBackgroundAppDetails(context) },
            onOpenBatterySettings = {
                openSystemSettings(
                    context,
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                )
            },
        )
    }
}

@Composable
private fun ScreenshotDiagnosticsPanel(
    health: ScreenshotHealthSnapshot,
    diagnostics: ScreenshotDiagnosticsSnapshot,
    notice: String?,
    onRescan: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val healthColor = when {
        !health.enabled -> colors.onSurfaceVariant
        !health.hasReadPermission || (!health.serviceRunning && !health.serviceStarting) -> colors.error
        else -> colors.primary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassInsetSurface(RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "监听健康与识别诊断",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
        )
        Text(
            text = health.statusText(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = healthColor,
        )
        health.lastRecoveryReason?.takeIf(String::isNotBlank)?.let { reason ->
            val result = if (health.lastRecoverySucceeded) "已发起恢复" else "恢复未成功"
            Text(
                text = "最近恢复：$result · $reason（${formatDiagnosticTime(health.lastRecoveryAtMillis)}）",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (health.enabled && !health.serviceRunning && !health.serviceStarting) {
            health.lastStopReason?.takeIf(String::isNotBlank)?.let { reason ->
                Text(
                    text = "最近停止：$reason（${formatDiagnosticTime(health.lastStopAtMillis)}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        if (health.pendingPreviewCount > 0) {
            Text(
                text = "待确认预览：${health.pendingPreviewCount} 张，尚未写入相册",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = colors.primary,
            )
        }
        Text(
            text = diagnostics.headline(),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurface,
        )
        Text(
            text = diagnostics.detailText(),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassButton(
                onClick = onRescan,
                enabled = health.enabled && health.hasReadPermission && !health.serviceStarting,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                tone = GlassTone.ACCENT,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "立即重新扫描",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                )
            }
            GlassButton(
                onClick = onClear,
                enabled = diagnostics.entries.isNotEmpty() || diagnostics.lastScanAtMillis > 0L,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                tone = GlassTone.CLEAR,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "清空诊断记录",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                )
            }
        }
        notice?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VendorBackgroundGuideDialog(
    onDismiss: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        Text(
            text = "厂商自启动与后台限制",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colors.onSurface,
        )
        Text(
            text = "不同系统版本路径可能略有差异。允许自启动和后台运行后，截图监听更容易在锁屏或清理后台后继续工作。",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        VendorGuideEntry(
            title = "小米 / 红米",
            body = "应用设置 > 授权管理 > 自启动；省电策略选择「无限制」。",
        )
        VendorGuideEntry(
            title = "OPPO / 一加 / realme",
            body = "应用 > 自启动；电池 > 应用耗电管理 > 允许后台运行。",
        )
        VendorGuideEntry(
            title = "vivo / iQOO",
            body = "应用与权限 > 权限管理 > 自启动；电池 > 后台耗电管理 > 允许后台高耗电。",
        )
        VendorGuideEntry(
            title = "华为 / 荣耀",
            body = "应用启动管理 > 关闭自动管理，允许自启动、关联启动和后台活动。",
        )
        VendorGuideEntry(
            title = "三星 Galaxy",
            body = "电池 > 后台使用限制 > 从不自动休眠的应用，加入壳图。",
        )
        VendorGuideEntry(
            title = "Google Pixel / 原生 Android",
            body = "电池 > 不受限制；并在应用信息中允许后台使用。",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassButton(
                onClick = { dialog.dismiss { onOpenAppSettings() } },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(16.dp),
                tone = GlassTone.CLEAR,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "应用设置",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            GlassButton(
                onClick = { dialog.dismiss { onOpenBatterySettings() } },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(16.dp),
                tone = GlassTone.ACCENT,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "电池优化",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        GlassButton(
            onClick = { dialog.dismiss() },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            tone = GlassTone.CLEAR,
        ) {
            Text(
                text = "知道了",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun VendorGuideEntry(
    title: String,
    body: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun BackgroundSettingRow(
    title: String,
    description: String,
    modifier: Modifier,
    trailing: @Composable () -> Unit,
) {
    val stacked = LocalDensity.current.fontScale > 1.35f
    if (stacked) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(modifier)
                .padding(horizontal = 14.dp, vertical = 13.dp),
        ) {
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
            Spacer(modifier = Modifier.height(9.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                trailing()
            }
        }
    } else {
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
}

@Composable
private fun SettingStatus(value: String) {
    Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}
