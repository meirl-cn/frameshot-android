package com.frameshot.app

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * Builds system-mediated screenshot cleanup actions.
 *
 * On Android 11+, MediaStore owns the confirmation dialog, so the app does not need broad
 * storage access merely to ask the user to delete an original screenshot.
 */
internal object ScreenshotCleanup {
    fun deleteConfirmationIntent(context: Context, uri: Uri): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val resolver = (context.applicationContext ?: context).contentResolver
        return runCatching {
            MediaStore.createDeleteRequest(resolver, listOf(uri))
        }.getOrNull()
    }
}
