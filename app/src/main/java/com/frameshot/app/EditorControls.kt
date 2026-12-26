package com.frameshot.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val ActionButtonShape = RoundedCornerShape(18.dp)
private val ChoiceCardShape = RoundedCornerShape(16.dp)
private val ChoicePreviewShape = RoundedCornerShape(11.dp)
private val PresetRowShape = RoundedCornerShape(18.dp)
private val MenuPanelShape = RoundedCornerShape(20.dp)
private val InfoNoteShape = RoundedCornerShape(16.dp)

@Composable
internal fun EditorControls(
    tool: EditorTool,
    session: EditSession,
    model: FrameShotViewModel,
    presets: List<SavedPreset>,
    onPickBackground: () -> Unit,
    onPickFrame: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollStates = remember { EditorTool.entries.associateWith { ScrollState(0) } }
    var deviceFamily by remember { mutableStateOf(session.edit.template.browseFamily) }
    LaunchedEffect(tool) { model.finishEdit() }
    LaunchedEffect(session.edit.template) { deviceFamily = session.edit.template.browseFamily }

    AnimatedContent(
        targetState = tool,
        transitionSpec = {
            val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
            val enter = fadeIn(tween(durationMillis = 170, delayMillis = 25)) +
                slideInHorizontally(
                    animationSpec = tween(durationMillis = 210, easing = FastOutSlowInEasing),
                    initialOffsetX = { width -> direction * width / 16 }
                )
            val exit = fadeOut(tween(durationMillis = 110)) +
                slideOutHorizontally(
                    animationSpec = tween(durationMillis = 140),
                    targetOffsetX = { width -> -direction * width / 24 }
                )
            enter togetherWith exit
        },
        modifier = modifier,
        label = "EditorToolPane"
    ) { paneTool ->
        val edit = session.edit
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(scrollStates.getValue(paneTool))
                .padding(
                    start = 18.dp,
                    top = 11.dp,
                    end = 18.dp,
                    bottom = editorGlassNavigationHeight + floatingNavigationGap + 6.dp
                ),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (paneTool) {
                EditorTool.BACKGROUND -> BackgroundControls(edit, model, onPickBackground)
                EditorTool.DEVICE -> DeviceControls(
                    session = session,
                    model = model,
                    onPick = onPickFrame,
                    selectedFamily = deviceFamily,
                    onFamilySelected = { deviceFamily = it }
                )
                EditorTool.PRESET -> PresetControls(session, model, presets)
                EditorTool.CANVAS -> CanvasControls(edit, model)
                EditorTool.SHADOW -> ShadowControls(edit, model)
                EditorTool.ADJUST -> AdjustControls(edit, model)
            }
        }
    }
}

@Composable
private fun BackgroundControls(edit: EditorState, model: FrameShotViewModel, onPick: () -> Unit) {
    var colors by remember { mutableStateOf(false) }
    Segmented(
        options = Backdrop.entries, selected = edit.background, label = Backdrop::label,
        onSelect = { type ->
            if (type == Backdrop.PHOTO && edit.backgroundUri == null) onPick()
            else model.edit { it.copy(background = type) }
        }
    )
    when (edit.background) {
        Backdrop.SOLID -> {
            SwatchBar(
                solidPresets, selected = edit.color, onSelect = { color -> model.edit { it.copy(color = color) } },
                onAdd = { colors = true }
            )
        }
        Backdrop.GRADIENT -> {
            LazyRow(
                modifier = Modifier.fillMaxWidth().height(54.dp),
                contentPadding = PaddingValues(horizontal = 1.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(gradientPresets, key = { it.label }) { preset ->
                    ColorSwatch(
                        colors = listOf(Color(preset.start), Color(preset.end)),
                        description = preset.label,
                        selected = edit.gradientStart == preset.start && edit.gradientEnd == preset.end,
                        onClick = {
                            model.edit {
                                it.copy(gradientStart = preset.start, gradientEnd = preset.end, gradientAngle = preset.angle)
                            }
                        }
                    )
                }
                item { AddSwatch("自定义渐变") { colors = true } }
            }
        }
        Backdrop.PHOTO -> GlassActionButton("更换背景图", onPick)
        Backdrop.BLUR -> Parameter("模糊", edit.blur, 0f..1f, model, ::percent) { state, value ->
            state.copy(blur = value)
        }
        Backdrop.TRANSPARENT -> InfoNote("导出透明背景时选择 PNG 或 WebP。")
    }
    Parameter("留白", edit.padding, 0f..0.6f, model, ::percent) { state, value -> state.copy(padding = value) }
    if (edit.background == Backdrop.GRADIENT) {
        GlassActionButton("从原图取色", model::suggestColors)
        Parameter("方向", edit.gradientAngle, 0f..360f, model, ::degrees) { state, value ->
            state.copy(gradientAngle = value)
        }
    }
    if (edit.background != Backdrop.TRANSPARENT) {
        Parameter("亮度", edit.brightness, -0.5f..0.5f, model, ::percent) { state, value ->
            state.copy(brightness = value)
        }
        Parameter("饱和度", edit.saturation, 0f..2f, model, ::percent) { state, value ->
            state.copy(saturation = value)
        }
        Parameter("颗粒", edit.grain, 0f..1f, model, ::percent) { state, value -> state.copy(grain = value) }
    }
    if (colors) {
        val gradient = edit.background == Backdrop.GRADIENT
        ColorDialog(
            title = if (gradient) "自定义渐变" else "背景颜色",
            startColor = if (gradient) edit.gradientStart else edit.color,
            endColor = if (gradient) edit.gradientEnd else null,
            onDismiss = { colors = false },
            onConfirm = { start, end ->
                model.edit { if (end != null) it.copy(gradientStart = start, gradientEnd = end) else it.copy(color = start) }
            }
        )
    }
}

@Composable
private fun DeviceControls(
    session: EditSession,
    model: FrameShotViewModel,
    onPick: () -> Unit,
    selectedFamily: DeviceFamily,
    onFamilySelected: (DeviceFamily) -> Unit
) {
    val edit = session.edit
    val hasArtwork = session.deviceFrames?.get(edit.template) != null
    var addColor by remember { mutableStateOf(false) }
    val familyListState = rememberLazyListState()
    val templates = DeviceTemplate.entries.filter { it.browseFamily == selectedFamily }

    LaunchedEffect(selectedFamily) {
        val selectedIndex = DeviceFamily.entries.indexOf(selectedFamily)
        if (selectedIndex >= 0 && familyListState.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }) {
            familyListState.animateScrollToItem(selectedIndex)
        }
    }

    LazyRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        state = familyListState,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 1.dp)
    ) {
        items(DeviceFamily.entries, key = { it.name }) { family ->
            SelectableGlassChip(
                label = family.label,
                selected = family == selectedFamily,
                onClick = { onFamilySelected(family) }
            )
        }
    }

    if (templates.isEmpty()) {
        InfoNote("该分类暂无可用机型")
    } else {
        key(selectedFamily) {
            val templateListState = rememberLazyListState()
            LaunchedEffect(selectedFamily, edit.template) {
                val selectedIndex = templates.indexOf(edit.template)
                if (selectedIndex >= 0 &&
                    templateListState.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }
                ) {
                    templateListState.animateScrollToItem(selectedIndex)
                }
            }
            LazyRow(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                state = templateListState,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 1.dp)
            ) {
                items(templates, key = { it.name }) { template ->
                    val chosen = edit.template == template
                    val thumb = edit.usingTemplate(template).copy(
                        background = Backdrop.GRADIENT, padding = 0.23f, rotation = 0f, scale = 1f,
                        offsetX = 0f, offsetY = 0f, tiltX = 0f, tiltY = 0f,
                        grain = 0f, brightness = 0f, saturation = 1f
                    )
                    ChoiceCard(template.label, chosen, onClick = {
                        if (template == DeviceTemplate.CUSTOM && edit.customFrameUri == null) onPick()
                        else model.edit { it.usingTemplate(template) }
                    }) {
                        session.images?.let { FrameCanvas(thumb, it, Modifier.fillMaxSize()) }
                    }
                }
            }
        }
    }

    if (hasArtwork) {
        Segmented(listOf(true, false), edit.realisticFrame, { if (it) "写实外框" else "可调外框" }) { realistic ->
            model.edit { it.copy(realisticFrame = realistic) }
        }
    }
    if (edit.template == DeviceTemplate.CUSTOM) {
        GlassActionButton("更换 PNG 外框", onPick)
        InfoNote("移动四条屏幕边界，让图片贴合外框的透明区域。")
        Parameter("左边界", edit.screenLeft, 0f..0.48f, model, ::percent) { state, value ->
            state.copy(screenLeft = value.coerceAtMost(state.screenRight - 0.06f))
        }
        Parameter("上边界", edit.screenTop, 0f..0.48f, model, ::percent) { state, value ->
            state.copy(screenTop = value.coerceAtMost(state.screenBottom - 0.06f))
        }
        Parameter("右边界", edit.screenRight, 0.52f..1f, model, ::percent) { state, value ->
            state.copy(screenRight = value.coerceAtLeast(state.screenLeft + 0.06f))
        }
        Parameter("下边界", edit.screenBottom, 0.52f..1f, model, ::percent) { state, value ->
            state.copy(screenBottom = value.coerceAtLeast(state.screenTop + 0.06f))
        }
        Parameter("屏幕圆角", edit.screenCorner, 0f..1.8f, model, ::percent) { state, value ->
            state.copy(screenCorner = value)
        }
    } else if (!hasArtwork || !edit.realisticFrame) {
        SwatchBar(framePresets, selected = edit.frameColor,
            onSelect = { color -> model.edit { it.copy(frameColor = color) } },
            onAdd = { addColor = true }
        )
        Segmented(FrameMaterial.entries, edit.material, FrameMaterial::label) { material ->
            model.edit { it.copy(material = material) }
        }
        Segmented(Cutout.entries, edit.cutout, Cutout::label) { cutout -> model.edit { it.copy(cutout = cutout) } }
        Row(Modifier.fillMaxWidth().height(50.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("显示侧键", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            GlassSwitch(
                checked = edit.showButtons,
                onCheckedChange = { checked -> model.edit { it.copy(showButtons = checked) } },
                modifier = Modifier.semantics { contentDescription = "显示侧键" }
            )
        }
        Parameter("边框宽度", edit.bezel, 0.35f..2.3f, model, ::percent) { state, value ->
            state.copy(bezel = value)
        }
        Parameter("机身圆角", edit.bodyCorner, 0.2f..1.8f, model, ::percent) { state, value ->
            state.copy(bodyCorner = value)
        }
        Parameter("屏幕圆角", edit.screenCorner, 0f..1.8f, model, ::percent) { state, value ->
            state.copy(screenCorner = value)
        }
    }
    if (addColor) ColorDialog("机身颜色", edit.frameColor, onDismiss = { addColor = false }) { start, _ ->
        model.edit { it.copy(frameColor = start) }
    }
}

@Composable
private fun PresetControls(session: EditSession, model: FrameShotViewModel, presets: List<SavedPreset>) {
    var create by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<SavedPreset?>(null) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    val builtIn = remember {
        val base = EditorState()
        listOf(
            "云霞" to base,
            "纸白" to base.copy(background = Backdrop.SOLID, color = 0xFFF9F7F3.toInt()),
            "蓝夜" to base.copy(gradientStart = 0xFF272744.toInt(), gradientEnd = 0xFF58639A.toInt()),
            "薄荷" to base.copy(gradientStart = 0xFFB7E0DE.toInt(), gradientEnd = 0xFFEBF3D4.toInt()),
            "奶杏" to base.copy(gradientStart = 0xFFFFECD5.toInt(), gradientEnd = 0xFFD8AAA7.toInt()),
            "透明" to base.copy(background = Backdrop.TRANSPARENT)
        )
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(builtIn, key = { it.first }) { (label, style) ->
            val recipe = style.copy(
                template = session.edit.template, realisticFrame = session.edit.realisticFrame,
                cutout = session.edit.cutout, fit = session.edit.fit,
                customFrameUri = session.edit.customFrameUri, screenLeft = session.edit.screenLeft,
                screenTop = session.edit.screenTop, screenRight = session.edit.screenRight,
                screenBottom = session.edit.screenBottom
            )
            ChoiceCard(label, recipe == session.edit, { model.edit { recipe } }) {
                session.images?.let { FrameCanvas(recipe, it, Modifier.fillMaxSize()) }
            }
        }
    }
    GlassActionButton("保存为模板", onClick = { create = true }, tone = GlassTone.ACCENT)
    presets.sortedByDescending { it.favorite }.forEach { preset ->
        key(preset.id) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale = animateFloatAsState(
                targetValue = if (pressed) 0.985f else 1f,
                animationSpec = spring(dampingRatio = 0.64f, stiffness = 520f),
                label = "presetRowScale"
            )
            val active = preset.state == session.edit
            Row(
                Modifier.fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .liquidGlass(
                        shape = PresetRowShape,
                        tone = if (active) GlassTone.SELECTED else GlassTone.CLEAR,
                        elevated = active,
                        interactionSource = interaction
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = { model.edit { preset.state } }
                    )
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (preset.favorite) "★  " + preset.name else preset.name,
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Box(contentAlignment = Alignment.Center) {
                    GlassIconButton(
                        onClick = { expandedId = if (expandedId == preset.id) null else preset.id },
                        modifier = Modifier.semantics { contentDescription = preset.name + " 的选项" },
                        tone = if (expandedId == preset.id) GlassTone.SELECTED else GlassTone.CLEAR
                    ) {
                        ActionGlyph(EditorAction.MORE, MaterialTheme.colorScheme.onSurface, Modifier.size(21.dp))
                    }
                    DropdownMenu(
                        expanded = expandedId == preset.id,
                        onDismissRequest = { expandedId = null },
                        modifier = Modifier.liquidGlass(
                            shape = MenuPanelShape,
                            tone = GlassTone.PANEL,
                            elevated = true
                        ),
                        shape = MenuPanelShape,
                        containerColor = Color.Transparent,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp
                    ) {
                        PresetMenuItem(if (preset.favorite) "取消收藏" else "收藏") {
                            expandedId = null
                            model.changePreset(preset.copy(favorite = !preset.favorite))
                        }
                        PresetMenuItem("重命名") {
                            expandedId = null
                            rename = preset
                        }
                        PresetMenuItem("删除", tone = GlassTone.DANGER) {
                            expandedId = null
                            model.deletePreset(preset)
                        }
                    }
                }
            }
        }
    }
    if (create) NameDialog("保存模板", "", { create = false }) {
        model.savePreset(it)
    }
    rename?.let { preset ->
        NameDialog("重命名模板", preset.name, { rename = null }) {
            model.changePreset(preset.copy(name = it))
        }
    }
}

@Composable
private fun PresetMenuItem(
    label: String,
    tone: GlassTone = GlassTone.CLEAR,
    onClick: () -> Unit
) {
    GlassButton(
        onClick = onClick,
        modifier = Modifier.width(176.dp).padding(horizontal = 6.dp, vertical = 2.dp),
        shape = RoundedCornerShape(14.dp),
        tone = tone,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CanvasControls(edit: EditorState, model: FrameShotViewModel) {
    var sizeDialog by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        CanvasRatio.entries.forEach { ratio ->
            SelectableGlassChip(
                label = ratio.label,
                selected = ratio == edit.ratio,
                onClick = {
                    if (ratio == CanvasRatio.CUSTOM) sizeDialog = true
                    else model.edit { it.copy(ratio = ratio) }
                }
            )
        }
    }
    if (edit.ratio == CanvasRatio.CUSTOM) {
        GlassActionButton("${edit.canvasWidth} × ${edit.canvasHeight}", onClick = { sizeDialog = true })
    }
    Segmented(ImageFit.entries, edit.fit, ImageFit::label) { fit -> model.edit { it.copy(fit = fit) } }
    Parameter("留白", edit.padding, 0f..0.6f, model, ::percent) { state, value -> state.copy(padding = value) }
    GlassActionButton("居中对齐", onClick = { model.edit { it.copy(offsetX = 0f, offsetY = 0f) } })
    if (sizeDialog) SizeDialog(edit.canvasWidth, edit.canvasHeight, { sizeDialog = false }) { width, height ->
        model.edit { it.copy(ratio = CanvasRatio.CUSTOM, canvasWidth = width, canvasHeight = height) }
    }
}

@Composable
private fun ShadowControls(edit: EditorState, model: FrameShotViewModel) {
    var colors by remember { mutableStateOf(false) }
    Parameter("不透明度", edit.shadowOpacity, 0f..1f, model, ::percent) { state, value ->
        state.copy(shadowOpacity = value)
    }
    Parameter("模糊", edit.shadowBlur, 0f..1f, model, ::percent) { state, value -> state.copy(shadowBlur = value) }
    Parameter("水平偏移", edit.shadowX, -0.15f..0.15f, model, ::percent) { state, value -> state.copy(shadowX = value) }
    Parameter("垂直偏移", edit.shadowY, -0.15f..0.15f, model, ::percent) { state, value -> state.copy(shadowY = value) }
    GlassButton(
        onClick = { colors = true },
        modifier = Modifier.fillMaxWidth(),
        shape = ActionButtonShape,
        tone = GlassTone.CLEAR,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp)
    ) {
        Box(
            Modifier.padding(end = 8.dp).size(16.dp)
                .background(Color(edit.shadowColor), CircleShape)
                .border(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f), CircleShape)
        )
        Text("阴影颜色", fontWeight = FontWeight.SemiBold)
    }
    if (colors) ColorDialog("阴影颜色", edit.shadowColor, onDismiss = { colors = false }) { start, _ ->
        model.edit { it.copy(shadowColor = start) }
    }
}

@Composable
private fun AdjustControls(edit: EditorState, model: FrameShotViewModel) {
    Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "3D 倾斜", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
        )
        Text(
            "±" + TILT_LIMIT_DEGREES.roundToInt() + "°",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Parameter("上下倾斜", edit.tiltX, -TILT_LIMIT_DEGREES..TILT_LIMIT_DEGREES, model, ::signedDegrees) { state, value ->
        state.copy(tiltX = value)
    }
    Parameter("左右倾斜", edit.tiltY, -TILT_LIMIT_DEGREES..TILT_LIMIT_DEGREES, model, ::signedDegrees) { state, value ->
        state.copy(tiltY = value)
    }
    Parameter("缩放", edit.scale, 0.35f..2.5f, model, ::percent) { state, value -> state.copy(scale = value) }
    Parameter("旋转", edit.rotation, -180f..180f, model, ::degrees) { state, value -> state.copy(rotation = value) }
    Parameter("反光", edit.reflection, 0f..1f, model, ::percent) { state, value -> state.copy(reflection = value) }
    GlassActionButton(
        "还原构图",
        onClick = {
            model.edit {
                it.copy(
                    offsetX = 0f, offsetY = 0f, scale = 1f, rotation = 0f,
                    tiltX = 0f, tiltY = 0f
                )
            }
        }
    )
}

@Composable
internal fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth()
            .liquidGlass(CircleShape, tone = GlassTone.CLEAR)
            .selectableGroup()
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEach { option ->
            val active = selected == option
            val interaction = remember(option) { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale = animateFloatAsState(
                targetValue = when {
                    pressed -> 0.95f
                    active -> 1.02f
                    else -> 1f
                },
                animationSpec = spring(dampingRatio = 0.62f, stiffness = 540f),
                label = "segmentScale"
            )
            val ink by animateColorAsState(
                targetValue = if (active) colors.primary else colors.onSurfaceVariant,
                animationSpec = tween(durationMillis = 180),
                label = "segmentInk"
            )
            Box(
                Modifier.weight(1f).height(44.dp)
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .liquidGlass(
                        shape = CircleShape,
                        tone = if (active) GlassTone.SELECTED else GlassTone.CLEAR,
                        elevated = active,
                        interactionSource = interaction
                    )
                    .selectable(
                        selected = active,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Tab,
                        onClick = {
                            if (!active) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(option)
                            }
                        },
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label(option),
                    modifier = Modifier.padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SelectableGlassChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = when {
            pressed -> 0.95f
            selected -> 1.02f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 560f),
        label = "chipScale"
    )
    val ink by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.onSurface,
        animationSpec = tween(durationMillis = 180),
        label = "chipInk"
    )
    Box(
        Modifier.heightIn(min = 44.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .liquidGlass(
                shape = CircleShape,
                tone = if (selected) GlassTone.SELECTED else GlassTone.CLEAR,
                elevated = selected,
                interactionSource = interaction
            )
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                onClick = {
                    if (!selected) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                },
            )
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun Parameter(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, model: FrameShotViewModel,
    format: (Float) -> String, change: (EditorState, Float) -> EditorState
) {
    SliderRow(label, value, range, format, model::finishEdit) { next ->
        model.edit(continuous = true) { change(it, next) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String, onFinished: (() -> Unit)? = null, onChange: (Float) -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val dragged by interaction.collectIsDraggedAsState()
    val valueScale by animateFloatAsState(
        targetValue = if (dragged) 1.1f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 520f),
        label = "sliderValueScale",
    )
    val valueInk by animateColorAsState(
        targetValue = if (dragged) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(durationMillis = 140),
        label = "sliderValueInk",
    )
    val span = (range.endInclusive - range.start).coerceAtLeast(0.0001f)
    var lastDetent by remember { mutableStateOf(Int.MIN_VALUE) }
    Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
        Slider(
            value = value.coerceIn(range),
            onValueChange = { raw ->
                val clamped = raw.coerceIn(range)
                val detent = (((clamped - range.start) / span) * 20f).roundToInt()
                if (lastDetent != Int.MIN_VALUE && detent != lastDetent) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                lastDetent = detent
                onChange(clamped)
            },
            modifier = Modifier.weight(1f).semantics { contentDescription = label },
            enabled = true,
            onValueChangeFinished = {
                lastDetent = Int.MIN_VALUE
                onFinished?.invoke()
            },
            interactionSource = interaction,
            thumb = { GlassSliderThumb(interaction) },
            track = { state -> GlassSliderTrack(state) },
            valueRange = range
        )
        Text(
            text = format(value),
            modifier = Modifier.padding(start = 11.dp).width(40.dp).graphicsLayer {
                scaleX = valueScale
                scaleY = valueScale
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (dragged) FontWeight.Bold else FontWeight.Medium,
            color = valueInk,
            maxLines = 1
        )
    }
}

@Composable
private fun GlassSliderThumb(interactionSource: MutableInteractionSource) {
    val pressed by interactionSource.collectIsPressedAsState()
    val dragged by interactionSource.collectIsDraggedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed || dragged) 1.2f else 1f,
        animationSpec = spring(dampingRatio = 0.54f, stiffness = 520f),
        label = "sliderThumbScale"
    )
    Box(
        Modifier.size(24.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .liquidGlass(
                shape = CircleShape,
                tone = GlassTone.CLEAR,
                elevated = true,
                interactionSource = interactionSource
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlassSliderTrack(state: SliderState) {
    val colors = MaterialTheme.colorScheme
    val range = state.valueRange
    val span = range.endInclusive - range.start
    val fraction = if (span > 0f) {
        ((state.value - range.start) / span).coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(
        Modifier.fillMaxWidth().height(24.dp)
            .liquidGlass(CircleShape, tone = GlassTone.CLEAR)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier.fillMaxWidth().height(4.dp)
                .clip(CircleShape)
                .background(colors.onSurface.copy(alpha = 0.14f))
        ) {
            Box(
                Modifier.fillMaxWidth(fraction).height(4.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(colors.primary.copy(alpha = 0.72f), colors.primary)
                        )
                    )
            )
        }
    }
}

@Composable
private fun ChoiceCard(
    label: String, active: Boolean, onClick: () -> Unit, preview: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = when {
            pressed -> 0.955f
            active -> 1f
            else -> 0.975f
        },
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 480f),
        label = "choiceCardScale"
    )
    val labelColor by animateColorAsState(
        targetValue = if (active) colors.primary else colors.onSurfaceVariant,
        animationSpec = tween(durationMillis = 180),
        label = "choiceCardInk"
    )
    Column(
        Modifier.width(85.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .liquidGlass(
                shape = ChoiceCardShape,
                tone = if (active) GlassTone.SELECTED else GlassTone.CLEAR,
                elevated = active,
                interactionSource = interaction
            )
            .selectable(
                selected = active,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick
            )
            .padding(5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.fillMaxWidth().height(70.dp)
                .liquidGlass(ChoicePreviewShape, tone = GlassTone.CLEAR)
                .padding(2.dp),
            contentAlignment = Alignment.Center
        ) {
            preview()
        }
        Text(
            label, Modifier.padding(vertical = 5.dp), style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SwatchBar(colors: List<Pair<String, Int>>, selected: Int, onSelect: (Int) -> Unit, onAdd: () -> Unit) {
    LazyRow(
        Modifier.fillMaxWidth().height(54.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(colors, key = { it.first }) { (name, color) ->
            ColorSwatch(listOf(Color(color), Color(color)), name, selected == color, onClick = { onSelect(color) })
        }
        item { AddSwatch("自定义颜色", onAdd) }
    }
}

@Composable
private fun ColorSwatch(colors: List<Color>, description: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = when {
            pressed -> 0.91f
            selected -> 1.04f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.58f, stiffness = 540f),
        label = "swatchScale"
    )
    Box(
        Modifier.size(46.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .liquidGlass(
                shape = CircleShape,
                tone = if (selected) GlassTone.SELECTED else GlassTone.CLEAR,
                elevated = selected,
                interactionSource = interaction
            )
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = {
                    if (!selected) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                },
            )
            .semantics { contentDescription = description }
            .padding(5.dp)
    ) {
        Box(
            Modifier.fillMaxSize()
                .clip(CircleShape)
                .background(Brush.linearGradient(colors), CircleShape)
                .border(
                    width = if (selected) 2.dp else 0.7.dp,
                    color = if (selected) scheme.primary.copy(alpha = 0.82f)
                    else scheme.outlineVariant.copy(alpha = 0.55f),
                    shape = CircleShape
                )
        )
    }
}

@Composable
private fun AddSwatch(description: String, onClick: () -> Unit) {
    GlassButton(
        onClick = onClick,
        modifier = Modifier.size(46.dp).semantics { contentDescription = description },
        shape = CircleShape,
        tone = GlassTone.CLEAR,
        contentPadding = PaddingValues(0.dp)
    ) {
        ActionGlyph(EditorAction.PLUS, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(18.dp))
    }
}

@Composable
private fun GlassActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    tone: GlassTone = GlassTone.CLEAR
) {
    GlassButton(
        onClick = onClick,
        modifier = modifier,
        shape = ActionButtonShape,
        tone = tone,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp)
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun InfoNote(text: String) {
    Box(
        Modifier.fillMaxWidth()
            .liquidGlass(shape = InfoNoteShape, tone = GlassTone.CLEAR)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private val DeviceTemplate.browseFamily: DeviceFamily
    get() = if (this == DeviceTemplate.CUSTOM) DeviceFamily.ANDROID else family

private fun percent(value: Float) = (value * 100).roundToInt().toString() + "%"
private fun degrees(value: Float) = value.roundToInt().toString() + "°"
private fun signedDegrees(value: Float): String {
    val rounded = value.roundToInt()
    return if (rounded > 0) "+" + rounded + "°" else rounded.toString() + "°"
}

private val solidPresets = listOf(
    "浅紫" to 0xFFF2EDF7.toInt(), "云白" to 0xFFF8F7FA.toInt(), "深墨" to 0xFF252439.toInt(),
    "奶油" to 0xFFF3E2C5.toInt(), "烟粉" to 0xFFF0CADB.toInt(), "雾蓝" to 0xFFBEDCEB.toInt()
)

private val framePresets = listOf(
    "石墨" to 0xFF262630.toInt(), "星银" to 0xFFBABBC7.toInt(), "钴蓝" to 0xFF334A7A.toInt(),
    "烟紫" to 0xFF73638B.toInt(), "玫瑰" to 0xFFAD737A.toInt(), "薄荷" to 0xFF588982.toInt()
)
