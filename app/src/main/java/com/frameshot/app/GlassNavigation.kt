package com.frameshot.app

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val liveGlassSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

internal val floatingNavigationGap = 2.dp
internal val mainGlassNavigationHeight = 60.dp
internal val editorGlassNavigationHeight = 62.dp

internal fun Modifier.captureGlassBackdrop(layer: GraphicsLayer?): Modifier {
    if (layer == null) return this
    return drawWithContent {
        if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        } else {
            drawContent()
        }
    }
}

@Composable
internal fun <T> GlassNavigation(
    sceneLayer: GraphicsLayer?,
    sceneOrigin: Offset,
    items: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    icon: @Composable (T, Color, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    horizontalItems: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    val largeText = fontScale > 1.4f
    val tabInteractions = remember(items.size) {
        List(items.size) { MutableInteractionSource() }
    }
    val selectedIndex = items.indexOf(selected).coerceAtLeast(0)
    val lensStretch = remember { Animatable(1f) }
    var hasSettledInitialLens by remember { mutableStateOf(false) }

    LaunchedEffect(selectedIndex) {
        if (!hasSettledInitialLens) {
            hasSettledInitialLens = true
            return@LaunchedEffect
        }
        lensStretch.snapTo(1.075f)
        lensStretch.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 460f),
        )
    }

    BoxWithConstraints(
        modifier.height(if (horizontalItems) mainGlassNavigationHeight else editorGlassNavigationHeight)
            .liquidGlassLens(CircleShape, sceneLayer, sceneOrigin)
            .selectableGroup()
            .padding(horizontal = 6.dp, vertical = if (largeText) 2.dp else 5.dp)
    ) {
        val slotWidth = maxWidth / items.size
        val indicator by animateDpAsState(
            targetValue = slotWidth * selectedIndex,
            animationSpec = spring(stiffness = 520f, dampingRatio = 0.76f),
            label = "toolSelection"
        )
        val activeInteraction = tabInteractions.getOrNull(selectedIndex)
        Box(
            Modifier.offset { IntOffset(indicator.roundToPx(), 0) }
                .width(slotWidth)
                .fillMaxHeight()
                .padding(horizontal = 2.dp)
                .graphicsLayer {
                    scaleX = lensStretch.value
                    scaleY = 1f - (lensStretch.value - 1f) * 0.55f
                    transformOrigin = TransformOrigin.Center
                }
                .liquidGlass(
                    shape = CircleShape,
                    tone = GlassTone.NAV_SELECTED,
                    interactionSource = activeInteraction,
                )
        )
        Row(Modifier.fillMaxSize()) {
            items.forEachIndexed { index, item ->
                val active = index == selectedIndex
                val ink by animateColorAsState(
                    if (active) colors.onPrimaryContainer else colors.onSurface,
                    label = "toolTint"
                )
                val interaction = tabInteractions[index]
                val pressed by interaction.collectIsPressedAsState()
                val iconScale by animateFloatAsState(
                    targetValue = if (pressed) 0.96f else if (active) 1.04f else 1f,
                    animationSpec = spring(stiffness = 560f, dampingRatio = 0.72f),
                    label = "tabPress"
                )
                val iconSize = Modifier.size(if (horizontalItems) 20.dp else 21.dp).graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                }
                val tab = Modifier.weight(1f)
                    .fillMaxHeight()
                    .selectable(
                        selected = active, role = Role.Tab, interactionSource = interaction,
                        indication = null, onClick = { onSelect(item) }
                    )
                Column(
                    tab,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    icon(item, ink, iconSize)
                    Spacer(Modifier.height(if (largeText) 1.dp else 2.dp))
                    GlassTabLabel(label(item), ink, active, wideTab = horizontalItems)
                }
            }
        }
    }
}

@Composable
private fun GlassTabLabel(label: String, ink: Color, active: Boolean, wideTab: Boolean) {
    Text(
        text = label, color = ink, fontSize = if (wideTab) 12.sp else 10.sp,
        lineHeight = if (wideTab) 13.sp else 12.sp,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
        maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun ToolGlyph(tool: EditorTool, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            when (tool) {
                EditorTool.PRESET -> {
                    for (x in listOf(3.5f, 13.4f)) for (y in listOf(3.5f, 13.4f)) {
                        drawRoundRect(color, Offset(x, y), Size(7f, 7f), CornerRadius(1.9f), style = stroke)
                    }
                }
                EditorTool.DEVICE -> {
                    drawRoundRect(color, Offset(6f, 2.7f), Size(12f, 18.7f), CornerRadius(3f), style = stroke)
                    drawLine(color, Offset(10.5f, 5.5f), Offset(13.5f, 5.5f), 1.5f, StrokeCap.Round)
                }
                EditorTool.BACKGROUND -> {
                    drawRoundRect(color, Offset(3.3f, 4.3f), Size(17.4f, 15.4f), CornerRadius(3f), style = stroke)
                    drawCircle(color, 1.25f, Offset(8.2f, 8.8f))
                    linePath(color, stroke) {
                        moveTo(4.1f, 16.5f); lineTo(9f, 12.5f); lineTo(12f, 15.4f)
                        lineTo(16.6f, 11.7f); lineTo(20.5f, 14.4f)
                    }
                }
                EditorTool.CANVAS -> {
                    linePath(color, stroke) {
                        moveTo(9f, 4f); lineTo(5f, 4f); quadraticTo(4f, 4f, 4f, 5f); lineTo(4f, 9f)
                        moveTo(15f, 4f); lineTo(19f, 4f); quadraticTo(20f, 4f, 20f, 5f); lineTo(20f, 9f)
                        moveTo(20f, 15f); lineTo(20f, 19f); quadraticTo(20f, 20f, 19f, 20f); lineTo(15f, 20f)
                        moveTo(4f, 15f); lineTo(4f, 19f); quadraticTo(4f, 20f, 5f, 20f); lineTo(9f, 20f)
                    }
                }
                EditorTool.SHADOW -> {
                    drawRoundRect(color, Offset(3.8f, 3.6f), Size(13f, 13.2f), CornerRadius(2.7f), style = stroke)
                    linePath(color.copy(alpha = 0.65f), stroke) {
                        moveTo(20.5f, 8.6f); lineTo(20.5f, 17.8f)
                        quadraticTo(20.5f, 20.5f, 17.8f, 20.5f); lineTo(8.5f, 20.5f)
                    }
                }
                EditorTool.ADJUST -> {
                    listOf(6f to 14f, 12f to 9f, 18f to 15.5f).forEach { (y, x) ->
                        drawLine(color, Offset(3.5f, y), Offset(x - 2.3f, y), 1.6f, StrokeCap.Round)
                        drawLine(color, Offset(x + 2.3f, y), Offset(20.5f, y), 1.6f, StrokeCap.Round)
                        drawCircle(color, 2.2f, Offset(x, y), style = stroke)
                    }
                }
            }
        }
    }
}

private fun DrawScope.linePath(color: Color, stroke: Stroke, trace: Path.() -> Unit) =
    drawPath(Path().apply(trace), color, style = stroke)
