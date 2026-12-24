package com.frameshot.app

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.function.Consumer

@Composable
internal fun FrameShotWindowSystemBars(window: Window) {
    val lightBars = MaterialTheme.colorScheme.background.luminance() > 0.45f
    FrameShotSystemBarsEffect(window = window, lightBars = lightBars)
}

@Composable
internal fun FrameShotDialogSystemBars(lightBars: Boolean, blurBehind: Boolean = false): Boolean {
    val window = LocalView.current.findDialogWindow()
    FrameShotSystemBarsEffect(
        window = window,
        lightBars = lightBars,
    )
    return if (window != null && blurBehind) GlassDialogBackdrop(window) else false
}

@Composable
private fun GlassDialogBackdrop(window: Window): Boolean {
    val radius = with(LocalDensity.current) { 18.dp.roundToPx() }
    var blurred by remember(window) { mutableStateOf(false) }
    DisposableEffect(window, radius) {
        val dimFlag = WindowManager.LayoutParams.FLAG_DIM_BEHIND
        val restoreDim = (window.attributes.flags and dimFlag) != 0
        window.clearFlags(dimFlag)
        val clearBlur = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            window.decorView.isHardwareAccelerated
        ) {
            startDialogBlur(window, radius) { blurred = it }
        } else null
        onDispose {
            clearBlur?.invoke()
            if (restoreDim) window.addFlags(dimFlag)
        }
    }
    return blurred
}

@RequiresApi(Build.VERSION_CODES.S)
private fun startDialogBlur(window: Window, radius: Int, onAvailability: (Boolean) -> Unit): (() -> Unit)? {
    val manager = window.context.getSystemService(WindowManager::class.java) ?: return null
    val blurFlag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
    val previousFlag = (window.attributes.flags and blurFlag) != 0
    val previousRadius = window.attributes.blurBehindRadius
    window.addFlags(blurFlag)
    window.attributes = window.attributes.apply { blurBehindRadius = radius }
    val listener = Consumer<Boolean> { enabled -> onAvailability(enabled) }
    manager.addCrossWindowBlurEnabledListener(window.context.mainExecutor, listener)
    return {
        manager.removeCrossWindowBlurEnabledListener(listener)
        window.attributes = window.attributes.apply { blurBehindRadius = previousRadius }
        if (!previousFlag) window.clearFlags(blurFlag)
    }
}

@Composable
private fun FrameShotSystemBarsEffect(
    window: Window?,
    lightBars: Boolean,
) {
    if (window == null) return
    val decorView = window.decorView
    val controller = remember(window, decorView) {
        WindowCompat.getInsetsController(window, decorView)
    }

    DisposableEffect(window, decorView, controller, lightBars) {
        val applyBars = Runnable {
            window.applyFrameShotSystemBarsTransparency()
            controller.applyFrameShotSystemBars(lightBars)
        }
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) applyBars.run()
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                view.post(applyBars)
            }

            override fun onViewDetachedFromWindow(view: View) = Unit
        }

        decorView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        decorView.addOnAttachStateChangeListener(attachListener)
        if (decorView.isAttachedToWindow) applyBars.run()

        onDispose {
            decorView.viewTreeObserver.takeIf { it.isAlive }
                ?.removeOnWindowFocusChangeListener(focusListener)
            decorView.removeOnAttachStateChangeListener(attachListener)
            decorView.removeCallbacks(applyBars)
        }
    }
}

@Suppress("DEPRECATION")
private fun Window.applyFrameShotSystemBarsTransparency() {
    statusBarColor = Color.TRANSPARENT
    navigationBarColor = Color.TRANSPARENT
    isStatusBarContrastEnforced = false
    isNavigationBarContrastEnforced = false
}

private fun View.findDialogWindow(): Window? {
    var current: View? = this
    while (current != null) {
        if (current is DialogWindowProvider) return current.window
        current = current.parent as? View
    }
    return null
}

private fun WindowInsetsControllerCompat.applyFrameShotSystemBars(lightBars: Boolean) {
    isAppearanceLightStatusBars = lightBars
    isAppearanceLightNavigationBars = lightBars
    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    // Keep both system bars visible; the app content remains edge-to-edge behind them.
    show(WindowInsetsCompat.Type.systemBars())
}
