package com.frameshot.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun UpdateAvailableDialog(
    release: UpdateRelease,
    onDismiss: () -> Unit,
    onOpenDownload: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme

    FrameShotGlassDialog(
        onDismissRequest = onDismiss,
        maxWidth = 460.dp,
    ) {
        val dialog = LocalGlassDialogController.current
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(16.dp),
                        tone = GlassTone.CLEAR,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                UpdateDownloadIcon(
                    modifier = Modifier.size(24.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "发现新版本",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "v${release.versionName}",
                    style = MaterialTheme.typography.labelLarge,
                    color = colorScheme.primary,
                )
            }
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = colorScheme.outlineVariant.copy(alpha = 0.68f),
        )

        Text(
            text = "更新内容",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
        )

        if (release.changelog.isEmpty()) {
            Text(
                text = "暂无更新说明。",
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                release.changelog.forEach { line ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 7.dp)
                                .size(5.dp)
                                .background(colorScheme.primary, CircleShape),
                        )
                        Text(
                            text = line,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(18.dp),
                    tone = GlassTone.CLEAR,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            val sourceHint = if (release.fromCache) {
                "更新通道暂时无法连接，当前信息来自最近一次有效的缓存清单。安装包仍将通过下载页面提供。"
            } else {
                "安装包将通过下载页面提供，下载后按系统提示安装。"
            }
            Text(
                text = sourceHint,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassButton(
                onClick = { dialog.dismiss() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(18.dp),
                tone = GlassTone.CLEAR,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "稍后再说",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
            GlassButton(
                onClick = { dialog.dismiss { onOpenDownload() } },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(18.dp),
                tone = GlassTone.ACCENT,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "前往下载",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun UpdateDownloadIcon(modifier: Modifier = Modifier) {
    val tint = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(
            width = 1.8f * unit,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)

        drawLine(
            color = tint,
            start = point(12f, 4f),
            end = point(12f, 15.5f),
            strokeWidth = 1.8f * unit,
            cap = StrokeCap.Round,
        )
        val arrow = Path().apply {
            moveTo(7.5f * unit, 11.2f * unit)
            lineTo(12f * unit, 15.7f * unit)
            lineTo(16.5f * unit, 11.2f * unit)
        }
        drawPath(path = arrow, color = tint, style = stroke)
        drawLine(
            color = tint,
            start = point(5.5f, 20f),
            end = point(18.5f, 20f),
            strokeWidth = 1.8f * unit,
            cap = StrokeCap.Round,
        )
    }
}
