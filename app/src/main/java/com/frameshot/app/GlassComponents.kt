package com.frameshot.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun GlassGroup(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    tone: GlassTone = GlassTone.PANEL,
    elevated: Boolean = false,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(
        LocalGlassContentDepth provides LocalGlassContentDepth.current + 1,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .liquidGlass(shape = shape, tone = tone, elevated = elevated),
            verticalArrangement = verticalArrangement,
            content = content,
        )
    }
}

@Composable
internal fun GlassGroupDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 18.dp),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.58f),
    )
}

@Composable
internal fun GlassSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.onBackground,
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun Modifier.glassInsetSurface(
    shape: Shape,
    accent: Boolean = false,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    val fill = if (accent) {
        colors.primary.copy(alpha = if (dark) 0.15f else 0.085f)
    } else {
        colors.onSurface.copy(alpha = if (dark) 0.075f else 0.045f)
    }
    return clip(shape).background(fill, shape)
}

@Composable
internal fun Modifier.tonalIconWell(
    shape: Shape,
    accent: Boolean = false,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.4f
    val fill = if (accent) {
        colors.primary.copy(alpha = if (dark) 0.20f else 0.12f)
    } else {
        colors.onSurface.copy(alpha = if (dark) 0.09f else 0.06f)
    }
    return clip(shape).background(fill, shape)
}
