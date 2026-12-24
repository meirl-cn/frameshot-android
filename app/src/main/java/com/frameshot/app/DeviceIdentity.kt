package com.frameshot.app

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

@Suppress("DEPRECATION")
internal fun Context.localDevice(): LocalDevice {
    val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val sizes = buildSet {
        display?.mode?.let { mode -> add(ScreenSize.from(mode.physicalWidth, mode.physicalHeight)) }
        if (display != null) {
            val logical = Point()
            display.getRealSize(logical)
            if (logical.x > 0 && logical.y > 0) add(ScreenSize.from(logical.x, logical.y))
        }
    }
    return LocalDevice(Build.MANUFACTURER, Build.MODEL, Build.DEVICE, sizes)
}
