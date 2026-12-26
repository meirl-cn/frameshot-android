package com.frameshot.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private enum class SponsorMethod {
    WeChat,
    Alipay,
}

private data class SponsorCode(
    val method: SponsorMethod,
    val image: ImageBitmap?,
)

private const val SponsorWechatAsset = "sponsor/wechat.png"
private const val SponsorAlipayAsset = "sponsor/alipay.png"

private enum class AboutGlyph {
    Sparkle,
    Shield,
    Layers,
    Heart,
    Download,
    ArrowRight,
}

private data class ProductFeature(
    val glyph: AboutGlyph,
    val title: String,
    val description: String,
)

private val ProductFeatures = listOf(
    ProductFeature(
        glyph = AboutGlyph.Sparkle,
        title = "为截图添一层质感",
        description = "手机外框、渐变背景、柔和阴影与画布比例自由组合。",
    ),
    ProductFeature(
        glyph = AboutGlyph.Shield,
        title = "图片只在本地处理",
        description = "选择、编辑和导出均在本机完成，不上传图片。",
    ),
    ProductFeature(
        glyph = AboutGlyph.Layers,
        title = "常见格式，自由导出",
        description = "支持 PNG、JPG、WebP 导入导出，透明背景可存为 PNG。",
    ),
)

@Composable
internal fun AboutScreen(
    contentPadding: PaddingValues,
    onSettings: () -> Unit,
    updateState: UpdateUiState = UpdateUiState(),
    onCheckUpdate: () -> Unit = {},
    onOpenSponsor: () -> Unit = {},
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter),
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                AboutHeader(onSettings = onSettings)
            }
            item {
                IdentityCard()
            }
            item {
                UpdateCard(
                    state = updateState,
                    onCheck = onCheckUpdate,
                )
            }
            item {
                SponsorCard(
                    onClick = onOpenSponsor,
                )
            }
            item {
                ProductInfoSection()
            }
        }
    }
}

@Composable
private fun AboutHeader(onSettings: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "关于",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
            color = colorScheme.onBackground,
        )
        SettingsActionButton(onClick = onSettings)
    }
}

@Composable
private fun IdentityCard() {
    val colorScheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(32.dp)
    val plateShape = RoundedCornerShape(25.dp)
    val iconShape = RoundedCornerShape(18.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = cardShape,
                tone = GlassTone.PANEL,
                elevated = true,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .liquidGlass(shape = plateShape, tone = GlassTone.CLEAR)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_launcher),
                    contentDescription = "壳图应用图标",
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(iconShape),
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "壳图 FrameShot",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(3.dp))

            Text(
                text = "版本 ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.82f),
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "轻量、精致的截图加壳工具。",
                modifier = Modifier.widthIn(max = 310.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ProductInfoSection() {
    val colorScheme = MaterialTheme.colorScheme

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "产品信息",
            modifier = Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onBackground,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(28.dp),
                    tone = GlassTone.PANEL,
                    elevated = true,
                ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                ProductFeatures.forEachIndexed { index, feature ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            thickness = 1.dp,
                            color = colorScheme.outlineVariant.copy(alpha = 0.72f),
                        )
                    }
                    ProductFeatureRow(feature = feature)
                }
            }
        }
    }
}

@Composable
private fun ProductFeatureRow(feature: ProductFeature) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .liquidGlass(
                    shape = RoundedCornerShape(15.dp),
                    tone = GlassTone.CLEAR,
                ),
            contentAlignment = Alignment.Center,
        ) {
            AboutGlyphIcon(
                glyph = feature.glyph,
                tint = colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = feature.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = feature.description,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UpdateCard(
    state: UpdateUiState,
    onCheck: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val subtitle = when {
        state.checking -> "正在检查新版本…"
        state.statusMessage != null -> state.statusMessage
        state.usingCachedManifest -> "更新通道异常，已使用缓存清单"
        state.failureType != null -> "更新通道异常，点按重试"
        state.available != null -> "发现新版本 v${state.available.versionName}"
        else -> "当前版本 ${BuildConfig.VERSION_NAME} · 自动检查已开启"
    }
    val metadata = updateMetadataText(state)
    val hasActiveFailure = state.failureType != null && !state.checking

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(28.dp),
                tone = GlassTone.PANEL,
                elevated = true,
                interactionSource = interactionSource,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = !state.checking,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheck()
                },
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(16.dp),
                        tone = GlassTone.CLEAR,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (state.checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = colorScheme.primary,
                        strokeWidth = 2.4.dp,
                    )
                } else {
                    AboutGlyphIcon(
                        glyph = AboutGlyph.Download,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "应用更新",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasActiveFailure) {
                        colorScheme.error.copy(alpha = 0.92f)
                    } else {
                        colorScheme.onSurfaceVariant
                    },
                )
                if (metadata != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = metadata,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasActiveFailure) {
                            colorScheme.error.copy(alpha = 0.82f)
                        } else {
                            colorScheme.onSurfaceVariant.copy(alpha = 0.74f)
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .liquidGlass(shape = CircleShape, tone = GlassTone.CLEAR),
                contentAlignment = Alignment.Center,
            ) {
                AboutGlyphIcon(
                    glyph = AboutGlyph.ArrowRight,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun updateMetadataText(state: UpdateUiState): String? {
    val parts = mutableListOf<String>()
    if (!state.checking) {
        state.failureType?.let { parts += it.label }
    }
    (state.lastCheckedAt ?: state.failureAt)?.let { checkedAt ->
        parts += "上次检查 ${formatUpdateCheckTime(checkedAt)}"
    }
    if (!state.checking && state.failureType == null) {
        state.lastSuccessVersionName?.let { versionName ->
            parts += "清单 v$versionName"
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun formatUpdateCheckTime(timestamp: Long): String {
    val checked = Calendar.getInstance().apply { timeInMillis = timestamp }
    val now = Calendar.getInstance()
    val sameDay = checked.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
        checked.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    val sameYear = checked.get(Calendar.YEAR) == now.get(Calendar.YEAR)
    val pattern = when {
        sameDay -> "HH:mm"
        sameYear -> "M月d日 HH:mm"
        else -> "yyyy年M月d日 HH:mm"
    }
    return SimpleDateFormat(pattern, Locale.CHINA).format(Date(timestamp))
}

@Composable
private fun SponsorCard(onClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val cardShape = RoundedCornerShape(28.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = cardShape,
                tone = GlassTone.PANEL,
                elevated = true,
                interactionSource = interactionSource,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(16.dp),
                        tone = GlassTone.CLEAR,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AboutGlyphIcon(
                    glyph = AboutGlyph.Heart,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "赞助我们",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "如果壳图对你有帮助，欢迎支持后续开发。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .liquidGlass(shape = CircleShape, tone = GlassTone.CLEAR),
                contentAlignment = Alignment.Center,
            ) {
                AboutGlyphIcon(
                    glyph = AboutGlyph.ArrowRight,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun SponsorOverlayDialog(onDismiss: () -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val wechatImage = remember(appContext) {
        loadSponsorQr(appContext, SponsorWechatAsset)
    }
    val alipayImage = remember(appContext) {
        loadSponsorQr(appContext, SponsorAlipayAsset)
    }
    val codes = listOf(
        SponsorCode(SponsorMethod.WeChat, wechatImage),
        SponsorCode(SponsorMethod.Alipay, alipayImage),
    )
    var enlargedMethodName by rememberSaveable { mutableStateOf<String?>(null) }
    val enlargedCode = codes.firstOrNull {
        it.method.name == enlargedMethodName && it.image != null
    }
    if (enlargedCode != null) {
        FrameShotOverlayDialog(
            onDismissRequest = { enlargedMethodName = null },
            maxWidth = 560.dp,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val dialog = LocalGlassDialogController.current
            SponsorEnlargedQrContent(
                code = enlargedCode,
                onClose = { dialog.dismiss() },
            )
        }
    } else {
        FrameShotOverlayDialog(
            onDismissRequest = onDismiss,
            maxWidth = 440.dp,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val dialog = LocalGlassDialogController.current
            SponsorQrPickerContent(
                codes = codes,
                onEnlarge = { enlargedMethodName = it.name },
                onDismiss = { dialog.dismiss() },
            )
        }
    }
}

@Composable
private fun SponsorQrPickerContent(
    codes: List<SponsorCode>,
    onEnlarge: (SponsorMethod) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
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
            AboutGlyphIcon(
                glyph = AboutGlyph.Heart,
                tint = colorScheme.primary,
                modifier = Modifier.size(23.dp),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.sponsor_dialog_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.sponsor_dialog_thanks),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }

    Text(
        text = stringResource(R.string.sponsor_dialog_scan_hint),
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium,
        color = colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        codes.forEach { code ->
            SponsorQrItem(
                code = code,
                onEnlarge = { onEnlarge(code.method) },
                modifier = Modifier.weight(1f),
            )
        }
    }

    GlassButton(
        onClick = onDismiss,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        shape = RoundedCornerShape(18.dp),
        tone = GlassTone.ACCENT,
    ) {
        Text(
            text = stringResource(R.string.sponsor_close),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SponsorQrItem(
    code: SponsorCode,
    onEnlarge: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val label = sponsorMethodLabel(code.method)
    val image = code.image
    val tileShape = RoundedCornerShape(18.dp)
    val tileModifier = Modifier
        .fillMaxWidth()
        .aspectRatio(1f)

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (image != null) {
            val description = stringResource(R.string.sponsor_qr_ready_description, label)
            val interactionSource = remember { MutableInteractionSource() }
            Box(
                modifier = tileModifier
                    .liquidGlass(
                        shape = tileShape,
                        tone = GlassTone.CLEAR,
                        elevated = true,
                        interactionSource = interactionSource,
                    )
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onEnlarge,
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = description
                    }
                    .padding(8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize(),
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White,
                    contentColor = Color.Black,
                    shadowElevation = 2.dp,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = image,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.High,
                        )
                    }
                }
            }
        } else {
            val description = stringResource(R.string.sponsor_qr_missing_description, label)
            Box(
                modifier = tileModifier
                    .liquidGlass(shape = tileShape, tone = GlassTone.CLEAR)
                    .clearAndSetSemantics {
                        contentDescription = description
                    }
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.sponsor_missing_code),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(modifier = Modifier.height(9.dp))

        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )

        if (image != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.sponsor_tap_to_enlarge),
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SponsorEnlargedQrContent(
    code: SponsorCode,
    onClose: () -> Unit,
) {
    val image = code.image ?: return
    val colorScheme = MaterialTheme.colorScheme
    val label = sponsorMethodLabel(code.method)

    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth(),
    ) {
        val qrSize = minOf(maxWidth, 520.dp)

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                modifier = Modifier.size(qrSize),
                shape = RoundedCornerShape(24.dp),
                color = Color.White,
                contentColor = Color.Black,
                shadowElevation = 8.dp,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = image,
                        contentDescription = stringResource(
                            R.string.sponsor_large_qr_description,
                            label,
                        ),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.High,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = stringResource(R.string.sponsor_large_qr_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(4.dp))

            GlassButton(
                onClick = onClose,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 160.dp),
                shape = RoundedCornerShape(18.dp),
                tone = GlassTone.ACCENT,
            ) {
                Text(
                    text = stringResource(R.string.sponsor_close),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun sponsorMethodLabel(method: SponsorMethod): String = stringResource(
    when (method) {
        SponsorMethod.WeChat -> R.string.sponsor_wechat
        SponsorMethod.Alipay -> R.string.sponsor_alipay
    },
)

private fun loadSponsorQr(context: Context, assetPath: String): ImageBitmap? {
    return runCatching {
        context.assets.open(assetPath).use { stream ->
            BitmapFactory.decodeStream(stream)?.asImageBitmap()
        }
    }.getOrNull()
}

@Composable
private fun AboutGlyphIcon(
    glyph: AboutGlyph,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        val roundStroke = Stroke(
            width = 1.7f * unit,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)

        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(
                color = tint,
                start = point(x1, y1),
                end = point(x2, y2),
                strokeWidth = 1.7f * unit,
                cap = StrokeCap.Round,
            )
        }

        when (glyph) {
            AboutGlyph.Sparkle -> {
                val star = Path().apply {
                    moveTo(12f * unit, 3f * unit)
                    quadraticTo(13.2f * unit, 10.8f * unit, 21f * unit, 12f * unit)
                    quadraticTo(13.2f * unit, 13.2f * unit, 12f * unit, 21f * unit)
                    quadraticTo(10.8f * unit, 13.2f * unit, 3f * unit, 12f * unit)
                    quadraticTo(10.8f * unit, 10.8f * unit, 12f * unit, 3f * unit)
                    close()
                }
                drawPath(path = star, color = tint)
                drawCircle(
                    color = tint.copy(alpha = 0.68f),
                    radius = 1.35f * unit,
                    center = point(19.1f, 4.9f),
                )
            }

            AboutGlyph.Shield -> {
                val shield = Path().apply {
                    moveTo(12f * unit, 3.2f * unit)
                    lineTo(19f * unit, 6.2f * unit)
                    lineTo(19f * unit, 11.8f * unit)
                    cubicTo(19f * unit, 16.4f * unit, 16f * unit, 19.5f * unit, 12f * unit, 20.8f * unit)
                    cubicTo(8f * unit, 19.5f * unit, 5f * unit, 16.4f * unit, 5f * unit, 11.8f * unit)
                    lineTo(5f * unit, 6.2f * unit)
                    close()
                }
                val check = Path().apply {
                    moveTo(9f * unit, 12.2f * unit)
                    lineTo(11.2f * unit, 14.4f * unit)
                    lineTo(15.3f * unit, 10.1f * unit)
                }
                drawPath(path = shield, color = tint, style = roundStroke)
                drawPath(
                    path = check,
                    color = tint,
                    style = Stroke(
                        width = 1.75f * unit,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }

            AboutGlyph.Layers -> {
                val top = Path().apply {
                    moveTo(12f * unit, 3.5f * unit)
                    lineTo(20.5f * unit, 8.2f * unit)
                    lineTo(12f * unit, 12.9f * unit)
                    lineTo(3.5f * unit, 8.2f * unit)
                    close()
                }
                val middle = Path().apply {
                    moveTo(3.5f * unit, 12.1f * unit)
                    lineTo(12f * unit, 16.8f * unit)
                    lineTo(20.5f * unit, 12.1f * unit)
                }
                val bottom = Path().apply {
                    moveTo(3.5f * unit, 16.1f * unit)
                    lineTo(12f * unit, 20.8f * unit)
                    lineTo(20.5f * unit, 16.1f * unit)
                }
                drawPath(path = top, color = tint, style = roundStroke)
                drawPath(path = middle, color = tint, style = roundStroke)
                drawPath(path = bottom, color = tint, style = roundStroke)
            }

            AboutGlyph.Heart -> {
                val heart = Path().apply {
                    moveTo(12f * unit, 20f * unit)
                    cubicTo(10.8f * unit, 19.1f * unit, 4f * unit, 14.8f * unit, 4f * unit, 9.2f * unit)
                    cubicTo(4f * unit, 6.2f * unit, 6.2f * unit, 4f * unit, 9f * unit, 4f * unit)
                    cubicTo(10.5f * unit, 4f * unit, 11.5f * unit, 4.7f * unit, 12f * unit, 5.8f * unit)
                    cubicTo(12.5f * unit, 4.7f * unit, 13.5f * unit, 4f * unit, 15f * unit, 4f * unit)
                    cubicTo(17.8f * unit, 4f * unit, 20f * unit, 6.2f * unit, 20f * unit, 9.2f * unit)
                    cubicTo(20f * unit, 14.8f * unit, 13.2f * unit, 19.1f * unit, 12f * unit, 20f * unit)
                    close()
                }
                drawPath(path = heart, color = tint)
            }

            AboutGlyph.Download -> {
                line(12f, 4f, 12f, 15.5f)
                val arrow = Path().apply {
                    moveTo(7.5f * unit, 11.2f * unit)
                    lineTo(12f * unit, 15.7f * unit)
                    lineTo(16.5f * unit, 11.2f * unit)
                }
                drawPath(path = arrow, color = tint, style = roundStroke)
                line(5.5f, 20f, 18.5f, 20f)
            }

            AboutGlyph.ArrowRight -> {
                line(5f, 12f, 19f, 12f)
                val chevron = Path().apply {
                    moveTo(13f * unit, 6f * unit)
                    lineTo(19f * unit, 12f * unit)
                    lineTo(13f * unit, 18f * unit)
                }
                drawPath(path = chevron, color = tint, style = roundStroke)
            }
        }
    }
}
