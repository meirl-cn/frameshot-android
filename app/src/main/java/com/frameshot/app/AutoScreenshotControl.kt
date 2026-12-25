package com.frameshot.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val PartialPhotoAccessMessage = "选择允许所有照片才能监听新截图"
private const val NotificationOffMessage = "通知已关闭，可在系统设置开启"

@Composable
internal fun AutoScreenshotControl(
    modifier: Modifier = Modifier,
    offerOverlayPermission: Boolean = true,
    showWorkflowSettings: Boolean = false,
    showBackgroundWhitelistGuide: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = MaterialTheme.colorScheme
    val monitorState by AutoScreenshotMonitor.state.collectAsStateWithLifecycle()
    var photoAvailable by remember { mutableStateOf(AutoScreenshotMonitor.hasReadPermission(context)) }
    var overlayAllowed by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var backgroundWhitelisted by remember { mutableStateOf(isBackgroundWhitelisted(context)) }
    var permissionNotice by remember { mutableStateOf<String?>(null) }
    var showSettingsAction by remember { mutableStateOf(false) }
    var permissionAttempted by remember { mutableStateOf(false) }
    var notificationRequestOnly by remember { mutableStateOf(false) }
    var saveMode by remember { mutableStateOf(AutoScreenshotMonitor.saveMode(context)) }
    var onlyKeepFramed by remember { mutableStateOf(AutoScreenshotMonitor.onlyKeepFramed(context)) }
    var fileAccessAllowed by remember {
        mutableStateOf(AutoScreenshotMonitor.canDeleteOriginalScreenshots(context))
    }
    val latestPermissionAttempted = rememberUpdatedState(permissionAttempted)

    val photoPermission = AutoScreenshotMonitor.permissionName

    val startMonitor: () -> Boolean = {
        val started = AutoScreenshotMonitor.state.value.enabled ||
            AutoScreenshotMonitor.start(context)
        photoAvailable = AutoScreenshotMonitor.hasReadPermission(context)
        if (started) {
            permissionNotice = null
            showSettingsAction = false
        } else {
            permissionNotice = "自动监听启动失败，请检查系统权限后重试。"
            showSettingsAction = true
        }
        started
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        val photoGranted = AutoScreenshotMonitor.hasReadPermission(context)
        val notificationsGranted = notificationsAllowed(context)
        photoAvailable = photoGranted

        if (notificationRequestOnly) {
            notificationRequestOnly = false
            when {
                !photoGranted && hasPartialPhotoAccess(context) -> {
                    permissionNotice = PartialPhotoAccessMessage
                    showSettingsAction = true
                }

                !photoGranted -> {
                    permissionNotice = "需要授予照片读取权限，请在系统设置中允许后重试。"
                    showSettingsAction = true
                }

                notificationsGranted -> {
                    permissionNotice = null
                    showSettingsAction = false
                }

                else -> {
                    permissionNotice = NotificationOffMessage
                    showSettingsAction = true
                }
            }
        } else {
            when {
                !photoGranted && hasPartialPhotoAccess(context) -> {
                    permissionNotice = PartialPhotoAccessMessage
                    showSettingsAction = true
                }

                !photoGranted -> {
                    permissionNotice = "需要授予照片读取权限，请在系统设置中允许后重试。"
                    showSettingsAction = true
                }

                else -> {
                    val started = AutoScreenshotMonitor.state.value.enabled || startMonitor()
                    if (started && !notificationsGranted) {
                        permissionNotice = NotificationOffMessage
                        showSettingsAction = true
                    }
                }
            }
        }
    }

    val fileAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        fileAccessAllowed = AutoScreenshotMonitor.canDeleteOriginalScreenshots(context)
    }

    val requestFileAccess: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            openFileAccessSettings(context)
        } else {
            fileAccessLauncher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    val setMonitoring: (Boolean) -> Unit = { enabled ->
        if (enabled) {
            permissionAttempted = true
            permissionNotice = null
            showSettingsAction = false
            if (AutoScreenshotMonitor.hasReadPermission(context)) {
                val started = startMonitor()
                if (started && !notificationsAllowed(context)) {
                    permissionNotice = NotificationOffMessage
                    showSettingsAction = true
                    notificationRequestOnly = true
                    permissionsLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
            } else {
                permissionsLauncher.launch(screenshotPermissions(photoPermission))
            }
        } else {
            permissionAttempted = false
            notificationRequestOnly = false
            AutoScreenshotMonitor.stop(context)
            photoAvailable = AutoScreenshotMonitor.hasReadPermission(context)
            permissionNotice = null
            showSettingsAction = false
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val photoReady = AutoScreenshotMonitor.hasReadPermission(context)
                val notificationReady = notificationsAllowed(context)
                photoAvailable = photoReady
                overlayAllowed = Settings.canDrawOverlays(context)
                backgroundWhitelisted = isBackgroundWhitelisted(context)
                saveMode = AutoScreenshotMonitor.saveMode(context)
                onlyKeepFramed = AutoScreenshotMonitor.onlyKeepFramed(context)
                fileAccessAllowed = AutoScreenshotMonitor.canDeleteOriginalScreenshots(context)
                if (latestPermissionAttempted.value) {
                    when {
                        !photoReady && hasPartialPhotoAccess(context) -> {
                            permissionNotice = PartialPhotoAccessMessage
                            showSettingsAction = true
                        }

                        !photoReady -> {
                            permissionNotice = "需要授予照片读取权限，请在系统设置中允许后重试。"
                            showSettingsAction = true
                        }

                        else -> {
                            val startedOrRunning = AutoScreenshotMonitor.state.value.enabled || startMonitor()
                            if (startedOrRunning) {
                                if (notificationReady) {
                                    permissionNotice = null
                                    showSettingsAction = false
                                } else {
                                    permissionNotice = NotificationOffMessage
                                    showSettingsAction = true
                                }
                            }
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val enabled = monitorState.enabled
    val permissionWarning = permissionNotice ?: if (enabled && !photoAvailable) {
        "照片读取权限已关闭，请重新授权后再继续监听新截图。"
    } else {
        null
    }
    val shouldOfferSettings = showSettingsAction || (enabled && !photoAvailable)
    val monitorMessage = monitorState.message?.takeIf { it.isNotBlank() && permissionWarning == null }
    val interaction = remember { MutableInteractionSource() }
    val cardShape = RoundedCornerShape(24.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = cardShape,
                tone = if (enabled) GlassTone.SELECTED else GlassTone.PANEL,
                interactionSource = interaction,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = enabled,
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = setMonitoring,
                )
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(15.dp),
                        tone = if (enabled) GlassTone.ACCENT else GlassTone.CLEAR,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AutoCaptureGlyph(
                    tint = if (enabled) colors.onPrimary else colors.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "截图自动加壳",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = when (saveMode) {
                        AutoScreenshotMode.AUTO_SAVE ->
                            "自动保存流程：新截图自动加壳并写入相册，可在左下角小窗查看、编辑或删除成品。"
                        AutoScreenshotMode.PREVIEW_FIRST ->
                            "预览优先流程：新截图先生成加壳预览，不写入相册；在小窗点保存后才存成品。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (enabled) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            "监听通知可滑动收起，收起后不会反复弹出。"
                        } else {
                            "监听期间显示低优先级通知，Android 13 及以上可滑动收起。"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant.copy(alpha = 0.86f),
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            GlassSwitch(
                checked = enabled,
                onCheckedChange = null,
            )
        }

        if (showWorkflowSettings) {
            val keepFramedInteraction = remember { MutableInteractionSource() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(20.dp),
                        tone = GlassTone.CLEAR,
                    )
                    .padding(10.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(7.dp),
            ) {
                Text(
                    text = "新截图处理流程",
                    modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                AutoScreenshotMode.entries.forEach { option ->
                    ScreenshotModeOption(
                        option = option,
                        selected = saveMode == option,
                        onSelect = {
                            if (saveMode != option) {
                                AutoScreenshotMonitor.setSaveMode(context, option)
                                saveMode = option
                            }
                        },
                    )
                }
                BackgroundSettingRow(
                    title = "只保留加壳成品",
                    description = when {
                        !onlyKeepFramed -> "系统原截图和加壳成品都会保留"
                        fileAccessAllowed -> "成品保存成功后删除系统原截图，失败时保留原图"
                        else -> "保存成功后删除系统原截图；需要文件管理权限"
                    },
                    modifier = Modifier
                        .liquidGlass(
                            shape = RoundedCornerShape(16.dp),
                            tone = if (onlyKeepFramed) GlassTone.SELECTED else GlassTone.CLEAR,
                            interactionSource = keepFramedInteraction,
                        )
                        .toggleable(
                            value = onlyKeepFramed,
                            interactionSource = keepFramedInteraction,
                            indication = null,
                            role = Role.Switch,
                        ) { enabled ->
                            AutoScreenshotMonitor.setOnlyKeepFramed(context, enabled)
                            onlyKeepFramed = enabled
                        },
                ) {
                    GlassSwitch(
                        checked = onlyKeepFramed,
                        onCheckedChange = null,
                    )
                }
                if (onlyKeepFramed && !fileAccessAllowed) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(
                                shape = RoundedCornerShape(15.dp),
                                tone = GlassTone.SELECTED,
                            )
                            .padding(12.dp),
                    ) {
                        Text(
                            text = "清理系统原截图需要文件管理权限。未授权或删除失败时会保留原截图，加壳成品不受影响。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                        )
                        Spacer(modifier = Modifier.height(9.dp))
                        GlassButton(
                            onClick = requestFileAccess,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp),
                            shape = RoundedCornerShape(14.dp),
                            tone = GlassTone.ACCENT,
                        ) {
                            Text(
                                text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    "开启文件管理权限"
                                } else {
                                    "允许写入存储"
                                },
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        if (monitorState.processing || monitorMessage != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(14.dp),
                        tone = GlassTone.CLEAR,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (monitorState.processing) {
                    Text(
                        text = "正在处理新截图…",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                    )
                }
                if (monitorMessage != null) {
                    if (monitorState.processing) {
                        Spacer(modifier = Modifier.height(3.dp))
                    }
                    Text(
                        text = monitorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        if (permissionWarning != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(15.dp),
                        tone = GlassTone.CLEAR,
                    )
                    .padding(12.dp),
            ) {
                Text(
                    text = permissionWarning,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                if (shouldOfferSettings) {
                    Spacer(modifier = Modifier.height(9.dp))
                    GlassButton(
                        onClick = { openBackgroundAppDetails(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(15.dp),
                        tone = GlassTone.ACCENT,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "打开应用权限设置",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        if (enabled && offerOverlayPermission && !overlayAllowed) {
            GlassButton(
                onClick = { openScreenshotOverlaySettings(context) },
                modifier = Modifier
                    .align(Alignment.Start)
                    .padding(start = 12.dp, bottom = 6.dp)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(16.dp),
                tone = GlassTone.CLEAR,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "授权截图悬浮预览",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = colors.primary,
                )
            }
        }
        if (enabled && showBackgroundWhitelistGuide && !backgroundWhitelisted) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(16.dp),
                        tone = GlassTone.CLEAR,
                    )
                    .padding(12.dp),
            ) {
                Text(
                    text = "建议加入后台白名单",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "避免系统省电策略暂停截图监听；如系统还有「后台高耗电 / 自启动」选项，请一并允许。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(9.dp))
                GlassButton(
                    onClick = { requestBackgroundWhitelist(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp),
                    shape = RoundedCornerShape(14.dp),
                    tone = GlassTone.ACCENT,
                ) {
                    Text(
                        text = "加入后台白名单",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScreenshotModeOption(
    option: AutoScreenshotMode,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val description = when (option) {
        AutoScreenshotMode.AUTO_SAVE ->
            "自动加壳并写入相册，小窗可查看、编辑或删除加壳成品。"
        AutoScreenshotMode.PREVIEW_FIRST ->
            "自动加壳但暂不写入相册，小窗点保存后再存成品；未授权悬浮窗时会自动保存避免丢失。"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(16.dp),
                tone = if (selected) GlassTone.SELECTED else GlassTone.CLEAR,
                interactionSource = interaction,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = option.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = if (selected) "已启用" else "选择",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun AutoCaptureGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(
            width = 1.8f * unit,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        drawRoundRect(
            color = tint,
            topLeft = Offset(3f * unit, 5.5f * unit),
            size = Size(15f * unit, 14.5f * unit),
            cornerRadius = CornerRadius(3f * unit, 3f * unit),
            style = stroke,
        )
        drawCircle(
            color = tint,
            radius = 1.15f * unit,
            center = Offset(13.2f * unit, 9.3f * unit),
        )
        val landscape = Path().apply {
            moveTo(4.7f * unit, 17.3f * unit)
            lineTo(8.2f * unit, 13.7f * unit)
            lineTo(10.7f * unit, 16f * unit)
            lineTo(13.5f * unit, 12.9f * unit)
            lineTo(16.5f * unit, 16.5f * unit)
        }
        drawPath(
            path = landscape,
            color = tint,
            style = Stroke(width = 1.5f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawLine(
            color = tint,
            start = Offset(19.6f * unit, 3.2f * unit),
            end = Offset(19.6f * unit, 9.4f * unit),
            strokeWidth = 1.7f * unit,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(16.5f * unit, 6.3f * unit),
            end = Offset(22.7f * unit, 6.3f * unit),
            strokeWidth = 1.7f * unit,
            cap = StrokeCap.Round,
        )
    }
}

private fun screenshotPermissions(photoPermission: String): Array<String> = buildList {
    add(photoPermission)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()

private fun notificationsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

private fun hasPartialPhotoAccess(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        ) == PackageManager.PERMISSION_GRANTED
