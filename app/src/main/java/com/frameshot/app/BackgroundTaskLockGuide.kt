package com.frameshot.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun BackgroundTaskLockGuideDialog(onDismiss: () -> Unit) {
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
                TaskLockGlyph(
                    tint = colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "后台运行加锁",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "锁定最近任务，清理后台时保留壳图",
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
            text = "操作步骤",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
        )

        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            LockGuideStep(
                number = 1,
                text = "从屏幕底部上滑并停顿，或点系统导航栏的多任务键，打开最近任务。",
            )
            LockGuideStep(
                number = 2,
                text = "找到「壳图 FrameShot」的任务卡片。",
            )
            LockGuideStep(
                number = 3,
                text = "点卡片角落的锁图标；部分品牌需要长按卡片，或在卡片菜单中选择「锁定」。",
            )
            LockGuideStep(
                number = 4,
                text = "锁定后清理后台时不要手动划掉壳图，让截图监听尽量保持运行。",
            )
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
            Text(
                text = "不同品牌可能写作「后台加锁」「锁定任务」或「锁定」。加锁需要你在系统最近任务中手动完成，壳图无法代替系统自动加锁。",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }

        GlassButton(
            onClick = { dialog.dismiss() },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            shape = RoundedCornerShape(18.dp),
            tone = GlassTone.ACCENT,
        ) {
            Text(
                text = "知道了",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LockGuideStep(
    number: Int,
    text: String,
) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .liquidGlass(
                    shape = CircleShape,
                    tone = GlassTone.CLEAR,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.primary,
            )
        }
        Text(
            text = text,
            modifier = Modifier
                .weight(1f)
                .padding(top = 2.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TaskLockGlyph(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(
            width = 1.8f * unit,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(5f * unit, 10.5f * unit),
            size = Size(14f * unit, 10f * unit),
            cornerRadius = CornerRadius(2.6f * unit, 2.6f * unit),
            style = stroke,
        )
        val shackle = Path().apply {
            moveTo(8f * unit, 10.5f * unit)
            lineTo(8f * unit, 8f * unit)
            cubicTo(8f * unit, 3.8f * unit, 16f * unit, 3.8f * unit, 16f * unit, 8f * unit)
            lineTo(16f * unit, 10.5f * unit)
        }
        drawPath(
            path = shackle,
            color = tint,
            style = stroke,
        )
        drawCircle(
            color = tint,
            radius = 1.25f * unit,
            center = Offset(12f * unit, 14.6f * unit),
        )
        drawLine(
            color = tint,
            start = Offset(12f * unit, 15.2f * unit),
            end = Offset(12f * unit, 17.3f * unit),
            strokeWidth = 1.7f * unit,
            cap = StrokeCap.Round,
        )
    }
}
