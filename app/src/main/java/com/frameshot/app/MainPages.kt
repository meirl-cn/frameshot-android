package com.frameshot.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal enum class MainPage(val label: String) {
    HOME("首页"), ABOUT("关于")
}

internal val mainNavigationClearance = mainGlassNavigationHeight + floatingNavigationGap + 10.dp

@Composable
internal fun MainPages(
    selected: MainPage,
    onSelect: (MainPage) -> Unit,
    liveGlass: Boolean = true,
    content: @Composable (MainPage, PaddingValues, LazyListState) -> Unit
) {
    val backdrop = if (liveGlass && liveGlassSupported) rememberGraphicsLayer() else null
    var backdropOrigin by remember { mutableStateOf(Offset.Zero) }
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val homeListState = rememberLazyListState()
    val aboutListState = rememberLazyListState()
    val activeListState = if (selected == MainPage.HOME) homeListState else aboutListState
    var navTucked by remember { mutableStateOf(false) }
    val hideThresholdPx = with(density) { 42.dp.toPx() }
    val showThresholdPx = with(density) { 14.dp.toPx() }

    LaunchedEffect(selected, activeListState) {
        navTucked = false
        var lastPosition = activeListState.firstVisibleItemIndex * 100_000 +
            activeListState.firstVisibleItemScrollOffset
        var downDistance = 0f
        var upDistance = 0f
        snapshotFlow {
            Triple(
                activeListState.firstVisibleItemIndex,
                activeListState.firstVisibleItemScrollOffset,
                activeListState.isScrollInProgress,
            )
        }.collectLatest { (index, offset, scrolling) ->
            val position = index * 100_000 + offset
            val delta = position - lastPosition
            lastPosition = position
            if (!scrolling) {
                downDistance = 0f
                upDistance = 0f
                delay(260)
                navTucked = false
            } else {
                when {
                    delta > 0 -> {
                        downDistance += delta.toFloat()
                        upDistance = 0f
                    }
                    delta < 0 -> {
                        upDistance -= delta.toFloat()
                        downDistance = 0f
                    }
                }
                if (upDistance >= showThresholdPx) {
                    navTucked = false
                } else if (downDistance >= hideThresholdPx && index > 0) {
                    navTucked = true
                }
            }
        }
    }
    val navTuck by animateFloatAsState(
        targetValue = if (navTucked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 430f),
        label = "Main navigation tuck",
    )
    val insets = WindowInsets.safeDrawing.union(
        WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom)
    )
    val edgePadding = insets.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val contentPadding = PaddingValues(
        start = 20.dp + edgePadding.calculateStartPadding(direction),
        top = 10.dp + edgePadding.calculateTopPadding(),
        end = 20.dp + edgePadding.calculateEndPadding(direction),
        bottom = mainNavigationClearance + edgePadding.calculateBottomPadding()
    )

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .onGloballyPositioned { backdropOrigin = it.positionInRoot() }
                .captureGlassBackdrop(backdrop)
        ) {
            GlassBackdrop(Modifier.matchParentSize())
            AnimatedContent(
                targetState = selected,
                modifier = Modifier.fillMaxSize().clipToBounds(),
                transitionSpec = {
                    val forward = targetState.ordinal > initialState.ordinal
                    val enter = fadeIn(tween(durationMillis = 170, delayMillis = 20)) +
                        slideInHorizontally(
                            animationSpec = tween(
                                durationMillis = 220,
                                easing = FastOutSlowInEasing,
                            ),
                        ) { width -> if (forward) width / 22 else -width / 22 }
                    val exit = fadeOut(tween(durationMillis = 110)) +
                        slideOutHorizontally(
                            animationSpec = tween(
                                durationMillis = 160,
                                easing = FastOutSlowInEasing,
                            ),
                        ) { width -> if (forward) -width / 32 else width / 32 }
                    enter togetherWith exit
                },
                label = "mainPage"
            ) { page ->
                content(
                    page,
                    contentPadding,
                    if (page == MainPage.HOME) homeListState else aboutListState,
                )
            }
        }
        GlassNavigation(
            sceneLayer = backdrop,
            sceneOrigin = backdropOrigin,
            items = MainPage.entries,
            selected = selected,
            onSelect = { page ->
                val pageState = if (page == MainPage.HOME) homeListState else aboutListState
                if (page != selected) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    navTucked = false
                    onSelect(page)
                } else if (pageState.firstVisibleItemIndex > 0 ||
                    pageState.firstVisibleItemScrollOffset > 0
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scope.launch { pageState.animateScrollToItem(0) }
                }
            },
            label = MainPage::label,
            icon = { page, color, size -> MainPageIcon(page, color, size) },
            modifier = Modifier.align(Alignment.BottomCenter)
                .graphicsLayer {
                    translationY = navTuck * (mainGlassNavigationHeight + floatingNavigationGap + 16.dp).toPx()
                    alpha = 1f - navTuck * 0.18f
                }
                .windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(start = 16.dp, end = 16.dp, bottom = floatingNavigationGap)
                .widthIn(max = 246.dp)
                .fillMaxWidth(),
            horizontalItems = true
        )
    }
}

@Composable
private fun MainPageIcon(page: MainPage, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
            when (page) {
                MainPage.HOME -> {
                    val house = Path().apply {
                        moveTo(3.2f, 11f)
                        lineTo(10.6f, 4.6f)
                        quadraticTo(12f, 3.4f, 13.4f, 4.6f)
                        lineTo(20.8f, 11f)
                        moveTo(5.5f, 9.2f)
                        lineTo(5.5f, 18.9f)
                        quadraticTo(5.5f, 20.2f, 7f, 20.2f)
                        lineTo(9.8f, 20.2f)
                        lineTo(9.8f, 15.6f)
                        quadraticTo(9.8f, 14.4f, 11f, 14.4f)
                        lineTo(13f, 14.4f)
                        quadraticTo(14.2f, 14.4f, 14.2f, 15.6f)
                        lineTo(14.2f, 20.2f)
                        lineTo(17f, 20.2f)
                        quadraticTo(18.5f, 20.2f, 18.5f, 18.9f)
                        lineTo(18.5f, 9.2f)
                    }
                    drawPath(house, color, style = stroke)
                }
                MainPage.ABOUT -> {
                    drawCircle(color, 8.3f, Offset(12f, 12f), style = stroke)
                    drawCircle(color, 1f, Offset(12f, 8.7f))
                    drawLine(color, Offset(12f, 11.8f), Offset(12f, 16.1f), 1.8f, StrokeCap.Round)
                }
            }
        }
    }
}
