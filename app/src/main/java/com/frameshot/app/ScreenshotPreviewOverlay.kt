package com.frameshot.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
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
    private var entryAnimatedViews: List<View> = emptyList()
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
        val appearance = userSettings ?: UserSettings()
        val palette = PreviewPalette.forSettings(context, appearance)
        val glass = (userSettings?.previewGlass ?: glassSettings).normalized()

        dismiss(animated = false, rescan = false)
        screenBackdrop = backdropBitmap
        persistentPreview = screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST
        draftPending = persistentPreview
        val previewFirst = persistentPreview
        val density = context.resources.displayMetrics.density
        val root = SwipeDismissFrameLayout(context).apply {
            setPadding(
                dp(SHADOW_ROOM_DP),
                dp(SHADOW_ROOM_DP),
                dp(SHADOW_ROOM_DP),
                dp(SHADOW_ROOM_DP),
            )
            clipToPadding = false
            clipChildren = false
        }
        var closeRequested = false
        var onCloseFailed: (() -> Unit)? = null
        fun requestClose(fromSwipe: Boolean = false) {
            if (card !== root || closing || closeRequested) return
            closeRequested = true
            handler.removeCallbacks(timeout)
            updateCardControls?.invoke(false)
            root.gesturesEnabled = false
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
                    if (card !== root || closing) return@launch
                    if (deferred) {
                        draftPending = false
                        dismiss(fromStartEdge = fromSwipe)
                    } else {
                        val restore = onCloseFailed
                        if (restore != null) {
                            restore()
                        } else {
                            closeRequested = false
                            (root as SwipeDismissFrameLayout).settleBack()
                            updateCardControls?.invoke(true)
                        }
                    }
                }
            } else {
                dismiss(fromStartEdge = fromSwipe)
            }
        }
        root.onGestureStart = {
            handler.removeCallbacks(timeout)
            root.animate().cancel()
            root.alpha = 1f
            root.translationY = 0f
            root.scaleX = 1f
            root.scaleY = 1f
        }
        root.onGestureCancel = {
            if (card === root && !closing && !closeRequested) moveTimeout()
        }
        root.onSwipedLeft = { requestClose(fromSwipe = true) }
        val panelRadius = dpf(glass.cornerRadiusDp)
        val glassDrawable = LiquidGlassDrawable(
            palette = palette,
            settings = glass,
            role = GlassRole.PANEL,
            shape = GlassShape.ROUNDED,
            cornerRadius = panelRadius,
            density = density,
        )
        val backdropLayer = LayerDrawable(
            arrayOf(ColorDrawable(Color.TRANSPARENT), glassDrawable),
        ).apply {
            setLayerGravity(0, Gravity.FILL)
            setLayerGravity(1, Gravity.FILL)
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = backdropLayer
            setPadding(dp(11), 0, dp(11), dp(11))
            outlineProvider = roundedOutlineProvider(panelRadius)
            clipToOutline = true
            elevation = dpf(10f * glass.shadowStrength)
            val shadow = scaleAlpha(palette.shadow, glass.shadowStrength)
            outlineAmbientShadowColor = shadow
            outlineSpotShadowColor = shadow
        }
        root.addView(
            panel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePanelBackdrop(panel, backdropLayer, backdropBitmap, glass)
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
        val title = label(initialTitle, palette.textPrimary, 14f).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            enableAutoSize(12, 14)
        }
        val subtitle = label(initialSubtitle, initialSubtitleColor, 10.5f, medium = false).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.03f)
            visibility = if (initialSubtitle.isEmpty()) View.GONE else View.VISIBLE
        }
        val headerText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(2), dp(2))
            addView(
                title,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                subtitle,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(2)
                },
            )
        }
        val closeButton = ImageView(context).apply {
            setImageResource(R.drawable.ic_close_glass)
            imageTintList = ColorStateList.valueOf(palette.closeGlyph)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(14), dp(14), dp(14), dp(14))
            contentDescription = "关闭截图预览"
            isClickable = true
            isFocusable = true
            background = circularRipple(palette.ripple)
            addPressMotion(0.98f, pressedRotation = 0f)
            setOnClickListener { requestClose() }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            addView(
                headerText,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(closeButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        panel.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        fun updateHeader(
            titleText: String,
            subtitleText: String? = null,
            subtitleColor: Int = palette.textSecondary,
            titleColor: Int = palette.textPrimary,
            animate: Boolean = true,
        ) {
            title.animate().cancel()
            title.text = titleText
            title.setTextColor(titleColor)
            if (animate && animationsEnabled()) {
                title.alpha = 0.6f
                title.animate().alpha(1f)
                    .setDuration(HEADER_FADE_DURATION_MS)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                title.alpha = 1f
            }

            subtitle.animate().cancel()
            if (subtitleText != null) {
                val textChanged = subtitle.text.toString() != subtitleText
                val entering = subtitle.visibility != View.VISIBLE
                subtitle.text = subtitleText
                subtitle.setTextColor(subtitleColor)
                if (entering) {
                    subtitle.visibility = View.VISIBLE
                    if (animate && animationsEnabled()) {
                        subtitle.alpha = 0f
                        subtitle.translationY = dp(3).toFloat()
                        subtitle.animate().alpha(1f).translationY(0f)
                            .setDuration(SUBTITLE_DURATION_MS)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    } else {
                        subtitle.alpha = 1f
                        subtitle.translationY = 0f
                    }
                } else if (textChanged && animate && animationsEnabled()) {
                    subtitle.alpha = 0.6f
                    subtitle.animate().alpha(1f)
                        .setDuration(HEADER_FADE_DURATION_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                } else {
                    subtitle.alpha = 1f
                    subtitle.translationY = 0f
                }
            } else {
                subtitle.visibility = View.GONE
                subtitle.alpha = 1f
                subtitle.translationY = 0f
            }
        }

        fun open(edit: Boolean) {
            if (card !== root || closing || closeRequested) return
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

        var thumbnailCard: FrameLayout? = null
        var thumbnailButton: ImageView? = null
        if (thumbnail != null) {
            val previewAspect = thumbnail.width.toFloat() /
                thumbnail.height.coerceAtLeast(1).toFloat()
            val innerWidthDp: Float
            val innerHeightDp: Float
            if (previewAspect >= THUMBNAIL_MAX_INNER_WIDTH_DP / THUMBNAIL_MAX_INNER_HEIGHT_DP) {
                innerWidthDp = THUMBNAIL_MAX_INNER_WIDTH_DP
                innerHeightDp = THUMBNAIL_MAX_INNER_WIDTH_DP / previewAspect
            } else {
                innerWidthDp = THUMBNAIL_MAX_INNER_HEIGHT_DP * previewAspect
                innerHeightDp = THUMBNAIL_MAX_INNER_HEIGHT_DP
            }
            val cardWidthDp = innerWidthDp.roundToInt()
                .coerceAtLeast(THUMBNAIL_MIN_INNER_SIDE_DP) + THUMBNAIL_PADDING_DP * 2
            val cardHeightDp = innerHeightDp.roundToInt()
                .coerceAtLeast(THUMBNAIL_MIN_INNER_SIDE_DP) + THUMBNAIL_PADDING_DP * 2
            val image = ImageView(context).apply {
                setImageBitmap(thumbnail)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = rounded(
                    withAlpha(
                        palette.glassTint,
                        (glass.glassDensity * 0.62f * 255f).roundToInt(),
                    ),
                    15,
                )
                outlineProvider = roundedOutlineProvider(dpf(15f))
                clipToOutline = true
                foreground = RippleDrawable(
                    ColorStateList.valueOf(palette.ripple),
                    null,
                    rounded(0xFFFFFFFF.toInt(), 15),
                )
                contentDescription = "编辑加壳截图"
                isClickable = true
                isFocusable = true
                addPressScale(0.98f)
                setOnClickListener { open(edit = true) }
            }
            val editBadge = ImageView(context).apply {
                setImageResource(R.drawable.ic_preview_edit)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = rounded(
                    withAlpha(palette.glassTint, if (palette.isDark) 232 else 240),
                    12,
                )
                elevation = dpf(1.5f * glass.shadowStrength)
                outlineAmbientShadowColor = scaleAlpha(palette.shadow, glass.shadowStrength)
                outlineSpotShadowColor = scaleAlpha(palette.shadow, glass.shadowStrength)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isClickable = false
                isFocusable = false
            }
            val preview = FrameLayout(context).apply {
                setPadding(
                    dp(THUMBNAIL_PADDING_DP),
                    dp(THUMBNAIL_PADDING_DP),
                    dp(THUMBNAIL_PADDING_DP),
                    dp(THUMBNAIL_PADDING_DP),
                )
                val radius = dpf(18f)
                background = LiquidGlassDrawable(
                    palette = palette,
                    settings = glass,
                    role = GlassRole.THUMBNAIL,
                    shape = GlassShape.ROUNDED,
                    cornerRadius = radius,
                    density = density,
                )
                outlineProvider = roundedOutlineProvider(radius)
                clipToOutline = true
                elevation = dpf(4f * glass.shadowStrength)
                outlineAmbientShadowColor = scaleAlpha(palette.shadow, glass.shadowStrength)
                outlineSpotShadowColor = scaleAlpha(palette.shadow, glass.shadowStrength)
                addView(
                    image,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                addView(
                    editBadge,
                    FrameLayout.LayoutParams(dp(24), dp(24), Gravity.BOTTOM or Gravity.END).apply {
                        setMargins(dp(6), 0, dp(6), dp(6))
                    },
                )
            }
            panel.addView(
                preview,
                LinearLayout.LayoutParams(
                    dp(cardWidthDp),
                    dp(cardHeightDp),
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(8)
                },
            )
            thumbnailCard = preview
            thumbnailButton = image
        }

        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val confirmActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        val primaryActionButtons = mutableListOf<View>()
        val confirmActionButtons = mutableListOf<View>()
        var saving = false
        var deleting = false

        fun switchActionRow(toConfirm: Boolean, animate: Boolean) {
            val incoming = if (toConfirm) confirmActions else actions
            val outgoing = if (toConfirm) actions else confirmActions
            outgoing.animate().cancel()
            incoming.animate().cancel()
            outgoing.visibility = View.GONE
            outgoing.alpha = 1f
            outgoing.translationY = 0f
            incoming.visibility = View.VISIBLE
            if (animate && animationsEnabled()) {
                incoming.alpha = 0f
                incoming.translationY = dp(6).toFloat()
                incoming.scaleX = 0.96f
                incoming.scaleY = 0.96f
                incoming.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(ROW_SWITCH_DURATION_MS)
                    .setInterpolator(OvershootInterpolator(1.05f))
                    .start()
            } else {
                incoming.alpha = 1f
                incoming.translationY = 0f
                incoming.scaleX = 1f
                incoming.scaleY = 1f
            }
        }

        fun setControlsEnabled(enabled: Boolean) {
            root.gesturesEnabled = enabled && !closeRequested
            listOf(primaryActionButtons, confirmActionButtons).flatten().forEach { button ->
                button.apply {
                    isEnabled = enabled
                    alpha = if (enabled) 1f else 0.55f
                }
            }
            closeButton.isEnabled = enabled
            closeButton.alpha = if (enabled) 1f else 0.55f
            thumbnailCard?.animate()?.cancel()
            thumbnailCard?.alpha = if (enabled) 1f else 0.72f
            thumbnailCard?.translationY = 0f
            thumbnailCard?.scaleX = 1f
            thumbnailCard?.scaleY = 1f
            thumbnailButton?.isEnabled = enabled
        }
        updateCardControls = { enabled -> setControlsEnabled(enabled) }
        onCloseFailed = {
            if (card === root && !closing) {
                closeRequested = false
                updateHeader(
                    "无法收起预览",
                    "待保存截图仍保留",
                    palette.errorText,
                    palette.errorText,
                )
                setControlsEnabled(true)
                (root as SwipeDismissFrameLayout).settleBack()
                title.announceForAccessibility("无法收起预览，待保存截图仍保留")
                moveTimeout(10_000)
            }
        }
        handleTimeout = {
            if (card === root && !closing) {
                if (previewFirst && draftPending) requestClose() else dismiss()
            }
        }

        fun resetHeader() {
            updateHeader(initialTitle, initialSubtitle, initialSubtitleColor)
        }

        fun confirmDelete() {
            if (card !== root || closing || closeRequested || deleting || saving) return
            deleting = true
            draftPending = false
            val keepsOriginal = previewFirst ||
                screenshot.sourceCleanup != SourceCleanupResult.DELETED
            updateHeader(
                if (previewFirst) "正在丢弃预览…" else "正在删除…",
                if (keepsOriginal) "系统原截图会保留" else "仅移除加壳成品",
            )
            setControlsEnabled(false)
            title.announceForAccessibility(
                if (keepsOriginal) "正在处理，系统原截图会保留" else "正在移除加壳成品",
            )
            handler.removeCallbacks(timeout)
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    if (previewFirst) onDiscardDraft(screenshot) else onDeleteOutput(screenshot)
                    if (card === root) dismiss()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Could not remove screenshot preview", failure)
                    if (card === root && !closing) {
                        draftPending = previewFirst
                        setControlsEnabled(true)
                        updateHeader(
                            if (previewFirst) "丢弃失败，请重试" else "删除失败，请重试",
                            if (keepsOriginal) "系统原截图未受影响" else "加壳成品未能移除",
                            palette.errorText,
                            palette.errorText,
                        )
                        title.announceForAccessibility(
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
            if (card !== root || closing || closeRequested || saving || deleting) return
            saving = true
            draftPending = false
            updateHeader("正在保存…", "加壳成品将写入相册")
            setControlsEnabled(false)
            title.announceForAccessibility("正在保存加壳成品")
            handler.removeCallbacks(timeout)
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    val result = onSave(screenshot)
                    if (card === root && !closing) {
                        updateHeader(
                            "已保存到相册",
                            result.originalCleanup.previewSubtitle(),
                            result.originalCleanup.previewSubtitleColor(palette),
                        )
                        title.announceForAccessibility("已保存到相册")
                        handler.postDelayed({
                            if (card === root && !closing) dismiss()
                        }, SAVE_SUCCESS_DURATION_MS)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Could not save screenshot draft", failure)
                    if (card === root && !closing) {
                        draftPending = previewFirst
                        setControlsEnabled(true)
                        updateHeader(
                            "保存失败，请重试",
                            "系统原截图未受影响",
                            palette.errorText,
                            palette.errorText,
                        )
                        title.announceForAccessibility("保存失败，请重试，系统原截图已保留")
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

        if (previewFirst) {
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_save,
                "保存",
                palette,
                GlassRole.ACCENT,
                palette.ripple,
            ) { saveDraft() }
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_edit,
                "编辑",
                palette,
                GlassRole.NEUTRAL,
                palette.ripple,
            ) { open(edit = true) }
        } else {
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_edit,
                "编辑",
                palette,
                GlassRole.ACCENT,
                palette.ripple,
            ) { open(edit = true) }
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_view,
                "查看",
                palette,
                GlassRole.NEUTRAL,
                palette.ripple,
            ) { open(edit = false) }
        }
        primaryActionButtons += actions.addAction(
            R.drawable.ic_preview_delete,
            "删除",
            palette,
            GlassRole.DESTRUCTIVE,
            palette.ripple,
        ) {
            if (!closeRequested && !deleting && !saving) {
                updateHeader(deleteTitle, deleteHint, palette.warningText)
                switchActionRow(toConfirm = true, animate = true)
                title.announceForAccessibility("$deleteTitle $deleteHint")
                moveTimeout(10_000)
            }
        }
        confirmActionButtons += confirmActions.addAction(
            R.drawable.ic_preview_cancel,
            "取消删除",
            palette,
            GlassRole.NEUTRAL,
            palette.ripple,
        ) {
            if (!closeRequested && !deleting && !saving) {
                resetHeader()
                switchActionRow(toConfirm = false, animate = true)
                moveTimeout()
            }
        }
        confirmActionButtons += confirmActions.addAction(
            R.drawable.ic_preview_confirm,
            "确认删除",
            palette,
            GlassRole.CONFIRM,
            palette.destructiveRipple,
        ) { confirmDelete() }

        val actionHost = FrameLayout(context).apply {
            addView(
                actions,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                confirmActions,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        panel.addView(
            actionHost,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            ),
        )

        val params = WindowManager.LayoutParams(
            dp(CARD_WIDTH_DP + SHADOW_ROOM_DP * 2),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // The preview uses the physical lower-left corner in every locale.
            @Suppress("RtlHardcoded")
            gravity = Gravity.LEFT or Gravity.BOTTOM
            x = dp(EDGE_MARGIN_DP - SHADOW_ROOM_DP)
            y = dp(EDGE_MARGIN_DP - SHADOW_ROOM_DP)
            setTitle("FrameShot Screenshot Preview")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && windows.isCrossWindowBlurEnabled) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            params.blurBehindRadius = dpf(8f + 22f * glass.frostStrength)
                .toInt()
                .coerceAtLeast(1)
        }

        val animateIn = animationsEnabled()
        if (animateIn) {
            root.alpha = 0f
            root.translationX = -dpf(10f)
            root.translationY = dpf(12f)
            root.scaleX = 0.96f
            root.scaleY = 0.96f
            headerText.alpha = 0f
            headerText.translationY = -dpf(4f)
            closeButton.alpha = 0f
            closeButton.scaleX = 0.82f
            closeButton.scaleY = 0.82f
            thumbnailCard?.apply {
                alpha = 0f
                translationY = dpf(8f)
                scaleX = 0.94f
                scaleY = 0.94f
            }
            actionHost.apply {
                alpha = 0f
                translationY = dpf(10f)
                scaleX = 0.98f
                scaleY = 0.98f
            }
            entryAnimatedViews = listOfNotNull(headerText, closeButton, thumbnailCard, actionHost)
        }
        var attached = false
        try {
            windows.addView(root, params)
            attached = true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Screenshot preview window unavailable", failure)
        }
        if (!attached) {
            entryAnimatedViews.forEach { it.animate().cancel() }
            entryAnimatedViews = emptyList()
            updateCardControls = null
            handleTimeout = null
            persistentPreview = false
            draftPending = false
            clearBackdropBitmaps()
            return false
        }
        card = root
        panel.post {
            if (card === root) {
                updatePanelBackdrop(panel, backdropLayer, backdropBitmap, glass)
            }
        }
        if (animateIn) {
            root.animate().alpha(1f).translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                .setInterpolator(DecelerateInterpolator(1.35f))
                .setDuration(ENTER_DURATION_MS)
                .start()
            headerText.animate().alpha(1f).translationY(0f)
                .setStartDelay(30)
                .setDuration(HEADER_ENTER_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
            closeButton.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setStartDelay(45)
                .setDuration(ITEM_ENTER_DURATION_MS)
                .setInterpolator(OvershootInterpolator(1.35f))
                .start()
            thumbnailCard?.animate()?.alpha(1f)?.translationY(0f)?.scaleX(1f)?.scaleY(1f)
                ?.setStartDelay(65)
                ?.setDuration(ITEM_ENTER_DURATION_MS)
                ?.setInterpolator(OvershootInterpolator(1.05f))
                ?.start()
            actionHost.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(95)
                .setDuration(ITEM_ENTER_DURATION_MS)
                .setInterpolator(OvershootInterpolator(1.0f))
                .start()
        }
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
            val crop = Bitmap.createBitmap(
                source,
                sourceLeft,
                sourceTop,
                sourceRight - sourceLeft,
                sourceBottom - sourceTop,
            )
            val reduction = 3f + frost * 16f
            val softWidth = (width / reduction).roundToInt().coerceIn(1, width)
            val softHeight = (height / reduction).roundToInt().coerceIn(1, height)
            val scaled = Bitmap.createScaledBitmap(crop, softWidth, softHeight, true)
            if (scaled !== crop && !crop.isRecycled) crop.recycle()
            scaled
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
        fromStartEdge: Boolean = false,
    ) {
        handler.removeCallbacks(timeout)
        val root = card ?: return
        (root as? SwipeDismissFrameLayout)?.gesturesEnabled = false
        entryAnimatedViews.forEach { it.animate().cancel() }
        entryAnimatedViews = emptyList()
        if (!animated) {
            root.animate().cancel()
            remove(root, rescan)
        } else if (!closing) {
            closing = true
            root.animate().cancel()
            if (!animationsEnabled()) {
                remove(root, rescan)
                return
            }
            val targetX = if (fromStartEdge) {
                -(root.width.coerceAtLeast(1).toFloat() + dp(SHADOW_ROOM_DP))
            } else {
                0f
            }
            val targetY = if (fromStartEdge) 0f else dp(6).toFloat()
            root.animate()
                .alpha(0f)
                .translationX(targetX)
                .translationY(targetY)
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(EXIT_DURATION_MS)
                .setInterpolator(AccelerateInterpolator(1.35f))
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
        entryAnimatedViews.forEach { it.animate().cancel() }
        entryAnimatedViews = emptyList()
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

    private fun LinearLayout.addAction(
        iconRes: Int,
        description: String,
        palette: PreviewPalette,
        role: GlassRole,
        rippleColor: Int,
        action: () -> Unit,
    ): ImageView {
        val button = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(11), dp(11), dp(11), dp(11))
            contentDescription = description
            isClickable = true
            isFocusable = true
            background = buttonRipple(palette, role, rippleColor)
            addPressScale(0.98f)
            setOnClickListener { action() }
        }
        addView(button, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            if (childCount > 0) marginStart = dp(5)
        })
        return button
    }

    private fun View.addPressScale(pressedScale: Float) {
        addPressMotion(pressedScale, pressedRotation = 0f)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun View.addPressMotion(pressedScale: Float, pressedRotation: Float) {
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (view.isEnabled) {
                    animatePress(view, pressedScale, pressedRotation, PRESS_IN_DURATION_MS, bounce = false)
                }
                MotionEvent.ACTION_UP -> {
                    if (view.isEnabled && view.isPressed) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    }
                    animatePress(view, 1f, 0f, PRESS_OUT_DURATION_MS, bounce = true)
                }
                MotionEvent.ACTION_CANCEL -> {
                    animatePress(view, 1f, 0f, PRESS_OUT_DURATION_MS, bounce = false)
                }
            }
            false
        }
    }

    private fun animatePress(
        view: View,
        scale: Float,
        rotation: Float,
        duration: Long,
        bounce: Boolean,
    ) {
        view.animate().cancel()
        val lift = if (scale < 0.999f) dpf(2f) else 0f
        if (!animationsEnabled()) {
            view.scaleX = scale
            view.scaleY = scale
            view.rotation = rotation
            view.translationZ = lift
            return
        }
        val interpolator = if (bounce) {
            OvershootInterpolator(1.9f)
        } else {
            DecelerateInterpolator(1.8f)
        }
        view.animate().scaleX(scale).scaleY(scale).rotation(rotation).translationZ(lift)
            .setDuration(duration)
            .setInterpolator(interpolator)
            .start()
    }

    private fun label(
        value: String,
        color: Int,
        size: Float,
        medium: Boolean = true,
    ) = TextView(context).apply {
        text = value
        gravity = Gravity.CENTER
        setTextColor(color)
        textSize = size
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun TextView.enableAutoSize(minSp: Int, maxSp: Int) {
        setAutoSizeTextTypeUniformWithConfiguration(
            minSp,
            maxSp,
            1,
            TypedValue.COMPLEX_UNIT_SP,
        )
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun rounded(
        color: Int,
        radius: Int,
        strokeColor: Int? = null,
        strokeWidth: Int = 0,
    ) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (strokeColor != null && strokeWidth > 0) setStroke(dp(strokeWidth), strokeColor)
    }

    private fun buttonRipple(
        palette: PreviewPalette,
        role: GlassRole,
        rippleColor: Int,
    ): RippleDrawable {
        val radius = dp(ACTION_RADIUS_DP)
        val inset = dp(2)
        val fill = when (role) {
            GlassRole.ACCENT -> withAlpha(palette.accentTint, if (palette.isDark) 58 else 40)
            GlassRole.DESTRUCTIVE -> withAlpha(
                palette.destructiveTint,
                if (palette.isDark) 54 else 34,
            )
            GlassRole.CONFIRM -> withAlpha(palette.confirmTint, if (palette.isDark) 72 else 54)
            else -> 0x00000000
        }
        val content = InsetDrawable(
            GradientDrawable().apply {
                setColor(fill)
                cornerRadius = radius.toFloat()
            },
            inset,
        )
        return RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            content,
            InsetDrawable(rounded(0xFFFFFFFF.toInt(), ACTION_RADIUS_DP), inset),
        )
    }

    private fun circularRipple(
        rippleColor: Int,
    ): RippleDrawable {
        val inset = dp(10)
        val mask = InsetDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFFFFFF.toInt())
            },
            inset,
        )
        return RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask)
    }

    // ViewPropertyAnimator applies Settings.Global.ANIMATOR_DURATION_SCALE to these
    // durations. Checking areAnimatorsEnabled lets transitions settle immediately when off.
    private fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
    private fun dpf(value: Float): Float = value * context.resources.displayMetrics.density

    private fun roundedOutlineProvider(radiusPx: Float) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private companion object {
        const val TAG = "FrameShotPreview"
        const val CARD_WIDTH_DP = 208
        const val SHADOW_ROOM_DP = 8
        const val EDGE_MARGIN_DP = 12
        const val ACTION_RADIUS_DP = 14
        const val THUMBNAIL_MAX_INNER_WIDTH_DP = 164f
        const val THUMBNAIL_MAX_INNER_HEIGHT_DP = 148f
        const val THUMBNAIL_MIN_INNER_SIDE_DP = 56
        const val THUMBNAIL_PADDING_DP = 3
        const val ENTER_DURATION_MS = 240L
        const val HEADER_ENTER_DURATION_MS = 180L
        const val ITEM_ENTER_DURATION_MS = 250L
        const val EXIT_DURATION_MS = 160L
        const val SAVE_SUCCESS_DURATION_MS = 950L
        const val PREVIEW_TIMEOUT_MS = 7_000
        const val DRAFT_TIMEOUT_MS = 60_000
        const val ROW_SWITCH_DURATION_MS = 235L
        const val HEADER_FADE_DURATION_MS = 140L
        const val SUBTITLE_DURATION_MS = 160L
        const val PRESS_IN_DURATION_MS = 72L
        const val PRESS_OUT_DURATION_MS = 280L
    }
}

/**
 * The preview window sits against the left screen edge, so a short leftward drag can be
 * completed by either distance or velocity without stealing normal taps from its controls.
 */
private class SwipeDismissFrameLayout(context: Context) : FrameLayout(context) {
    var onGestureStart: (() -> Unit)? = null
    var onGestureCancel: (() -> Unit)? = null
    var onSwipedLeft: (() -> Unit)? = null

    var gesturesEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                val wasDragging = dragging
                if (tracking || dragging) {
                    clearTracking()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                if (wasDragging) settleBack()
            }
        }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingVelocity = 760f * context.resources.displayMetrics.density
    private val velocityTracker = VelocityTracker.obtain()
    private var tracking = false
    private var dragging = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var startTranslationX = 0f

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginTracking(event)
            MotionEvent.ACTION_MOVE -> {
                if (!tracking || !gesturesEnabled) return false
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) {
                    clearTracking()
                    return false
                }
                val dx = event.getRawX(pointerIndex) - downX
                val dy = event.getRawY(pointerIndex) - downY
                tryStartDrag(dx, dy)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerId = event.getPointerId(event.actionIndex)
                if (pointerId == activePointerId) {
                    if (dragging) cancelActiveDrag() else clearTracking()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) clearTracking()
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!tracking || !gesturesEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) {
                    cancelActiveDrag()
                    return true
                }
                val dx = event.getRawX(pointerIndex) - downX
                val dy = event.getRawY(pointerIndex) - downY
                if (!dragging && !tryStartDrag(dx, dy)) return true
                velocityTracker.addMovement(event)
                updateDrag(dx + touchSlop)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    clearTracking()
                    return true
                }
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) {
                    cancelActiveDrag()
                    return true
                }
                velocityTracker.addMovement(event)
                velocityTracker.computeCurrentVelocity(1000)
                val xVelocity = velocityTracker.getXVelocity(activePointerId)
                val dx = event.getRawX(pointerIndex) - downX
                val width = width.coerceAtLeast(1).toFloat()
                val shouldDismiss = -translationX >= width * MIN_SWIPE_FRACTION ||
                    (xVelocity <= -flingVelocity && dx < -touchSlop * 1.4f)
                dragging = false
                tracking = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                if (shouldDismiss) {
                    onSwipedLeft?.invoke()
                } else {
                    settleBack()
                    onGestureCancel?.invoke()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerId = event.getPointerId(event.actionIndex)
                if (pointerId == activePointerId) cancelActiveDrag()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelActiveDrag()
                return true
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        clearTracking()
        velocityTracker.recycle()
        super.onDetachedFromWindow()
    }

    private fun beginTracking(event: MotionEvent): Boolean {
        clearTracking()
        if (!gesturesEnabled) return false
        tracking = true
        activePointerId = event.getPointerId(0)
        downX = event.getRawX(0)
        downY = event.getRawY(0)
        velocityTracker.clear()
        return false
    }

    private fun tryStartDrag(dx: Float, dy: Float): Boolean {
        if (dragging || dx >= -touchSlop || -dx <= kotlin.math.abs(dy) * 1.15f) return false
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        animate().cancel()
        onGestureStart?.invoke()
        startTranslationX = translationX
        velocityTracker.clear()
        updateDrag(dx + touchSlop)
        return true
    }

    private fun cancelActiveDrag() {
        val wasDragging = dragging
        clearTracking()
        parent?.requestDisallowInterceptTouchEvent(false)
        if (wasDragging) {
            settleBack()
            onGestureCancel?.invoke()
        }
    }

    private fun updateDrag(dx: Float) {
        val raw = startTranslationX + dx
        val dragged = -raw.coerceAtMost(0f)
        val width = width.coerceAtLeast(1).toFloat()
        val resisted = if (dragged <= width) {
            dragged
        } else {
            width + (dragged - width) * 0.16f
        }
        translationX = -resisted
        alpha = (1f - resisted / width * 0.24f).coerceIn(0.72f, 1f)
    }

    fun settleBack() {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            animate().cancel()
            translationX = 0f
            alpha = 1f
            return
        }
        animate().translationX(0f).alpha(1f)
            .setDuration(SETTLE_DURATION_MS)
            .setInterpolator(DecelerateInterpolator(1.45f))
            .start()
    }

    private fun clearTracking() {
        tracking = false
        dragging = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        velocityTracker.clear()
    }

    private companion object {
        const val MIN_SWIPE_FRACTION = 0.28f
        const val SETTLE_DURATION_MS = 190L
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

private data class PreviewPalette(
    val isDark: Boolean,
    val glassTint: Int,
    val panelOutline: Int,
    val accentTint: Int,
    val destructiveTint: Int,
    val confirmTint: Int,
    val edgeShade: Int,
    val shadow: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val successText: Int,
    val warningText: Int,
    val errorText: Int,
    val closeGlyph: Int,
    val ripple: Int,
    val destructiveRipple: Int,
) {
    companion object {
        fun forSettings(context: Context, settings: UserSettings): PreviewPalette {
            val dark = settings.theme.resolveDark(context)
            val dynamicColor = settings.dynamicColor &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            val scheme = frameShotColorScheme(context, dark, dynamicColor)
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
            val accentTint = (if (dark) scheme.primaryContainer else scheme.primary).toArgb()
            val destructiveTint = (if (dark) scheme.errorContainer else scheme.error).toArgb()
            val confirmTint = lerp(
                scheme.errorContainer,
                scheme.error,
                if (dark) 0.24f else 0.84f,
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
                panelOutline = rim,
                accentTint = accentTint,
                destructiveTint = destructiveTint,
                confirmTint = confirmTint,
                edgeShade = edgeShade,
                shadow = shadow,
                textPrimary = scheme.onSurface.toArgb(),
                textSecondary = scheme.onSurfaceVariant.toArgb(),
                successText = if (dark) 0xFF7DDDB8.toInt() else 0xFF137A58.toInt(),
                warningText = if (dark) 0xFFF4C66A.toInt() else 0xFF8A5507.toInt(),
                errorText = scheme.error.toArgb(),
                closeGlyph = scheme.primary.toArgb(),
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

private fun ThemeMode.resolveDark(context: Context): Boolean = when (this) {
    ThemeMode.SYSTEM -> {
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

private enum class GlassRole {
    PANEL,
    THUMBNAIL,
    BADGE,
    CLOSE,
    NEUTRAL,
    ACCENT,
    DESTRUCTIVE,
    CONFIRM,
}

private enum class GlassShape { ROUNDED, CIRCLE }

private class LiquidGlassDrawable(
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
            GlassRole.THUMBNAIL -> 0.84f
            GlassRole.BADGE -> 0.86f
            GlassRole.CLOSE -> 0.84f
            GlassRole.NEUTRAL -> 0.78f
            GlassRole.ACCENT -> 0.92f
            GlassRole.DESTRUCTIVE -> 0.86f
            GlassRole.CONFIRM -> 0.94f
        }
        val tintRgb = when (role) {
            GlassRole.ACCENT, GlassRole.CLOSE -> palette.accentTint
            GlassRole.DESTRUCTIVE -> palette.destructiveTint
            GlassRole.CONFIRM -> palette.confirmTint
            else -> palette.glassTint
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

private fun withAlpha(color: Int, alpha: Int): Int = Color.argb(
    alpha.coerceIn(0, 255),
    Color.red(color),
    Color.green(color),
    Color.blue(color),
)

private fun scaleAlpha(color: Int, scale: Float): Int =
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
