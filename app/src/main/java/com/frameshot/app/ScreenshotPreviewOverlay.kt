package com.frameshot.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS
import android.view.accessibility.AccessibilityManager.FLAG_CONTENT_ICONS
import android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class AutomaticSaveResult(
    val artwork: Artwork,
    val originalCleanup: SourceCleanupResult,
)

internal data class AutomaticScreenshot(
    val source: Uri,
    val edit: EditorState,
    val artwork: Artwork?,
    val sourceKey: String,
    val mode: AutoScreenshotMode,
    val editSource: Uri = source,
    val sourceCleanup: SourceCleanupResult = SourceCleanupResult.NOT_ATTEMPTED,
)

internal data class ScreenshotPreviewRequest(val screenshot: AutomaticScreenshot, val edit: Boolean)

internal object ScreenshotPreviewNavigation {
    private val pending = MutableStateFlow<ScreenshotPreviewRequest?>(null)
    val request = pending.asStateFlow()

    fun consume(request: ScreenshotPreviewRequest): Boolean = pending.compareAndSet(request, null)

    fun offer(screenshot: AutomaticScreenshot, edit: Boolean) {
        pending.value = ScreenshotPreviewRequest(screenshot, edit)
    }

    fun open(context: Context, screenshot: AutomaticScreenshot, edit: Boolean) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        ))
        offer(screenshot, edit)
    }
}

internal fun Context.canShowScreenshotPreview(): Boolean = Settings.canDrawOverlays(this) &&
    getSystemService(PowerManager::class.java).isInteractive &&
    !getSystemService(KeyguardManager::class.java).isKeyguardLocked

internal class ScreenshotPreviewOverlay(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSave: suspend (AutomaticScreenshot) -> AutomaticSaveResult,
    private val onDeleteOutput: suspend (AutomaticScreenshot) -> Unit,
    private val onDiscardDraft: suspend (AutomaticScreenshot) -> Unit = {},
    private val onDeferDraft: suspend (AutomaticScreenshot) -> Unit = {},
    private val onHandoffDraft: (AutomaticScreenshot) -> Unit = {},
    private val onDismissed: (rescan: Boolean) -> Unit = {},
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val store by lazy { ProjectStore(context.applicationContext ?: context) }
    private val timeout = Runnable {
        if (card == null) return@Runnable
        val callback = handleTimeout
        if (callback != null) callback() else dismiss()
    }
    private var card: View? = null
    private var updateCardControls: ((Boolean) -> Unit)? = null
    private var handleTimeout: (() -> Unit)? = null
    private var closing = false
    private var persistentPreview = false
    private var draftPending = false
    private var cardMotion: PreviewOverlayWindowMotion? = null
    private var screenBackdrop: Bitmap? = null
    private var backdropCrop: Bitmap? = null
    private var backdropKey: String? = null

    val isShowing: Boolean
        get() = card != null && !closing

    suspend fun show(
        screenshot: AutomaticScreenshot,
        thumbnail: Bitmap?,
        glassSettings: PreviewGlassSettings,
        backdropBitmap: Bitmap? = null,
    ): Boolean {
        if (!context.canShowScreenshotPreview()) {
            if (backdropBitmap != null && !backdropBitmap.isRecycled) backdropBitmap.recycle()
            return false
        }
        val userSettings = try {
            withContext(Dispatchers.IO) { store.settings.first() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Could not read preview theme settings", failure)
            null
        }
        val glass = (userSettings?.previewGlass ?: glassSettings).normalized()
        val palette = PreviewPalette.forAppearance(context, glass.appearance)

        dismiss(animated = false, rescan = false)
        screenBackdrop = backdropBitmap
        persistentPreview = screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST
        draftPending = persistentPreview
        val previewFirst = persistentPreview
        val density = context.resources.displayMetrics.density
        lateinit var chrome: PreviewOverlayChrome
        var closeRequested = false
        var onCloseFailed: (() -> Unit)? = null

        fun setControlsEnabled(enabled: Boolean) {
            chrome.setControlsEnabled(enabled)
            cardMotion?.setEnabled(enabled && !closeRequested)
        }

        fun updateHeader(
            titleText: String,
            subtitleText: String? = null,
            subtitleColor: Int = palette.textSecondary,
            titleColor: Int = palette.textPrimary,
            animate: Boolean = true,
        ) {
            chrome.updateHeader(
                titleText = titleText,
                subtitleText = subtitleText,
                subtitleColor = subtitleColor,
                titleColor = titleColor,
                animate = animate,
            )
        }

        fun requestClose() {
            if (card !== chrome.root || closing || closeRequested) return
            closeRequested = true
            handler.removeCallbacks(timeout)
            updateCardControls?.invoke(false)
            if (previewFirst && draftPending) {
                // Closing only hides the floating preview. The draft remains pending until
                // the user explicitly discards it or confirms save in the editor.
                scope.launch(Dispatchers.Main.immediate) {
                    val deferred = try {
                        onDeferDraft(screenshot)
                        true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w(TAG, "Could not defer screenshot draft", failure)
                        false
                    }
                    if (card !== chrome.root || closing) return@launch
                    if (deferred) {
                        draftPending = false
                        dismiss()
                    } else {
                        val restore = onCloseFailed
                        if (restore != null) {
                            restore()
                        } else {
                            closeRequested = false
                            updateCardControls?.invoke(true)
                        }
                    }
                }
            } else {
                dismiss()
            }
        }

        val initialTitle = if (previewFirst) "加壳预览 · 待保存" else "已加壳并保存"
        val initialSubtitle = if (previewFirst) {
            "待保存 · 尚未写入相册"
        } else {
            screenshot.sourceCleanup.previewSubtitle()
        }
        val initialSubtitleColor = if (previewFirst) {
            palette.warningText
        } else {
            screenshot.sourceCleanup.previewSubtitleColor(palette)
        }

        fun open(edit: Boolean) {
            if (card !== chrome.root || closing || closeRequested) return
            try {
                ScreenshotPreviewNavigation.open(context, screenshot, edit)
                if (previewFirst && draftPending) {
                    // The editor now owns this draft; remove it from the floating-preview queue.
                    onHandoffDraft(screenshot)
                }
                draftPending = false
                // Do not immediately surface older drafts on top of the editor.
                dismiss(rescan = false)
            } catch (failure: RuntimeException) {
                Log.w(TAG, "Could not open screenshot", failure)
                updateHeader(
                    "无法打开，请重试",
                    "当前预览仍可继续操作",
                    palette.errorText,
                    palette.errorText,
                )
                moveTimeout()
            }
        }

        var saving = false
        var deleting = false
        updateCardControls = { enabled -> setControlsEnabled(enabled) }
        onCloseFailed = {
            if (card === chrome.root && !closing) {
                closeRequested = false
                updateHeader(
                    "无法收起预览",
                    "待保存截图仍保留",
                    palette.errorText,
                    palette.errorText,
                )
                setControlsEnabled(true)
                chrome.title.announceForAccessibility("无法收起预览，待保存截图仍保留")
                moveTimeout(10_000)
            }
        }
        handleTimeout = {
            if (card === chrome.root && !closing) {
                if (previewFirst && draftPending) requestClose() else dismiss()
            }
        }

        fun resetHeader() {
            updateHeader(initialTitle, initialSubtitle, initialSubtitleColor)
        }

        fun confirmDelete() {
            if (card !== chrome.root || closing || closeRequested || deleting || saving) return
            deleting = true
            draftPending = false
            val keepsOriginal = previewFirst ||
                screenshot.sourceCleanup != SourceCleanupResult.DELETED
            updateHeader(
                if (previewFirst) "正在丢弃预览…" else "正在删除…",
                if (keepsOriginal) "系统原截图会保留" else "仅移除加壳成品",
            )
            setControlsEnabled(false)
            chrome.title.announceForAccessibility(
                if (keepsOriginal) "正在处理，系统原截图会保留" else "正在移除加壳成品",
            )
            handler.removeCallbacks(timeout)
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    if (previewFirst) onDiscardDraft(screenshot) else onDeleteOutput(screenshot)
                    if (card === chrome.root) dismiss()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Could not remove screenshot preview", failure)
                    if (card === chrome.root && !closing) {
                        draftPending = previewFirst
                        setControlsEnabled(true)
                        updateHeader(
                            if (previewFirst) "丢弃失败，请重试" else "删除失败，请重试",
                            if (keepsOriginal) "系统原截图未受影响" else "加壳成品未能移除",
                            palette.errorText,
                            palette.errorText,
                        )
                        chrome.title.announceForAccessibility(
                            if (keepsOriginal) {
                                "操作失败，请重试，系统原截图未受影响"
                            } else {
                                "操作失败，请重试，加壳成品未能移除"
                            },
                        )
                        moveTimeout(10_000)
                    }
                } finally {
                    deleting = false
                }
            }
        }

        fun saveDraft() {
            if (card !== chrome.root || closing || closeRequested || saving || deleting) return
            saving = true
            draftPending = false
            updateHeader("正在保存…", "加壳成品将写入相册")
            setControlsEnabled(false)
            chrome.title.announceForAccessibility("正在保存加壳成品")
            handler.removeCallbacks(timeout)
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    val result = onSave(screenshot)
                    if (card === chrome.root && !closing) {
                        updateHeader(
                            "已保存到相册",
                            result.originalCleanup.previewSubtitle(),
                            result.originalCleanup.previewSubtitleColor(palette),
                        )
                        chrome.title.announceForAccessibility("已保存到相册")
                        handler.postDelayed({
                            if (card === chrome.root && !closing) dismiss()
                        }, SAVE_SUCCESS_DURATION_MS)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Could not save screenshot draft", failure)
                    if (card === chrome.root && !closing) {
                        draftPending = previewFirst
                        setControlsEnabled(true)
                        updateHeader(
                            "保存失败，请重试",
                            "系统原截图未受影响",
                            palette.errorText,
                            palette.errorText,
                        )
                        chrome.title.announceForAccessibility("保存失败，请重试，系统原截图已保留")
                        moveTimeout(10_000)
                    }
                } finally {
                    saving = false
                }
            }
        }

        val deleteTitle = if (previewFirst) "丢弃加壳预览？" else "删除加壳成品？"
        val deleteHint = when {
            previewFirst -> "尚未保存 · 原截图保留"
            screenshot.sourceCleanup == SourceCleanupResult.DELETED ->
                "仅移除成品与编辑缓存"
            else -> "系统原截图会保留"
        }

        chrome = PreviewOverlayChrome(
            context = context,
            previewFirst = previewFirst,
            thumbnail = thumbnail,
            glass = glass,
            palette = palette,
            initialTitle = initialTitle,
            initialSubtitle = initialSubtitle,
            initialSubtitleColor = initialSubtitleColor,
            callbacks = object : PreviewOverlayChrome.Callbacks {
                override fun onClose() = requestClose()

                override fun onSave() = saveDraft()

                override fun onEdit() = open(edit = true)

                override fun onView() = open(edit = false)

                override fun onDelete() {
                    if (!closeRequested && !deleting && !saving) {
                        updateHeader(deleteTitle, deleteHint, palette.warningText)
                        chrome.showDeleteConfirmation(animate = true)
                        chrome.title.announceForAccessibility("$deleteTitle $deleteHint")
                        moveTimeout(10_000)
                    }
                }

                override fun onCancelDelete() {
                    if (!closeRequested && !deleting && !saving) {
                        resetHeader()
                        chrome.showPrimaryActions(animate = true)
                        moveTimeout()
                    }
                }

                override fun onConfirmDelete() = confirmDelete()
            },
        )
        chrome.panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePanelBackdrop(chrome.panel, chrome.backdropLayer, backdropBitmap, glass)
        }

        val params = WindowManager.LayoutParams(
            dp(CARD_WIDTH_DP + SHADOW_ROOM_DP * 2),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            @Suppress("RtlHardcoded")
            gravity = Gravity.TOP or Gravity.LEFT
            x = 0
            y = 0
            setTitle("FrameShot Screenshot Preview")
        }
        fun refreshBackdrop() {
            chrome.panel.post {
                if (card === chrome.root) {
                    updatePanelBackdrop(chrome.panel, chrome.backdropLayer, backdropBitmap, glass)
                }
            }
        }
        val motion = PreviewOverlayWindowMotion(
            context = context,
            windows = windows,
            root = chrome.root,
            params = params,
            shadowRoomPx = dp(SHADOW_ROOM_DP),
            edgeMarginPx = dp(EDGE_MARGIN_DP),
            onDragStart = {
                handler.removeCallbacks(timeout)
                chrome.root.animate().cancel()
                chrome.root.alpha = 1f
                chrome.root.translationY = 0f
            },
            onDragEnd = {
                refreshBackdrop()
                if (card === chrome.root && !closing && !closeRequested) moveTimeout()
            },
            onDragCancel = {
                refreshBackdrop()
                if (card === chrome.root && !closing && !closeRequested) moveTimeout()
            },
            onPositionSettled = { refreshBackdrop() },
        )
        cardMotion = motion
        motion.attach(chrome.dragHandle)
        chrome.prepareEntryAnimation()
        var attached = false
        try {
            windows.addView(chrome.root, params)
            attached = true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Screenshot preview window unavailable", failure)
        }
        if (!attached) {
            chrome.cancelEntryAnimation()
            motion.detach()
            cardMotion = null
            updateCardControls = null
            handleTimeout = null
            persistentPreview = false
            draftPending = false
            clearBackdropBitmaps()
            return false
        }
        card = chrome.root
        fun revealOverlay(attempt: Int = 0) {
            if (card !== chrome.root || closing) return
            if (
                (chrome.root.width <= 0 || chrome.root.height <= 0) &&
                attempt < REVEAL_LAYOUT_RETRIES
            ) {
                chrome.root.postDelayed(
                    { revealOverlay(attempt + 1) },
                    REVEAL_LAYOUT_RETRY_MS,
                )
                return
            }
            motion.settleIntoBounds()
            updatePanelBackdrop(chrome.panel, chrome.backdropLayer, backdropBitmap, glass)
            chrome.playEntryAnimation()
        }
        chrome.root.post { revealOverlay() }
        moveTimeout()
        return true
    }

    private fun updatePanelBackdrop(
        panel: View,
        backdropLayer: LayerDrawable,
        source: Bitmap?,
        settings: PreviewGlassSettings,
    ) {
        if (source == null || source.isRecycled) return
        val width = panel.width
        val height = panel.height
        if (width <= 0 || height <= 0) return
        val location = IntArray(2)
        panel.getLocationOnScreen(location)
        val screenWidth: Int
        val screenHeight: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windows.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
        } else {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windows.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
        }
        if (screenWidth <= 0 || screenHeight <= 0) return

        val frost = settings.frostStrength.coerceIn(0f, 1f)
        val refraction = settings.refractionStrength.coerceIn(0f, 1f)
        val key = "${location[0]},${location[1]},$width,$height,${source.width},${source.height}," +
            "${(frost * 100f).roundToInt()},${(refraction * 100f).roundToInt()}"
        if (key == backdropKey && backdropCrop?.isRecycled == false) return

        val scaleX = source.width.toFloat() / screenWidth
        val scaleY = source.height.toFloat() / screenHeight
        // Pull a sliver of surrounding pixels into the panel so the curved rim carries the
        // colours behind it like a real lens instead of flattening to a single pale sheet.
        val overscan = dpf(6f + 12f * refraction)
        val sourceLeft = ((location[0] - overscan) * scaleX).roundToInt()
            .coerceIn(0, source.width - 1)
        val sourceTop = ((location[1] - overscan) * scaleY).roundToInt()
            .coerceIn(0, source.height - 1)
        val sourceRight = ((location[0] + width + overscan) * scaleX).roundToInt()
            .coerceIn(sourceLeft + 1, source.width)
        val sourceBottom = ((location[1] + height + overscan) * scaleY).roundToInt()
            .coerceIn(sourceTop + 1, source.height)
        if (sourceRight - sourceLeft < 2 || sourceBottom - sourceTop < 2) return

        val softened = runCatching {
            createBlurredBackdrop(
                source = source,
                sourceLeft = sourceLeft,
                sourceTop = sourceTop,
                sourceRight = sourceRight,
                sourceBottom = sourceBottom,
                width = width,
                height = height,
                frost = frost,
            )
        }.getOrNull() ?: return

        val previous = backdropCrop
        backdropCrop = softened
        backdropLayer.setDrawable(
            0,
            BitmapDrawable(context.resources, softened).apply {
                gravity = Gravity.FILL
                setFilterBitmap(true)
                colorFilter = ColorMatrixColorFilter(backdropColorMatrix())
            },
        )
        panel.invalidate()
        if (previous != null && previous !== softened && !previous.isRecycled) previous.recycle()
        backdropKey = key
    }

    private fun createBlurredBackdrop(
        source: Bitmap,
        sourceLeft: Int,
        sourceTop: Int,
        sourceRight: Int,
        sourceBottom: Int,
        width: Int,
        height: Int,
        frost: Float,
    ): Bitmap {
        // Keep enough pixels for the blur to average real content. The previous
        // thumbnail-sized sampling made text expand into visible mosaic tiles when it was
        // stretched back to the panel size.
        val edgeLimit = 480f
        val scale = minOf(1f, edgeLimit / maxOf(width, height).toFloat())
        val softWidth = (width * scale).roundToInt().coerceIn(1, width)
        val softHeight = (height * scale).roundToInt().coerceIn(1, height)
        val softened = Bitmap.createBitmap(softWidth, softHeight, Bitmap.Config.ARGB_8888)
        val copyPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        Canvas(softened).drawBitmap(
            source,
            Rect(sourceLeft, sourceTop, sourceRight, sourceBottom),
            RectF(0f, 0f, softWidth.toFloat(), softHeight.toFloat()),
            copyPaint,
        )
        if (softWidth <= 2 || softHeight <= 2) return softened

        val safeFrost = if (frost.isFinite()) frost.coerceIn(0f, 1f) else 0f
        val pixels = IntArray(softWidth * softHeight)
        softened.getPixels(pixels, 0, softWidth, 0, 0, softWidth, softHeight)
        val scratch = IntArray(pixels.size)
        val radius = maxOf(
            1,
            ((0.08f + 0.92f * safeFrost) * minOf(softWidth, softHeight) * 0.06f).roundToInt(),
        )

        // Three separable passes closely approximate a Gaussian blur without smearing a
        // downsampled thumbnail across the glass.
        repeat(3) {
            boxBlurHorizontal(pixels, scratch, softWidth, softHeight, radius)
            boxBlurVertical(scratch, pixels, softWidth, softHeight, radius)
        }
        softened.setPixels(pixels, 0, softWidth, 0, 0, softWidth, softHeight)
        return softened
    }

    private fun boxBlurHorizontal(
        source: IntArray,
        destination: IntArray,
        width: Int,
        height: Int,
        radius: Int,
    ) {
        val window = radius * 2 + 1
        val maxX = width - 1
        for (y in 0 until height) {
            val row = y * width
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (offset in -radius..radius) {
                val color = source[row + offset.coerceIn(0, maxX)]
                sumA += (color ushr 24) and 0xFF
                sumR += (color ushr 16) and 0xFF
                sumG += (color ushr 8) and 0xFF
                sumB += color and 0xFF
            }
            for (x in 0 until width) {
                destination[row + x] = ((sumA / window) shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)
                val outX = if (x >= radius) x - radius else 0
                val inX = if (x + radius + 1 < width) x + radius + 1 else maxX
                val outgoing = source[row + outX]
                val incoming = source[row + inX]
                sumA += ((incoming ushr 24) and 0xFF) - ((outgoing ushr 24) and 0xFF)
                sumR += ((incoming ushr 16) and 0xFF) - ((outgoing ushr 16) and 0xFF)
                sumG += ((incoming ushr 8) and 0xFF) - ((outgoing ushr 8) and 0xFF)
                sumB += (incoming and 0xFF) - (outgoing and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(
        source: IntArray,
        destination: IntArray,
        width: Int,
        height: Int,
        radius: Int,
    ) {
        val window = radius * 2 + 1
        val maxY = height - 1
        for (x in 0 until width) {
            var sumA = 0
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (offset in -radius..radius) {
                val color = source[offset.coerceIn(0, maxY) * width + x]
                sumA += (color ushr 24) and 0xFF
                sumR += (color ushr 16) and 0xFF
                sumG += (color ushr 8) and 0xFF
                sumB += color and 0xFF
            }
            for (y in 0 until height) {
                val index = y * width + x
                destination[index] = ((sumA / window) shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)
                val outY = if (y >= radius) y - radius else 0
                val inY = if (y + radius + 1 < height) y + radius + 1 else maxY
                val outgoing = source[outY * width + x]
                val incoming = source[inY * width + x]
                sumA += ((incoming ushr 24) and 0xFF) - ((outgoing ushr 24) and 0xFF)
                sumR += ((incoming ushr 16) and 0xFF) - ((outgoing ushr 16) and 0xFF)
                sumG += ((incoming ushr 8) and 0xFF) - ((outgoing ushr 8) and 0xFF)
                sumB += (incoming and 0xFF) - (outgoing and 0xFF)
            }
        }
    }

    private fun clearBackdropBitmaps() {
        backdropKey = null
        backdropCrop?.takeIf { !it.isRecycled }?.recycle()
        backdropCrop = null
        screenBackdrop?.takeIf { !it.isRecycled }?.recycle()
        screenBackdrop = null
    }

    fun dismiss(
        animated: Boolean = true,
        rescan: Boolean = true,
    ) {
        handler.removeCallbacks(timeout)
        val root = card ?: return
        cardMotion?.setEnabled(false)
        root.animate().cancel()
        if (!animated) {
            remove(root, rescan)
        } else if (!closing) {
            closing = true
            if (!animationsEnabled()) {
                remove(root, rescan)
                return
            }
            root.animate()
                .alpha(0f)
                .translationY(dp(4).toFloat())
                .setDuration(EXIT_DURATION_MS)
                .setInterpolator(AccelerateInterpolator(1.15f))
                .withEndAction { remove(root, rescan) }
                .start()
        }
    }

    private fun remove(root: View, rescan: Boolean) {
        if (card !== root) return
        card = null
        updateCardControls = null
        handleTimeout = null
        closing = false
        persistentPreview = false
        draftPending = false
        cardMotion?.detach()
        cardMotion = null
        runCatching { windows.removeViewImmediate(root) }
        clearBackdropBitmaps()
        runCatching { onDismissed(rescan) }
    }

    private fun moveTimeout(millis: Int = 0) {
        handler.removeCallbacks(timeout)
        val delayMillis = when {
            millis > 0 -> millis
            persistentPreview -> DRAFT_TIMEOUT_MS
            else -> PREVIEW_TIMEOUT_MS
        }
        val flags = FLAG_CONTENT_ICONS or FLAG_CONTENT_TEXT or FLAG_CONTENT_CONTROLS
        handler.postDelayed(timeout, accessibility.getRecommendedTimeoutMillis(delayMillis, flags).toLong())
    }

    // ViewPropertyAnimator applies Settings.Global.ANIMATOR_DURATION_SCALE to these
    // durations. Checking areAnimatorsEnabled lets transitions settle immediately when off.
    private fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
    private fun dpf(value: Float): Float = value * context.resources.displayMetrics.density

    private companion object {
        const val TAG = "FrameShotPreview"
        const val CARD_WIDTH_DP = 208
        const val SHADOW_ROOM_DP = 8
        const val EDGE_MARGIN_DP = 12
        const val REVEAL_LAYOUT_RETRIES = 8
        const val REVEAL_LAYOUT_RETRY_MS = 16L
        const val EXIT_DURATION_MS = 130L
        const val SAVE_SUCCESS_DURATION_MS = 950L
        const val PREVIEW_TIMEOUT_MS = 7_000
        const val DRAFT_TIMEOUT_MS = 60_000
    }
}

private fun SourceCleanupResult.previewSubtitle(): String = when (this) {
    SourceCleanupResult.DELETED -> "原截图已清理"
    SourceCleanupResult.RETAINED_NO_PERMISSION -> "原截图保留 · 缺少文件权限"
    SourceCleanupResult.RETAINED_FAILED -> "原截图清理失败，已保留"
    SourceCleanupResult.NOT_ATTEMPTED -> "原截图已保留"
}

private fun SourceCleanupResult.previewSubtitleColor(palette: PreviewPalette): Int = when (this) {
    SourceCleanupResult.DELETED -> palette.successText
    SourceCleanupResult.RETAINED_NO_PERMISSION,
    SourceCleanupResult.RETAINED_FAILED -> palette.warningText
    SourceCleanupResult.NOT_ATTEMPTED -> palette.textSecondary
}

internal data class PreviewPalette(
    val isDark: Boolean,
    val glassTint: Int,
    val dockTint: Int,
    val panelOutline: Int,
    val edgeShade: Int,
    val shadow: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val successText: Int,
    val warningText: Int,
    val errorText: Int,
    val ripple: Int,
    val destructiveRipple: Int,
) {
    companion object {
        fun forAppearance(
            context: Context,
            appearance: PreviewGlassAppearance,
        ): PreviewPalette {
            val dark = appearance == PreviewGlassAppearance.DARK
            val scheme = frameShotColorScheme(context, dark, dynamicColor = false)
            val glassTint = lerp(
                scheme.surfaceContainerHigh,
                scheme.primaryContainer,
                if (dark) 0.24f else 0.18f,
            ).toArgb()
            val rim = lerp(
                ComposeColor.White,
                scheme.primaryContainer,
                if (dark) 0.14f else 0.10f,
            ).toArgb()
            val dockTint = lerp(
                scheme.surfaceContainerLow,
                scheme.primaryContainer,
                0.06f,
            ).toArgb()
            val edgeShade = if (dark) {
                scheme.surfaceContainerLowest.toArgb()
            } else {
                lerp(scheme.outline, scheme.primary, 0.22f).toArgb()
            }
            val shadow = if (dark) {
                withAlpha(Color.BLACK, 194)
            } else {
                withAlpha(lerp(scheme.onSurface, scheme.primary, 0.35f).toArgb(), 52)
            }
            return PreviewPalette(
                isDark = dark,
                glassTint = glassTint,
                dockTint = dockTint,
                panelOutline = rim,
                edgeShade = edgeShade,
                shadow = shadow,
                textPrimary = scheme.onSurface.toArgb(),
                textSecondary = scheme.onSurfaceVariant.toArgb(),
                successText = if (dark) 0xFF7DDDB8.toInt() else 0xFF137A58.toInt(),
                warningText = if (dark) 0xFFF4C66A.toInt() else 0xFF8A5507.toInt(),
                errorText = scheme.error.toArgb(),
                ripple = withAlpha(
                    lerp(scheme.onSurfaceVariant, scheme.primary, 0.32f).toArgb(),
                    if (dark) 82 else 66,
                ),
                destructiveRipple = withAlpha(
                    scheme.error.toArgb(),
                    if (dark) 96 else 74,
                ),
            )
        }
    }
}

internal enum class GlassRole {
    PANEL,
    DOCK,
    CLOSE,
}

internal enum class GlassShape { ROUNDED, CIRCLE }

internal class LiquidGlassDrawable(
    private val palette: PreviewPalette,
    private val settings: PreviewGlassSettings,
    private val role: GlassRole,
    private val shape: GlassShape,
    private val cornerRadius: Float,
    private val density: Float,
) : Drawable() {
    private val drawBounds = RectF()
    private val scratchRect = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private var drawAlpha = 255
    private var activeColorFilter: ColorFilter? = null
    private var pressed = false
    private var cacheDirty = true
    private var cachedPressed = false

    private var baseFillColor = 0
    private var sheenShader: Shader? = null
    private var depthShader: Shader? = null
    private var outerRimShader: Shader? = null
    private var innerRimShader: Shader? = null

    override fun onBoundsChange(bounds: Rect) {
        drawBounds.set(bounds)
        cacheDirty = true
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val nextPressed = state.contains(android.R.attr.state_pressed)
        if (pressed == nextPressed) return false
        pressed = nextPressed
        cacheDirty = true
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {
        val clamped = alpha.coerceIn(0, 255)
        if (drawAlpha == clamped) return
        drawAlpha = clamped
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        activeColorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
        detailPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun getColorFilter(): ColorFilter? = activeColorFilter

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getOutline(outline: Outline) {
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) {
            outline.setEmpty()
            return
        }
        val radius = when (shape) {
            GlassShape.CIRCLE -> minOf(width, height) / 2f
            GlassShape.ROUNDED -> cornerRadius.coerceIn(0f, minOf(width, height) / 2f)
        }
        outline.setRoundRect(bounds, radius)
    }

    override fun draw(canvas: Canvas) {
        if (drawBounds.width() <= 0f || drawBounds.height() <= 0f) return
        updateCache()

        fillPaint.shader = null
        fillPaint.color = withAlpha(
            baseFillColor,
            (Color.alpha(baseFillColor) * drawAlpha / 255f).roundToInt(),
        )
        fillPaint.style = Paint.Style.FILL
        drawGlassShape(canvas, fillPaint)

        detailPaint.style = Paint.Style.FILL
        detailPaint.alpha = drawAlpha
        detailPaint.shader = sheenShader
        drawGlassShape(canvas, detailPaint)
        detailPaint.shader = depthShader
        drawGlassShape(canvas, detailPaint)

        if (pressed) {
            detailPaint.shader = null
            detailPaint.color = withAlpha(
                palette.panelOutline,
                ((18 + 18 * settings.highlightStrength) * drawAlpha / 255f).roundToInt(),
            )
            drawGlassShape(canvas, detailPaint)
        }

        val outerStroke = (0.9f + 0.35f * settings.refractionStrength) * density
        rimPaint.shader = outerRimShader
        rimPaint.alpha = drawAlpha
        rimPaint.strokeWidth = outerStroke
        drawGlassStroke(canvas, outerStroke / 2f, rimPaint)

        val innerStroke = (0.55f + 0.28f * settings.refractionStrength) * density
        rimPaint.shader = innerRimShader
        rimPaint.alpha = drawAlpha
        rimPaint.strokeWidth = innerStroke
        drawGlassStroke(canvas, 1.15f * density + innerStroke / 2f, rimPaint)
    }

    private fun updateCache() {
        if (!cacheDirty && cachedPressed == pressed) return

        val left = drawBounds.left
        val top = drawBounds.top
        val right = drawBounds.right
        val bottom = drawBounds.bottom
        val width = right - left
        val height = bottom - top
        if (width <= 0f || height <= 0f) return

        val roleScale = when (role) {
            GlassRole.PANEL -> 0.88f
            GlassRole.DOCK -> 0.78f
            GlassRole.CLOSE -> 0.68f
        }
        val tintRgb = when (role) {
            GlassRole.PANEL -> palette.glassTint
            GlassRole.DOCK -> palette.dockTint
            GlassRole.CLOSE -> palette.dockTint
        }
        val frost = settings.frostStrength.coerceIn(0f, 1f)
        val densityValue = (
            settings.glassDensity * (0.78f + 0.22f * frost) + if (pressed) 0.05f else 0f
        ).coerceIn(0f, 0.88f)
        baseFillColor = withAlpha(
            tintRgb,
            (densityValue * roleScale * 255f).roundToInt().coerceIn(0, 255),
        )

        val highlight = settings.highlightStrength.coerceIn(0f, 1f)
        val refraction = settings.refractionStrength.coerceIn(0f, 1f)
        val bright = palette.panelOutline
        val darkEdge = palette.edgeShade
        val pressBoost = if (pressed) 1f else 0f

        val sheenPeak = (
            (if (palette.isDark) 74f else 112f) * highlight + pressBoost * 10f
        ).roundToInt().coerceIn(0, 255)
        val sheenColor = withAlpha(bright, sheenPeak)
        sheenShader = LinearGradient(
            left,
            top,
            left,
            top + maxOf(height * 0.68f, 1f),
            intArrayOf(
                sheenColor,
                withAlpha(sheenColor, (sheenPeak * 0.28f).roundToInt()),
                withAlpha(sheenColor, 0),
            ),
            floatArrayOf(0f, 0.34f, 1f),
            Shader.TileMode.CLAMP,
        )

        val depthAlpha = (
            (if (palette.isDark) 66f else 46f) * refraction * (if (pressed) 0.82f else 1f)
        ).roundToInt().coerceIn(0, 255)
        val depthColor = withAlpha(darkEdge, depthAlpha)
        depthShader = LinearGradient(
            left,
            top + height * 0.52f,
            left,
            bottom,
            withAlpha(depthColor, 0),
            depthColor,
            Shader.TileMode.CLAMP,
        )

        val outerHighlight = (
            (if (palette.isDark) 160f else 202f) * (0.35f + 0.65f * refraction) +
                pressBoost * 18f
        ).roundToInt().coerceIn(0, 255)
        val outerDark = (
            (if (palette.isDark) 104f else 78f) * refraction
        ).roundToInt().coerceIn(0, 255)
        outerRimShader = LinearGradient(
            left,
            top,
            right,
            bottom,
            intArrayOf(
                withAlpha(bright, outerHighlight),
                withAlpha(bright, (outerHighlight * 0.46f).roundToInt()),
                withAlpha(darkEdge, outerDark),
            ),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP,
        )

        val innerPeak = (
            (if (palette.isDark) 126f else 148f) * refraction + pressBoost * 16f
        ).roundToInt().coerceIn(0, 255)
        val innerColor = withAlpha(bright, innerPeak)
        innerRimShader = LinearGradient(
            left,
            top,
            right,
            bottom,
            intArrayOf(
                innerColor,
                withAlpha(innerColor, (innerPeak * 0.24f).roundToInt()),
                withAlpha(innerColor, 0),
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP,
        )

        cacheDirty = false
        cachedPressed = pressed
    }

    private fun drawGlassShape(canvas: Canvas, paint: Paint) {
        if (shape == GlassShape.CIRCLE) {
            canvas.drawOval(drawBounds, paint)
        } else {
            canvas.drawRoundRect(drawBounds, cornerRadius, cornerRadius, paint)
        }
    }

    private fun drawGlassStroke(canvas: Canvas, inset: Float, paint: Paint) {
        scratchRect.set(drawBounds)
        scratchRect.inset(inset, inset)
        if (scratchRect.width() <= 0f || scratchRect.height() <= 0f) return
        if (shape == GlassShape.CIRCLE) {
            canvas.drawOval(scratchRect, paint)
        } else {
            val radius = (cornerRadius - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(scratchRect, radius, radius, paint)
        }
    }
}

internal fun withAlpha(color: Int, alpha: Int): Int = Color.argb(
    alpha.coerceIn(0, 255),
    Color.red(color),
    Color.green(color),
    Color.blue(color),
)

internal fun scaleAlpha(color: Int, scale: Float): Int =
    withAlpha(color, (Color.alpha(color) * scale).roundToInt())

private fun backdropColorMatrix(): ColorMatrix = ColorMatrix().apply {
    setSaturation(1.16f)
    postConcat(
        ColorMatrix(
            floatArrayOf(
                1.02f, 0f, 0f, 0f, 2f,
                0f, 1.01f, 0f, 0f, 2f,
                0f, 0f, 1.03f, 0f, 1f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}
