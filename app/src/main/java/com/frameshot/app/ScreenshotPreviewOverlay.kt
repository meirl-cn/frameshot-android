package com.frameshot.app

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    fun open(context: Context, screenshot: AutomaticScreenshot, edit: Boolean) {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        ))
        pending.value = ScreenshotPreviewRequest(screenshot, edit)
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
    private val onDismissed: (rescan: Boolean) -> Unit = {},
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable {
        val root = card ?: return@Runnable
        val draft = activeDraft
        if (draftPending && draft != null) {
            // An unanswered preview-first draft quietly folds away; the original stays put.
            draftPending = false
            scope.launch(Dispatchers.Main.immediate) {
                runCatching { onDiscardDraft(draft) }
                if (card === root) dismiss()
            }
        } else {
            dismiss()
        }
    }
    private var card: View? = null
    private var closing = false
    private var persistentPreview = false
    private var draftPending = false
    private var activeDraft: AutomaticScreenshot? = null

    val isShowing: Boolean
        get() = card != null && !closing

    fun show(screenshot: AutomaticScreenshot, thumbnail: Bitmap?): Boolean {
        if (!context.canShowScreenshotPreview()) return false
        dismiss(animated = false, rescan = false)
        persistentPreview = screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST
        draftPending = persistentPreview
        activeDraft = screenshot.takeIf { persistentPreview }

        val palette = PreviewPalette.forContext(context)
        val density = context.resources.displayMetrics.density
        val root = FrameLayout(context).apply {
            setPadding(
                dp(SHADOW_ROOM_DP),
                dp(SHADOW_ROOM_DP),
                dp(SHADOW_ROOM_DP),
                dp(SHADOW_ROOM_DP),
            )
            clipToPadding = false
            clipChildren = false
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, dp(11), dp(11))
            val radius = dpf(PANEL_RADIUS_DP.toFloat())
            background = LiquidGlassDrawable(
                palette = palette,
                role = GlassRole.PANEL,
                shape = GlassShape.ROUNDED,
                cornerRadius = radius,
                density = density,
            )
            outlineProvider = roundedOutlineProvider(radius)
            clipToOutline = true
            elevation = dpf(8f)
            outlineAmbientShadowColor = palette.shadow
            outlineSpotShadowColor = palette.shadow
        }
        root.addView(
            panel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val previewFirst = screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST
        val initialTitle = if (previewFirst) "加壳预览 · 待保存" else "已加壳并保存"
        val initialSubtitle = if (previewFirst) {
            "尚未写入相册"
        } else {
            screenshot.sourceCleanup.subtitle()
        }
        val title = label(initialTitle, palette.textPrimary, 14f).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            enableAutoSize(11, 14)
        }
        val subtitle = label(initialSubtitle, palette.textSecondary, 11f, medium = false).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            enableAutoSize(9, 11)
            visibility = if (initialSubtitle.isEmpty()) View.GONE else View.VISIBLE
        }
        val headerText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, 0, 0)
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
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "关闭截图预览"
            isClickable = true
            isFocusable = true
            background = circularRipple(palette, GlassRole.CLOSE, palette.ripple)
            addPressMotion(0.88f, pressedRotation = -90f)
            setOnClickListener {
                if (previewFirst && draftPending) {
                    // Closing an unresolved draft is the same as discarding the preview.
                    draftPending = false
                    handler.removeCallbacks(timeout)
                    scope.launch(Dispatchers.Main.immediate) {
                        runCatching { onDiscardDraft(screenshot) }
                        if (card === root) dismiss()
                    }
                } else {
                    dismiss()
                }
            }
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
            animate: Boolean = true,
        ) {
            title.animate().cancel()
            title.text = titleText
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
            if (card !== root || closing) return
            try {
                ScreenshotPreviewNavigation.open(context, screenshot, edit)
                draftPending = false
                // Do not immediately surface older drafts on top of the editor.
                dismiss(rescan = false)
            } catch (failure: RuntimeException) {
                Log.w(TAG, "Could not open screenshot", failure)
                updateHeader("无法打开，请重试")
                moveTimeout()
            }
        }

        var thumbnailCard: FrameLayout? = null
        var thumbnailButton: ImageView? = null
        if (thumbnail != null) {
            val image = ImageView(context).apply {
                setImageBitmap(thumbnail)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = rounded(palette.thumbnailFill, 14)
                outlineProvider = roundedOutlineProvider(dpf(14f))
                clipToOutline = true
                foreground = RippleDrawable(
                    ColorStateList.valueOf(palette.ripple),
                    null,
                    rounded(0xFFFFFFFF.toInt(), 14),
                )
                contentDescription = "编辑加壳截图"
                isClickable = true
                isFocusable = true
                addPressScale(0.985f)
                setOnClickListener { open(edit = true) }
            }
            val editBadge = GlyphView(context, PreviewGlyph.EDIT, palette.editBadgeGlyph).apply {
                background = LiquidGlassDrawable(
                    palette = palette,
                    role = GlassRole.BADGE,
                    shape = GlassShape.CIRCLE,
                    cornerRadius = dpf(13f),
                    density = density,
                )
                elevation = dpf(1f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isClickable = false
                isFocusable = false
            }
            val preview = FrameLayout(context).apply {
                setPadding(dp(3), dp(3), dp(3), dp(3))
                val radius = dpf(18f)
                background = LiquidGlassDrawable(
                    palette = palette,
                    role = GlassRole.THUMBNAIL,
                    shape = GlassShape.ROUNDED,
                    cornerRadius = radius,
                    density = density,
                )
                outlineProvider = roundedOutlineProvider(radius)
                clipToOutline = true
                elevation = dpf(1.5f)
                addView(
                    image,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                addView(
                    editBadge,
                    FrameLayout.LayoutParams(dp(26), dp(26), Gravity.BOTTOM or Gravity.END).apply {
                        setMargins(dp(7), 0, dp(7), dp(7))
                    },
                )
            }
            panel.addView(
                preview,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(THUMBNAIL_HEIGHT_DP),
                ).apply {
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
                incoming.translationY = dp(5).toFloat()
                incoming.animate().alpha(1f).translationY(0f)
                    .setDuration(ROW_SWITCH_DURATION_MS)
                    .setInterpolator(OvershootInterpolator(0.75f))
                    .start()
            } else {
                incoming.alpha = 1f
                incoming.translationY = 0f
            }
        }

        fun setControlsEnabled(enabled: Boolean) {
            listOf(primaryActionButtons, confirmActionButtons).flatten().forEach { button ->
                button.apply {
                    isEnabled = enabled
                    alpha = if (enabled) 1f else 0.55f
                }
            }
            closeButton.isEnabled = enabled
            closeButton.alpha = if (enabled) 1f else 0.55f
            thumbnailCard?.alpha = if (enabled) 1f else 0.72f
            thumbnailButton?.isEnabled = enabled
        }

        fun resetHeader() {
            updateHeader(initialTitle, initialSubtitle.takeIf(String::isNotEmpty))
        }

        fun confirmDelete() {
            if (card !== root || closing || deleting || saving) return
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
                    draftPending = previewFirst
                    if (card === root && !closing) {
                        setControlsEnabled(true)
                        updateHeader(
                            if (previewFirst) "丢弃失败，请重试" else "删除失败，请重试",
                            if (keepsOriginal) "系统原截图未受影响" else "加壳成品未能移除",
                        )
                        title.announceForAccessibility(
                            if (keepsOriginal) "操作失败，请重试，系统原截图未受影响"
                            else "操作失败，请重试，加壳成品未能移除",
                        )
                        moveTimeout(10_000)
                    }
                } finally {
                    deleting = false
                }
            }
        }

        fun saveDraft() {
            if (card !== root || closing || saving || deleting) return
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
                            result.originalCleanup.saveResultSubtitle(),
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
                    draftPending = previewFirst
                    if (card === root && !closing) {
                        setControlsEnabled(true)
                        updateHeader("保存失败，请重试", "系统原截图已保留")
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
            previewFirst -> "尚未写入相册，系统原截图会保留"
            screenshot.sourceCleanup == SourceCleanupResult.DELETED ->
                "仅移除加壳成品与编辑缓存"
            else -> "系统原截图会保留"
        }

        if (previewFirst) {
            primaryActionButtons += actions.addAction(
                "保存", palette, GlassRole.ACCENT, palette.accentText, palette.ripple,
            ) { saveDraft() }
            primaryActionButtons += actions.addAction(
                "编辑", palette, GlassRole.NEUTRAL, palette.neutralText, palette.ripple,
            ) { open(edit = true) }
        } else {
            primaryActionButtons += actions.addAction(
                "编辑", palette, GlassRole.ACCENT, palette.accentText, palette.ripple,
            ) { open(edit = true) }
            primaryActionButtons += actions.addAction(
                "查看", palette, GlassRole.NEUTRAL, palette.neutralText, palette.ripple,
            ) { open(edit = false) }
        }
        primaryActionButtons += actions.addAction(
            "删除", palette, GlassRole.DESTRUCTIVE, palette.destructiveText, palette.ripple,
        ) {
            if (!deleting && !saving) {
                updateHeader(deleteTitle, deleteHint)
                switchActionRow(toConfirm = true, animate = true)
                title.announceForAccessibility("$deleteTitle $deleteHint")
                moveTimeout(10_000)
            }
        }
        confirmActionButtons += confirmActions.addAction(
            "取消", palette, GlassRole.NEUTRAL, palette.neutralText, palette.ripple,
        ) {
            if (!deleting && !saving) {
                resetHeader()
                switchActionRow(toConfirm = false, animate = true)
                moveTimeout()
            }
        }
        confirmActionButtons += confirmActions.addAction(
            "确认删除",
            palette,
            GlassRole.CONFIRM,
            palette.destructiveTextOnFill,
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

        val animateIn = animationsEnabled()
        if (animateIn) {
            root.alpha = 0f
            root.translationX = -dpf(10f)
            root.translationY = dpf(12f)
            root.scaleX = 0.95f
            root.scaleY = 0.95f
        }
        var attached = false
        try {
            windows.addView(root, params)
            attached = true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Screenshot preview window unavailable", failure)
        }
        if (!attached) return false
        card = root
        if (animateIn) {
            root.animate().alpha(1f).translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                .setInterpolator(OvershootInterpolator(0.72f))
                .setDuration(ENTER_DURATION_MS)
                .start()
        }
        moveTimeout()
        return true
    }

    fun dismiss(animated: Boolean = true, rescan: Boolean = true) {
        handler.removeCallbacks(timeout)
        val root = card ?: return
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
            root.animate().alpha(0f).translationY(dp(6).toFloat()).scaleX(0.98f).scaleY(0.98f)
                .setDuration(EXIT_DURATION_MS)
                .setInterpolator(AccelerateInterpolator())
                .withEndAction { remove(root, rescan) }
                .start()
        }
    }

    private fun remove(root: View, rescan: Boolean) {
        if (card !== root) return
        card = null
        closing = false
        persistentPreview = false
        draftPending = false
        activeDraft = null
        runCatching { windows.removeViewImmediate(root) }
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
        text: String,
        palette: PreviewPalette,
        role: GlassRole,
        color: Int,
        rippleColor: Int,
        action: () -> Unit,
    ): TextView {
        val button = label(text, color, 13f).apply {
            gravity = Gravity.CENTER
            enableAutoSize(10, 13)
            isClickable = true
            isFocusable = true
            background = buttonRipple(palette, role, rippleColor)
            addPressScale(0.96f)
            setOnClickListener { action() }
        }
        addView(button, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            if (childCount > 0) marginStart = dp(6)
        })
        return button
    }

    private fun View.addPressScale(pressedScale: Float) {
        addPressMotion(pressedScale, pressedRotation = 0f)
    }

    private fun View.addPressMotion(pressedScale: Float, pressedRotation: Float) {
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (view.isEnabled) {
                    animatePress(view, pressedScale, pressedRotation, PRESS_IN_DURATION_MS, bounce = false)
                }
                MotionEvent.ACTION_UP -> {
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
        if (!animationsEnabled()) {
            view.scaleX = scale
            view.scaleY = scale
            view.rotation = rotation
            return
        }
        val interpolator = if (bounce) {
            OvershootInterpolator(1.55f)
        } else {
            DecelerateInterpolator(1.8f)
        }
        view.animate().scaleX(scale).scaleY(scale).rotation(rotation)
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
        val content = LiquidGlassDrawable(
            palette = palette,
            role = role,
            shape = GlassShape.ROUNDED,
            cornerRadius = radius.toFloat(),
            density = context.resources.displayMetrics.density,
        )
        return RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            content,
            rounded(0xFFFFFFFF.toInt(), ACTION_RADIUS_DP),
        )
    }

    private fun circularRipple(
        palette: PreviewPalette,
        role: GlassRole,
        rippleColor: Int,
    ): RippleDrawable {
        val inset = dp(6)
        val content = InsetDrawable(
            LiquidGlassDrawable(
                palette = palette,
                role = role,
                shape = GlassShape.CIRCLE,
                cornerRadius = dpf(18f),
                density = context.resources.displayMetrics.density,
            ),
            inset,
        )
        val mask = InsetDrawable(
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFFFFFF.toInt())
            },
            inset,
        )
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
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
        const val CARD_WIDTH_DP = 196
        const val SHADOW_ROOM_DP = 8
        const val EDGE_MARGIN_DP = 12
        const val PANEL_RADIUS_DP = 26
        const val ACTION_RADIUS_DP = 14
        const val THUMBNAIL_HEIGHT_DP = 124
        const val ENTER_DURATION_MS = 300L
        const val EXIT_DURATION_MS = 160L
        const val SAVE_SUCCESS_DURATION_MS = 950L
        const val PREVIEW_TIMEOUT_MS = 7_000
        const val DRAFT_TIMEOUT_MS = 60_000
        const val ROW_SWITCH_DURATION_MS = 210L
        const val HEADER_FADE_DURATION_MS = 140L
        const val SUBTITLE_DURATION_MS = 160L
        const val PRESS_IN_DURATION_MS = 90L
        const val PRESS_OUT_DURATION_MS = 280L
    }
}

private fun SourceCleanupResult.subtitle(): String = when (this) {
    SourceCleanupResult.DELETED -> "原截图已清理"
    SourceCleanupResult.RETAINED_NO_PERMISSION -> "原截图保留 · 未获文件管理权限"
    SourceCleanupResult.RETAINED_FAILED -> "原截图未能删除，已保留"
    SourceCleanupResult.NOT_ATTEMPTED -> ""
}

private fun SourceCleanupResult.saveResultSubtitle(): String = when (this) {
    SourceCleanupResult.DELETED -> "系统原截图已清理"
    SourceCleanupResult.RETAINED_NO_PERMISSION -> "原截图保留 · 需文件管理权限"
    SourceCleanupResult.RETAINED_FAILED -> "原截图未能删除，已保留"
    SourceCleanupResult.NOT_ATTEMPTED -> "系统原截图已保留"
}

private data class PreviewPalette(
    val isDark: Boolean,
    val panelStart: Int,
    val panelEnd: Int,
    val panelOutline: Int,
    val shadow: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val closeFill: Int,
    val closeGlyph: Int,
    val thumbnailFill: Int,
    val thumbnailOutline: Int,
    val neutralFill: Int,
    val neutralText: Int,
    val accentFill: Int,
    val accentText: Int,
    val destructiveText: Int,
    val destructiveFill: Int,
    val destructiveTextOnFill: Int,
    val confirmFill: Int,
    val ripple: Int,
    val destructiveRipple: Int,
    val editBadgeFill: Int,
    val editBadgeGlyph: Int,
    val iceGlow: Int,
    val lavenderGlow: Int,
    val rimHighlight: Int,
    val rimShadow: Int,
) {
    companion object {
        fun forContext(context: Context): PreviewPalette {
            val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            return if (dark) {
                PreviewPalette(
                    isDark = true,
                    panelStart = 0xDA17243F.toInt(),
                    panelEnd = 0xD02B244D.toInt(),
                    panelOutline = 0x9BCFE4FF.toInt(),
                    shadow = 0xB300050D.toInt(),
                    textPrimary = 0xFFF8FBFF.toInt(),
                    textSecondary = 0xFFD3DDF4.toInt(),
                    closeFill = 0xB8253460.toInt(),
                    closeGlyph = 0xFFF5F7FF.toInt(),
                    thumbnailFill = 0xBF10182B.toInt(),
                    thumbnailOutline = 0x80B9D8FF.toInt(),
                    neutralFill = 0xAB303A63.toInt(),
                    neutralText = 0xFFF6F8FF.toInt(),
                    accentFill = 0xC04558D1.toInt(),
                    accentText = 0xFFFCF9FF.toInt(),
                    destructiveText = 0xFFFFD3DF.toInt(),
                    destructiveFill = 0xAD7F294A.toInt(),
                    destructiveTextOnFill = 0xFFFFF7FA.toInt(),
                    confirmFill = 0xE6B52652.toInt(),
                    ripple = 0x4DE8F1FF,
                    destructiveRipple = 0x66FFD7E3,
                    editBadgeFill = 0xE53F58CA.toInt(),
                    editBadgeGlyph = 0xFFFFFFFF.toInt(),
                    iceGlow = 0x4D88D7FF,
                    lavenderGlow = 0x529B84FF,
                    rimHighlight = 0xE6FFFFFF.toInt(),
                    rimShadow = 0x8C030817.toInt(),
                )
            } else {
                PreviewPalette(
                    isDark = false,
                    panelStart = 0xCFF7FAFF.toInt(),
                    panelEnd = 0xC9F3F0FF.toInt(),
                    panelOutline = 0x997480C4.toInt(),
                    shadow = 0x38332C78,
                    textPrimary = 0xFF1B1930.toInt(),
                    textSecondary = 0xFF4C4868.toInt(),
                    closeFill = 0xE8FFFFFF.toInt(),
                    closeGlyph = 0xFF2F2A50.toInt(),
                    thumbnailFill = 0xD1F6F8FF.toInt(),
                    thumbnailOutline = 0x8A7380C4.toInt(),
                    neutralFill = 0xBAFFFFFF.toInt(),
                    neutralText = 0xFF28243F.toInt(),
                    accentFill = 0xBF8A9BFF.toInt(),
                    accentText = 0xFF24184F.toInt(),
                    destructiveText = 0xFF7B1738.toInt(),
                    destructiveFill = 0xB8FFDCE6.toInt(),
                    destructiveTextOnFill = 0xFFFFF8FA.toInt(),
                    confirmFill = 0xEBB52850.toInt(),
                    ripple = 0x46515FC8,
                    destructiveRipple = 0x52C32858,
                    editBadgeFill = 0xE54A5AC9.toInt(),
                    editBadgeGlyph = 0xFFFFFFFF.toInt(),
                    iceGlow = 0x668AD8FF,
                    lavenderGlow = 0x6D9A82FF,
                    rimHighlight = 0xF2FFFFFF.toInt(),
                    rimShadow = 0x45323A73,
                )
            }
        }
    }
}

private enum class PreviewGlyph { EDIT }

private class GlyphView(
    context: Context,
    private val glyph: PreviewGlyph,
    tint: Int,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = tint
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val unit = minOf(width, height) / 24f
        val centerX = width / 2f
        val centerY = height / 2f
        when (glyph) {
            PreviewGlyph.EDIT -> {
                paint.strokeWidth = maxOf(1.55f * density, unit)
                fun x(value: Float) = centerX + (value - 12f) * unit
                fun y(value: Float) = centerY + (value - 12f) * unit
                canvas.drawLine(x(5f), y(19f), x(7f), y(13f), paint)
                canvas.drawLine(x(7f), y(13f), x(15.5f), y(4.5f), paint)
                canvas.drawLine(x(15.5f), y(4.5f), x(19.5f), y(8.5f), paint)
                canvas.drawLine(x(19.5f), y(8.5f), x(11f), y(17f), paint)
                canvas.drawLine(x(11f), y(17f), x(5f), y(19f), paint)
                canvas.drawLine(x(13.5f), y(6.5f), x(17.5f), y(10.5f), paint)
            }
        }
    }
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

    private var fillShader: Shader? = null
    private var iceGlowShader: Shader? = null
    private var lavenderGlowShader: Shader? = null
    private var topSheenShader: Shader? = null
    private var diagonalSheenShader: Shader? = null
    private var bottomShadeShader: Shader? = null
    private var outerRimColor = 0
    private var innerRimShader: Shader? = null
    private var bottomRimShader: Shader? = null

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

        val baseShader = fillShader ?: return
        fillPaint.shader = baseShader
        fillPaint.style = Paint.Style.FILL
        fillPaint.alpha = drawAlpha
        drawGlassShape(canvas, fillPaint)

        detailPaint.style = Paint.Style.FILL
        detailPaint.alpha = drawAlpha
        detailPaint.shader = iceGlowShader
        drawGlassShape(canvas, detailPaint)
        detailPaint.shader = lavenderGlowShader
        drawGlassShape(canvas, detailPaint)
        detailPaint.shader = topSheenShader
        drawGlassShape(canvas, detailPaint)
        detailPaint.shader = diagonalSheenShader
        drawGlassShape(canvas, detailPaint)
        detailPaint.shader = bottomShadeShader
        drawGlassShape(canvas, detailPaint)

        if (pressed) {
            detailPaint.shader = null
            detailPaint.color = withAlpha(palette.rimHighlight, 25)
            detailPaint.alpha = drawAlpha
            drawGlassShape(canvas, detailPaint)
        }

        val outerStroke = 1.15f * density
        rimPaint.shader = null
        rimPaint.color = outerRimColor
        rimPaint.alpha = drawAlpha
        rimPaint.strokeWidth = outerStroke
        drawGlassStroke(canvas, outerStroke / 2f, rimPaint)

        val innerStroke = 0.72f * density
        rimPaint.shader = innerRimShader
        rimPaint.alpha = drawAlpha
        rimPaint.strokeWidth = innerStroke
        drawGlassStroke(canvas, 1.25f * density + innerStroke / 2f, rimPaint)

        val bottomStroke = 0.8f * density
        rimPaint.shader = bottomRimShader
        rimPaint.alpha = drawAlpha
        rimPaint.strokeWidth = bottomStroke
        drawGlassStroke(canvas, 1.1f * density + bottomStroke / 2f, rimPaint)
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

        val rawStart = when (role) {
            GlassRole.PANEL -> palette.panelStart
            GlassRole.THUMBNAIL -> palette.thumbnailFill
            GlassRole.BADGE -> palette.editBadgeFill
            GlassRole.CLOSE -> palette.closeFill
            GlassRole.NEUTRAL -> palette.neutralFill
            GlassRole.ACCENT -> palette.accentFill
            GlassRole.DESTRUCTIVE -> palette.destructiveFill
            GlassRole.CONFIRM -> palette.confirmFill
        }
        val rawEnd = if (role == GlassRole.PANEL) {
            palette.panelEnd
        } else {
            blendRgb(rawStart, palette.panelEnd, if (palette.isDark) 0.20f else 0.14f)
        }
        val startColor = glassColor(rawStart)
        val endColor = glassColor(rawEnd)
        val topColor = if (pressed) blendRgb(startColor, Color.WHITE, 0.10f) else startColor
        val bottomColor = if (pressed) blendRgb(endColor, Color.WHITE, 0.06f) else endColor
        fillShader = LinearGradient(
            left,
            top,
            right,
            bottom,
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP,
        )

        val glowStrength = when (role) {
            GlassRole.PANEL -> 1f
            GlassRole.THUMBNAIL -> 0.55f
            GlassRole.BADGE -> 0.86f
            GlassRole.CLOSE -> 0.78f
            GlassRole.NEUTRAL -> 0.64f
            GlassRole.ACCENT -> 0.82f
            GlassRole.DESTRUCTIVE -> 0.68f
            GlassRole.CONFIRM -> 0.50f
        } * (if (palette.isDark) 0.70f else 1f) *
            0.84f
        val pressGlow = if (pressed) 1.08f else 1f
        val iceColor = scaleAlpha(palette.iceGlow, glowStrength * pressGlow)
        val lavenderColor = scaleAlpha(palette.lavenderGlow, glowStrength * pressGlow)
        val glowRadius = maxOf(width, height).coerceAtLeast(1f) *
            (if (shape == GlassShape.CIRCLE) 0.72f else 0.94f)
        iceGlowShader = RadialGradient(
            left + width * 0.16f,
            top + height * 0.06f,
            glowRadius,
            iceColor,
            withAlpha(iceColor, 0),
            Shader.TileMode.CLAMP,
        )
        lavenderGlowShader = RadialGradient(
            left + width * 0.88f,
            top + height * 0.92f,
            glowRadius * 0.9f,
            lavenderColor,
            withAlpha(lavenderColor, 0),
            Shader.TileMode.CLAMP,
        )

        val baseSheen = when (role) {
            GlassRole.PANEL -> if (palette.isDark) 44 else 112
            GlassRole.THUMBNAIL -> if (palette.isDark) 32 else 48
            GlassRole.BADGE -> if (palette.isDark) 62 else 142
            GlassRole.CLOSE -> if (palette.isDark) 56 else 124
            GlassRole.NEUTRAL -> if (palette.isDark) 32 else 78
            GlassRole.ACCENT -> if (palette.isDark) 34 else 106
            GlassRole.DESTRUCTIVE -> if (palette.isDark) 30 else 88
            GlassRole.CONFIRM -> if (palette.isDark) 38 else 96
        }
        val pressSheen = if (pressed) (if (palette.isDark) 14 else 24) else 0
        val sheenAlpha = (baseSheen + pressSheen).coerceIn(0, 255)
        val sheenColor = withAlpha(palette.rimHighlight, sheenAlpha)
        topSheenShader = LinearGradient(
            left,
            top,
            left + width * 0.30f,
            top + height * 0.62f,
            intArrayOf(
                sheenColor,
                scaleAlpha(sheenColor, 0.22f),
                withAlpha(sheenColor, 0),
            ),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP,
        )
        val streakColor = withAlpha(sheenColor, (sheenAlpha * 0.28f).roundToInt())
        diagonalSheenShader = LinearGradient(
            left,
            top,
            left + width * 0.75f,
            top + height * 0.50f,
            intArrayOf(
                withAlpha(streakColor, 0),
                streakColor,
                withAlpha(streakColor, 0),
            ),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP,
        )

        val shadeScale = 0.66f * (if (pressed) 0.76f else 1f)
        val shadeColor = scaleAlpha(palette.rimShadow, shadeScale)
        bottomShadeShader = LinearGradient(
            left,
            top + height * 0.54f,
            left,
            bottom,
            withAlpha(shadeColor, 0),
            shadeColor,
            Shader.TileMode.CLAMP,
        )

        val baseRim = when (role) {
            GlassRole.THUMBNAIL -> palette.thumbnailOutline
            GlassRole.BADGE, GlassRole.CONFIRM -> palette.rimHighlight
            else -> palette.panelOutline
        }
        val rimBoost = 24 + if (pressed) 22 else 0
        outerRimColor = withAlpha(baseRim, Color.alpha(baseRim) + rimBoost)

        val innerAlpha = when (role) {
            GlassRole.PANEL -> 150
            GlassRole.THUMBNAIL -> 110
            GlassRole.BADGE -> 190
            GlassRole.CLOSE -> 170
            GlassRole.NEUTRAL -> 135
            GlassRole.ACCENT -> 165
            GlassRole.DESTRUCTIVE -> 140
            GlassRole.CONFIRM -> 190
        } + if (pressed) 20 else 0
        val innerColor = withAlpha(palette.rimHighlight, innerAlpha)
        innerRimShader = LinearGradient(
            left,
            top,
            right,
            bottom,
            innerColor,
            withAlpha(innerColor, innerAlpha / 5),
            Shader.TileMode.CLAMP,
        )

        val bounceColor = scaleAlpha(palette.iceGlow, 1.05f)
        bottomRimShader = LinearGradient(
            left,
            top,
            left,
            bottom,
            withAlpha(bounceColor, 0),
            bounceColor,
            Shader.TileMode.CLAMP,
        )

        cacheDirty = false
        cachedPressed = pressed
    }

    private fun glassColor(color: Int): Int {
        val pressBoost = if (pressed) 10 else 0
        return withAlpha(color, Color.alpha(color) + pressBoost)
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

private fun blendRgb(base: Int, target: Int, fraction: Float): Int {
    val factor = fraction.coerceIn(0f, 1f)
    fun blendChannel(from: Int, to: Int): Int =
        (from + (to - from) * factor).roundToInt().coerceIn(0, 255)
    return Color.argb(
        Color.alpha(base),
        blendChannel(Color.red(base), Color.red(target)),
        blendChannel(Color.green(base), Color.green(target)),
        blendChannel(Color.blue(base), Color.blue(target)),
    )
}
