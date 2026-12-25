package com.frameshot.app

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colorScheme = MaterialTheme.colorScheme
    val buttonSize = if (compact) 36.dp else 48.dp
    val glyphSize = if (compact) 20.dp else 22.dp

    GlassIconButton(
        onClick = onClick,
        modifier = modifier
            .size(buttonSize)
            .semantics { contentDescription = "打开设置" },
        tone = GlassTone.CLEAR,
    ) {
        FrameGlyph(
            glyph = Glyph.Settings,
            modifier = Modifier.size(glyphSize),
            tint = colorScheme.onSurface,
        )
    }
}
