package com.frameshot.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal enum class GlassTone { CLEAR, PANEL, ACCENT, SELECTED, DANGER, NAV, NAV_SELECTED }

internal val LocalGlassContentDepth = staticCompositionLocalOf { 0 }

@Composable
internal fun GlassBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.background(colors.background))
}

@Composable
internal fun Modifier.liquidGlass(
    shape: Shape,
    tone: GlassTone = GlassTone.PANEL,
    elevated: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
): Modifier = glassMaterial(shape, tone, elevated, interactionSource, null, Offset.Zero)

@Composable
internal fun Modifier.liquidGlassLens(
    shape: Shape,
    sceneLayer: GraphicsLayer?,
    sceneOrigin: Offset,
    interactionSource: MutableInteractionSource? = null,
): Modifier = glassMaterial(
    shape,
    GlassTone.NAV,
    true,
    interactionSource,
    sceneLayer,
    sceneOrigin,
)

@Composable
internal fun Modifier.glassRowSurface(
    shape: Shape,
    selected: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    val pressed = interactionSource?.collectIsPressedAsState()
    val pressure = animateFloatAsState(
        targetValue = if (pressed?.value == true) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 540f),
        label = "Glass row pressure",
    )
    val fill = if (selected) {
        colors.primary.copy(alpha = if (dark) 0.17f else 0.095f)
    } else {
        Color.Transparent
    }
    return graphicsLayer {
        val amount = pressure.value.coerceIn(0f, 1f)
        scaleX = 1f - amount * 0.020f
        scaleY = 1f - amount * 0.020f
    }
        .clip(shape)
        .background(fill, shape)
        .drawWithContent {
            val amount = pressure.value.coerceIn(0f, 1f)
            if (amount > 0.001f) {
                drawRect(
                    Color.White.copy(
                        alpha = (if (dark) 0.075f else 0.13f) * amount,
                    ),
                )
            }
            drawContent()
        }
}

@Composable
private fun Modifier.glassMaterial(
    shape: Shape,
    tone: GlassTone,
    elevated: Boolean,
    interactionSource: MutableInteractionSource?,
    sceneLayer: GraphicsLayer?,
    sceneOrigin: Offset,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    val pressed = interactionSource?.collectIsPressedAsState()
    val pressure = if (pressed != null) {
        animateFloatAsState(
            if (pressed.value) 1f else 0f,
            spring(dampingRatio = 0.72f, stiffness = 520f),
            label = "Glass pressure",
        )
    } else null
    var contact by remember(interactionSource) { mutableStateOf(Offset.Unspecified) }
    if (interactionSource != null) {
        LaunchedEffect(interactionSource) {
            interactionSource.interactions.collect { event ->
                if (event is PressInteraction.Press) contact = event.pressPosition
            }
        }
    }
    val hardwareAccelerated = LocalView.current.isHardwareAccelerated
    val lensLayer = if (sceneLayer != null && hardwareAccelerated) rememberGraphicsLayer() else null
    var origin by remember { mutableStateOf(Offset.Zero) }
    val position = if (lensLayer != null) {
        Modifier.onGloballyPositioned { origin = it.positionInRoot() }
    } else Modifier
    val motion = if (pressure != null) {
        Modifier.graphicsLayer {
            scaleX = 1f - pressure.value * 0.020f
            scaleY = 1f - pressure.value * 0.020f
        }
    } else Modifier
    val navigation = tone == GlassTone.NAV
    val fill = when (tone) {
        GlassTone.CLEAR -> colors.surfaceContainerHigh.copy(alpha = 0.72f)
        GlassTone.PANEL -> if (dark) colors.surfaceContainer else colors.surfaceContainerLowest
        GlassTone.ACCENT -> colors.primary
        GlassTone.SELECTED -> colors.primaryContainer.copy(alpha = 0.78f)
        GlassTone.DANGER -> colors.errorContainer.copy(alpha = 0.72f)
        GlassTone.NAV -> lerp(colors.surfaceContainerLow, colors.primaryContainer, 0.06f)
        GlassTone.NAV_SELECTED -> colors.primaryContainer.copy(alpha = 0.88f)
    }

    return then(position).then(motion).clip(shape).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val samplePad = 24.dp.roundToPx()
        val samplerSize = IntSize(
            size.width.roundToInt() + samplePad * 2,
            size.height.roundToInt() + samplePad * 2,
        )
        if (lensLayer != null) {
            val radius = 14.dp.toPx()
            lensLayer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        }
        val edge = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (dark) 0.26f else 0.94f),
                colors.outlineVariant.copy(alpha = 0.36f),
                colors.outline.copy(alpha = if (dark) 0.35f else 0.24f),
            ),
            end = Offset(size.width * 0.34f, size.height),
        )
        val rim = Stroke(if (navigation) 1.6.dp.toPx() else 1.dp.toPx())
        onDrawWithContent {
            val canSample = lensLayer != null && sceneLayer != null &&
                sceneLayer.size.width > 0 && sceneLayer.size.height > 0 &&
                drawContext.canvas.nativeCanvas.isHardwareAccelerated
            if (canSample) {
                val relative = origin - sceneOrigin
                lensLayer.record(samplerSize) {
                    translate(samplePad - relative.x, samplePad - relative.y) { drawLayer(sceneLayer) }
                }
                translate(-samplePad.toFloat(), -samplePad.toFloat()) { drawLayer(lensLayer) }
            }
            val opacity = when {
                !navigation -> 1f
                !canSample -> 0.97f
                dark -> 0.80f
                else -> 0.73f
            }
            drawRect(fill.copy(alpha = fill.alpha * opacity))
            val press = pressure?.value?.coerceIn(0f, 1f) ?: 0f
            if (press > 0.001f) {
                val point = contact.takeIf { it.x.isFinite() && it.y.isFinite() } ?: center
                val light = if (tone == GlassTone.ACCENT) colors.onPrimary else colors.primary
                drawRect(
                    Brush.radialGradient(
                        listOf(light.copy(alpha = 0.12f * press), Color.Transparent),
                        center = point,
                        radius = maxOf(1f, size.maxDimension * 0.58f),
                    ),
                )
            }
            if (elevated || tone == GlassTone.NAV_SELECTED) {
                drawOutline(outline, edge, style = rim)
            }
            drawContent()
        }
    }
}

@Composable
private fun glassContentColor(tone: GlassTone, enabled: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    val ink = when (tone) {
        GlassTone.ACCENT -> colors.onPrimary
        GlassTone.DANGER -> colors.onErrorContainer
        GlassTone.SELECTED, GlassTone.NAV_SELECTED -> colors.onPrimaryContainer
        else -> colors.onSurface
    }
    return if (enabled) ink else ink.copy(alpha = 0.42f)
}

@Composable
private fun Modifier.inlineGlassSurface(
    shape: Shape,
    tone: GlassTone,
    enabled: Boolean,
    pressure: State<Float>,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    val fill = when {
        !enabled -> colors.onSurface.copy(alpha = 0.035f)
        tone == GlassTone.ACCENT -> colors.primary
        tone == GlassTone.DANGER -> colors.errorContainer
        tone == GlassTone.SELECTED || tone == GlassTone.NAV_SELECTED -> {
            colors.primaryContainer
        }
        tone == GlassTone.PANEL -> colors.onSurface.copy(alpha = if (dark) 0.11f else 0.055f)
        else -> colors.onSurface.copy(alpha = if (dark) 0.085f else 0.055f)
    }
    return graphicsLayer {
        val amount = pressure.value.coerceIn(0f, 1f)
        scaleX = 1f - amount * 0.020f
        scaleY = 1f - amount * 0.020f
    }
        .clip(shape)
        .background(fill, shape)
        .drawWithContent {
            val amount = pressure.value.coerceIn(0f, 1f)
            if (amount > 0.001f && enabled) {
                drawRect(
                    Color.White.copy(
                        alpha = (if (tone == GlassTone.ACCENT) 0.10f else {
                            if (dark) 0.075f else 0.14f
                        }) * amount,
                    ),
                    alpha = 1f,
                )
            }
            drawContent()
        }
}

@Composable
internal fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CircleShape,
    tone: GlassTone = GlassTone.ACCENT,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val nested = LocalGlassContentDepth.current > 0
    val enabledTone = if (enabled) tone else GlassTone.CLEAR
    val pressed by interaction.collectIsPressedAsState()
    val pressure = animateFloatAsState(
        targetValue = if (nested && pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "Inline glass pressure",
    )
    val surface = if (nested) {
        Modifier.inlineGlassSurface(shape, enabledTone, enabled, pressure)
    } else {
        Modifier.liquidGlass(shape, enabledTone, interactionSource = interaction)
    }
    Row(
        modifier.defaultMinSize(minHeight = 48.dp, minWidth = 44.dp)
            .then(surface)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(contentPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val contentColor = glassContentColor(enabledTone, enabled)
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable
internal fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: GlassTone = GlassTone.CLEAR,
    content: @Composable () -> Unit,
) {
    GlassButton(
        onClick = onClick,
        modifier = modifier.size(48.dp),
        enabled = enabled,
        tone = tone,
        contentPadding = PaddingValues(0.dp),
    ) { content() }
}

@Composable
internal fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val onToggle = onCheckedChange
    val pressed by interaction.collectIsPressedAsState()
    val pressure by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "Glass switch pressure",
    )
    val offset by animateDpAsState(
        targetValue = if (checked) 27.dp else 3.dp,
        animationSpec = spring(stiffness = 490f, dampingRatio = 0.69f),
        label = "Glass switch",
    )
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    val trackColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.onSurface.copy(alpha = 0.07f)
            checked -> colors.primary.copy(alpha = if (dark) 0.88f else 0.92f)
            else -> colors.onSurface.copy(alpha = if (dark) 0.17f else 0.12f)
        },
        animationSpec = androidx.compose.animation.core.tween(170),
        label = "Glass switch track",
    )
    val thumbColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.onSurface.copy(alpha = 0.32f)
            checked -> colors.onPrimary
            else -> if (dark) colors.onSurface else colors.surfaceContainerLowest
        },
        animationSpec = androidx.compose.animation.core.tween(170),
        label = "Glass switch thumb",
    )
    val touch = if (onToggle != null) {
        Modifier.toggleable(checked, interaction, null, enabled, Role.Switch) { next ->
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onToggle(next)
        }
    } else Modifier
    Box(
        modifier.size(52.dp, 30.dp)
            .graphicsLayer {
                scaleX = 1f - pressure * 0.020f
                scaleY = 1f - pressure * 0.020f
            }
            .clip(CircleShape)
            .background(trackColor, CircleShape)
            .then(touch),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.offset { IntOffset(offset.roundToPx(), 0) }
                .size(24.dp)
                .clip(CircleShape)
                .background(thumbColor, CircleShape),
        )
    }
}
