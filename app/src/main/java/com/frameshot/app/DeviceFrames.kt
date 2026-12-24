package com.frameshot.app

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.util.Log
import java.io.IOException

internal data class DeviceArtwork(
    val bitmap: Bitmap,
    val aperture: RectF,
    val hasCamera: Boolean,
    val apertureCornerRadius: Float,
)

class DeviceFrames internal constructor(assets: AssetManager) {
    private val frames = listOf(
        ArtworkSpec(DeviceTemplate.IQOO_NEO5, "iqoo_neo5.png", RectF(25f, 27f, 578f, 1321f), true),
        ArtworkSpec(DeviceTemplate.PIXEL_9, "pixel_9.png", RectF(32f, 32f, 685f, 1532f)),
        ArtworkSpec(DeviceTemplate.IQOO_NEO5_LITE, "iqoo_neo5_lite.png", RectF(35f, 39f, 679f, 1498f)),
        ArtworkSpec(
            DeviceTemplate.IPHONE_15, "iphone_15.png", RectF(35f, 30f, 642f, 1333f),
            hasCamera = true, apertureCornerRadius = 80f,
        ),
        ArtworkSpec(DeviceTemplate.GALAXY_S24_ULTRA, "galaxy_s24_ultra.png", RectF(26f, 27f, 640f, 1317f), true),
    ).mapNotNull { spec ->
        val image = try {
            assets.open("device/${spec.fileName}").use { BitmapFactory.decodeStream(it) }
        } catch (error: IOException) {
            Log.w("FrameShot", "Cannot load device artwork ${spec.fileName}", error)
            null
        }
        image?.let { spec.template to DeviceArtwork(it, spec.aperture, spec.hasCamera, spec.apertureCornerRadius) }
    }.toMap()

    internal operator fun get(template: DeviceTemplate): DeviceArtwork? = frames[template]

    private data class ArtworkSpec(
        val template: DeviceTemplate,
        val fileName: String,
        val aperture: RectF,
        val hasCamera: Boolean = false,
        val apertureCornerRadius: Float = 0f,
    )
}
