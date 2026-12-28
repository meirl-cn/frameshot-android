package com.frameshot.app

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private val editorNavigationClearance = editorGlassNavigationHeight + floatingNavigationGap
private val EditorTopBarHeight = 54.dp
private val EditorPanelShape = RoundedCornerShape(30.dp)
private val PreviewToolbarShape = RoundedCornerShape(22.dp)
private val QuickActionShape = RoundedCornerShape(22.dp)
private val ArtworkFrameShape = RoundedCornerShape(24.dp)
private val CompactArtworkFrameShape = RoundedCornerShape(18.dp)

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
    var parametersExpanded by rememberSaveable { mutableStateOf(true) }
    val sceneLayer = if (liveGlass && liveGlassSupported) rememberGraphicsLayer() else null
    var sceneOrigin by remember { mutableStateOf(Offset.Zero) }
    val hapticFeedback = LocalHapticFeedback.current
    val density = LocalDensity.current
    val fontScale = density.fontScale
    val largeText = fontScale > 1.35f
    val editorInsets = WindowInsets.safeDrawing.union(
        WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
    )
    val quickSaveBarHeight = when {
        !showsQuickSaveBar -> 0.dp
        fontScale > 1.7f -> 100.dp
        largeText -> 96.dp
        else -> 52.dp
    }
    val navigationReserve = editorNavigationClearance + 4.dp
    val collapsedPanelHeight = when {
        fontScale > 1.7f -> 96.dp
        largeText -> 78.dp
        else -> 56.dp
    }

    Box(modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .onGloballyPositioned { sceneOrigin = it.positionInRoot() }
                .captureGlassBackdrop(sceneLayer)
        ) {
            GlassBackdrop(Modifier.matchParentSize())
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(editorInsets)) {
                val twoColumns = maxWidth >= 480.dp && maxWidth > maxHeight * 1.25f
                val workspaceHeight = (maxHeight - EditorTopBarHeight - quickSaveBarHeight - navigationReserve)
                    .coerceAtLeast(0.dp)
                val portraitPanelRatio = if (showsQuickSaveBar) 0.38f else 0.43f
                val portraitPanelMinimum = if (showsQuickSaveBar) 176.dp else 196.dp
                val idealPortraitHeight = (workspaceHeight * portraitPanelRatio)
                    .coerceAtLeast(portraitPanelMinimum)
                    .coerceAtMost(300.dp)
                val maxPortraitHeight = (workspaceHeight - 132.dp).coerceAtLeast(132.dp)
                val portraitPanelHeight = minOf(idealPortraitHeight, maxPortraitHeight)
                val maxControlWidth = (maxWidth - 280.dp).coerceAtLeast(236.dp)
                val idealControlWidth = (maxWidth * 0.37f)
                    .coerceAtLeast(268.dp)
                    .coerceAtMost(356.dp)
                val expandedControlWidth = minOf(idealControlWidth, maxControlWidth)
                val expandedPanelHeightPx = with(density) { portraitPanelHeight.toPx() }
                val collapsedPanelHeightPx = with(density) { collapsedPanelHeight.toPx() }
                var panelHeightPx by remember {
                    mutableFloatStateOf(
                        if (parametersExpanded) expandedPanelHeightPx else collapsedPanelHeightPx,
                    )
                }
                var panelDragging by remember { mutableStateOf(false) }
                LaunchedEffect(
                    parametersExpanded,
                    expandedPanelHeightPx,
                    collapsedPanelHeightPx,
                    panelDragging,
                ) {
                    if (!panelDragging) {
                        val targetHeightPx = if (parametersExpanded) {
                            expandedPanelHeightPx
                        } else {
                            collapsedPanelHeightPx
                        }
                        animate(
                            initialValue = panelHeightPx,
                            targetValue = targetHeightPx,
                            animationSpec = spring(dampingRatio = 1f, stiffness = 520f),
                        ) { value, _ ->
                            if (!panelDragging) panelHeightPx = value
                        }
                    }
                }
                val panelHeight = with(density) { panelHeightPx.toDp() }
                val panelContentVisible =
                    parametersExpanded || panelHeightPx > collapsedPanelHeightPx + 0.5f
                val panelDragCallbacks = EditorPanelDragCallbacks(
                    onStart = { panelDragging = true },
                    onDrag = { dragY ->
                        panelHeightPx = (panelHeightPx - dragY).coerceIn(
                            collapsedPanelHeightPx,
                            expandedPanelHeightPx,
                        )
                    },
                    onEnd = { velocityY ->
                        val flingThreshold = with(density) { 900.dp.toPx() }
                        val targetExpanded = when {
                            velocityY <= -flingThreshold -> true
                            velocityY >= flingThreshold -> false
                            else -> panelHeightPx >
                                (expandedPanelHeightPx + collapsedPanelHeightPx) * 0.5f
                        }
                        panelDragging = false
                        if (targetExpanded != parametersExpanded) {
                            parametersExpanded = targetExpanded
                            true
                        } else {
                            false
                        }
                    },
                    onCancel = { panelDragging = false },
                )
                val controlWidth by animateDpAsState(
                    targetValue = if (parametersExpanded) expandedControlWidth else 72.dp,
                    animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
                    label = "editorPanelWidth",
                )

                Column(Modifier.fillMaxSize()) {
                    EditorTopBar(session, model, onExport, onClose, onSettings)
                    if (showsQuickSaveBar) {
                        QuickSaveBar(
                            entry = session.entry,
                            automaticSaved = session.automaticWasSaved,
                            enabled = session.photo != null && !session.loading,
                            onSaveDefaultPng = onSaveDefaultPng,
                            modifier = Modifier.fillMaxWidth().height(quickSaveBarHeight),
                        )
                    }
                    if (twoColumns) {
                        Row(
                            Modifier.weight(1f).fillMaxWidth().padding(bottom = navigationReserve),
                        ) {
                            PreviewPane(
                                session = session,
                                model = model,
                                onRatio = {
                                    selected = EditorTool.CANVAS
                                    parametersExpanded = true
                                },
                                onDevice = {
                                    selected = EditorTool.DEVICE
                                    parametersExpanded = true
                                },
                                onReplace = onReplacePhoto,
                                onFullscreen = { fullscreen = true },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                            EditorControls(
                                tool = selected,
                                session = session,
                                model = model,
                                presets = presets,
                                onPickBackground = onPickBackground,
                                onPickFrame = onPickFrame,
                                modifier = Modifier
                                    .width(controlWidth)
                                    .fillMaxHeight()
                                    .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 2.dp)
                                    .liquidGlass(
                                        shape = EditorPanelShape,
                                        tone = GlassTone.PANEL,
                                        elevated = true,
                                    ),
                                expanded = parametersExpanded,
                                onToggleExpanded = { parametersExpanded = !parametersExpanded },
                                compactRail = !parametersExpanded,
                            )
                        }
                    } else {
                        PreviewPane(
                            session = session,
                            model = model,
                            onRatio = {
                                selected = EditorTool.CANVAS
                                parametersExpanded = true
                            },
                            onDevice = {
                                selected = EditorTool.DEVICE
                                parametersExpanded = true
                            },
                            onReplace = onReplacePhoto,
                            onFullscreen = { fullscreen = true },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                        EditorControls(
                            tool = selected,
                            session = session,
                            model = model,
                            presets = presets,
                            onPickBackground = onPickBackground,
                            onPickFrame = onPickFrame,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(panelHeight)
                                .padding(horizontal = 10.dp)
                                .liquidGlass(
                                    shape = EditorPanelShape,
                                    tone = GlassTone.PANEL,
                                    elevated = true,
                                ),
                            expanded = parametersExpanded,
                            onToggleExpanded = { parametersExpanded = !parametersExpanded },
                            contentVisible = panelContentVisible,
                            panelDragCallbacks = panelDragCallbacks,
                        )
                        Spacer(Modifier.height(navigationReserve))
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
                    if (it != selected) {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    selected = it
                    parametersExpanded = true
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
    CompositionLocalProvider(
        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().height(EditorTopBarHeight).padding(horizontal = 10.dp),
        ) {
            val fontScale = LocalDensity.current.fontScale
            val compact = maxWidth < 366.dp || fontScale > 1.25f
            val actionSize = if (compact) 40.dp else 42.dp
            val exportHeight = if (compact) 44.dp else 46.dp
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
            ) {
                EditorIconButton(EditorAction.BACK, "返回首页", onClose, Modifier.size(actionSize))
                if (compact) {
                    Spacer(Modifier.weight(1f))
                } else {
                    Text(
                        text = "编辑",
                        modifier = Modifier.weight(1f).padding(start = 6.dp),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                EditorIconButton(
                    icon = EditorAction.UNDO,
                    description = "撤销",
                    onClick = model::undoEdit,
                    modifier = Modifier.size(actionSize),
                    enabled = session.canUndo,
                )
                EditorIconButton(
                    icon = EditorAction.REDO,
                    description = "重做",
                    onClick = model::redoEdit,
                    modifier = Modifier.size(actionSize),
                    enabled = session.canRedo,
                )
                EditorIconButton(
                    icon = EditorAction.RESET,
                    description = "重置编辑",
                    onClick = model::reset,
                    modifier = Modifier.size(actionSize),
                    enabled = session.photo != null,
                )
                GlassButton(
                    onClick = onExport,
                    enabled = session.photo != null && !session.loading,
                    modifier = Modifier.height(exportHeight),
                    contentPadding = PaddingValues(horizontal = if (compact) 12.dp else 18.dp),
                ) {
                    Text(
                        text = "导出",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                SettingsActionButton(onClick = onSettings, compact = true)
            }
        }
    }
}

@Composable
private fun QuickSaveBar(
    entry: PhotoEntry,
    automaticSaved: Boolean,
    enabled: Boolean,
    onSaveDefaultPng: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val automatic = entry == PhotoEntry.AUTOMATIC
    val fontScale = LocalDensity.current.fontScale
    val largeText = fontScale > 1.35f
    CompositionLocalProvider(
        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
    ) {
        Row(
            modifier = modifier
                .padding(start = 12.dp, end = 12.dp, bottom = 4.dp)
                .glassRowSurface(QuickActionShape, selected = true)
                .padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.share_source_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary.copy(alpha = 0.86f),
                    maxLines = 1,
                )
                Text(
                    text = when {
                        automatic && automaticSaved -> "截图自动加壳 · 成品已保存"
                        automatic -> "加壳预览尚未保存"
                        else -> stringResource(R.string.share_source_screenshot_to_frame)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = if (largeText && fontScale <= 1.7f) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            GlassButton(
                onClick = onSaveDefaultPng,
                enabled = enabled,
                modifier = Modifier.height(if (largeText) 52.dp else 42.dp),
                shape = CircleShape,
                tone = GlassTone.SELECTED,
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
                Text(
                    text = when {
                        automatic && !automaticSaved -> "保存成品"
                        automatic -> "另存 PNG"
                        else -> stringResource(R.string.share_quick_save_default_png)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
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
    modifier: Modifier = Modifier,
) {
    val photo = session.photo
    val images = session.images
    val colors = MaterialTheme.colorScheme
    val ratio = session.edit.canvasAspect(photo?.width ?: 4, photo?.height ?: 5)
    val fontScale = LocalDensity.current.fontScale
    val largeText = fontScale > 1.35f
    var transforming by remember { mutableStateOf(false) }
    var comparingOriginal by remember { mutableStateOf(false) }
    LaunchedEffect(photo, session.index) { comparingOriginal = false }

    CompositionLocalProvider(
        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
    ) {
        Column(modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
            BoxWithConstraints(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                val artworkWidth = minOf(maxWidth, maxHeight * ratio).coerceAtLeast(1.dp)
                val artworkHeight = artworkWidth / ratio
                val previewLabel = if (comparingOriginal) "原图预览" else "实时预览，长按查看原图"
                Box(
                    modifier = Modifier
                        .size(artworkWidth, artworkHeight)
                        .clip(ArtworkFrameShape)
                        .background(colors.surfaceContainerLow)
                        .semantics { contentDescription = previewLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    if (images == null) {
                        if (session.loading) {
                            CircularProgressIndicator(Modifier.size(30.dp), strokeWidth = 3.dp)
                        } else {
                            GlassButton(onClick = onReplace, tone = GlassTone.SELECTED) {
                                Text("重新选择图片")
                            }
                        }
                    } else {
                        Box(
                            Modifier.matchParentSize().editorCanvasGestures(
                                onTransform = { dx, dy, zoom, rotation ->
                                    transforming = true
                                    model.edit(continuous = true) {
                                        it.copy(
                                            offsetX = (it.offsetX + dx).coerceIn(-0.85f, 0.85f),
                                            offsetY = (it.offsetY + dy).coerceIn(-0.85f, 0.85f),
                                            scale = (it.scale * zoom).coerceIn(0.35f, 2.5f),
                                            rotation = ((it.rotation + rotation + 540f) % 360f) - 180f,
                                        )
                                    }
                                },
                                onFinish = {
                                    if (transforming) {
                                        model.edit(continuous = true) {
                                            it.copy(
                                                offsetX = if (abs(it.offsetX) < 0.013f) 0f else it.offsetX,
                                                offsetY = if (abs(it.offsetY) < 0.013f) 0f else it.offsetY,
                                            )
                                        }
                                        model.finishEdit()
                                    }
                                    transforming = false
                                },
                                onDoubleTap = {
                                    model.edit {
                                        it.copy(
                                            offsetX = 0f,
                                            offsetY = 0f,
                                            scale = 1f,
                                            rotation = 0f,
                                            tiltX = 0f,
                                            tiltY = 0f,
                                        )
                                    }
                                },
                                onCompareChange = { comparingOriginal = it },
                            )
                        ) {
                            if (comparingOriginal) {
                                OriginalPreview(images, Modifier.matchParentSize())
                            } else {
                                FrameCanvas(
                                    state = session.edit,
                                    images = images,
                                    modifier = Modifier.matchParentSize(),
                                    guides = transforming,
                                )
                            }
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = comparingOriginal,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(120)),
                    ) {
                        Text(
                            text = "原图 · 松开恢复",
                            modifier = Modifier
                                .glassRowSurface(CircleShape, selected = true)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                }
            }

            val toolHeight = when {
                fontScale > 1.7f -> 78.dp
                largeText -> 60.dp
                else -> 44.dp
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .heightIn(min = toolHeight + 8.dp)
                    .glassInsetSurface(PreviewToolbarShape),
            ) {
                val dense = maxWidth < 308.dp || largeText
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (dense) 1.dp else 3.dp),
                ) {
                    GlassButton(
                        onClick = onRatio,
                        modifier = Modifier.height(toolHeight),
                        tone = GlassTone.CLEAR,
                        contentPadding = PaddingValues(horizontal = if (dense) 7.dp else 10.dp),
                    ) {
                        Text(session.edit.ratio.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        Spacer(Modifier.width(4.dp))
                        ActionGlyph(EditorAction.DOWN, colors.primary, Modifier.size(15.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        if (session.uris.size > 1) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(if (dense) 0.dp else 2.dp),
                            ) {
                                EditorIconButton(
                                    EditorAction.PREVIOUS,
                                    "上一张",
                                    { model.selectPhoto(session.index - 1) },
                                    Modifier.size(44.dp),
                                    enabled = session.index > 0,
                                )
                                Text(
                                    text = (session.index + 1).toString() + " / " + session.uris.size,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                EditorIconButton(
                                    EditorAction.NEXT,
                                    "下一张",
                                    { model.selectPhoto(session.index + 1) },
                                    Modifier.size(44.dp),
                                    enabled = session.index < session.uris.lastIndex,
                                )
                            }
                        } else if (photo != null) {
                            val basis = session.matchedFrame
                                ?.takeIf { it.template == session.edit.template }
                                ?.basis
                            GlassButton(
                                onClick = onDevice,
                                modifier = Modifier.height(toolHeight),
                                tone = GlassTone.CLEAR,
                                contentPadding = PaddingValues(horizontal = 9.dp),
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        session.edit.template.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    basis?.label?.let { label ->
                                        Text(
                                            label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!dense || session.uris.size == 1) {
                        EditorIconButton(EditorAction.IMAGE, "更换图片", onReplace, Modifier.size(44.dp))
                    }
                    EditorIconButton(
                        EditorAction.EXPAND,
                        "全屏预览",
                        onFullscreen,
                        Modifier.size(44.dp),
                        enabled = photo != null,
                    )
                }
            }
        }
    }
}

@Composable
private fun OriginalPreview(images: RenderInput, modifier: Modifier = Modifier) {
    val source = images.source
    val image = remember(source) { source.asImageBitmap() }
    val canvasColor = MaterialTheme.colorScheme.surfaceContainerLowest
    Canvas(modifier) {
        drawRect(canvasColor)
        if (source.width <= 0 || source.height <= 0) return@Canvas
        val fit = minOf(size.width / source.width, size.height / source.height)
        val drawWidth = (source.width * fit).roundToInt().coerceAtLeast(1)
        val drawHeight = (source.height * fit).roundToInt().coerceAtLeast(1)
        val left = ((size.width - drawWidth) / 2f).roundToInt()
        val top = ((size.height - drawHeight) / 2f).roundToInt()
        drawImage(
            image = image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(source.width, source.height),
            dstOffset = IntOffset(left, top),
            dstSize = IntSize(drawWidth, drawHeight),
            filterQuality = FilterQuality.Medium,
        )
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
    val colors = MaterialTheme.colorScheme
    val ratio = session.edit.canvasAspect(photo.width, photo.height)
    val transitionState = remember { MutableTransitionState(false) }
    var closing by remember { mutableStateOf(false) }
    var comparingOriginal by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestOnClose by rememberUpdatedState(onClose)
    val largeText = LocalDensity.current.fontScale > 1.35f
    val lightBars = colors.background.luminance() > 0.45f
    LaunchedEffect(Unit) {
        transitionState.targetState = true
    }
    val closePreview = {
        if (!closing) {
            closing = true
            comparingOriginal = false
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
        frameShotDialogSystemBars(lightBars = lightBars)
        val previewInsets = WindowInsets.safeDrawing.union(
            WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
        )
        Box(Modifier.fillMaxSize()) {
            GlassBackdrop(Modifier.matchParentSize())
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(previewInsets)) {
                val compact = maxHeight < 430.dp
                AnimatedVisibility(
                    visibleState = transitionState,
                    modifier = Modifier.fillMaxSize(),
                    enter = fadeIn(tween(200)) + scaleIn(
                        initialScale = 0.96f,
                        animationSpec = spring(
                            dampingRatio = 0.76f,
                            stiffness = 340f,
                        ),
                    ),
                    exit = fadeOut(tween(150)) + scaleOut(
                        targetScale = 0.96f,
                        animationSpec = tween(150),
                    ),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        BoxWithConstraints(
                            Modifier.fillMaxSize().padding(
                                start = 12.dp,
                                top = if (compact) 56.dp else 64.dp,
                                end = 12.dp,
                                bottom = 12.dp,
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            val artworkWidth = minOf(maxWidth, maxHeight * ratio).coerceAtLeast(1.dp)
                            val artworkHeight = artworkWidth / ratio
                            val frameShape = if (compact) CompactArtworkFrameShape else ArtworkFrameShape
                            val previewLabel = if (comparingOriginal) "原图预览" else "全屏预览，长按查看原图"
                            Box(
                                modifier = Modifier
                                    .size(artworkWidth, artworkHeight)
                                    .clip(frameShape)
                                    .background(colors.surfaceContainerLow)
                                    .semantics { contentDescription = previewLabel },
                            ) {
                                Box(
                                    Modifier.matchParentSize().editorCanvasGestures(
                                        onTransform = null,
                                        onFinish = null,
                                        onDoubleTap = null,
                                        onCompareChange = { comparingOriginal = it },
                                    )
                                ) {
                                    if (comparingOriginal) {
                                        OriginalPreview(images, Modifier.matchParentSize())
                                    } else {
                                        FrameCanvas(
                                            state = session.edit,
                                            images = images,
                                            modifier = Modifier.matchParentSize(),
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = comparingOriginal,
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
                                    enter = fadeIn(tween(120)),
                                    exit = fadeOut(tween(120)),
                                ) {
                                    Text(
                                        text = "原图 · 松开恢复",
                                        modifier = Modifier
                                            .glassRowSurface(CircleShape, selected = true)
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primary,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            EditorIconButton(
                                icon = EditorAction.CLOSE,
                                description = "关闭全屏预览",
                                onClick = closePreview,
                                modifier = Modifier.size(44.dp),
                            )
                            Spacer(Modifier.weight(1f))
                            if (!compact && !largeText) {
                                Text(
                                    text = "长按画布看原图",
                                    modifier = Modifier
                                        .glassInsetSurface(CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.editorCanvasGestures(
    onTransform: ((Float, Float, Float, Float) -> Unit)?,
    onFinish: (() -> Unit)?,
    onDoubleTap: (() -> Unit)?,
    onCompareChange: (Boolean) -> Unit,
): Modifier {
    val transform by rememberUpdatedState(onTransform)
    val finish by rememberUpdatedState(onFinish)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val compareChange by rememberUpdatedState(onCompareChange)
    return pointerInput(Unit) {
        var previousTapTime = Long.MIN_VALUE
        var previousTapPosition = Offset.Unspecified
        awaitPointerEventScope {
            while (true) {
                val firstDown = awaitFirstDown(requireUnconsumed = false)
                val canvasSize = size
                val gestureStart = firstDown.uptimeMillis
                val longPressDeadline = gestureStart + viewConfiguration.longPressTimeoutMillis
                val slop = viewConfiguration.touchSlop
                val secondTapCandidate = previousTapTime != Long.MIN_VALUE &&
                    gestureStart - previousTapTime <= viewConfiguration.doubleTapTimeoutMillis &&
                    (firstDown.position - previousTapPosition).getDistance() <= slop * 2f
                var totalPan = Offset.Zero
                var started = false
                var comparing = false
                var canLongPress = true
                var pointerMoved = false

                fun beginCompare() {
                    comparing = true
                    canLongPress = false
                    previousTapTime = Long.MIN_VALUE
                    compareChange(true)
                }

                try {
                    while (true) {
                        val event = if (canLongPress && !started && !comparing) {
                            val remaining = longPressDeadline - SystemClock.uptimeMillis()
                            if (remaining <= 0L) {
                                beginCompare()
                                null
                            } else {
                                withTimeoutOrNull(remaining) {
                                    awaitPointerEvent()
                                } ?: run {
                                    beginCompare()
                                    null
                                }
                            }
                        } else {
                            awaitPointerEvent()
                        }
                        if (event == null) continue

                        val pressedCount = event.changes.count { it.pressed }
                        val multiTouch = event.changes.count { it.pressed && it.previousPressed } >= 2
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        val turn = event.calculateRotation()

                        if (pressedCount >= 2) {
                            canLongPress = false
                        }
                        totalPan += pan
                        if (totalPan.getDistance() > slop) {
                            pointerMoved = true
                            if (!comparing) canLongPress = false
                        }

                        if (comparing) {
                            if (pressedCount >= 2 || pointerMoved) {
                                comparing = false
                                compareChange(false)
                                if (transform != null) started = true else pointerMoved = true
                            } else {
                                event.changes.forEach { if (it.pressed) it.consume() }
                            }
                        }

                        if (!comparing && !started && transform != null) {
                            val shouldTransform = pointerMoved || (multiTouch &&
                                (abs(zoom - 1f) > 0.001f || abs(turn) > 0.001f))
                            if (shouldTransform) {
                                started = true
                                previousTapTime = Long.MIN_VALUE
                            }
                        }

                        if (started) {
                            transform?.invoke(
                                pan.x / canvasSize.width.coerceAtLeast(1),
                                pan.y / canvasSize.height.coerceAtLeast(1),
                                zoom,
                                turn,
                            )
                            event.changes
                                .filter { it.position != it.previousPosition }
                                .forEach { it.consume() }
                        } else if (!comparing && transform == null && pointerMoved) {
                            event.changes
                                .filter { it.position != it.previousPosition }
                                .forEach { it.consume() }
                        }

                        if (pressedCount == 0) {
                            if (!started && !comparing && !pointerMoved && !multiTouch && canLongPress) {
                                if (doubleTap != null) {
                                    if (secondTapCandidate) {
                                        doubleTap?.invoke()
                                        previousTapTime = Long.MIN_VALUE
                                    } else {
                                        previousTapTime = SystemClock.uptimeMillis()
                                        previousTapPosition = firstDown.position
                                    }
                                }
                            } else if (!started) {
                                previousTapTime = Long.MIN_VALUE
                            }
                            break
                        }
                    }
                } finally {
                    if (comparing) compareChange(false)
                    if (started) finish?.invoke()
                }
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
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val ink = colors.onSurface
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.36f)
            .tonalIconWell(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        ActionGlyph(icon, if (enabled) ink else ink.copy(alpha = 0.4f), Modifier.size(20.dp))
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
