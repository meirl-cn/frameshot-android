package com.frameshot.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil

private val editorNavigationClearance = editorGlassNavigationHeight + floatingNavigationGap

@Composable
internal fun EditorScreen(
    session: EditSession,
    model: FrameShotViewModel,
    presets: List<SavedPreset>,
    onReplacePhoto: () -> Unit,
    onPickBackground: () -> Unit,
    onPickFrame: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit,
    onSaveDefaultPng: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    liveGlass: Boolean = true,
) {
    val showsQuickSaveBar = session.entry == PhotoEntry.SHARE || session.entry == PhotoEntry.AUTOMATIC
    var selected by rememberSaveable { mutableStateOf(EditorTool.BACKGROUND) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val sceneLayer = if (liveGlass && liveGlassSupported) rememberGraphicsLayer() else null
    var sceneOrigin by remember { mutableStateOf(Offset.Zero) }
    val panelShape = RoundedCornerShape(29.dp)
    val hapticFeedback = LocalHapticFeedback.current
    val editorInsets = WindowInsets.safeDrawing.union(
        WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
    )

    Box(modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .onGloballyPositioned { sceneOrigin = it.positionInRoot() }
                .captureGlassBackdrop(sceneLayer)
        ) {
            GlassBackdrop(Modifier.matchParentSize())
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(editorInsets)) {
                val twoColumns = maxWidth >= 620.dp && maxHeight < 580.dp
                val quickSaveBarHeight = if (showsQuickSaveBar) 64.dp else 0.dp
                val maxPanelHeight = (maxHeight - 66.dp - 96.dp - quickSaveBarHeight).coerceAtLeast(0.dp)
                val panelHeight = (maxHeight * 0.37f)
                    .coerceIn(174.dp, 306.dp)
                    .coerceAtMost(maxPanelHeight)

                Column(Modifier.fillMaxSize()) {
                    EditorTopBar(session, model, onExport, onClose, onSettings)
                    if (showsQuickSaveBar) {
                        QuickSaveBar(
                            entry = session.entry,
                            automaticSaved = session.automaticWasSaved,
                            enabled = session.photo != null && !session.loading,
                            onSaveDefaultPng = onSaveDefaultPng
                        )
                    }
                    if (twoColumns) {
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            PreviewPane(
                                session, model, { selected = EditorTool.CANVAS }, { selected = EditorTool.DEVICE },
                                onReplacePhoto, { fullscreen = true },
                                Modifier.weight(1f).fillMaxHeight().padding(bottom = editorNavigationClearance)
                            )
                            EditorControls(
                                selected, session, model, presets, onPickBackground, onPickFrame,
                                Modifier.weight(1f).fillMaxHeight()
                                    .padding(start = 2.dp, end = 12.dp, top = 4.dp)
                                    .liquidGlass(panelShape, elevated = true)
                            )
                        }
                    } else {
                        PreviewPane(
                            session, model, { selected = EditorTool.CANVAS }, { selected = EditorTool.DEVICE },
                            onReplacePhoto, { fullscreen = true }, Modifier.weight(1f)
                        )
                        EditorControls(
                            selected, session, model, presets, onPickBackground, onPickFrame,
                            Modifier.fillMaxWidth().height(panelHeight)
                                .padding(horizontal = 11.dp)
                                .liquidGlass(panelShape, elevated = true)
                        )
                    }
                }
            }
        }

        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(editorInsets),
            contentAlignment = Alignment.BottomCenter
        ) {
            val navigationWidth = (maxWidth - 34.dp).coerceIn(0.dp, 510.dp)
            GlassNavigation(
                sceneLayer = sceneLayer,
                sceneOrigin = sceneOrigin,
                items = EditorTool.entries,
                selected = selected,
                onSelect = {
                    model.finishEdit()
                    if (it != selected) hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    selected = it
                },
                label = EditorTool::label,
                icon = { tool, ink, size -> ToolGlyph(tool, ink, size) },
                modifier = Modifier.padding(bottom = floatingNavigationGap).width(navigationWidth)
            )
        }
    }

    if (fullscreen && session.images != null) {
        FullScreenPreview(
            session = session,
            onClose = { fullscreen = false },
        )
    }
}

@Composable
private fun EditorTopBar(
    session: EditSession,
    model: FrameShotViewModel,
    onExport: () -> Unit,
    onClose: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(66.dp).padding(horizontal = 11.dp, vertical = 5.dp)
            .liquidGlass(RoundedCornerShape(29.dp), GlassTone.CLEAR, elevated = true)
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        EditorIconButton(EditorAction.BACK, "返回首页", onClose, Modifier.size(38.dp))
        Text(
            "编辑", modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        EditorIconButton(EditorAction.UNDO, "撤销", model::undoEdit, Modifier.size(36.dp), enabled = session.canUndo)
        EditorIconButton(EditorAction.REDO, "重做", model::redoEdit, Modifier.size(36.dp), enabled = session.canRedo)
        EditorIconButton(EditorAction.RESET, "重置编辑", model::reset, Modifier.size(36.dp), enabled = session.photo != null)
        GlassButton(
            onClick = onExport, enabled = session.photo != null && !session.loading,
            modifier = Modifier.height(42.dp),
            contentPadding = PaddingValues(horizontal = 14.dp),
        ) { Text("导出", fontWeight = FontWeight.SemiBold) }
        SettingsActionButton(onClick = onSettings, compact = true)
    }
}

@Composable
private fun QuickSaveBar(
    entry: PhotoEntry,
    automaticSaved: Boolean,
    enabled: Boolean,
    onSaveDefaultPng: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val automatic = entry == PhotoEntry.AUTOMATIC
    Row(
        Modifier.fillMaxWidth().height(64.dp)
            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
            .liquidGlass(RoundedCornerShape(22.dp), GlassTone.SELECTED)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.share_source_label),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSecondaryContainer.copy(alpha = 0.72f),
                maxLines = 1
            )
            Text(
                when {
                    automatic && automaticSaved -> "截图自动加壳 · 成品已保存"
                    automatic -> "加壳预览尚未保存"
                    else -> stringResource(R.string.share_source_screenshot_to_frame)
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        GlassButton(
            onClick = onSaveDefaultPng,
            enabled = enabled,
            shape = RoundedCornerShape(50),
            contentPadding = PaddingValues(horizontal = 14.dp)
        ) {
            Text(
                when {
                    automatic && !automaticSaved -> "保存成品"
                    automatic -> "另存 PNG"
                    else -> stringResource(R.string.share_quick_save_default_png)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PreviewPane(
    session: EditSession,
    model: FrameShotViewModel,
    onRatio: () -> Unit,
    onDevice: () -> Unit,
    onReplace: () -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val photo = session.photo
    val images = session.images
    val ratio = session.edit.canvasAspect(photo?.width ?: 4, photo?.height ?: 5)
    var transforming by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(horizontal = 17.dp)) {
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().padding(top = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            val width = minOf(maxWidth - 6.dp, (maxHeight - 6.dp) * ratio).coerceAtLeast(1.dp)
            val frame = Modifier.size(width + 6.dp, width / ratio + 6.dp)
                .liquidGlass(RoundedCornerShape(25.dp), GlassTone.CLEAR, elevated = true)
                .padding(3.dp)
                .clip(RoundedCornerShape(22.dp))
            if (images == null) {
                Box(
                    frame,
                    contentAlignment = Alignment.Center
                ) {
                    if (session.loading) {
                        CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 3.dp)
                    } else {
                        GlassButton(onClick = onReplace, tone = GlassTone.CLEAR) { Text("重新选择图片") }
                    }
                }
            } else {
                FrameCanvas(
                    state = session.edit, images = images,
                    modifier = frame.semantics { contentDescription = "实时预览" }.editGestures(
                        onTransform = { dx, dy, zoom, rotation ->
                            transforming = true
                            model.edit(continuous = true) {
                                it.copy(
                                    offsetX = (it.offsetX + dx).coerceIn(-0.85f, 0.85f),
                                    offsetY = (it.offsetY + dy).coerceIn(-0.85f, 0.85f),
                                    scale = (it.scale * zoom).coerceIn(0.35f, 2.5f),
                                    rotation = ((it.rotation + rotation + 540f) % 360f) - 180f
                                )
                            }
                        },
                        onFinish = {
                            if (transforming) {
                                model.edit(continuous = true) {
                                    it.copy(
                                        offsetX = if (abs(it.offsetX) < 0.013f) 0f else it.offsetX,
                                        offsetY = if (abs(it.offsetY) < 0.013f) 0f else it.offsetY
                                    )
                                }
                                model.finishEdit()
                            }
                            transforming = false
                        },
                        onDoubleTap = {
                            model.edit {
                                it.copy(offsetX = 0f, offsetY = 0f, scale = 1f, rotation = 0f, tiltX = 0f, tiltY = 0f)
                            }
                        }
                    ),
                    guides = transforming
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().height(53.dp).padding(top = 4.dp, bottom = 5.dp)
                .liquidGlass(RoundedCornerShape(24.dp), GlassTone.CLEAR).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            GlassButton(
                onClick = onRatio, modifier = Modifier.height(35.dp), tone = GlassTone.CLEAR,
                contentPadding = PaddingValues(horizontal = 9.dp),
            ) {
                Text(session.edit.ratio.label, style = MaterialTheme.typography.labelLarge)
                ActionGlyph(EditorAction.DOWN, MaterialTheme.colorScheme.primary, Modifier.size(15.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                if (session.uris.size > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EditorIconButton(
                            EditorAction.PREVIOUS, "上一张", { model.selectPhoto(session.index - 1) },
                            Modifier.size(42.dp), enabled = session.index > 0
                        )
                        Text(
                            (session.index + 1).toString() + " / " + session.uris.size,
                            style = MaterialTheme.typography.labelMedium
                        )
                        EditorIconButton(
                            EditorAction.NEXT, "下一张", { model.selectPhoto(session.index + 1) },
                            Modifier.size(42.dp), enabled = session.index < session.uris.lastIndex
                        )
                    }
                } else if (photo != null) {
                    val basis = session.matchedFrame?.takeIf { it.template == session.edit.template }?.basis
                    GlassButton(
                        onClick = onDevice, modifier = Modifier.height(35.dp), tone = GlassTone.CLEAR,
                        contentPadding = PaddingValues(horizontal = 9.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                session.edit.template.label,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            basis?.label?.let { label ->
                                Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
            EditorIconButton(EditorAction.IMAGE, "更换图片", onReplace, modifier = Modifier.size(36.dp))
            EditorIconButton(EditorAction.EXPAND, "全屏预览", onFullscreen, Modifier.size(36.dp), enabled = photo != null)
        }
    }
}

@Composable
internal fun FrameCanvas(
    state: EditorState,
    images: RenderInput,
    modifier: Modifier = Modifier,
    guides: Boolean = false,
    showChecker: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier) {
        if (state.background == Backdrop.TRANSPARENT && showChecker) {
            val tile = 12.dp.toPx()
            drawRect(colors.surface)
            val rows = ceil(size.height / tile).toInt()
            val cols = ceil(size.width / tile).toInt()
            for (row in 0 until rows) {
                for (col in row % 2 until cols step 2) {
                    drawRect(colors.surfaceContainerHigh, Offset(col * tile, row * tile), Size(tile, tile))
                }
            }
        }
        FrameRenderer.draw(drawContext.canvas.nativeCanvas, size.width, size.height, state, images)
        if (guides) {
            val ink = colors.primary.copy(alpha = 0.56f)
            if (abs(state.offsetX) < 0.013f) {
                drawLine(ink, Offset(center.x, 0f), Offset(center.x, size.height), strokeWidth = 0.9.dp.toPx())
            }
            if (abs(state.offsetY) < 0.013f) {
                drawLine(ink, Offset(0f, center.y), Offset(size.width, center.y), strokeWidth = 0.9.dp.toPx())
            }
        }
    }
}

@Composable
private fun FullScreenPreview(session: EditSession, onClose: () -> Unit) {
    val images = session.images ?: return
    val photo = session.photo ?: return
    val ratio = session.edit.canvasAspect(photo.width, photo.height)
    val transitionState = remember { MutableTransitionState(false) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(Unit) {
        transitionState.targetState = true
    }
    val closePreview = {
        if (!closing) {
            closing = true
            transitionState.targetState = false
            scope.launch {
                snapshotFlow {
                    transitionState.isIdle && !transitionState.currentState
                }.first { it }
                latestOnClose()
            }
        }
    }
    Dialog(
        onDismissRequest = closePreview,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        FrameShotDialogSystemBars(lightBars = false)
        val previewInsets = WindowInsets.safeDrawing.union(
            WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
        )
        FrameShotTheme(UserSettings(theme = ThemeMode.DARK)) {
            Box(Modifier.fillMaxSize()) {
                GlassBackdrop(Modifier.matchParentSize())
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(previewInsets)) {
                    AnimatedVisibility(
                        visibleState = transitionState,
                        modifier = Modifier.fillMaxSize(),
                        enter = fadeIn(tween(200)) + scaleIn(
                            initialScale = 0.92f,
                            animationSpec = spring(
                                dampingRatio = 0.76f,
                                stiffness = 340f,
                            ),
                        ),
                        exit = fadeOut(tween(150)) + scaleOut(
                            targetScale = 0.94f,
                            animationSpec = tween(150),
                        ),
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            BoxWithConstraints(
                                Modifier.fillMaxSize()
                                    .padding(start = 12.dp, top = 60.dp, end = 12.dp, bottom = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val width = minOf(maxWidth - 6.dp, (maxHeight - 6.dp) * ratio).coerceAtLeast(1.dp)
                                FrameCanvas(
                                    session.edit, images, Modifier.size(width + 6.dp, width / ratio + 6.dp)
                                        .liquidGlass(RoundedCornerShape(20.dp), elevated = true).padding(3.dp)
                                        .clip(RoundedCornerShape(17.dp)),
                                )
                            }
                            GlassIconButton(
                                onClick = closePreview,
                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(48.dp)
                                    .semantics { contentDescription = "关闭全屏预览" },
                            ) {
                                ActionGlyph(EditorAction.CLOSE, Color.White, Modifier.size(22.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.editGestures(
    onTransform: (Float, Float, Float, Float) -> Unit,
    onFinish: () -> Unit,
    onDoubleTap: () -> Unit
): Modifier {
    val change by rememberUpdatedState(onTransform)
    val finish by rememberUpdatedState(onFinish)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    return pointerInput(Unit) { detectTapGestures(onDoubleTap = { doubleTap() }) }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var totalPan = Offset.Zero
                var started = false
                try {
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) break
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        val turn = event.calculateRotation()
                        val multiTouch = event.changes.count { it.pressed && it.previousPressed } >= 2
                        totalPan += pan
                        val crossedSlop = totalPan.getDistance() > viewConfiguration.touchSlop
                        if (started || crossedSlop || (multiTouch && (zoom != 1f || turn != 0f))) {
                            started = true
                            change(
                                pan.x / size.width.coerceAtLeast(1),
                                pan.y / size.height.coerceAtLeast(1), zoom, turn
                            )
                            event.changes.filter { it.position != it.previousPosition }.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                } finally {
                    if (started) finish()
                }
            }
        }
}

internal enum class EditorAction { BACK, UNDO, REDO, RESET, IMAGE, EXPAND, DOWN, PREVIOUS, NEXT, CLOSE, PLUS, MORE }

@Composable
internal fun EditorIconButton(
    icon: EditorAction,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    GlassIconButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.semantics { contentDescription = description }
    ) {
        val ink = MaterialTheme.colorScheme.onSurface
        ActionGlyph(icon, if (enabled) ink else ink.copy(alpha = 0.28f), Modifier.size(21.dp))
    }
}

@Composable
internal fun ActionGlyph(action: EditorAction, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val trace = Path().apply {
                when (action) {
                    EditorAction.BACK -> {
                        moveTo(13f, 5f); lineTo(6f, 12f); lineTo(13f, 19f)
                        moveTo(6.5f, 12f); lineTo(20f, 12f)
                    }
                    EditorAction.UNDO, EditorAction.REDO -> {
                        moveTo(9f, 5f); lineTo(4f, 10f); lineTo(9f, 15f)
                        moveTo(4.5f, 10f); lineTo(14f, 10f)
                        cubicTo(18f, 10f, 20f, 12.5f, 20f, 16f); lineTo(20f, 18.5f)
                    }
                    EditorAction.RESET -> {
                        moveTo(19f, 9f)
                        cubicTo(17.5f, 4f, 13f, 3.2f, 9f, 5f)
                        cubicTo(3.5f, 7.5f, 3.1f, 15f, 8.2f, 18.4f)
                        cubicTo(12.5f, 21.1f, 17.6f, 19f, 19.3f, 15.5f)
                        moveTo(14.7f, 9.3f); lineTo(19.6f, 9.3f); lineTo(19.6f, 4.4f)
                    }
                    EditorAction.IMAGE -> {
                        moveTo(12f, 4f); lineTo(6f, 4f); quadraticTo(4f, 4f, 4f, 6f)
                        lineTo(4f, 18f); quadraticTo(4f, 20f, 6f, 20f); lineTo(18f, 20f)
                        quadraticTo(20f, 20f, 20f, 18f); lineTo(20f, 12f)
                        moveTo(4.5f, 16f); lineTo(9.5f, 11f); lineTo(14f, 15.5f); lineTo(16.5f, 13f); lineTo(19.5f, 16f)
                        moveTo(17.5f, 3.5f); lineTo(17.5f, 10f)
                        moveTo(14.2f, 6.8f); lineTo(20.8f, 6.8f)
                    }
                    EditorAction.EXPAND -> {
                        moveTo(9f, 4f); lineTo(4f, 4f); lineTo(4f, 9f)
                        moveTo(15f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
                        moveTo(20f, 15f); lineTo(20f, 20f); lineTo(15f, 20f)
                        moveTo(4f, 15f); lineTo(4f, 20f); lineTo(9f, 20f)
                    }
                    EditorAction.DOWN -> { moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f) }
                    EditorAction.PREVIOUS, EditorAction.NEXT -> {
                        moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f)
                    }
                    EditorAction.CLOSE -> {
                        moveTo(6f, 6f); lineTo(18f, 18f); moveTo(6f, 18f); lineTo(18f, 6f)
                    }
                    EditorAction.PLUS -> {
                        moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f)
                    }
                    EditorAction.MORE -> Unit
                }
            }
            when (action) {
                EditorAction.MORE -> listOf(6f, 12f, 18f).forEach { drawCircle(color, 1.4f, Offset(12f, it)) }
                EditorAction.REDO, EditorAction.NEXT -> scale(-1f, 1f, Offset(12f, 12f)) {
                    drawPath(trace, color, style = stroke)
                }
                else -> drawPath(trace, color, style = stroke)
            }
        }
    }
}
