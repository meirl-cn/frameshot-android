package com.frameshot.app

import android.net.Uri
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val ThumbnailMaxPixels = 512
private const val ThumbnailCacheEntries = 16

private val ThumbnailCache = object : LruCache<String, ImageBitmap>(ThumbnailCacheEntries) {}

internal fun invalidateArtworkThumbnail(uri: Uri) {
    val prefix = "$uri:"
    ThumbnailCache.snapshot().keys
        .filter { it.startsWith(prefix) }
        .forEach { key -> ThumbnailCache.remove(key) }
}

@Composable
fun HomeScreen(
    artworks: List<Artwork>,
    onPick: () -> Unit,
    onBatch: () -> Unit,
    onDemo: () -> Unit,
    onSettings: () -> Unit,
    onArtwork: (Artwork) -> Unit,
    hero: @Composable (Modifier) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onDeleteArtwork: (Artwork) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
) {
    val artworkRows = remember(artworks) { artworks.chunked(2) }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter),
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                HomeHeader(onSettings = onSettings)
            }
            item {
                HeroCard(hero)
            }
            item {
                HomeActions(
                    onPick = onPick,
                    onBatch = onBatch,
                    onDemo = onDemo,
                )
            }
            item {
                AutoScreenshotControl(modifier = Modifier.fillMaxWidth())
            }
            item {
                RecentHeader()
            }
            if (artworks.isEmpty()) {
                item {
                    EmptyRecent()
                }
            } else {
                items(count = artworkRows.size) { rowIndex ->
                    val row = artworkRows[rowIndex]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        row.forEach { artwork ->
                            ArtworkCard(
                                artwork = artwork,
                                onClick = { onArtwork(artwork) },
                                onDelete = { onDeleteArtwork(artwork) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (row.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    settings: UserSettings,
    onChange: (UserSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicColorInteraction = remember { MutableInteractionSource() }
    val dynamicColorEnabled = settings.dynamicColor && supportsDynamicColor
    var permissionDialogOpen by rememberSaveable { mutableStateOf(false) }
    val insets = WindowInsets.safeDrawing.union(
        WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
    )
    val edgePadding = insets.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val contentPadding = PaddingValues(
        start = 20.dp + edgePadding.calculateStartPadding(direction),
        top = 10.dp + edgePadding.calculateTopPadding(),
        end = 20.dp + edgePadding.calculateEndPadding(direction),
        bottom = 36.dp + edgePadding.calculateBottomPadding(),
    )

    Box(modifier = modifier.fillMaxSize()) {
        GlassBackdrop(Modifier.matchParentSize())
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            item {
                SettingsHeader(onBack = onBack)
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "外观",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onBackground,
                    )
                    Text(
                        text = "选择界面明暗与取色方式",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    ThemeSelector(settings = settings, onChange = onChange)
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (supportsDynamicColor) 1f else 0.62f)
                        .liquidGlass(
                            shape = RoundedCornerShape(24.dp),
                            tone = if (dynamicColorEnabled) GlassTone.SELECTED else GlassTone.PANEL,
                            interactionSource = dynamicColorInteraction,
                        )
                        .toggleable(
                            value = settings.dynamicColor,
                            enabled = supportsDynamicColor,
                            role = Role.Switch,
                            interactionSource = dynamicColorInteraction,
                            indication = null,
                            onValueChange = { enabled ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onChange(settings.copy(dynamicColor = enabled))
                            },
                        )
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .liquidGlass(
                                shape = RoundedCornerShape(15.dp),
                                tone = GlassTone.CLEAR,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        FrameGlyph(
                            glyph = Glyph.Palette,
                            modifier = Modifier.size(23.dp),
                            tint = if (dynamicColorEnabled) colorScheme.primary else colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "动态取色",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = if (supportsDynamicColor) {
                                "跟随壁纸颜色，让界面更协调"
                            } else {
                                "需要 Android 12 或更高版本"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    GlassSwitch(
                        checked = settings.dynamicColor,
                        onCheckedChange = null,
                        enabled = supportsDynamicColor,
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "自动化",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onBackground,
                    )
                    AutoScreenshotControl(
                        modifier = Modifier.fillMaxWidth(),
                        offerOverlayPermission = false,
                        showWorkflowSettings = true,
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "预览小窗",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onBackground,
                    )
                    Text(
                        text = "调整悬浮预览的液态玻璃核心参数",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    PreviewGlassSettingsCard(
                        settings = settings.previewGlass,
                        onChange = { glass ->
                            onChange(settings.copy(previewGlass = glass))
                        },
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "后台与悬浮窗",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onBackground,
                    )
                    ScreenshotBackgroundSettings(modifier = Modifier.fillMaxWidth())
                }
            }

            item {
                PermissionAccessCard(onOpen = { permissionDialogOpen = true })
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(
                            shape = RoundedCornerShape(24.dp),
                            tone = GlassTone.PANEL,
                        )
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .liquidGlass(
                                shape = RoundedCornerShape(14.dp),
                                tone = GlassTone.CLEAR,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        FrameGlyph(
                            glyph = Glyph.Shield,
                            modifier = Modifier.size(21.dp),
                            tint = colorScheme.primary,
                        )
                    }
                    Spacer(modifier = Modifier.width(13.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "图片只在本地处理",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = "编辑和导出都在此设备完成，无需上传。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (permissionDialogOpen) {
            PermissionOnboardingDialog(onDismiss = { permissionDialogOpen = false })
        }
    }
}

@Composable
private fun HomeHeader(onSettings: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark()
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "壳图",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.2).sp,
                color = colorScheme.onBackground,
            )
            Text(
                text = "FrameShot",
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.onSurfaceVariant,
            )
        }
        SettingsActionButton(onClick = onSettings)
    }
}

@Composable
private fun BrandMark(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)

    Box(
        modifier = modifier
            .size(42.dp)
            .liquidGlass(shape = shape, tone = GlassTone.CLEAR),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher),
            contentDescription = null,
            modifier = Modifier.size(34.dp),
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun HeroCard(hero: @Composable (Modifier) -> Unit) {
    val palette = LocalFrameShotPalette.current
    val cardShape = RoundedCornerShape(32.dp)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = cardShape,
                tone = GlassTone.PANEL,
                elevated = true,
            ),
    ) {
        val cardHeight = (maxWidth * 1.04f).coerceIn(328.dp, 388.dp)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(cardHeight),
        ) {
            HeroBackdrop(modifier = Modifier.matchParentSize())
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 22.dp, top = 20.dp, end = 22.dp, bottom = 10.dp),
            ) {
                Text(
                    text = "加壳示例",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.onHero,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    hero(Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun HeroBackdrop(modifier: Modifier = Modifier) {
    val palette = LocalFrameShotPalette.current

    Canvas(modifier = modifier) {
        val upperCenter = Offset(size.width * 0.88f, size.height * 0.12f)
        val upperRadius = size.width * 0.54f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    palette.heroGlowPrimary.copy(alpha = 0.38f),
                    palette.heroGlowPrimary.copy(alpha = 0f),
                ),
                center = upperCenter,
                radius = upperRadius,
            ),
            radius = upperRadius,
            center = upperCenter,
        )

        val lowerCenter = Offset(size.width * 0.12f, size.height * 0.84f)
        val lowerRadius = size.width * 0.48f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    palette.heroGlowSecondary.copy(alpha = 0.32f),
                    palette.heroGlowSecondary.copy(alpha = 0f),
                ),
                center = lowerCenter,
                radius = lowerRadius,
            ),
            radius = lowerRadius,
            center = lowerCenter,
        )

        drawCircle(
            color = palette.onHero.copy(alpha = 0.05f),
            radius = size.width * 0.17f,
            center = Offset(size.width * 0.06f, size.height * 0.47f),
            style = Stroke(width = 1.dp.toPx()),
        )
        drawCircle(
            color = palette.onHero.copy(alpha = 0.045f),
            radius = size.width * 0.25f,
            center = Offset(size.width * 0.96f, size.height * 0.72f),
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}

@Composable
private fun HomeActions(
    onPick: () -> Unit,
    onBatch: () -> Unit,
    onDemo: () -> Unit,
) {
    val buttonShape = RoundedCornerShape(20.dp)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassButton(
            onClick = onPick,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            shape = buttonShape,
            tone = GlassTone.ACCENT,
            contentPadding = PaddingValues(start = 20.dp, end = 14.dp),
        ) {
            FrameGlyph(
                glyph = Glyph.PhotoPlus,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "选择图片",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.weight(1f))
            val arrowTint = LocalContentColor.current
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(arrowTint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                FrameGlyph(
                    glyph = Glyph.ArrowRight,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            QuickAction(
                icon = Glyph.Layers,
                title = "批量加壳",
                subtitle = "最多 20 张",
                onClick = onBatch,
                modifier = Modifier.weight(1f),
            )
            QuickAction(
                icon = Glyph.Sparkle,
                title = "试用示例",
                subtitle = "使用内置示例图",
                onClick = onDemo,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun QuickAction(
    icon: Glyph,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(22.dp)

    Column(
        modifier = modifier
            .height(98.dp)
            .liquidGlass(
                shape = shape,
                tone = GlassTone.CLEAR,
                interactionSource = interaction,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(12.dp),
                        tone = GlassTone.CLEAR,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                FrameGlyph(
                    glyph = icon,
                    modifier = Modifier.size(20.dp),
                    tint = colorScheme.primary,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            FrameGlyph(
                glyph = Glyph.ChevronRight,
                modifier = Modifier.size(17.dp),
                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecentHeader() {
    Text(
        text = "最近作品",
        modifier = Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

@Composable
private fun EmptyRecent() {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(26.dp),
                tone = GlassTone.PANEL,
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .liquidGlass(
                    shape = CircleShape,
                    tone = GlassTone.CLEAR,
                ),
            contentAlignment = Alignment.Center,
        ) {
            FrameGlyph(
                glyph = Glyph.Image,
                modifier = Modifier.size(21.dp),
                tint = colorScheme.primary,
            )
        }
        Text(
            text = "导出的图片会显示在这里",
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ArtworkCard(
    artwork: Artwork,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val title = artwork.title.ifBlank { "未命名作品" }
    val dimensions = if (artwork.width > 0 && artwork.height > 0) {
        "${artwork.width} × ${artwork.height}"
    } else {
        "图片作品"
    }

    Column(
        modifier = modifier
            .liquidGlass(
                shape = RoundedCornerShape(22.dp),
                tone = GlassTone.CLEAR,
                interactionSource = interaction,
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            ArtworkThumbnail(
                artwork = artwork,
                title = title,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.12f),
            )
            ArtworkDeleteButton(
                title = title,
                onClick = onDelete,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 6.dp),
            )
        }
        Column(
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, end = 12.dp, bottom = 12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = dimensions,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ArtworkDeleteButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .size(44.dp)
            .semantics { contentDescription = "删除作品：$title" }
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .liquidGlass(
                    shape = CircleShape,
                    tone = GlassTone.CLEAR,
                    interactionSource = interaction,
                ),
            contentAlignment = Alignment.Center,
        ) {
            FrameGlyph(
                glyph = Glyph.Delete,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.88f),
            )
        }
    }
}

@Composable
private fun ArtworkThumbnail(
    artwork: Artwork,
    title: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFrameShotPalette.current
    val colorScheme = MaterialTheme.colorScheme
    val context = LocalContext.current.applicationContext
    val files = remember(context) { ImageFiles(context) }
    val cacheKey = "${artwork.uri}:${artwork.width}x${artwork.height}:$ThumbnailMaxPixels"
    var thumbnail by remember(cacheKey) { mutableStateOf(ThumbnailCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        if (thumbnail == null) {
            val decoded = files.decodeForDisplay(artwork.uri, ThumbnailMaxPixels)?.bitmap?.asImageBitmap()
            if (decoded != null) ThumbnailCache.put(cacheKey, decoded)
            thumbnail = decoded
        }
    }

    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                listOf(
                    palette.surfaceMuted.copy(alpha = 0.52f),
                    palette.iconWell.copy(alpha = 0.52f),
                ),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        val image = thumbnail
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = "$title 的预览",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            FrameGlyph(
                glyph = Glyph.Image,
                modifier = Modifier.size(30.dp),
                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                contentDescription = "图片预览暂不可用",
            )
        }
    }
}

@Composable
private fun SettingsHeader(onBack: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(
            onClick = onBack,
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "返回" },
            tone = GlassTone.CLEAR,
        ) {
            FrameGlyph(
                glyph = Glyph.Back,
                modifier = Modifier.size(22.dp),
                tint = colorScheme.onSurface,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = "设置",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onBackground,
        )
    }
}

@Composable
private fun ThemeSelector(
    settings: UserSettings,
    onChange: (UserSettings) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val modes = listOf(ThemeMode.SYSTEM, ThemeMode.LIGHT, ThemeMode.DARK)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                shape = RoundedCornerShape(24.dp),
                tone = GlassTone.PANEL,
            )
            .padding(5.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        modes.forEach { mode ->
            val selected = settings.theme == mode
            val interaction = remember(mode) { MutableInteractionSource() }
            val contentColor = if (selected) colorScheme.onSurface else colorScheme.onSurfaceVariant

            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(82.dp)
                    .liquidGlass(
                        shape = RoundedCornerShape(18.dp),
                        tone = if (selected) GlassTone.SELECTED else GlassTone.CLEAR,
                        interactionSource = interaction,
                    )
                    .selectable(
                        selected = selected,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.RadioButton,
                        onClick = {
                            if (!selected) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onChange(settings.copy(theme = mode))
                            }
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                FrameGlyph(
                    glyph = when (mode) {
                        ThemeMode.SYSTEM -> Glyph.System
                        ThemeMode.LIGHT -> Glyph.Sun
                        ThemeMode.DARK -> Glyph.Moon
                    },
                    modifier = Modifier.size(22.dp),
                    tint = contentColor,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1,
                )
            }
        }
    }
}

internal enum class Glyph {
    Settings,
    Back,
    ArrowRight,
    PhotoPlus,
    Layers,
    Sparkle,
    Image,
    Delete,
    Sun,
    Moon,
    System,
    Palette,
    Shield,
    ChevronRight,
    Notification,
    FloatingWindow,
}

@Composable
internal fun FrameGlyph(
    glyph: Glyph,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = null,
) {
    val semanticsModifier = if (contentDescription == null) {
        Modifier
    } else {
        Modifier.semantics { this.contentDescription = contentDescription }
    }

    Canvas(modifier = modifier.then(semanticsModifier)) {
        val unit = size.minDimension / 24f
        val strokeWidth = 1.85f * unit
        val roundStroke = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )

        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)

        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(
                color = tint,
                start = point(x1, y1),
                end = point(x2, y2),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }

        fun strokeCircle(cx: Float, cy: Float, radius: Float, width: Float = strokeWidth) {
            drawCircle(
                color = tint,
                radius = radius * unit,
                center = point(cx, cy),
                style = Stroke(width = width),
            )
        }

        fun fillCircle(cx: Float, cy: Float, radius: Float) {
            drawCircle(
                color = tint,
                radius = radius * unit,
                center = point(cx, cy),
            )
        }

        fun strokePath(path: Path, width: Float = strokeWidth) {
            drawPath(
                path = path,
                color = tint,
                style = Stroke(
                    width = width,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }

        when (glyph) {
            Glyph.Settings -> {
                line(4.5f, 7f, 19.5f, 7f)
                line(4.5f, 12f, 19.5f, 12f)
                line(4.5f, 17f, 19.5f, 17f)
                fillCircle(15.5f, 7f, 2.25f)
                fillCircle(8.5f, 12f, 2.25f)
                fillCircle(14f, 17f, 2.25f)
            }

            Glyph.Back -> {
                line(19f, 12f, 5f, 12f)
                val chevron = Path().apply {
                    move(11f, 6f, unit)
                    line(5f, 12f, unit)
                    line(11f, 18f, unit)
                }
                strokePath(chevron)
            }

            Glyph.ArrowRight -> {
                line(5f, 12f, 19f, 12f)
                val chevron = Path().apply {
                    move(13f, 6f, unit)
                    line(19f, 12f, unit)
                    line(13f, 18f, unit)
                }
                strokePath(chevron)
            }

            Glyph.PhotoPlus -> {
                drawRoundRect(
                    color = tint,
                    topLeft = point(3f, 5.5f),
                    size = Size(14.5f * unit, 14f * unit),
                    cornerRadius = CornerRadius(3f * unit, 3f * unit),
                    style = roundStroke,
                )
                fillCircle(13.3f, 9.5f, 1.05f)
                val landscape = Path().apply {
                    move(4.8f, 17.5f, unit)
                    line(8.1f, 14.3f, unit)
                    line(10.5f, 16.6f, unit)
                    line(12.5f, 14.8f, unit)
                    line(15.6f, 17.6f, unit)
                }
                strokePath(landscape, width = 1.55f * unit)
                line(19.8f, 3.4f, 19.8f, 8.6f)
                line(17.2f, 6f, 22.4f, 6f)
            }

            Glyph.Layers -> {
                val top = Path().apply {
                    move(12f, 3.5f, unit)
                    line(20.5f, 8.2f, unit)
                    line(12f, 12.9f, unit)
                    line(3.5f, 8.2f, unit)
                    close()
                }
                val middle = Path().apply {
                    move(3.5f, 12.1f, unit)
                    line(12f, 16.8f, unit)
                    line(20.5f, 12.1f, unit)
                }
                val bottom = Path().apply {
                    move(3.5f, 16.1f, unit)
                    line(12f, 20.8f, unit)
                    line(20.5f, 16.1f, unit)
                }
                strokePath(top)
                strokePath(middle)
                strokePath(bottom)
            }

            Glyph.Sparkle -> {
                val star = Path().apply {
                    move(12f, 3.2f, unit)
                    quad(13.2f, 10.8f, 20.8f, 12f, unit)
                    quad(13.2f, 13.2f, 12f, 20.8f, unit)
                    quad(10.8f, 13.2f, 3.2f, 12f, unit)
                    quad(10.8f, 10.8f, 12f, 3.2f, unit)
                    close()
                }
                drawPath(path = star, color = tint)
            }

            Glyph.Image -> {
                drawRoundRect(
                    color = tint,
                    topLeft = point(3.5f, 4.5f),
                    size = Size(17f * unit, 15f * unit),
                    cornerRadius = CornerRadius(3.2f * unit, 3.2f * unit),
                    style = roundStroke,
                )
                fillCircle(15.8f, 9f, 1.25f)
                val landscape = Path().apply {
                    move(5.4f, 16.9f, unit)
                    line(9.2f, 13.1f, unit)
                    line(12.1f, 15.8f, unit)
                    line(14.5f, 13.6f, unit)
                    line(18.5f, 17f, unit)
                }
                strokePath(landscape, width = 1.6f * unit)
            }

            Glyph.Delete -> {
                line(5f, 7f, 19f, 7f)
                val handle = Path().apply {
                    move(9f, 7f, unit)
                    line(9.5f, 4.6f, unit)
                    line(14.5f, 4.6f, unit)
                    line(15f, 7f, unit)
                }
                val bin = Path().apply {
                    move(6.5f, 7f, unit)
                    line(7.4f, 19.4f, unit)
                    line(16.6f, 19.4f, unit)
                    line(17.5f, 7f, unit)
                }
                strokePath(handle)
                strokePath(bin)
                line(10.2f, 10.4f, 10.8f, 16.4f)
                line(13.8f, 10.4f, 13.2f, 16.4f)
            }

            Glyph.Sun -> {
                strokeCircle(12f, 12f, 3.8f)
                line(12f, 2.8f, 12f, 5.2f)
                line(12f, 18.8f, 12f, 21.2f)
                line(2.8f, 12f, 5.2f, 12f)
                line(18.8f, 12f, 21.2f, 12f)
                line(5.5f, 5.5f, 7.2f, 7.2f)
                line(16.8f, 16.8f, 18.5f, 18.5f)
                line(18.5f, 5.5f, 16.8f, 7.2f)
                line(7.2f, 16.8f, 5.5f, 18.5f)
            }

            Glyph.Moon -> {
                val crescent = Path().apply {
                    move(18.6f, 15.1f, unit)
                    curve(17.1f, 15.7f, 15.4f, 15.5f, 14f, 14.5f, unit)
                    curve(11.9f, 13f, 11.3f, 10.3f, 12.3f, 8f, unit)
                    curve(12.9f, 6.6f, 14f, 5.5f, 15.4f, 4.8f, unit)
                    curve(12.7f, 4.1f, 9.8f, 4.9f, 7.8f, 6.9f, unit)
                    curve(5f, 9.9f, 5.2f, 14.6f, 8.3f, 17.3f, unit)
                    curve(11.1f, 19.7f, 15.4f, 19.3f, 18.6f, 15.1f, unit)
                    close()
                }
                strokePath(crescent)
            }

            Glyph.System -> {
                strokeCircle(12f, 12f, 8.3f)
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = point(3.7f, 3.7f),
                    size = Size(16.6f * unit, 16.6f * unit),
                )
            }

            Glyph.Palette -> {
                strokeCircle(12f, 12f, 8.3f)
                fillCircle(8.4f, 8.5f, 1.35f)
                fillCircle(13.4f, 7.6f, 1.35f)
                fillCircle(16.3f, 11.4f, 1.35f)
                fillCircle(8.8f, 14.8f, 1.35f)
                val thumbGap = Path().apply {
                    move(14.1f, 16.2f, unit)
                    curve(15.4f, 17.3f, 17.1f, 17.3f, 18.2f, 16.2f, unit)
                }
                strokePath(thumbGap, width = 1.5f * unit)
            }

            Glyph.Shield -> {
                val shield = Path().apply {
                    move(12f, 3.2f, unit)
                    line(19f, 6.2f, unit)
                    line(19f, 11.8f, unit)
                    curve(19f, 16.4f, 16f, 19.5f, 12f, 20.8f, unit)
                    curve(8f, 19.5f, 5f, 16.4f, 5f, 11.8f, unit)
                    line(5f, 6.2f, unit)
                    close()
                }
                val check = Path().apply {
                    move(9f, 12.2f, unit)
                    line(11.2f, 14.4f, unit)
                    line(15.3f, 10.1f, unit)
                }
                strokePath(shield)
                strokePath(check, width = 1.7f * unit)
            }

            Glyph.ChevronRight -> {
                val chevron = Path().apply {
                    move(9f, 6f, unit)
                    line(15f, 12f, unit)
                    line(9f, 18f, unit)
                }
                strokePath(chevron)
            }

            Glyph.Notification -> {
                val bell = Path().apply {
                    move(6.1f, 16.8f, unit)
                    line(7.5f, 15.3f, unit)
                    line(7.5f, 10.8f, unit)
                    curve(7.5f, 8.1f, 9.3f, 6.2f, 12f, 6.2f, unit)
                    curve(14.7f, 6.2f, 16.5f, 8.1f, 16.5f, 10.8f, unit)
                    line(16.5f, 15.3f, unit)
                    line(17.9f, 16.8f, unit)
                    close()
                }
                strokePath(bell)
                line(12f, 3.6f, 12f, 5.1f)
                val clapper = Path().apply {
                    move(10.2f, 19.1f, unit)
                    curve(10.8f, 20.4f, 13.2f, 20.4f, 13.8f, 19.1f, unit)
                }
                strokePath(clapper, width = 1.6f * unit)
            }

            Glyph.FloatingWindow -> {
                drawRoundRect(
                    color = tint,
                    topLeft = point(3f, 4.5f),
                    size = Size(18f * unit, 15f * unit),
                    cornerRadius = CornerRadius(3.2f * unit, 3.2f * unit),
                    style = roundStroke,
                )
                drawRoundRect(
                    color = tint,
                    topLeft = point(11.6f, 11.4f),
                    size = Size(6.4f * unit, 4.9f * unit),
                    cornerRadius = CornerRadius(1.4f * unit, 1.4f * unit),
                    style = Stroke(
                        width = 1.5f * unit,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
}

private fun Path.move(x: Float, y: Float, unit: Float) {
    moveTo(x * unit, y * unit)
}

private fun Path.line(x: Float, y: Float, unit: Float) {
    lineTo(x * unit, y * unit)
}

private fun Path.curve(
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    x3: Float,
    y3: Float,
    unit: Float,
) {
    cubicTo(x1 * unit, y1 * unit, x2 * unit, y2 * unit, x3 * unit, y3 * unit)
}

private fun Path.quad(
    controlX: Float,
    controlY: Float,
    endX: Float,
    endY: Float,
    unit: Float,
) {
    quadraticTo(controlX * unit, controlY * unit, endX * unit, endY * unit)
}
