package com.frameshot.app

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@Stable
internal class GlassDialogController internal constructor(
    private val closeAction: (after: (() -> Unit)?) -> Unit,
) {
    fun dismiss(after: (() -> Unit)? = null) = closeAction(after)
}

internal val LocalGlassDialogController = staticCompositionLocalOf {
    GlassDialogController { }
}

@Composable
internal fun FrameShotGlassDialog(
    onDismissRequest: () -> Unit,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    maxWidth: Dp = 560.dp,
    shape: Shape = RoundedCornerShape(30.dp),
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val lightBars = MaterialTheme.colorScheme.background.luminance() > 0.45f
    val transitionState = remember { MutableTransitionState(false) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    val pendingAfter = remember { mutableStateOf<(() -> Unit)?>(null) }

    LaunchedEffect(Unit) {
        transitionState.targetState = true
    }

    val controller = remember(scope, transitionState) {
        GlassDialogController { after ->
            if (closing) return@GlassDialogController
            closing = true
            pendingAfter.value = after
            transitionState.targetState = false
            scope.launch {
                snapshotFlow {
                    transitionState.isIdle && !transitionState.currentState
                }.first { it }
                try {
                    pendingAfter.value?.invoke()
                } finally {
                    pendingAfter.value = null
                    latestOnDismiss()
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { controller.dismiss() },
        properties = DialogProperties(
            dismissOnBackPress = dismissOnBackPress,
            dismissOnClickOutside = dismissOnClickOutside,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val blurred = frameShotDialogSystemBars(lightBars, blurBehind = true)
        val scrimColor = MaterialTheme.colorScheme.scrim.copy(
            alpha = if (blurred) 0.19f else 0.32f,
        )
        val scrimAlpha by animateFloatAsState(
            targetValue = if (closing) 0f else 1f,
            animationSpec = tween(durationMillis = if (closing) 150 else 180),
            label = "Glass dialog scrim",
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrimColor.copy(alpha = scrimColor.alpha * scrimAlpha)),
        ) {
            if (dismissOnClickOutside) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .pointerInput(controller) {
                            detectTapGestures(onTap = { controller.dismiss() })
                        },
                )
            }

            val safeInsets = WindowInsets.safeDrawing
                .union(WindowInsets.ime)
                .union(
                    WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom),
                )

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(safeInsets)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val panelMaxHeight = maxHeight

                AnimatedVisibility(
                    visibleState = transitionState,
                    enter = fadeIn(animationSpec = tween(durationMillis = 180)) +
                        scaleIn(
                            initialScale = 0.96f,
                            animationSpec = spring(
                                dampingRatio = 0.74f,
                                stiffness = 360f,
                            ),
                        ),
                    exit = fadeOut(animationSpec = tween(durationMillis = 150)) +
                        scaleOut(
                            targetScale = 0.96f,
                            animationSpec = tween(
                                durationMillis = 150,
                                easing = FastOutSlowInEasing,
                            ),
                        ),
                ) {
                    CompositionLocalProvider(
                        LocalGlassDialogController provides controller,
                        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = maxWidth)
                                .fillMaxWidth()
                                .heightIn(max = panelMaxHeight)
                                .liquidGlass(
                                    shape = shape,
                                    tone = GlassTone.PANEL,
                                    elevated = true,
                                ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .padding(contentPadding),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                horizontalAlignment = horizontalAlignment,
                                content = content,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Same liquid-glass dialog visuals as [FrameShotGlassDialog], rendered inside the activity's own
 * edge-to-edge window instead of a separate dialog window. Compose dialog windows are measured to
 * the app's safe bounds, which would leave the status and navigation bars outside the scrim.
 */
@Composable
internal fun FrameShotOverlayDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    maxWidth: Dp = 560.dp,
    shape: Shape = RoundedCornerShape(30.dp),
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val transitionState = remember { MutableTransitionState(false) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    val pendingAfter = remember { mutableStateOf<(() -> Unit)?>(null) }

    LaunchedEffect(Unit) {
        transitionState.targetState = true
    }

    val controller = remember(scope, transitionState) {
        GlassDialogController { after ->
            if (closing) return@GlassDialogController
            closing = true
            pendingAfter.value = after
            transitionState.targetState = false
            scope.launch {
                snapshotFlow {
                    transitionState.isIdle && !transitionState.currentState
                }.first { it }
                try {
                    pendingAfter.value?.invoke()
                } finally {
                    pendingAfter.value = null
                    latestOnDismiss()
                }
            }
        }
    }

    if (dismissOnBackPress) {
        BackHandler { controller.dismiss() }
    }

    val scrimAlpha by animateFloatAsState(
        targetValue = if (closing) 0f else 1f,
        animationSpec = tween(durationMillis = if (closing) 150 else 180),
        label = "Overlay dialog scrim",
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f * scrimAlpha)),
    ) {
        if (dismissOnClickOutside) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(controller) {
                        detectTapGestures(onTap = { controller.dismiss() })
                    },
            )
        }
        val safeInsets = WindowInsets.safeDrawing
            .union(WindowInsets.ime)
            .union(
                WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom),
            )
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(safeInsets)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val panelMaxHeight = maxHeight
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(animationSpec = tween(durationMillis = 180)) +
                    scaleIn(
                        initialScale = 0.96f,
                        animationSpec = spring(
                            dampingRatio = 0.74f,
                            stiffness = 360f,
                        ),
                    ),
                exit = fadeOut(animationSpec = tween(durationMillis = 150)) +
                    scaleOut(
                        targetScale = 0.96f,
                        animationSpec = tween(
                            durationMillis = 150,
                            easing = FastOutSlowInEasing,
                        ),
                    ),
            ) {
                CompositionLocalProvider(
                    LocalGlassDialogController provides controller,
                    LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = maxWidth)
                            .fillMaxWidth()
                            .heightIn(max = panelMaxHeight)
                            .liquidGlass(
                                shape = shape,
                                tone = GlassTone.PANEL,
                                elevated = true,
                            ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(contentPadding),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            horizontalAlignment = horizontalAlignment,
                            content = content,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColorDialog(
    title: String,
    startColor: Int,
    endColor: Int? = null,
    onDismiss: () -> Unit,
    onConfirm: (Int, Int?) -> Unit,
) {
    var start by rememberSaveable { mutableStateOf(hex(startColor)) }
    var end by rememberSaveable { mutableStateOf(endColor?.let(::hex).orEmpty()) }
    val first = parseHex(start)
    val second = parseHex(end)
    val buttonShape = RoundedCornerShape(18.dp)

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        GlassDialogTitle(title)

        val previewStart = Color(first ?: startColor)
        val previewEnd = Color(second ?: endColor ?: first ?: startColor)
        val previewShape = RoundedCornerShape(20.dp)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .glassInsetSurface(previewShape)
                .padding(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(Brush.linearGradient(listOf(previewStart, previewEnd))),
            )
        }

        HexField(
            value = start,
            label = if (endColor == null) "颜色" else "起始色",
            onValueChange = { start = it },
        )
        if (endColor != null) {
            HexField(
                value = end,
                label = "结束色",
                onValueChange = { end = it },
            )
        }

        DialogButtonRow {
            GlassButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.CLEAR,
            ) {
                DialogButtonLabel("取消")
            }
            GlassButton(
                onClick = {
                    dialog.dismiss {
                        onConfirm(requireNotNull(first), second)
                    }
                },
                enabled = first != null && (endColor == null || second != null),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.ACCENT,
            ) {
                DialogButtonLabel("应用")
            }
        }
    }
}

@Composable
private fun HexField(value: String, label: String, onValueChange: (String) -> Unit) {
    GlassTextField(
        value = value,
        onValueChange = { text ->
            if (text.length <= 7) onValueChange(text)
        },
        label = label,
        placeholder = "#6750A4",
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
        ),
    )
}

private fun hex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xFFFFFF)

private fun parseHex(text: String): Int? {
    val code = text.trim().removePrefix("#")
    if (code.length != 6) return null
    return code.toIntOrNull(16)?.or(0xFF000000.toInt())
}

@Composable
internal fun NameDialog(
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    val buttonShape = RoundedCornerShape(18.dp)

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        GlassDialogTitle(title)
        GlassTextField(
            value = name,
            onValueChange = { name = it.take(32) },
            label = "模板名称",
            modifier = Modifier.fillMaxWidth(),
        )

        DialogButtonRow {
            GlassButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.CLEAR,
            ) {
                DialogButtonLabel("取消")
            }
            GlassButton(
                onClick = {
                    val submittedName = name.trim()
                    dialog.dismiss { onSave(submittedName) }
                },
                enabled = name.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.ACCENT,
            ) {
                DialogButtonLabel("保存")
            }
        }
    }
}

@Composable
internal fun SizeDialog(
    initialWidth: Int,
    initialHeight: Int,
    onDismiss: () -> Unit,
    onSave: (Int, Int) -> Unit,
) {
    var width by rememberSaveable { mutableStateOf(initialWidth.toString()) }
    var height by rememberSaveable { mutableStateOf(initialHeight.toString()) }
    val w = width.toIntOrNull()
    val h = height.toIntOrNull()
    val valid = w != null && h != null && w in 64..4096 && h in 64..4096 &&
        w.toFloat() / h in 0.08f..12.5f
    val buttonShape = RoundedCornerShape(18.dp)

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        GlassDialogTitle("自定义画布")

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassTextField(
                value = width,
                onValueChange = { width = it.filter(Char::isDigit).take(4) },
                label = "宽度",
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            GlassTextField(
                value = height,
                onValueChange = { height = it.filter(Char::isDigit).take(4) },
                label = "高度",
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }

        Text(
            text = "每边 64–4096 像素，宽高比在 1:12.5 到 12.5:1 之间。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        DialogButtonRow {
            GlassButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.CLEAR,
            ) {
                DialogButtonLabel("取消")
            }
            GlassButton(
                onClick = {
                    dialog.dismiss {
                        onSave(requireNotNull(w), requireNotNull(h))
                    }
                },
                enabled = valid,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.ACCENT,
            ) {
                DialogButtonLabel("应用")
            }
        }
    }
}

private enum class ExportSize(val label: String, val edge: Int) {
    HD("1080", 1080),
    FULL_HD("1920", 1920),
    TWO_K("2K", 2560),
    FOUR_K("4K", 4096),
    SOURCE("原图长边", 0),
    EXACT("画布尺寸", 0),
}

@Composable
internal fun ExportDialog(
    session: EditSession,
    onDismiss: () -> Unit,
    onStart: (ExportOptions) -> Unit,
) {
    val photo = session.photo ?: return
    val state = session.edit
    var format by rememberSaveable { mutableStateOf(ExportFormat.PNG) }
    var size by rememberSaveable {
        mutableStateOf(if (state.ratio == CanvasRatio.CUSTOM) ExportSize.EXACT else ExportSize.FULL_HD)
    }
    var quality by rememberSaveable { mutableFloatStateOf(95f) }
    val ratio = state.canvasAspect(photo.width, photo.height)
    val longEdge = if (size == ExportSize.SOURCE) {
        max(photo.width, photo.height).coerceIn(1, 4096)
    } else {
        size.edge
    }
    val width = when {
        size == ExportSize.EXACT -> state.canvasWidth
        ratio >= 1f -> longEdge
        else -> (longEdge * ratio).roundToInt().coerceAtLeast(1)
    }
    val height = when {
        size == ExportSize.EXACT -> state.canvasHeight
        ratio < 1f -> longEdge
        else -> (longEdge / ratio).roundToInt().coerceAtLeast(1)
    }
    val batch = session.uris.size
    val buttonShape = RoundedCornerShape(18.dp)

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 560.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        GlassDialogTitle("导出图片")

        Text(
            text = "格式",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Segmented(ExportFormat.entries, format, ExportFormat::label) { format = it }

        Text(
            text = "分辨率",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Segmented(
            listOf(ExportSize.HD, ExportSize.FULL_HD, ExportSize.TWO_K, ExportSize.FOUR_K),
            size,
            ExportSize::label,
        ) {
            size = it
        }
        Segmented(
            if (state.ratio == CanvasRatio.CUSTOM) {
                listOf(ExportSize.SOURCE, ExportSize.EXACT)
            } else {
                listOf(ExportSize.SOURCE)
            },
            size,
            ExportSize::label,
        ) {
            size = it
        }

        Text(
            text = width.toString() + " × " + height + " px" +
                if (batch > 1) " · 当前图片" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (format == ExportFormat.JPEG ||
            (format == ExportFormat.WEBP && state.background != Backdrop.TRANSPARENT)
        ) {
            SliderRow(
                label = "质量",
                value = quality,
                range = 10f..100f,
                format = { it.roundToInt().toString() + "%" },
            ) {
                quality = it
            }
        }

        if (format == ExportFormat.JPEG && state.background == Backdrop.TRANSPARENT) {
            Text(
                text = "JPEG 导出会使用白色背景。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        DialogButtonRow {
            GlassButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.CLEAR,
            ) {
                DialogButtonLabel("取消")
            }
            GlassButton(
                onClick = {
                    val options = ExportOptions(
                        format = format,
                        longEdge = longEdge.coerceAtLeast(1),
                        quality = quality.roundToInt(),
                        customWidth = width.takeIf { size == ExportSize.EXACT },
                        customHeight = height.takeIf { size == ExportSize.EXACT },
                        sourceLongEdge = size == ExportSize.SOURCE,
                    )
                    dialog.dismiss { onStart(options) }
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.ACCENT,
            ) {
                DialogButtonLabel(if (batch > 1) "保存 " + batch + " 张" else "保存到相册")
            }
        }
    }
}

@Composable
internal fun ExportProgressDialog(
    progress: ExportProgress,
    visible: Boolean = true,
    onHidden: () -> Unit = {},
) {
    FrameShotGlassDialog(
        onDismissRequest = onHidden,
        dismissOnBackPress = false,
        dismissOnClickOutside = false,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        LaunchedEffect(visible) {
            if (!visible) dialog.dismiss()
        }
        Text(
            text = "正在保存",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        LinearProgressIndicator(
            progress = {
                progress.completed.toFloat() / progress.total.coerceAtLeast(1)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        )
        Text(
            text = progress.completed.toString() + " / " + progress.total,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ExportResultDialog(
    result: ExportResult,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onView: (() -> Unit)? = null,
    onCleanupOriginal: ((Uri) -> Unit)? = null,
) {
    val saved = result.artworks.size
    val haptics = LocalHapticFeedback.current
    val buttonShape = RoundedCornerShape(18.dp)
    val pendingCleanup = result.pendingCleanupUri?.takeIf {
        result.originalCleanup == SourceCleanupResult.RETAINED_NO_PERMISSION && onCleanupOriginal != null
    }
    LaunchedEffect(Unit) {
        if (saved > 0) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        GlassDialogTitle("已保存到相册")

        val count = if (saved == 1) {
            "图片已存入 FrameShot 相册。"
        } else {
            "已存入 " + saved + " 张图片。"
        }
        val cleanupText = when (result.originalCleanup) {
            SourceCleanupResult.DELETED -> "\n系统原截图已按设置清理。"
            SourceCleanupResult.RETAINED_NO_PERMISSION ->
                "\n未获得文件管理权限，系统原截图已保留。"
            SourceCleanupResult.RETAINED_FAILED ->
                "\n系统原截图未能清理，已保留。"
            SourceCleanupResult.NOT_ATTEMPTED -> ""
        }
        Text(
            text = count +
                (if (result.failed > 0) "\n" + result.failed + " 张导出失败。" else "") +
                cleanupText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (pendingCleanup != null) {
            GlassButton(
                onClick = { dialog.dismiss { onCleanupOriginal?.invoke(pendingCleanup) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.PANEL,
            ) {
                DialogButtonLabel("授权清理系统原图")
            }
        }

        if (onView != null && saved > 0) {
            GlassButton(
                onClick = { dialog.dismiss { onView() } },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.PANEL,
            ) {
                DialogButtonLabel("查看成品")
            }
        }

        DialogButtonRow {
            GlassButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.CLEAR,
            ) {
                DialogButtonLabel("完成")
            }
            GlassButton(
                onClick = { dialog.dismiss { onShare() } },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = buttonShape,
                tone = GlassTone.ACCENT,
            ) {
                DialogButtonLabel("分享")
            }
        }
    }
}

@Composable
private fun GlassDialogTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
internal fun DialogButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun RowScope.DialogButtonLabel(text: String) {
    Text(
        text = text,
        modifier = Modifier.weight(1f),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val colorScheme = MaterialTheme.colorScheme
    val fieldShape = RoundedCornerShape(18.dp)
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = colorScheme.onSurface,
        unfocusedTextColor = colorScheme.onSurface,
        disabledTextColor = colorScheme.onSurfaceVariant,
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        cursorColor = colorScheme.primary,
        focusedBorderColor = Color.Transparent,
        unfocusedBorderColor = Color.Transparent,
        disabledBorderColor = Color.Transparent,
        focusedLabelColor = colorScheme.primary,
        unfocusedLabelColor = colorScheme.onSurfaceVariant,
        focusedPlaceholderColor = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        unfocusedPlaceholderColor = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
    )
    val nested = LocalGlassContentDepth.current > 0
    val fieldSurface = if (nested) {
        Modifier.glassInsetSurface(fieldShape)
    } else {
        Modifier.liquidGlass(shape = fieldShape, tone = GlassTone.CLEAR)
    }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.then(fieldSurface),
        enabled = true,
        label = { Text(label) },
        placeholder = placeholder?.let { text -> { Text(text) } },
        singleLine = true,
        shape = fieldShape,
        colors = fieldColors,
        keyboardOptions = keyboardOptions,
    )
}
