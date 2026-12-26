package com.frameshot.app

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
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

internal enum class GlassTone { CLEAR, PANEL, ACCENT, SELECTED, DANGER }

@Composable
internal fun GlassBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    Box(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val extent = maxOf(w, h)
            val base = Brush.linearGradient(
                if (dark) listOf(Color(0xFF10172A), Color(0xFF1C2741), Color(0xFF141428))
                else listOf(Color(0xFFF5FAFF), Color(0xFFDEE9FC), Color(0xFFEAE9FB)),
                end = Offset(w * 0.9f, h),
            )
            val upperLight = Brush.radialGradient(
                listOf(
                    lerp(
                        if (dark) Color(0xFF37598A) else Color(0xFF9DD8FF),
                        colors.primary, 0.20f,
                    ).copy(alpha = if (dark) 0.75f else 0.65f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.98f, h * 0.26f),
                radius = extent * 0.47f,
            )
            val lavenderLight = Brush.radialGradient(
                listOf(
                    if (dark) Color(0xB7514086) else Color(0xB0AFABFA),
                    Color.Transparent,
                ),
                center = Offset(w * 0.02f, h * 0.70f),
                radius = extent * 0.52f,
            )
            val lowerLight = Brush.radialGradient(
                listOf(
                    if (dark) Color(0x70508C9C) else Color(0xBDBAF5EF),
                    Color.Transparent,
                ),
                center = Offset(w * 0.98f, h * 0.94f),
                radius = extent * 0.39f,
            )
            val arc = Path().apply {
                moveTo(-w * 0.12f, h * 0.52f)
                cubicTo(w * 0.30f, h * 0.25f, w * 0.92f, h * 0.35f, w * 1.15f, h * 0.06f)
            }
            val arcInk = Brush.linearGradient(
                listOf(Color.Transparent, Color.White.copy(alpha = if (dark) 0.10f else 0.45f), Color.Transparent),
                start = Offset(0f, h * 0.47f),
                end = Offset(w, h * 0.11f),
            )
            onDrawBehind {
                drawRect(base)
                if (extent > 0f) {
                    drawRect(upperLight)
                    drawRect(lavenderLight)
                    drawRect(lowerLight)
                    drawPath(arc, arcInk, style = Stroke(1.dp.toPx()))
                }
            }
        },
    )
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
): Modifier = glassMaterial(shape, GlassTone.CLEAR, true, null, sceneLayer, sceneOrigin)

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
            spring(dampingRatio = 0.66f, stiffness = 440f),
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
    val lensLayer = if (sceneLayer != null && LocalView.current.isHardwareAccelerated) rememberGraphicsLayer() else null
    var origin by remember { mutableStateOf(Offset.Zero) }
    val position = if (lensLayer != null) {
        Modifier.onGloballyPositioned { origin = it.positionInRoot() }
    } else Modifier
    val motion = if (pressure != null) {
        Modifier.graphicsLayer {
            scaleX = 1f - pressure.value * 0.019f
            scaleY = 1f - pressure.value * 0.051f
        }
    } else Modifier
    // Hardware RenderNode shadows behind translucent glass showed up as a rectangular band
    // inside elevated cards on real devices, so elevated glass relies on its bevel and rim.
    val cobalt = if (dark) {
        lerp(Color(0xFFA2BCFC), colors.primary, 0.28f)
    } else {
        lerp(Color(0xFF2854AF), colors.primary, 0.28f)
    }
    val coating = when (tone) {
        GlassTone.CLEAR -> if (dark) listOf(Color(0xC4455A7B), Color(0xAE202C46), Color(0xCF20283F))
            else listOf(Color(0xD9FFFFFF), Color(0x80ECF4FF), Color(0xAADEE8FA))
        GlassTone.PANEL -> if (dark) listOf(Color(0xDD3A4C6D), Color(0xD027354E), Color(0xE1222941))
            else listOf(Color(0xECFFFFFF), Color(0xAEEAF3FF), Color(0xC9F3F1FC))
        GlassTone.SELECTED -> if (dark) listOf(Color(0xDD617BAB), Color(0xC4395176), Color(0xE22D426C))
            else listOf(Color(0xF0F1F9FF), Color(0xD3C2D7FF), Color(0xE2CBD6FA))
        GlassTone.ACCENT -> listOf(
            lerp(cobalt, Color.White, if (dark) 0.32f else 0.18f),
            cobalt,
            lerp(cobalt, if (dark) Color.White else Color(0xFF183778), if (dark) 0.12f else 0.20f),
        )
        GlassTone.DANGER -> if (dark) listOf(Color(0xFF633842), Color(0xFF512A34), Color(0xFF39232E))
            else listOf(Color(0xFFFEE9EC), Color(0xFFF9D8DF), Color(0xFFFCE7E9))
    }

    return then(position).then(motion).clip(shape).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val samplePad = 18.dp.toPx()
        val corner = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
        val samplerSize = IntSize(
            (size.width + samplePad * 2).roundToInt(),
            (size.height + samplePad * 2).roundToInt(),
        )
        val modernLens = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val blur = if (lensLayer != null) {
            val radius = (if (modernLens) 2.4.dp else 6.dp).toPx()
            BlurEffect(radius, radius, TileMode.Clamp)
        } else null
        // Shader creation is keyed to size, separate from the per-frame backdrop recording.
        if (lensLayer != null) {
            lensLayer.renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                makeGlassRefraction(size, samplePad, corner, 8.dp.toPx(), 0.8.dp.toPx()) ?: blur
            } else blur
        }
        val rimPath = if (lensLayer != null && !modernLens) {
            val inset = minOf(6.dp.toPx(), size.minDimension * 0.24f)
            Path().apply {
                addRoundRect(
                    RoundRect(
                        inset, inset, size.width - inset, size.height - inset,
                        CornerRadius((corner - inset).coerceAtLeast(0f)),
                    ),
                )
            }
        } else null
        val tint = Brush.linearGradient(coating, end = Offset(size.width * 0.28f, size.height))
        val highlight = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = if (dark) 0.59f else 0.98f),
                0.38f to Color.White.copy(alpha = if (dark) 0.24f else 0.72f),
                0.68f to Color(0xFF7F9CCC).copy(alpha = if (dark) 0.24f else 0.38f),
                1f to Color.White.copy(alpha = if (dark) 0.42f else 0.82f),
            ),
            end = Offset(size.width * 0.36f, size.height),
        )
        val bevel = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (dark) 0.16f else 0.54f),
                Color.Transparent,
                Color(0xFF496EA7).copy(alpha = if (dark) 0.22f else 0.30f),
            ),
            end = Offset(size.width * 0.52f, size.height),
        )
        val shine = Brush.radialGradient(
            listOf(Color.White.copy(alpha = if (dark) 0.15f else 0.39f), Color.Transparent),
            center = Offset(size.width * 0.20f, 0f),
            radius = maxOf(1f, size.width * 0.64f),
        )
        val rimWidth = 2.dp.toPx()
        val bevelWidth = 5.dp.toPx()
        onDrawWithContent {
            if (lensLayer != null && sceneLayer != null && sceneLayer.size.width > 0 &&
                drawContext.canvas.nativeCanvas.isHardwareAccelerated
            ) {
                val relative = origin - sceneOrigin
                lensLayer.record(samplerSize) {
                    translate(samplePad - relative.x, samplePad - relative.y) { drawLayer(sceneLayer) }
                }
                translate(-samplePad, -samplePad) { drawLayer(lensLayer) }
                rimPath?.let {
                    clipPath(it, ClipOp.Difference) {
                        scale(1.06f, 1.18f, center) {
                            translate(-samplePad, -samplePad) { drawLayer(lensLayer) }
                        }
                    }
                }
            }
            drawRect(tint, alpha = if (lensLayer != null) 0.69f else 1f)
            drawRect(shine)
            val press = pressure?.value?.coerceIn(0f, 1f) ?: 0f
            if (press > 0.001f) {
                val point = contact.takeIf { it.x.isFinite() && it.y.isFinite() } ?: center
                drawRect(
                    Brush.radialGradient(
                        listOf(Color.White.copy(alpha = 0.31f * press), Color.Transparent),
                        center = point,
                        radius = maxOf(1f, size.maxDimension * 0.66f),
                    ),
                )
            }
            drawOutline(outline, bevel, style = Stroke(bevelWidth))
            drawOutline(outline, highlight, style = Stroke(rimWidth))
            drawContent()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@VisibleForTesting
internal fun makeGlassRefraction(
    size: Size,
    padding: Float,
    corner: Float,
    bend: Float,
    dispersion: Float,
): androidx.compose.ui.graphics.RenderEffect? = try {
    val shader = RuntimeShader(
        """
        uniform shader backdrop;
        uniform float2 lensSize;
        uniform float padding;
        uniform float radius;
        uniform float bend;
        uniform float dispersion;

        float edgeDistance(float2 local) {
            float2 q = abs(local) - lensSize * 0.5 + radius;
            return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
        }

        half4 main(float2 xy) {
            float2 local = xy - padding - lensSize * 0.5;
            float distance = edgeDistance(local);
            float rim = smoothstep(-bend * 2.3, 0.0, distance);
            float2 gradient = float2(
                edgeDistance(local + float2(1.0, 0.0)) - edgeDistance(local - float2(1.0, 0.0)),
                edgeDistance(local + float2(0.0, 1.0)) - edgeDistance(local - float2(0.0, 1.0))
            );
            float2 normal = gradient / max(length(gradient), 0.001);
            float2 pos = xy - normal * bend * rim * rim;
            float2 shift = normal * dispersion * rim;
            half4 sampleColor = backdrop.eval(pos) * 0.64 +
                (backdrop.eval(pos + float2(0.0, bend * 0.33)) +
                backdrop.eval(pos - float2(0.0, bend * 0.33))) * 0.18;
            half4 sampleRed = backdrop.eval(pos + shift);
            half4 sampleBlue = backdrop.eval(pos - shift);
            return half4(mix(sampleColor.r, sampleRed.r, rim * 0.42), sampleColor.g,
                mix(sampleColor.b, sampleBlue.b, rim * 0.42), sampleColor.a);
        }
        """.trimIndent(),
    )
    shader.setFloatUniform("lensSize", size.width, size.height)
    shader.setFloatUniform("padding", padding)
    shader.setFloatUniform("radius", corner)
    shader.setFloatUniform("bend", bend)
    shader.setFloatUniform("dispersion", dispersion)
    RenderEffect.createRuntimeShaderEffect(shader, "backdrop").asComposeRenderEffect()
} catch (error: IllegalArgumentException) {
    android.util.Log.w("FrameShot", "Unable to create glass refraction", error)
    null
}

@Composable
private fun glassContentColor(tone: GlassTone, enabled: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    val ink = when (tone) {
        GlassTone.ACCENT -> if (colors.background.luminance() < 0.4f) Color(0xFF101D39) else Color.White
        GlassTone.DANGER -> colors.error
        else -> colors.onSurface
    }
    return if (enabled) ink else ink.copy(alpha = 0.42f)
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
    val enabledTone = if (enabled) tone else GlassTone.CLEAR
    Row(
        modifier.defaultMinSize(minHeight = 44.dp, minWidth = 44.dp)
            .liquidGlass(shape, enabledTone, interactionSource = interaction)
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(contentPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides glassContentColor(enabledTone, enabled)) {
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
        modifier = modifier.size(44.dp),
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
    val offset by animateDpAsState(
        targetValue = if (checked) 26.dp else 3.dp,
        animationSpec = spring(stiffness = 490f, dampingRatio = 0.69f),
        label = "Glass switch",
    )
    val touch = if (onToggle != null) {
        Modifier.toggleable(checked, interaction, null, enabled, Role.Switch) { next ->
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onToggle(next)
        }
    } else Modifier
    Box(
        modifier.size(52.dp, 30.dp)
            .liquidGlass(
                CircleShape,
                tone = if (checked && enabled) GlassTone.ACCENT else GlassTone.CLEAR,
                interactionSource = interaction,
            )
            .then(touch),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.offset { IntOffset(offset.roundToPx(), 0) }.size(23.dp)
                .liquidGlass(CircleShape, GlassTone.CLEAR)
                .background(Color.White.copy(alpha = if (checked) 0.65f else 0.24f), CircleShape),
        )
    }
}
