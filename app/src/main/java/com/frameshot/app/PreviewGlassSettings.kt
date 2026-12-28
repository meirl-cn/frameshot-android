package com.frameshot.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class PreviewGlassAppearance(val label: String) {
    DARK("深色"),
    LIGHT("浅色"),
}

/**
 * Shared parameters for the native screenshot-preview overlay. These values drive the
 * panel tint, local backdrop blur, thumbnail framing, highlights and shadows.
 */
data class PreviewGlassSettings(
    val appearance: PreviewGlassAppearance = PreviewGlassAppearance.DARK,
    val glassDensity: Float = 0.54f,
    val frostStrength: Float = 0.58f,
    val highlightStrength: Float = 0.72f,
    val refractionStrength: Float = 0.72f,
    val shadowStrength: Float = 0.58f,
    val cornerRadiusDp: Float = 26f,
) {
    fun normalized(): PreviewGlassSettings = copy(
        glassDensity = glassDensity.finiteOr(Default.glassDensity)
            .coerceIn(MinGlassDensity, MaxGlassDensity),
        frostStrength = frostStrength.finiteOr(Default.frostStrength)
            .coerceIn(MinFrostStrength, MaxFrostStrength),
        highlightStrength = highlightStrength.finiteOr(Default.highlightStrength)
            .coerceIn(MinHighlightStrength, MaxHighlightStrength),
        refractionStrength = refractionStrength.finiteOr(Default.refractionStrength)
            .coerceIn(MinRefractionStrength, MaxRefractionStrength),
        shadowStrength = shadowStrength.finiteOr(Default.shadowStrength)
            .coerceIn(MinShadowStrength, MaxShadowStrength),
        cornerRadiusDp = cornerRadiusDp.finiteOr(Default.cornerRadiusDp)
            .coerceIn(MinCornerRadiusDp, MaxCornerRadiusDp),
    )

    companion object {
        val Default = PreviewGlassSettings()
        const val MinGlassDensity = 0.34f
        const val MaxGlassDensity = 0.78f
        const val MinFrostStrength = 0f
        const val MaxFrostStrength = 1f
        const val MinHighlightStrength = 0.15f
        const val MaxHighlightStrength = 1f
        const val MinRefractionStrength = 0.15f
        const val MaxRefractionStrength = 1f
        const val MinShadowStrength = 0f
        const val MaxShadowStrength = 1f
        const val MinCornerRadiusDp = 18f
        const val MaxCornerRadiusDp = 32f
    }
}

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

@Composable
internal fun PreviewGlassSettingsCard(
    settings: PreviewGlassSettings,
    onChange: (PreviewGlassSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var draft by remember(settings) { mutableStateOf(settings.normalized()) }

    CompositionLocalProvider(
        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(26.dp),
                    tone = GlassTone.PANEL,
                    elevated = true,
                )
                .padding(6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 9.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .tonalIconWell(RoundedCornerShape(14.dp), accent = true),
                    contentAlignment = Alignment.Center,
                ) {
                    FrameGlyph(
                        glyph = Glyph.FloatingWindow,
                        modifier = Modifier.size(21.dp),
                        tint = colors.primary,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "小窗玻璃材质",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "独立配色与材质，不跟随应用主题或动态取色 · 下次截图生效",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                GlassButton(
                    onClick = {
                        val reset = PreviewGlassSettings()
                        draft = reset
                        onChange(reset)
                    },
                    shape = RoundedCornerShape(14.dp),
                    tone = GlassTone.CLEAR,
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "重置",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, top = 5.dp, end = 8.dp),
            ) {
                PreviewGlassAppearance.entries.forEach { appearance ->
                    val selected = draft.appearance == appearance
                    GlassButton(
                        onClick = {
                            val updated = draft.copy(appearance = appearance).normalized()
                            draft = updated
                            onChange(updated)
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(15.dp),
                        tone = if (selected) GlassTone.SELECTED else GlassTone.CLEAR,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "${appearance.label}玻璃",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                    if (appearance != PreviewGlassAppearance.entries.last()) {
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, top = 5.dp, end = 8.dp, bottom = 7.dp),
            ) {
                SliderRow(
                    label = "浓度",
                    value = draft.glassDensity,
                    range = PreviewGlassSettings.MinGlassDensity..PreviewGlassSettings.MaxGlassDensity,
                    format = { "${(it * 100f).roundToInt()}%" },
                    onFinished = { onChange(draft.normalized()) },
                ) { value -> draft = draft.copy(glassDensity = value) }
                SliderRow(
                    label = "柔焦",
                    value = draft.frostStrength,
                    range = PreviewGlassSettings.MinFrostStrength..PreviewGlassSettings.MaxFrostStrength,
                    format = { "${(it * 100f).roundToInt()}%" },
                    onFinished = { onChange(draft.normalized()) },
                ) { value -> draft = draft.copy(frostStrength = value) }
                SliderRow(
                    label = "高光",
                    value = draft.highlightStrength,
                    range = PreviewGlassSettings.MinHighlightStrength..PreviewGlassSettings.MaxHighlightStrength,
                    format = { "${(it * 100f).roundToInt()}%" },
                    onFinished = { onChange(draft.normalized()) },
                ) { value -> draft = draft.copy(highlightStrength = value) }
                SliderRow(
                    label = "折射",
                    value = draft.refractionStrength,
                    range = PreviewGlassSettings.MinRefractionStrength..PreviewGlassSettings.MaxRefractionStrength,
                    format = { "${(it * 100f).roundToInt()}%" },
                    onFinished = { onChange(draft.normalized()) },
                ) { value -> draft = draft.copy(refractionStrength = value) }
                SliderRow(
                    label = "阴影",
                    value = draft.shadowStrength,
                    range = PreviewGlassSettings.MinShadowStrength..PreviewGlassSettings.MaxShadowStrength,
                    format = { "${(it * 100f).roundToInt()}%" },
                    onFinished = { onChange(draft.normalized()) },
                ) { value -> draft = draft.copy(shadowStrength = value) }
                SliderRow(
                    label = "圆角",
                    value = draft.cornerRadiusDp,
                    range = PreviewGlassSettings.MinCornerRadiusDp..PreviewGlassSettings.MaxCornerRadiusDp,
                    format = { "${it.roundToInt()}" },
                    onFinished = { onChange(draft.normalized()) },
                ) { value -> draft = draft.copy(cornerRadiusDp = value) }
            }
        }
    }
}
