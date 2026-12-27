package com.frameshot.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

private const val PermissionPreferencesName = "frameshot_permission_onboarding"
private const val OnboardingSeenKey = "onboarding_seen"

private enum class PhotoAccess { FULL, PARTIAL, NONE }

@Composable
internal fun PermissionOnboardingHost(
    enabled: Boolean = true,
    onVisibilityChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences(PermissionPreferencesName, Context.MODE_PRIVATE)
    }
    var pending by rememberSaveable {
        mutableStateOf(!preferences.getBoolean(OnboardingSeenKey, false))
    }
    var showing by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(enabled, pending) {
        if (enabled && pending) showing = true
    }
    val visible = pending && showing
    LaunchedEffect(visible) {
        onVisibilityChanged(visible)
    }
    if (!visible) return

    PermissionOnboardingDialog(
        firstRun = true,
        onDismiss = {
            preferences.edit().putBoolean(OnboardingSeenKey, true).apply()
            pending = false
            showing = false
        },
    )
}

@Composable
internal fun PermissionOnboardingDialog(
    onDismiss: () -> Unit,
    firstRun: Boolean = false,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    var photoAccess by remember { mutableStateOf(readPhotoAccess(context)) }
    var notificationsReady by remember { mutableStateOf(notificationsAllowed(context)) }
    var overlayAllowed by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var fileAccessReady by remember {
        mutableStateOf(AutoScreenshotMonitor.canDeleteOriginalScreenshots(context))
    }
    var requested by rememberSaveable { mutableStateOf(false) }
    var showLockGuide by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        photoAccess = readPhotoAccess(context)
        notificationsReady = notificationsAllowed(context)
        requested = true
    }

    val fileAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        fileAccessReady = AutoScreenshotMonitor.canDeleteOriginalScreenshots(context)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        photoAccess = readPhotoAccess(context)
        notificationsReady = notificationsAllowed(context)
        overlayAllowed = Settings.canDrawOverlays(context)
        fileAccessReady = AutoScreenshotMonitor.canDeleteOriginalScreenshots(context)
    }

    val allReady = photoAccess == PhotoAccess.FULL && notificationsReady
    val needsSettingsHint = requested && !allReady
    val requestRuntimePermissions = {
        val permissions = runtimePermissionsToRequest(context)
        if (permissions.isNotEmpty()) {
            requested = true
            permissionLauncher.launch(permissions)
        }
    }
    val requestFileAccess = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            openFileAccessSettings(context)
        } else {
            fileAccessLauncher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .tonalIconWell(RoundedCornerShape(16.dp), accent = true),
                contentAlignment = Alignment.Center,
            ) {
                FrameGlyph(
                    glyph = Glyph.Shield,
                    modifier = Modifier.size(24.dp),
                    tint = colorScheme.primary,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (firstRun) "开启所需权限" else "权限管理",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (firstRun) "首次使用请开启以下权限" else "按需开启或检查当前授权状态",
                    style = MaterialTheme.typography.labelLarge,
                    color = colorScheme.primary,
                )
            }
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = colorScheme.outlineVariant.copy(alpha = 0.68f),
        )

        Text(
            text = "壳图只在本机处理图片。照片和通知用于自动加壳，悬浮窗用于左下角预览；开启“只保留加壳成品”时，文件管理权限用于在成品保存成功后清理系统原截图。",
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PermissionRow(
                glyph = Glyph.Image,
                title = "照片与截图",
                description = when (photoAccess) {
                    PhotoAccess.FULL -> "已开启，可自动发现新截图"
                    PhotoAccess.PARTIAL -> "仅可读取已选照片，自动监听需允许访问全部照片"
                    PhotoAccess.NONE -> "用于发现新截图并自动加壳"
                },
                granted = photoAccess == PhotoAccess.FULL,
            ) {
                PermissionStatus(
                    text = when (photoAccess) {
                        PhotoAccess.FULL -> "已开启"
                        PhotoAccess.PARTIAL -> "部分开启"
                        PhotoAccess.NONE -> "待开启"
                    },
                    granted = photoAccess == PhotoAccess.FULL,
                )
            }

            PermissionRow(
                glyph = Glyph.Notification,
                title = "通知",
                description = if (notificationsReady) {
                    "已开启，可显示后台状态与更新提醒"
                } else {
                    "用于后台加壳状态与版本更新提醒"
                },
                granted = notificationsReady,
            ) {
                PermissionStatus(
                    text = if (notificationsReady) "已开启" else "待开启",
                    granted = notificationsReady,
                )
            }

            PermissionRow(
                glyph = Glyph.FloatingWindow,
                title = "悬浮预览小窗",
                description = if (overlayAllowed) {
                    "已开启，左下角可快速查看与编辑成品"
                } else {
                    "可选，开启后在左下角预览、编辑或删除成品"
                },
                granted = overlayAllowed,
            ) {
                if (overlayAllowed) {
                    PermissionStatus(text = "已开启", granted = true)
                } else {
                    GlassButton(
                        onClick = { openScreenshotOverlaySettings(context) },
                        shape = RoundedCornerShape(14.dp),
                        tone = GlassTone.CLEAR,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "去开启",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            PermissionRow(
                glyph = Glyph.Layers,
                title = "文件管理（可选）",
                description = if (fileAccessReady) {
                    "已开启；保存成品后可按需清理系统原截图"
                } else {
                    "仅开启“只保留加壳成品”时需要，删除失败会保留原图"
                },
                granted = fileAccessReady,
            ) {
                if (fileAccessReady) {
                    PermissionStatus(text = "已开启", granted = true)
                } else {
                    GlassButton(
                        onClick = requestFileAccess,
                        shape = RoundedCornerShape(14.dp),
                        tone = GlassTone.CLEAR,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "去开启",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            PermissionRow(
                glyph = Glyph.Shield,
                title = "后台运行加锁（建议）",
                description = "在多任务界面锁定壳图，清理后台时保留截图监听",
                granted = false,
            ) {
                GlassButton(
                    onClick = { showLockGuide = true },
                    shape = RoundedCornerShape(14.dp),
                    tone = GlassTone.CLEAR,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "查看方法",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (needsSettingsHint) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassInsetSurface(RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "若系统未弹出授权框，可前往应用设置手动开启。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                GlassButton(
                    onClick = { openBackgroundAppDetails(context) },
                    modifier = Modifier.align(Alignment.End),
                    shape = RoundedCornerShape(14.dp),
                    tone = GlassTone.CLEAR,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "去设置",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!allReady) {
                GlassButton(
                    onClick = { dialog.dismiss() },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(18.dp),
                    tone = GlassTone.CLEAR,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "稍后再说",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            GlassButton(
                onClick = {
                    if (allReady) dialog.dismiss() else requestRuntimePermissions()
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(18.dp),
                tone = GlassTone.ACCENT,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = when {
                        allReady -> "完成"
                        requested -> "重新授权"
                        else -> "开启所需权限"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    if (showLockGuide) {
        BackgroundTaskLockGuideDialog(onDismiss = { showLockGuide = false })
    }
}

@Composable
internal fun PermissionAccessCard(
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(24.dp),
                tone = GlassTone.PANEL,
                interactionSource = interaction,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onOpen,
            )
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .tonalIconWell(RoundedCornerShape(14.dp), accent = true),
            contentAlignment = Alignment.Center,
        ) {
            FrameGlyph(
                glyph = Glyph.Shield,
                modifier = Modifier.size(21.dp),
                tint = colorScheme.primary,
            )
        }
        Spacer(modifier = Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "权限管理",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "照片、通知、悬浮预览与文件管理授权",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "管理",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.primary,
        )
    }
}

@Composable
private fun PermissionRow(
    glyph: Glyph,
    title: String,
    description: String,
    granted: Boolean,
    trailing: @Composable () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val stacked = LocalDensity.current.fontScale > 1.35f
    val rowModifier = Modifier
        .fillMaxWidth()
        .glassRowSurface(
            shape = RoundedCornerShape(20.dp),
            selected = granted,
        )

    if (stacked) {
        Column(
            modifier = rowModifier.padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PermissionGlyph(glyph, granted)
                Spacer(modifier = Modifier.width(11.dp))
                PermissionCopy(title, description)
            }
            Spacer(modifier = Modifier.height(9.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                trailing()
            }
        }
    } else {
        Row(
            modifier = rowModifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PermissionGlyph(glyph, granted)
            Spacer(modifier = Modifier.width(11.dp))
            PermissionCopy(title, description)
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
private fun PermissionGlyph(glyph: Glyph, granted: Boolean) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(40.dp)
            .tonalIconWell(RoundedCornerShape(13.dp), accent = granted),
        contentAlignment = Alignment.Center,
    ) {
        FrameGlyph(
            glyph = glyph,
            modifier = Modifier.size(21.dp),
            tint = if (granted) colorScheme.primary else colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.PermissionCopy(
    title: String,
    description: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(modifier = Modifier.weight(1f)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PermissionStatus(
    text: String,
    granted: Boolean,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = if (granted) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        textAlign = TextAlign.End,
    )
}

private fun readPhotoAccess(context: Context): PhotoAccess {
    if (AutoScreenshotMonitor.hasReadPermission(context)) return PhotoAccess.FULL
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
        PackageManager.PERMISSION_GRANTED
    ) {
        return PhotoAccess.PARTIAL
    }
    return PhotoAccess.NONE
}

private fun notificationsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

private fun runtimePermissionsToRequest(context: Context): Array<String> = buildList {
    if (!AutoScreenshotMonitor.hasReadPermission(context)) {
        add(AutoScreenshotMonitor.permissionName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !notificationsAllowed(context)
    ) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()
