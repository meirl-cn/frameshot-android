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
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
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
    private val timeout = Runnable {
        val root = card ?: return@Runnable
        val draft = activeDraft
        if (draftPending && draft != null) {
            // An unanswered preview-first draft folds away but stays in the pending queue so
            // the user can resume it from the notification or after unlocking the device.
            draftPending = false
            scope.launch(Dispatchers.Main.immediate) {
                runCatching { onDeferDraft(draft) }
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
    private var entryAnimatedViews: List<View> = emptyList()
    private var screenBackdrop: Bitmap? = null
    private var backdropCrop: Bitmap? = null
    private var backdropKey: String? = null

    val isShowing: Boolean
        get() = card != null && !closing

    fun show(
        screenshot: AutomaticScreenshot,
        thumbnail: Bitmap?,
        glassSettings: PreviewGlassSettings,
        backdropBitmap: Bitmap? = null,
    ): Boolean {
        if (!context.canShowScreenshotPreview()) {
            if (backdropBitmap != null && !backdropBitmap.isRecycled) backdropBitmap.recycle()
            return false
        }
        dismiss(animated = false, rescan = false)
        screenBackdrop = backdropBitmap
        persistentPreview = screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST
        draftPending = persistentPreview
        activeDraft = screenshot.takeIf { persistentPreview }

        val palette = PreviewPalette.forContext(context)
        val glass = glassSettings.normalized()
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
        val panel = FrameLayout(context).apply {
            val radius = dpf(glass.cornerRadiusDp)
            outlineProvider = roundedOutlineProvider(radius)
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
        val backdropView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            colorFilter = ColorMatrixColorFilter(backdropColorMatrix())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.INVISIBLE
            isClickable = false
            isFocusable = false
        }
        panel.addView(
            backdropView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        val panelRadius = dpf(glass.cornerRadiusDp)
        val glassSurface = View(context).apply {
            background = LiquidGlassDrawable(
                palette = palette,
                settings = glass,
                role = GlassRole.PANEL,
                shape = GlassShape.ROUNDED,
                cornerRadius = panelRadius,
                density = density,
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }
        panel.addView(
            glassSurface,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, dp(11), dp(11))
        }
        panel.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePanelBackdrop(panel, backdropView, backdropBitmap, glass)
        }

        val previewFirst = screenshot.mode == AutoScreenshotMode.PREVIEW_FIRST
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
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = "关闭截图预览"
            isClickable = true
            isFocusable = true
            background = circularRipple(palette, glass, GlassRole.CLOSE, palette.ripple)
            addPressMotion(0.86f, pressedRotation = -90f)
            setOnClickListener {
                if (previewFirst && draftPending) {
                    // Closing only hides the floating preview. The draft remains pending until
                    // the user explicitly discards it or confirms save in the editor.
                    draftPending = false
                    handler.removeCallbacks(timeout)
                    scope.launch(Dispatchers.Main.immediate) {
                        runCatching { onDeferDraft(screenshot) }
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
        content.addView(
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
            if (card !== root || closing) return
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
                addPressScale(0.975f)
                setOnClickListener { open(edit = true) }
            }
            val editBadge = ImageView(context).apply {
                setImageResource(R.drawable.ic_preview_edit)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = LiquidGlassDrawable(
                    palette = palette,
                    settings = glass,
                    role = GlassRole.BADGE,
                    shape = GlassShape.CIRCLE,
                    cornerRadius = dpf(12f),
                    density = density,
                )
                elevation = dpf(3f * glass.shadowStrength)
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
            content.addView(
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

        fun resetHeader() {
            updateHeader(initialTitle, initialSubtitle, initialSubtitleColor)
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
                            palette.errorText,
                            palette.errorText,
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
                    draftPending = previewFirst
                    if (card === root && !closing) {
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
                glass,
                GlassRole.ACCENT,
                palette.ripple,
            ) { saveDraft() }
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_edit,
                "编辑",
                palette,
                glass,
                GlassRole.NEUTRAL,
                palette.ripple,
            ) { open(edit = true) }
        } else {
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_edit,
                "编辑",
                palette,
                glass,
                GlassRole.ACCENT,
                palette.ripple,
            ) { open(edit = true) }
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_view,
                "查看",
                palette,
                glass,
                GlassRole.NEUTRAL,
                palette.ripple,
            ) { open(edit = false) }
        }
        primaryActionButtons += actions.addAction(
            R.drawable.ic_preview_delete,
            "删除",
            palette,
            glass,
            GlassRole.DESTRUCTIVE,
            palette.ripple,
        ) {
            if (!deleting && !saving) {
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
            glass,
            GlassRole.NEUTRAL,
            palette.ripple,
        ) {
            if (!deleting && !saving) {
                resetHeader()
                switchActionRow(toConfirm = false, animate = true)
                moveTimeout()
            }
        }
        confirmActionButtons += confirmActions.addAction(
            R.drawable.ic_preview_confirm,
            "确认删除",
            palette,
            glass,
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
        content.addView(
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
            clearBackdropBitmaps()
            return false
        }
        card = root
        panel.post {
            if (card === root) {
                updatePanelBackdrop(panel, backdropView, backdropBitmap, glass)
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
        backdropView: ImageView,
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
            val reduction = 2f + frost * 12f
            val softWidth = (width / reduction).roundToInt().coerceIn(1, width)
            val softHeight = (height / reduction).roundToInt().coerceIn(1, height)
            val scaled = Bitmap.createScaledBitmap(crop, softWidth, softHeight, true)
            if (scaled !== crop && !crop.isRecycled) crop.recycle()
            scaled
        }.getOrNull() ?: return

        val previous = backdropCrop
        backdropCrop = softened
        backdropView.setImageBitmap(softened)
        (backdropView.drawable as? BitmapDrawable)?.setFilterBitmap(true)
        backdropView.visibility = View.VISIBLE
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

    fun dismiss(animated: Boolean = true, rescan: Boolean = true) {
        handler.removeCallbacks(timeout)
        val root = card ?: return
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
        settings: PreviewGlassSettings,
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
            background = buttonRipple(palette, settings, role, rippleColor)
            addPressScale(0.92f)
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
        settings: PreviewGlassSettings,
        role: GlassRole,
        rippleColor: Int,
    ): RippleDrawable {
        val radius = dp(ACTION_RADIUS_DP)
        val inset = dp(2)
        val content = LiquidGlassDrawable(
            palette = palette,
            settings = settings,
            role = role,
            shape = GlassShape.ROUNDED,
            cornerRadius = radius.toFloat(),
            density = context.resources.displayMetrics.density,
        )
        return RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            InsetDrawable(content, inset),
            InsetDrawable(rounded(0xFFFFFFFF.toInt(), ACTION_RADIUS_DP), inset),
        )
    }

    private fun circularRipple(
        palette: PreviewPalette,
        settings: PreviewGlassSettings,
        role: GlassRole,
        rippleColor: Int,
    ): RippleDrawable {
        val inset = dp(7)
        val content = InsetDrawable(
            LiquidGlassDrawable(
                palette = palette,
                settings = settings,
                role = role,
                shape = GlassShape.CIRCLE,
                cornerRadius = dpf(17f),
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
        const val ACTION_RADIUS_DP = 14
        const val THUMBNAIL_MAX_INNER_WIDTH_DP = 152f
        const val THUMBNAIL_MAX_INNER_HEIGHT_DP = 142f
        const val THUMBNAIL_MIN_INNER_SIDE_DP = 52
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
        const val PRESS_OUT_DURATION_MS = 330L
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
        fun forContext(context: Context): PreviewPalette {
            val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            return if (dark) {
                PreviewPalette(
                    isDark = true,
                    glassTint = 0xFF1A2C4A.toInt(),
                    panelOutline = 0xFFF3F7FF.toInt(),
                    shadow = 0xC2000207.toInt(),
                    textPrimary = 0xFFF8FAFD.toInt(),
                    textSecondary = 0xFFD6DDE8.toInt(),
                    successText = 0xFF76E2B8.toInt(),
                    warningText = 0xFFFFD27C.toInt(),
                    errorText = 0xFFFFA0B5.toInt(),
                    closeGlyph = 0xFFF7F9FD.toInt(),
                    ripple = 0x52EAF2FF,
                    destructiveRipple = 0x66FFD7E3,
                )
            } else {
                PreviewPalette(
                    isDark = false,
                    glassTint = 0xFF8FB4F0.toInt(),
                    panelOutline = 0xFFFFFFFF.toInt(),
                    shadow = 0x4D161B24,
                    textPrimary = 0xFF151922.toInt(),
                    textSecondary = 0xFF4D5665.toInt(),
                    successText = 0xFF137A58.toInt(),
                    warningText = 0xFF9B5A07.toInt(),
                    errorText = 0xFFB12548.toInt(),
                    closeGlyph = 0xFF242A35.toInt(),
                    ripple = 0x46536D9A,
                    destructiveRipple = 0x50C72B4E,
                )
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

        fillPaint.shader = null
        fillPaint.color = baseFillColor
        fillPaint.style = Paint.Style.FILL
        fillPaint.alpha = drawAlpha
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
                (18 + 18 * settings.highlightStrength).roundToInt(),
            )
            detailPaint.alpha = drawAlpha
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

        val bottomStroke = (0.58f + 0.30f * settings.refractionStrength) * density
        rimPaint.shader = bottomRimShader
        rimPaint.alpha = drawAlpha
        rimPaint.strokeWidth = bottomStroke
        drawGlassStroke(canvas, 1.05f * density + bottomStroke / 2f, rimPaint)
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
            GlassRole.PANEL -> 0.76f
            GlassRole.THUMBNAIL -> 0.66f
            GlassRole.BADGE -> 0.58f
            GlassRole.CLOSE -> 0.56f
            GlassRole.NEUTRAL -> 0.42f
            GlassRole.ACCENT -> 0.52f
            GlassRole.DESTRUCTIVE -> 0.48f
            GlassRole.CONFIRM -> 0.58f
        }
        val tintRgb = when (role) {
            GlassRole.ACCENT -> if (palette.isDark) 0xFF5B86EB.toInt() else 0xFF4A78DD.toInt()
            GlassRole.DESTRUCTIVE -> if (palette.isDark) 0xFFDD536C.toInt() else 0xFFD14964.toInt()
            GlassRole.CONFIRM -> if (palette.isDark) 0xFFE13B5A.toInt() else 0xFFC72A4C.toInt()
            else -> palette.glassTint
        }
        val densityValue = (
            settings.glassDensity * 0.72f + if (pressed) 0.05f else 0f
        ).coerceIn(0f, 0.82f)
        baseFillColor = withAlpha(
            tintRgb,
            (densityValue * roleScale * 255f).roundToInt().coerceIn(0, 255),
        )

        val highlight = settings.highlightStrength.coerceIn(0f, 1f)
        val refraction = settings.refractionStrength.coerceIn(0f, 1f)
        val bright = palette.panelOutline
        val darkEdge = if (palette.isDark) 0xFF020305.toInt() else 0xFF3E4C61.toInt()
        val pressBoost = if (pressed) 1f else 0f

        val sheenPeak = (
            (if (palette.isDark) 58f else 96f) * highlight + pressBoost * 10f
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

        val bottomAlpha = (
            (if (palette.isDark) 108f else 78f) * refraction
        ).roundToInt().coerceIn(0, 255)
        val bottomColor = withAlpha(darkEdge, bottomAlpha)
        bottomRimShader = LinearGradient(
            left,
            top,
            left,
            bottom,
            withAlpha(bottomColor, 0),
            bottomColor,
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
    setSaturation(1.34f)
    postConcat(
        ColorMatrix(
            floatArrayOf(
                1.03f, 0f, 0f, 0f, 4f,
                0f, 1.02f, 0f, 0f, 3f,
                0f, 0f, 1.05f, 0f, 2f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )
}
