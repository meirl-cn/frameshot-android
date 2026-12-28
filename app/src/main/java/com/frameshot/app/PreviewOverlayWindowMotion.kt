package com.frameshot.app

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager

@Suppress("RtlHardcoded")
internal class PreviewOverlayWindowMotion(
    private val context: Context,
    private val windows: WindowManager,
    private val root: View,
    private val params: WindowManager.LayoutParams,
    private val shadowRoomPx: Int,
    private val edgeMarginPx: Int,
    private val onDragStart: () -> Unit,
    private val onDragEnd: () -> Unit,
    private val onDragCancel: () -> Unit,
    private val onPositionSettled: () -> Unit = {},
) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val shadowRoom = shadowRoomPx.coerceAtLeast(0)
    private val edgeMargin = edgeMarginPx.coerceAtLeast(0)

    private var dragHandle: View? = null
    private var attached = false
    private var enabled = true
    private var initialPositionApplied = false
    private var tracking = false
    private var dragging = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downRawX = 0f
    private var downRawY = 0f
    private var startWindowX = 0
    private var startWindowY = 0

    private val refreshPosition = Runnable { refreshPositionNow() }

    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        refreshPositionNow()
    }
    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        refreshPositionNow()
    }

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (!attached) return
            val wasDragging = dragging
            finishTouch()
            if (wasDragging) onDragCancel()
            root.removeCallbacks(refreshPosition)
            root.post(refreshPosition)
        }

        override fun onLowMemory() = Unit
    }

    private val dragTouchListener = View.OnTouchListener { _, event ->
        if (!attached || !enabled) return@OnTouchListener false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginTouch(event)
            MotionEvent.ACTION_MOVE -> updateTouch(event)
            MotionEvent.ACTION_POINTER_UP -> cancelIfActivePointer(event)
            MotionEvent.ACTION_UP -> finishActiveTouch(event)
            MotionEvent.ACTION_CANCEL -> cancelTouch()
            else -> tracking
        }
    }

    init {
        params.gravity = Gravity.LEFT or Gravity.TOP
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach(dragHandle: View) {
        if (attached && this.dragHandle === dragHandle) return
        if (attached) detach()
        this.dragHandle = dragHandle
        attached = true
        initialPositionApplied = false
        dragHandle.setOnTouchListener(dragTouchListener)
        root.addOnLayoutChangeListener(layoutListener)
        root.viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
        context.registerComponentCallbacks(componentCallbacks)
        root.removeCallbacks(refreshPosition)
        root.post(refreshPosition)
    }

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        if (enabled || (!tracking && !dragging)) return
        val wasDragging = dragging
        finishTouch()
        if (wasDragging) onDragCancel()
    }

    fun settleIntoBounds() {
        refreshPositionNow()
    }

    fun detach() {
        if (!attached) return
        root.removeCallbacks(refreshPosition)
        root.removeOnLayoutChangeListener(layoutListener)
        root.viewTreeObserver.removeOnGlobalLayoutListener(globalLayoutListener)
        finishTouch()
        dragHandle?.setOnTouchListener(null)
        runCatching { context.unregisterComponentCallbacks(componentCallbacks) }
        dragHandle = null
        attached = false
        initialPositionApplied = false
    }

    private fun beginTouch(event: MotionEvent): Boolean {
        finishTouch()
        if (root.width <= 0 || root.height <= 0) return false
        val pointerIndex = event.actionIndex
        tracking = true
        activePointerId = event.getPointerId(pointerIndex)
        downRawX = event.getRawX(pointerIndex)
        downRawY = event.getRawY(pointerIndex)
        startWindowX = params.x
        startWindowY = params.y
        return true
    }

    private fun updateTouch(event: MotionEvent): Boolean {
        if (!tracking) return false
        val pointerIndex = event.findPointerIndex(activePointerId)
        if (pointerIndex < 0) {
            cancelTouch()
            return true
        }
        val rawX = event.getRawX(pointerIndex)
        val rawY = event.getRawY(pointerIndex)
        val deltaX = rawX - downRawX
        val deltaY = rawY - downRawY
        if (!dragging) {
            if (deltaX * deltaX + deltaY * deltaY < touchSlop * touchSlop) return true
            dragging = true
            dragHandle?.parent?.requestDisallowInterceptTouchEvent(true)
            onDragStart()
            if (!attached || !dragging || !enabled) return true
        }
        moveWindow(
            startWindowX + deltaX.toInt(),
            startWindowY + deltaY.toInt(),
        )
        return true
    }

    private fun finishActiveTouch(event: MotionEvent): Boolean {
        if (!tracking) return false
        if (dragging) {
            val pointerIndex = event.findPointerIndex(activePointerId)
            if (pointerIndex >= 0) {
                moveWindow(
                    startWindowX + (event.getRawX(pointerIndex) - downRawX).toInt(),
                    startWindowY + (event.getRawY(pointerIndex) - downRawY).toInt(),
                )
            }
        }
        val wasDragging = dragging
        finishTouch()
        if (wasDragging) onDragEnd()
        return true
    }

    private fun cancelIfActivePointer(event: MotionEvent): Boolean {
        if (!tracking) return false
        val pointerId = event.getPointerId(event.actionIndex)
        if (pointerId == activePointerId) cancelTouch()
        return true
    }

    private fun cancelTouch(): Boolean {
        val wasDragging = dragging
        finishTouch()
        if (wasDragging) onDragCancel()
        return true
    }

    private fun finishTouch() {
        tracking = false
        dragging = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        dragHandle?.parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun refreshPositionNow() {
        if (!attached) return
        val windowWidth = root.width
        val windowHeight = root.height
        if (windowWidth <= 0 || windowHeight <= 0) return
        val safeBounds = currentSafeBounds() ?: return
        val minX = safeBounds.left + edgeMargin - shadowRoom
        val maxX = safeBounds.right - edgeMargin - (windowWidth - shadowRoom)
        val minY = safeBounds.top + edgeMargin - shadowRoom
        val maxY = safeBounds.bottom - edgeMargin - (windowHeight - shadowRoom)
        var targetX = params.x
        var targetY = params.y
        if (!initialPositionApplied) {
            targetX = minX
            targetY = maxY
            initialPositionApplied = true
        }
        val moved = moveWindow(
            clampAxis(targetX, minX, maxX),
            clampAxis(targetY, minY, maxY),
            safeBounds,
        )
        if (moved) onPositionSettled()
    }

    private fun moveWindow(
        x: Int,
        y: Int,
        safeBounds: Rect? = currentSafeBounds(),
    ): Boolean {
        val bounds = safeBounds ?: return false
        val minX = bounds.left + edgeMargin - shadowRoom
        val maxX = bounds.right - edgeMargin - (root.width - shadowRoom)
        val minY = bounds.top + edgeMargin - shadowRoom
        val maxY = bounds.bottom - edgeMargin - (root.height - shadowRoom)
        val safeX = clampAxis(x, minX, maxX)
        val safeY = clampAxis(y, minY, maxY)
        if (params.x == safeX && params.y == safeY) return false
        params.x = safeX
        params.y = safeY
        if (!root.isAttachedToWindow) return true
        runCatching { windows.updateViewLayout(root, params) }
        return true
    }

    private fun clampAxis(value: Int, minimum: Int, maximum: Int): Int {
        if (minimum <= maximum) return value.coerceIn(minimum, maximum)
        return ((minimum.toLong() + maximum.toLong()) / 2L).toInt()
    }

    private fun currentSafeBounds(): Rect? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windows.currentWindowMetrics
            val bounds = Rect(metrics.bounds)
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or
                    WindowInsets.Type.mandatorySystemGestures(),
            )
            // Overlay window parameters are relative to the inset-aware parent frame. Return
            // a local safe rectangle so x/y do not count status and navigation bars twice.
            val safeWidth = bounds.width() - insets.left - insets.right
            val safeHeight = bounds.height() - insets.top - insets.bottom
            if (safeWidth > 0 && safeHeight > 0) {
                return Rect(0, 0, safeWidth, safeHeight)
            }
        }
        val visibleFrame = Rect()
        root.getWindowVisibleDisplayFrame(visibleFrame)
        if (visibleFrame.width() > 0 && visibleFrame.height() > root.height) {
            return Rect(0, 0, visibleFrame.width(), visibleFrame.height())
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windows.defaultDisplay.getRealMetrics(metrics)
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) return null
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

}
