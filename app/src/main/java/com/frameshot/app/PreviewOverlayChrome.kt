package com.frameshot.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal class PreviewOverlayChrome(
    context: Context,
    previewFirst: Boolean,
    thumbnail: Bitmap?,
    glass: PreviewGlassSettings,
    private val palette: PreviewPalette,
    initialTitle: String,
    initialSubtitle: String,
    initialSubtitleColor: Int,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onClose()
        fun onSave()
        fun onEdit()
        fun onView()
        fun onDelete()
        fun onCancelDelete()
        fun onConfirmDelete()
    }

    private val density = context.resources.displayMetrics.density
    val backdropLayer: LayerDrawable
    private val actionDock: FrameLayout
    private val actions = LinearLayout(context)
    private val confirmActions = LinearLayout(context)
    private val primaryActionButtons = mutableListOf<View>()
    private val confirmActionButtons = mutableListOf<View>()

    val root: FrameLayout = FrameLayout(context).apply {
        setPadding(
            dp(SHADOW_ROOM_DP),
            dp(SHADOW_ROOM_DP),
            dp(SHADOW_ROOM_DP),
            dp(SHADOW_ROOM_DP),
        )
        clipToPadding = false
        clipChildren = false
    }
    val panel: LinearLayout
    val title: TextView
    val subtitle: TextView
    val closeButton: ImageView
    val thumbnailButton: ImageView?
    val dragHandle: View

    private var entryPrepared = false

    init {
        val panelRadius = glass.cornerRadiusDp * density
        val panelGlass = LiquidGlassDrawable(
            palette = palette,
            settings = glass,
            role = GlassRole.PANEL,
            shape = GlassShape.ROUNDED,
            cornerRadius = panelRadius,
            density = density,
        )
        backdropLayer = LayerDrawable(
            arrayOf(
                android.graphics.drawable.ColorDrawable(Color.TRANSPARENT),
                panelGlass,
            ),
        ).apply {
            setLayerGravity(0, Gravity.FILL)
            setLayerGravity(1, Gravity.FILL)
        }
        panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = backdropLayer
            setPadding(dp(11), 0, dp(11), dp(10))
            outlineProvider = roundedOutlineProvider(panelRadius)
            clipToOutline = true
            elevation = 10f * density * glass.shadowStrength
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

        title = label(context, initialTitle, palette.textPrimary, 14f).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            enableAutoSize(12, 14)
        }
        subtitle = label(context, initialSubtitle, initialSubtitleColor, 10.5f, medium = false).apply {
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
        closeButton = ImageView(context).apply {
            setImageResource(R.drawable.ic_close_glass)
            imageTintList = ColorStateList.valueOf(palette.textPrimary)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(14), dp(14), dp(14), dp(14))
            contentDescription = "关闭截图预览"
            isClickable = true
            isFocusable = true
            val lens = InsetDrawable(
                LiquidGlassDrawable(
                    palette = palette,
                    settings = glass,
                    role = GlassRole.CLOSE,
                    shape = GlassShape.CIRCLE,
                    cornerRadius = 0f,
                    density = density,
                ),
                dp(4),
            )
            val mask = InsetDrawable(
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFFFFFFF.toInt())
                },
                dp(4),
            )
            background = RippleDrawable(
                ColorStateList.valueOf(palette.ripple),
                lens,
                mask,
            )
            addPressMotion(0.96f)
            setOnClickListener { callbacks.onClose() }
        }
        dragHandle = LinearLayout(context).apply {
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
            dragHandle,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        thumbnailButton = thumbnail?.let { bitmap ->
            val previewAspect = bitmap.width.toFloat() /
                bitmap.height.coerceAtLeast(1).toFloat()
            val imageWidthDp: Float
            val imageHeightDp: Float
            if (previewAspect >= THUMBNAIL_MAX_WIDTH_DP / THUMBNAIL_MAX_HEIGHT_DP) {
                imageWidthDp = THUMBNAIL_MAX_WIDTH_DP
                imageHeightDp = THUMBNAIL_MAX_WIDTH_DP / previewAspect
            } else {
                imageHeightDp = THUMBNAIL_MAX_HEIGHT_DP
                imageWidthDp = THUMBNAIL_MAX_HEIGHT_DP * previewAspect
            }
            val widthDp = imageWidthDp.roundToInt().coerceAtLeast(THUMBNAIL_MIN_SIDE_DP)
            val heightDp = imageHeightDp.roundToInt().coerceAtLeast(THUMBNAIL_MIN_SIDE_DP)
            ImageView(context).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
                val radius = 18f * density
                outlineProvider = roundedOutlineProvider(radius)
                clipToOutline = true
                foreground = roundedRipple(palette.ripple, radius, insetDp = 0)
                contentDescription = "编辑加壳截图"
                isClickable = true
                isFocusable = true
                addPressMotion(0.975f)
                setOnClickListener { callbacks.onEdit() }
            }.also { image ->
                panel.addView(
                    image,
                    LinearLayout.LayoutParams(dp(widthDp), dp(heightDp)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = dp(10)
                    },
                )
            }
        }

        actions.orientation = LinearLayout.HORIZONTAL
        confirmActions.orientation = LinearLayout.HORIZONTAL
        confirmActions.visibility = View.GONE

        if (previewFirst) {
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_save,
                "保存",
                palette,
                PreviewActionTone.NEUTRAL,
                palette.ripple,
            ) { callbacks.onSave() }
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_edit,
                "编辑",
                palette,
                PreviewActionTone.NEUTRAL,
                palette.ripple,
            ) { callbacks.onEdit() }
        } else {
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_edit,
                "编辑",
                palette,
                PreviewActionTone.NEUTRAL,
                palette.ripple,
            ) { callbacks.onEdit() }
            primaryActionButtons += actions.addAction(
                R.drawable.ic_preview_view,
                "查看",
                palette,
                PreviewActionTone.NEUTRAL,
                palette.ripple,
            ) { callbacks.onView() }
        }
        primaryActionButtons += actions.addAction(
            R.drawable.ic_preview_delete,
            "删除",
            palette,
            PreviewActionTone.NEUTRAL,
            palette.destructiveRipple,
        ) { callbacks.onDelete() }
        confirmActionButtons += confirmActions.addAction(
            R.drawable.ic_preview_cancel,
            "取消删除",
            palette,
            PreviewActionTone.NEUTRAL,
            palette.ripple,
        ) { callbacks.onCancelDelete() }
        confirmActionButtons += confirmActions.addAction(
            R.drawable.ic_preview_confirm,
            "确认删除",
            palette,
            PreviewActionTone.ERROR,
            palette.destructiveRipple,
        ) { callbacks.onConfirmDelete() }

        actionDock = FrameLayout(context).apply {
            val radius = 26f * density
            background = LiquidGlassDrawable(
                palette = palette,
                settings = glass,
                role = GlassRole.DOCK,
                shape = GlassShape.ROUNDED,
                cornerRadius = radius,
                density = density,
            )
            outlineProvider = roundedOutlineProvider(radius)
            clipToOutline = true
            clipChildren = true
            setPadding(dp(4), dp(3), dp(4), dp(3))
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
            actionDock,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(DOCK_HEIGHT_DP),
            ),
        )
    }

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
                    subtitle.translationY = 3f * density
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

    fun showDeleteConfirmation(animate: Boolean) {
        switchActionRow(toConfirm = true, animate)
    }

    fun showPrimaryActions(animate: Boolean) {
        switchActionRow(toConfirm = false, animate)
    }

    fun setControlsEnabled(enabled: Boolean) {
        listOf(primaryActionButtons, confirmActionButtons).flatten().forEach { button ->
            button.apply {
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.5f
            }
        }
        closeButton.isEnabled = enabled
        closeButton.alpha = if (enabled) 1f else 0.5f
        thumbnailButton?.isEnabled = enabled
        thumbnailButton?.alpha = if (enabled) 1f else 0.7f
    }

    fun prepareEntryAnimation() {
        entryPrepared = true
        root.alpha = 0f
        root.translationY = 6f * density
    }

    fun playEntryAnimation() {
        if (!entryPrepared) {
            root.alpha = 1f
            root.translationY = 0f
            return
        }
        entryPrepared = false
        if (!animationsEnabled()) {
            root.alpha = 1f
            root.translationY = 0f
            return
        }
        root.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(ENTRY_DURATION_MS)
            .setInterpolator(DecelerateInterpolator(1.35f))
            .start()
    }

    fun cancelEntryAnimation() {
        entryPrepared = false
        root.animate().cancel()
    }

    private fun switchActionRow(toConfirm: Boolean, animate: Boolean) {
        val incoming = if (toConfirm) confirmActions else actions
        val outgoing = if (toConfirm) actions else confirmActions
        outgoing.animate().cancel()
        incoming.animate().cancel()
        outgoing.visibility = View.GONE
        outgoing.alpha = 1f
        incoming.visibility = View.VISIBLE
        if (animate && animationsEnabled()) {
            incoming.alpha = 0f
            incoming.animate().alpha(1f)
                .setDuration(ROW_SWITCH_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            incoming.alpha = 1f
        }
    }

    private fun LinearLayout.addAction(
        iconRes: Int,
        description: String,
        palette: PreviewPalette,
        tone: PreviewActionTone,
        rippleColor: Int,
        action: () -> Unit,
    ): ImageView {
        val button = ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(palette.actionTint(tone))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(14), dp(13), dp(14), dp(13))
            contentDescription = description
            isClickable = true
            isFocusable = true
            background = roundedRipple(rippleColor, 21f * density, insetDp = 2)
            addPressMotion(0.94f)
            setOnClickListener { action() }
        }
        addView(
            button,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f),
        )
        return button
    }

    private fun label(
        context: Context,
        value: String,
        color: Int,
        size: Float,
        medium: Boolean = true,
    ) = TextView(context).apply {
        text = value
        gravity = Gravity.CENTER
        setTextColor(color)
        textSize = size
        typeface = android.graphics.Typeface.create(
            if (medium) "sans-serif-medium" else "sans-serif",
            android.graphics.Typeface.NORMAL,
        )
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

    @SuppressLint("ClickableViewAccessibility")
    private fun View.addPressMotion(pressedScale: Float) {
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (view.isEnabled) {
                    animatePress(view, pressedScale, PRESS_IN_DURATION_MS)
                }
                MotionEvent.ACTION_UP -> {
                    if (view.isEnabled && view.isPressed) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    }
                    animatePress(view, 1f, PRESS_OUT_DURATION_MS)
                }
                MotionEvent.ACTION_CANCEL -> animatePress(view, 1f, PRESS_OUT_DURATION_MS)
            }
            false
        }
    }

    private fun animatePress(view: View, scale: Float, duration: Long) {
        view.animate().cancel()
        if (!animationsEnabled()) {
            view.scaleX = scale
            view.scaleY = scale
            return
        }
        view.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .start()
    }

    private fun roundedRipple(
        rippleColor: Int,
        radiusPx: Float,
        insetDp: Int,
    ): RippleDrawable {
        val mask = InsetDrawable(
            GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                cornerRadius = radiusPx
            },
            dp(insetDp),
        )
        return RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask)
    }

    private fun roundedOutlineProvider(radiusPx: Float) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun animationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()
    private fun dp(value: Int): Int = (value * density).roundToInt()

    private companion object {
        const val SHADOW_ROOM_DP = 8
        const val DOCK_HEIGHT_DP = 52
        const val THUMBNAIL_MAX_WIDTH_DP = 172f
        const val THUMBNAIL_MAX_HEIGHT_DP = 146f
        const val THUMBNAIL_MIN_SIDE_DP = 56
        const val ENTRY_DURATION_MS = 190L
        const val ROW_SWITCH_DURATION_MS = 130L
        const val HEADER_FADE_DURATION_MS = 130L
        const val SUBTITLE_DURATION_MS = 145L
        const val PRESS_IN_DURATION_MS = 65L
        const val PRESS_OUT_DURATION_MS = 150L
    }
}

private enum class PreviewActionTone {
    NEUTRAL,
    ERROR,
}

private fun PreviewPalette.actionTint(tone: PreviewActionTone): Int = when (tone) {
    PreviewActionTone.ERROR -> errorText
    PreviewActionTone.NEUTRAL -> textPrimary
}
