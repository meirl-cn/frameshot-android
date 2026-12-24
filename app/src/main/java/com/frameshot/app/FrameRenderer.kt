package com.frameshot.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** All bitmaps needed by [FrameRenderer.draw]. The renderer never owns or recycles them. */
data class RenderInput(
    val source: Bitmap,
    val background: Bitmap? = null,
    val customFrame: Bitmap? = null,
    val blurredSource: Bitmap? = null,
    val deviceFrames: DeviceFrames? = null,
)

/**
 * Shared Canvas renderer for the Compose live preview and the offscreen exporter.
 *
 * Every dimension is derived from the supplied canvas width/height, so the same drawing code
 * produces identical layouts at preview size and at 4K. Callers should pass a canvas whose
 * width/height match `EditorState.canvasAspect(sourceWidth, sourceHeight)`.
 *
 * A transparent backdrop draws no background pixels, allowing a preview Canvas to keep its
 * checkerboard underneath. Offscreen export targets should therefore start as transparent.
 */
object FrameRenderer {
    private const val DEFAULT_BLUR_EDGE = 512
    private const val SHARP_BLUR_EDGE = 1024
    private const val SAMPLE_EDGE = 48
    private const val GRAIN_TILE_SIZE = 192
    private const val CAMERA_DIAGONALS = 2.0
    private const val MAX_CORNER_DEPTH_DEVIATION = 0.28

    private val paintFlags = Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG
    private val bitmapFlags = paintFlags or Paint.FILTER_BITMAP_FLAG

    private val grainTile: Bitmap by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val count = GRAIN_TILE_SIZE * GRAIN_TILE_SIZE
        val pixels = IntArray(count)
        val random = java.util.Random(0x4652414DL)
        for (i in 0 until count) {
            val value = random.nextInt(256)
            pixels[i] = Color.argb(255, value, value, value)
        }
        Bitmap.createBitmap(pixels, GRAIN_TILE_SIZE, GRAIN_TILE_SIZE, Bitmap.Config.ARGB_8888)
    }

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        state: EditorState,
        images: RenderInput,
    ) {
        if (width <= 0f || height <= 0f || !width.isFinite() || !height.isFinite()) return
        if (images.source.width <= 0 || images.source.height <= 0) return

        val save = canvas.save()
        canvas.clipRect(0f, 0f, width, height)

        drawBackground(canvas, width, height, state, images)

        val sourceAspect = images.source.width.toFloat() / images.source.height.toFloat()
        val tiltMatrix = buildTiltMatrix(width, height, state)
        if (tiltMatrix == null) {
            drawForeground(canvas, width, height, state, images, sourceAspect)
        } else {
            val foregroundSave = canvas.save()
            canvas.concat(tiltMatrix)
            drawForeground(canvas, width, height, state, images, sourceAspect)
            canvas.restoreToCount(foregroundSave)
        }

        canvas.restoreToCount(save)
    }

    private fun drawForeground(
        canvas: Canvas,
        width: Float,
        height: Float,
        state: EditorState,
        images: RenderInput,
        sourceAspect: Float,
    ) {
        when (state.template) {
            DeviceTemplate.CUSTOM -> {
                val frame = images.customFrame?.takeUnless { it.isRecycled }
                if (frame != null && frame.width > 0 && frame.height > 0) {
                    drawCustomDevice(canvas, width, height, state, images, frame)
                } else {
                    // A missing custom asset should still leave the editor useful.
                    drawStandardDevice(
                        canvas, width, height, state, images, sourceAspect, DeviceTemplate.ANDROID,
                    )
                }
            }
            else -> {
                val frame = images.deviceFrames?.get(state.template)?.takeIf { state.realisticFrame }
                if (frame != null) {
                    drawRealisticDevice(canvas, width, height, state, images, sourceAspect, frame)
                } else {
                    drawStandardDevice(canvas, width, height, state, images, sourceAspect, state.template)
                }
            }
        }
    }

    /**
     * Analytic projective transform for a planar card pitched around X and yawed around Y.
     *
     * Positive `tiltX` brings the bottom edge closer to the viewer; positive `tiltY` brings
     * the left edge closer. The camera distance scales with the canvas diagonal so preview
     * and high-resolution exports produce identical composition. When an offset pushes the
     * subject far from the canvas, the distance is increased to keep the homogeneous
     * denominator strictly positive and bounded at every visible canvas corner.
     */
    internal fun buildTiltMatrix(width: Float, height: Float, state: EditorState): Matrix? {
        val tiltX = normalizedTiltDegrees(state.tiltX)
        val tiltY = normalizedTiltDegrees(state.tiltY)
        if (tiltX == 0f && tiltY == 0f) return null
        if (!state.offsetX.isFinite() || !state.offsetY.isFinite()) return null

        val centerX = width.toDouble() * (0.5 + state.offsetX.toDouble())
        val centerY = height.toDouble() * (0.5 + state.offsetY.toDouble())
        if (!centerX.isFinite() || !centerY.isFinite()) return null

        val radiansX = tiltX.toDouble() * PI / 180.0
        val radiansY = tiltY.toDouble() * PI / 180.0
        val sinX = sin(radiansX)
        val cosX = cos(radiansX)
        val sinY = sin(radiansY)
        val cosY = cos(radiansY)

        val maxCornerRadius = maxOf(
            hypot(centerX, centerY),
            hypot(width.toDouble() - centerX, centerY),
            hypot(centerX, height.toDouble() - centerY),
            hypot(width.toDouble() - centerX, height.toDouble() - centerY),
        )
        val perspectiveNorm = hypot(sinY, sinX * cosY)
        if (!perspectiveNorm.isFinite() || perspectiveNorm <= 0.0) return null

        val baseDistance = CAMERA_DIAGONALS * hypot(width.toDouble(), height.toDouble())
        val baseDeviation = perspectiveNorm * maxCornerRadius / baseDistance
        val cameraDistance = if (baseDeviation > MAX_CORNER_DEPTH_DEVIATION) {
            perspectiveNorm * maxCornerRadius / MAX_CORNER_DEPTH_DEVIATION
        } else {
            baseDistance
        }
        if (!cameraDistance.isFinite() || cameraDistance <= 0.0) return null

        // Rotate around X (pitch) then Y (yaw), project with z toward the viewer, and
        // express the homography in canvas coordinates around the subject center.
        val g = sinY / cameraDistance
        val h = -sinX * cosY / cameraDistance
        val a = cosY
        val b = sinX * sinY
        val e = cosX
        val denomAtOrigin = 1.0 - g * centerX - h * centerY
        if (!denomAtOrigin.isFinite() || denomAtOrigin <= 0.0) return null

        val normalize = 1.0 / denomAtOrigin
        val values = floatArrayOf(
            ((a + centerX * g) * normalize).toFloat(),
            ((b + centerX * h) * normalize).toFloat(),
            ((centerX * denomAtOrigin - a * centerX - b * centerY) * normalize).toFloat(),
            ((centerY * g) * normalize).toFloat(),
            ((e + centerY * h) * normalize).toFloat(),
            ((centerY * denomAtOrigin - e * centerY) * normalize).toFloat(),
            (g * normalize).toFloat(),
            (h * normalize).toFloat(),
            1f,
        )
        if (values.any { !it.isFinite() }) return null
        return Matrix().apply { setValues(values) }
    }

    /**
     * Produces a soft, memory-bounded version of [source] suitable for a full-canvas backdrop.
     * The result is capped at 512 px on its longest edge and is a fresh software bitmap.
     */
    fun blurSource(source: Bitmap, strength: Float): Bitmap {
        val safeStrength = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 0f
        val sw = source.width.coerceAtLeast(1)
        val sh = source.height.coerceAtLeast(1)
        val edgeLimit = if (safeStrength <= 0.001f) SHARP_BLUR_EDGE else DEFAULT_BLUR_EDGE
        val ratio = min(1f, edgeLimit.toFloat() / max(sw, sh).toFloat())
        val w = max(1, (sw * ratio).roundToInt())
        val h = max(1, (sh * ratio).roundToInt())

        val working = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val workingCanvas = Canvas(working)
        val copyPaint = Paint(bitmapFlags)
        workingCanvas.drawBitmap(source, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), copyPaint)

        if (safeStrength <= 0.001f || (w <= 2 && h <= 2)) return working

        val pixels = IntArray(w * h)
        working.getPixels(pixels, 0, w, 0, 0, w, h)
        val scratch = IntArray(w * h)
        val radius = max(1, (safeStrength * min(w, h) * 0.065f).roundToInt())

        // Three separable box passes closely approximate a Gaussian blur while staying fast in Kotlin.
        repeat(3) {
            boxBlurHorizontal(pixels, scratch, w, h, radius)
            boxBlurVertical(scratch, pixels, w, h, radius)
        }
        working.setPixels(pixels, 0, w, 0, 0, w, h)
        return working
    }

    /**
     * Extracts two opaque gradient stops from [source]. Colours are gently normalised so even
     * flat screenshots yield a usable, designed-looking backdrop palette.
     */
    fun extractColors(source: Bitmap): List<Int> {
        val sw = source.width
        val sh = source.height
        if (sw <= 0 || sh <= 0) return DEFAULT_GRADIENT.toList()

        val ratio = min(1f, SAMPLE_EDGE.toFloat() / max(sw, sh).toFloat())
        val w = max(1, (sw * ratio).roundToInt())
        val h = max(1, (sh * ratio).roundToInt())
        val sample = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val sampleCanvas = Canvas(sample)
        sampleCanvas.drawBitmap(
            source,
            null,
            RectF(0f, 0f, w.toFloat(), h.toFloat()),
            Paint(bitmapFlags),
        )
        val pixels = IntArray(w * h)
        sample.getPixels(pixels, 0, w, 0, 0, w, h)
        sample.recycle()

        val rs = FloatArray(pixels.size)
        val gs = FloatArray(pixels.size)
        val bs = FloatArray(pixels.size)
        var count = 0
        var minLum = Float.MAX_VALUE
        var maxLum = -1f
        var darkSeed = -1
        var lightSeed = -1

        for (pixel in pixels) {
            if (Color.alpha(pixel) < 32) continue
            val r = Color.red(pixel).toFloat()
            val g = Color.green(pixel).toFloat()
            val b = Color.blue(pixel).toFloat()
            rs[count] = r
            gs[count] = g
            bs[count] = b
            val lum = 0.213f * r + 0.715f * g + 0.072f * b
            if (lum < minLum) {
                minLum = lum
                darkSeed = count
            }
            if (lum > maxLum) {
                maxLum = lum
                lightSeed = count
            }
            count++
        }
        if (count == 0) return DEFAULT_GRADIENT.toList()

        var c0r = rs[darkSeed]
        var c0g = gs[darkSeed]
        var c0b = bs[darkSeed]
        var c1r = rs[lightSeed]
        var c1g = gs[lightSeed]
        var c1b = bs[lightSeed]

        // If the image is essentially one colour, split the initial centroids around its luminance.
        if (abs(minLum - maxLum) < 6f) {
            c0r = (c0r * 0.78f).coerceAtLeast(0f)
            c0g = (c0g * 0.78f).coerceAtLeast(0f)
            c0b = (c0b * 0.78f).coerceAtLeast(0f)
            c1r = (c1r * 1.08f + 12f).coerceAtMost(255f)
            c1g = (c1g * 1.08f + 12f).coerceAtMost(255f)
            c1b = (c1b * 1.08f + 12f).coerceAtMost(255f)
        }

        var iteration = 0
        while (iteration < 9) {
            var s0r = 0f; var s0g = 0f; var s0b = 0f; var n0 = 0
            var s1r = 0f; var s1g = 0f; var s1b = 0f; var n1 = 0
            for (i in 0 until count) {
                val r = rs[i]; val g = gs[i]; val b = bs[i]
                val d0 = sq(r - c0r) + sq(g - c0g) + sq(b - c0b)
                val d1 = sq(r - c1r) + sq(g - c1g) + sq(b - c1b)
                if (d0 <= d1) {
                    s0r += r; s0g += g; s0b += b; n0++
                } else {
                    s1r += r; s1g += g; s1b += b; n1++
                }
            }
            val next0r = if (n0 > 0) s0r / n0 else c0r
            val next0g = if (n0 > 0) s0g / n0 else c0g
            val next0b = if (n0 > 0) s0b / n0 else c0b
            val next1r = if (n1 > 0) s1r / n1 else c1r
            val next1g = if (n1 > 0) s1g / n1 else c1g
            val next1b = if (n1 > 0) s1b / n1 else c1b
            val moved = abs(next0r - c0r) + abs(next0g - c0g) + abs(next0b - c0b) +
                abs(next1r - c1r) + abs(next1g - c1g) + abs(next1b - c1b)
            c0r = next0r; c0g = next0g; c0b = next0b
            c1r = next1r; c1g = next1g; c1b = next1b
            iteration++
            if (moved < 0.8f) break
        }

        val lum0 = 0.213f * c0r + 0.715f * c0g + 0.072f * c0b
        val lum1 = 0.213f * c1r + 0.715f * c1g + 0.072f * c1b
        val darkRgb: Int
        val lightRgb: Int
        if (lum0 <= lum1) {
            darkRgb = Color.rgb(c0r.roundToInt(), c0g.roundToInt(), c0b.roundToInt())
            lightRgb = Color.rgb(c1r.roundToInt(), c1g.roundToInt(), c1b.roundToInt())
        } else {
            darkRgb = Color.rgb(c1r.roundToInt(), c1g.roundToInt(), c1b.roundToInt())
            lightRgb = Color.rgb(c0r.roundToInt(), c0g.roundToInt(), c0b.roundToInt())
        }

        val first = stylizeBackdropColor(darkRgb, darkRole = true)
        var second = stylizeBackdropColor(lightRgb, darkRole = false)
        if (colorDistance(first, second) < 46) {
            val hsv = FloatArray(3)
            Color.colorToHSV(second, hsv)
            hsv[0] = (hsv[0] + 26f) % 360f
            hsv[1] = (hsv[1] + 0.06f).coerceAtMost(0.74f)
            hsv[2] = (hsv[2] + 0.07f).coerceAtMost(0.9f)
            second = Color.HSVToColor(hsv)
        }
        return listOf(first, second)
    }

    // ---------------------------------------------------------------------------------------------
    // Background
    // ---------------------------------------------------------------------------------------------

    private fun drawBackground(
        canvas: Canvas,
        width: Float,
        height: Float,
        state: EditorState,
        images: RenderInput,
    ) {
        if (state.background == Backdrop.TRANSPARENT) return

        val paint = Paint(bitmapFlags)
        if (abs(state.brightness) > 0.0005f || abs(state.saturation - 1f) > 0.0005f) {
            paint.colorFilter = ColorMatrixColorFilter(buildBackgroundMatrix(state))
        }

        when (state.background) {
            Backdrop.SOLID -> {
                paint.color = state.color
                canvas.drawRect(0f, 0f, width, height, paint)
            }
            Backdrop.GRADIENT -> {
                val angle = if (state.gradientAngle.isFinite()) state.gradientAngle else 0f
                val radians = angle.toDouble() * PI / 180.0
                val dx = cos(radians).toFloat()
                val dy = sin(radians).toFloat()
                val cx = width * 0.5f
                val cy = height * 0.5f
                val extent = 0.5f * (width * abs(dx) + height * abs(dy))
                paint.shader = LinearGradient(
                    cx - dx * extent,
                    cy - dy * extent,
                    cx + dx * extent,
                    cy + dy * extent,
                    state.gradientStart,
                    state.gradientEnd,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, width, height, paint)
            }
            Backdrop.PHOTO -> {
                paint.color = state.color
                canvas.drawRect(0f, 0f, width, height, paint)
                val photo = images.background?.takeUnless { it.isRecycled }
                if (photo != null && photo.width > 0 && photo.height > 0) {
                    drawBitmapInRect(
                        canvas, photo, RectF(0f, 0f, width, height), ImageFit.FILL, paint,
                    )
                }
            }
            Backdrop.BLUR -> {
                paint.color = state.color
                canvas.drawRect(0f, 0f, width, height, paint)
                val blurBitmap = images.blurredSource?.takeUnless { it.isRecycled }
                    ?: blurSource(images.source, state.blur)
                if (blurBitmap.width > 0 && blurBitmap.height > 0) {
                    drawBitmapInRect(
                        canvas, blurBitmap, RectF(0f, 0f, width, height), ImageFit.FILL, paint,
                    )
                }
            }
            Backdrop.TRANSPARENT -> Unit
        }

        drawGrain(canvas, width, height, state.grain)
    }

    private fun buildBackgroundMatrix(state: EditorState): ColorMatrix {
        val sat = state.saturation.coerceIn(0f, 2f)
        val inv = 1f - sat
        val offset = state.brightness.coerceIn(-0.5f, 0.5f) * 255f
        val matrix = floatArrayOf(
            0.213f * inv + sat, 0.715f * inv, 0.072f * inv, 0f, offset,
            0.213f * inv, 0.715f * inv + sat, 0.072f * inv, 0f, offset,
            0.213f * inv, 0.715f * inv, 0.072f * inv + sat, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        )
        return ColorMatrix(matrix)
    }

    private fun drawGrain(canvas: Canvas, width: Float, height: Float, grain: Float) {
        val amount = grain.coerceIn(0f, 1f)
        if (amount <= 0.001f) return
        val shortSide = min(width, height)
        val scale = max(0.25f, shortSide * 0.42f / GRAIN_TILE_SIZE)
        val shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        shader.setLocalMatrix(Matrix().apply { setScale(scale, scale) })
        val paint = Paint(paintFlags).apply {
            this.shader = shader
            alpha = (amount * 150f).roundToInt().coerceIn(0, 255)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
        }
        canvas.drawRect(0f, 0f, width, height, paint)
    }

    // ---------------------------------------------------------------------------------------------
    // Custom and bundled frame artwork
    // ---------------------------------------------------------------------------------------------

    private fun drawCustomDevice(
        canvas: Canvas,
        width: Float,
        height: Float,
        state: EditorState,
        images: RenderInput,
        customFrame: Bitmap,
    ) {
        val padding = state.padding.coerceIn(0f, 0.6f)
        val availW = width * (1f - padding)
        val availH = height * (1f - padding)
        val frameW0 = customFrame.width.toFloat()
        val frameH0 = customFrame.height.toFloat()
        val baseScale = min(availW / frameW0, availH / frameH0)
        val unitScale = baseScale * state.scale.coerceIn(0.05f, 6f)
        val frameW = frameW0 * unitScale
        val frameH = frameH0 * unitScale
        val cx = width * 0.5f + state.offsetX * width
        val cy = height * 0.5f + state.offsetY * height
        val frameRect = RectF(
            cx - frameW * 0.5f, cy - frameH * 0.5f,
            cx + frameW * 0.5f, cy + frameH * 0.5f,
        )
        val shortSide = min(width, height)
        val corner = min(frameW, frameH) * 0.12f * state.bodyCorner.coerceIn(0.05f, 2.5f)

        drawSoftShadow(
            canvas, cx, cy, frameW * 0.5f, frameH * 0.5f, corner,
            state.rotation, state, shortSide,
        )

        val edges = normalizedScreenEdges(state)
        val screenRect = RectF(
            frameRect.left + frameRect.width() * edges[0],
            frameRect.top + frameRect.height() * edges[1],
            frameRect.left + frameRect.width() * edges[2],
            frameRect.top + frameRect.height() * edges[3],
        )
        val screenShort = min(screenRect.width(), screenRect.height())
        val maxRadius = screenShort * 0.5f
        val screenRadius = (
            screenShort * 0.055f * state.screenCorner.coerceIn(0f, 2.5f)
            ).coerceIn(0f, maxRadius)
        val unit = max(1f, screenRect.width())

        val save = canvas.save()
        canvas.rotate(state.rotation, cx, cy)
        drawScreenContent(canvas, screenRect, screenRadius, state, images)
        drawScreenEdge(canvas, screenRect, screenRadius, unit, state.material)
        val framePaint = Paint(bitmapFlags)
        canvas.drawBitmap(customFrame, null, frameRect, framePaint)
        drawReflection(canvas, screenRect, screenRadius, state)
        canvas.restoreToCount(save)
    }

    private fun drawRealisticDevice(
        canvas: Canvas,
        width: Float,
        height: Float,
        state: EditorState,
        images: RenderInput,
        sourceAspect: Float,
        frame: DeviceArtwork,
    ) {
        val available = 1f - state.padding.coerceIn(0f, 0.6f)
        val aspect = state.template.orientedScreenAspect(sourceAspect)
        val landscape = aspect > 1f
        val portraitAspect = if (landscape) 1f / aspect else aspect
        val aperture = frame.aperture
        val widthCorrection = portraitAspect * aperture.height() / aperture.width()
        val naturalWidth = frame.bitmap.width * widthCorrection
        val naturalHeight = frame.bitmap.height.toFloat()
        val scale = available * state.scale.coerceIn(0.05f, 6f) * if (landscape) {
            min(width / naturalHeight, height / naturalWidth)
        } else {
            min(width / naturalWidth, height / naturalHeight)
        }
        val cx = width * (0.5f + state.offsetX)
        val cy = height * (0.5f + state.offsetY)
        val halfWidth = naturalWidth * scale / 2f
        val halfHeight = naturalHeight * scale / 2f
        val frameRect = RectF(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
        val xScale = scale * widthCorrection
        val portraitScreen = RectF(
            frameRect.left + aperture.left * xScale,
            frameRect.top + aperture.top * scale,
            frameRect.left + aperture.right * xScale,
            frameRect.top + aperture.bottom * scale,
        )
        val screen = if (landscape) {
            RectF(
                cx + cy - portraitScreen.bottom, cy + portraitScreen.left - cx,
                cx + cy - portraitScreen.top, cy + portraitScreen.right - cx,
            )
        } else portraitScreen
        val shortSide = min(screen.width(), screen.height())
        // The screen and its reflection share the aperture curve beneath the artwork.
        val screenRadius = frame.apertureCornerRadius * scale
        val frameRotation = if (landscape) 90f else 0f
        drawSoftShadow(
            canvas, cx, cy, halfWidth, halfHeight, halfWidth * 2f * baseBodyCorner(state.template),
            state.rotation + frameRotation, state, min(width, height),
        )

        val save = canvas.save()
        canvas.rotate(state.rotation, cx, cy)
        drawScreenContent(canvas, screen, screenRadius, state, images, state.template, edgeOverlap = scale * 2f)
        drawReflection(canvas, screen, screenRadius, state)
        if (!frame.hasCamera) {
            val lensOffset = shortSide * 0.061f
            val lensX = if (landscape) screen.right - lensOffset else screen.centerX()
            val lensY = if (landscape) screen.centerY() else screen.top + lensOffset
            drawPunchHole(canvas, lensX, lensY, shortSide * 0.017f, shortSide)
        }
        canvas.rotate(frameRotation, cx, cy)
        canvas.drawBitmap(frame.bitmap, null, frameRect, Paint(bitmapFlags))
        canvas.restoreToCount(save)
    }

    // ---------------------------------------------------------------------------------------------
    // Procedural phone and tablet frames
    // ---------------------------------------------------------------------------------------------

    private fun drawStandardDevice(
        canvas: Canvas,
        width: Float,
        height: Float,
        state: EditorState,
        images: RenderInput,
        sourceAspect: Float,
        template: DeviceTemplate,
    ) {
        val padding = state.padding.coerceIn(0f, 0.6f)
        val availW = width * (1f - padding)
        val availH = height * (1f - padding)
        if (availW <= 0f || availH <= 0f) return

        val screenAspect = resolveScreenAspect(template, sourceAspect)
        val bezelUnits = baseBezel(template) * state.bezel.coerceIn(0.15f, 3f)
        val bodyUnitsW = 1f + 2f * bezelUnits
        val bodyUnitsH = 1f / screenAspect + 2f * bezelUnits
        val fitUnit = min(availW / bodyUnitsW, availH / bodyUnitsH)
        if (!fitUnit.isFinite() || fitUnit <= 0f) return

        val unit = fitUnit * state.scale.coerceIn(0.05f, 6f)
        val cx = width * 0.5f + state.offsetX * width
        val cy = height * 0.5f + state.offsetY * height
        val bodyW = bodyUnitsW * unit
        val bodyH = bodyUnitsH * unit
        val bezelPx = bezelUnits * unit
        val screenW = unit
        val screenH = unit / screenAspect
        val bodyRect = RectF(
            cx - bodyW * 0.5f, cy - bodyH * 0.5f,
            cx + bodyW * 0.5f, cy + bodyH * 0.5f,
        )
        val screenRect = RectF(
            cx - screenW * 0.5f, cy - screenH * 0.5f,
            cx + screenW * 0.5f, cy + screenH * 0.5f,
        )
        val shortBody = min(bodyW, bodyH)
        val maxBodyRadius = shortBody * 0.5f
        val bodyRadius = (
            shortBody * baseBodyCorner(template) * state.bodyCorner.coerceIn(0.05f, 2.5f)
            ).coerceIn(0f, maxBodyRadius)
        val maxScreenRadius = min(screenW, screenH) * 0.5f
        val concentricScreen = (bodyRadius - bezelPx * 0.82f).coerceAtLeast(0f)
        val screenRadius = (
            concentricScreen * state.screenCorner.coerceIn(0f, 2.5f)
            ).coerceIn(0f, maxScreenRadius)

        drawSoftShadow(
            canvas, cx, cy, bodyW * 0.5f, bodyH * 0.5f, bodyRadius,
            state.rotation, state, min(width, height),
        )

        val save = canvas.save()
        canvas.rotate(state.rotation, cx, cy)
        if (state.showButtons) {
            drawSideButtons(canvas, bodyRect, bodyW, bodyH, unit, state, template)
        }
        drawBody(canvas, bodyRect, bodyRadius, state, unit)
        drawScreenContent(canvas, screenRect, screenRadius, state, images, template)
        drawScreenEdge(canvas, screenRect, screenRadius, unit, state.material)
        drawCutout(canvas, screenRect, unit, state.cutout, template)
        drawReflection(canvas, screenRect, screenRadius, state)
        canvas.restoreToCount(save)
    }

    private fun resolveScreenAspect(template: DeviceTemplate, sourceAspect: Float): Float {
        val src = if (sourceAspect.isFinite() && sourceAspect > 0f) sourceAspect else 0.5f
        return template.orientedScreenAspect(src)
    }

    private fun baseBezel(template: DeviceTemplate): Float = when (template) {
        DeviceTemplate.ANDROID -> 0.036f
        DeviceTemplate.PIXEL, DeviceTemplate.PIXEL_9 -> 0.040f
        DeviceTemplate.IQOO_NEO5, DeviceTemplate.IQOO_NEO5_LITE, DeviceTemplate.VIVO_STYLE -> 0.034f
        DeviceTemplate.VIVO_X100 -> 0.024f
        DeviceTemplate.GALAXY -> 0.031f
        DeviceTemplate.GALAXY_S24_ULTRA -> 0.024f
        DeviceTemplate.ISLAND -> 0.035f
        DeviceTemplate.IPHONE_15, DeviceTemplate.IPHONE_15_PRO_MAX -> 0.031f
        DeviceTemplate.XIAOMI_14, DeviceTemplate.REDMI_NOTE_13_PRO, DeviceTemplate.XIAOMI_STYLE -> 0.028f
        DeviceTemplate.OPPO_FIND_X7_ULTRA, DeviceTemplate.ONEPLUS_12, DeviceTemplate.OPPO_STYLE -> 0.020f
        DeviceTemplate.HUAWEI_PURA_70, DeviceTemplate.HONOR_MAGIC6_PRO, DeviceTemplate.HUAWEI_STYLE -> 0.026f
        DeviceTemplate.TABLET -> 0.046f
        DeviceTemplate.LONG -> 0.034f
        else -> 0.036f
    }

    private fun baseBodyCorner(template: DeviceTemplate): Float = when (template) {
        DeviceTemplate.ANDROID -> 0.120f
        DeviceTemplate.PIXEL, DeviceTemplate.PIXEL_9 -> 0.125f
        DeviceTemplate.IQOO_NEO5, DeviceTemplate.IQOO_NEO5_LITE, DeviceTemplate.VIVO_STYLE -> 0.106f
        DeviceTemplate.VIVO_X100 -> 0.128f
        DeviceTemplate.GALAXY -> 0.095f
        DeviceTemplate.GALAXY_S24_ULTRA -> 0.039f
        DeviceTemplate.ISLAND, DeviceTemplate.IPHONE_15, DeviceTemplate.IPHONE_15_PRO_MAX -> 0.145f
        DeviceTemplate.XIAOMI_14, DeviceTemplate.REDMI_NOTE_13_PRO, DeviceTemplate.XIAOMI_STYLE -> 0.120f
        DeviceTemplate.OPPO_FIND_X7_ULTRA, DeviceTemplate.ONEPLUS_12, DeviceTemplate.OPPO_STYLE -> 0.131f
        DeviceTemplate.HUAWEI_PURA_70, DeviceTemplate.HONOR_MAGIC6_PRO, DeviceTemplate.HUAWEI_STYLE -> 0.105f
        DeviceTemplate.TABLET -> 0.068f
        DeviceTemplate.LONG -> 0.115f
        else -> 0.120f
    }

    private fun drawBody(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        state: EditorState,
        unit: Float,
    ) {
        val base = state.frameColor
        val isMetal = state.material == FrameMaterial.METAL
        val fill = Paint(paintFlags).apply {
            shader = bodyGradient(rect, base, state.material)
        }
        canvas.drawRoundRect(rect, radius, radius, fill)

        // Clipped sheen adds material depth without bitmap allocations.
        val bodyClip = Path().apply {
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        val sheenSave = canvas.save()
        canvas.clipPath(bodyClip)
        val sheen = Paint(paintFlags)
        if (isMetal) {
            val band = LinearGradient(
                rect.left, rect.bottom, rect.right, rect.top,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(24, 255, 255, 255),
                    Color.argb(76, 255, 255, 255),
                    Color.argb(16, 255, 255, 255),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.20f, 0.34f, 0.45f, 0.65f),
                Shader.TileMode.CLAMP,
            )
            sheen.shader = band
            canvas.drawRect(rect, sheen)
        } else {
            val topLight = RadialGradient(
                rect.left + rect.width() * 0.24f,
                rect.top + rect.height() * 0.16f,
                max(rect.width(), rect.height()) * 0.76f,
                Color.argb(42, 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            sheen.shader = topLight
            canvas.drawRect(rect, sheen)
            sheen.shader = RadialGradient(
                rect.right - rect.width() * 0.12f,
                rect.bottom - rect.height() * 0.08f,
                max(rect.width(), rect.height()) * 0.72f,
                Color.argb(46, 0, 0, 0),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(rect, sheen)
        }
        canvas.restoreToCount(sheenSave)

        // Fine outer rim: bright on the lit corner, dark on the opposite side.
        val rimWidth = max(1.1f, unit * 0.006f)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = rimWidth
            shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(
                    Color.argb(if (isMetal) 165 else 100, 255, 255, 255),
                    Color.argb(if (isMetal) 46 else 28, 255, 255, 255),
                    Color.argb(if (isMetal) 125 else 95, 0, 0, 0),
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        val rimInset = rimWidth * 0.5f
        val rimRect = RectF(
            rect.left + rimInset, rect.top + rimInset,
            rect.right - rimInset, rect.bottom - rimInset,
        )
        canvas.drawRoundRect(rimRect, (radius - rimInset).coerceAtLeast(0f), (radius - rimInset).coerceAtLeast(0f), rim)

        // Inner bevel ring creates a crisp, machined edge just inside the outer silhouette.
        val bevelInset = max(1.6f, unit * 0.012f)
        if (rect.width() > bevelInset * 3f && rect.height() > bevelInset * 3f) {
            val bevelRect = RectF(
                rect.left + bevelInset, rect.top + bevelInset,
                rect.right - bevelInset, rect.bottom - bevelInset,
            )
            val bevelRadius = (radius - bevelInset).coerceAtLeast(0f)
            val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(0.9f, unit * 0.004f)
                shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(
                        Color.argb(if (isMetal) 62 else 38, 255, 255, 255),
                        Color.argb(0, 255, 255, 255),
                        Color.argb(if (isMetal) 110 else 72, 0, 0, 0),
                    ),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(bevelRect, bevelRadius, bevelRadius, bevel)
        }
    }

    private fun bodyGradient(rect: RectF, base: Int, material: FrameMaterial): Shader {
        return if (material == FrameMaterial.METAL) {
            LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(
                    darken(base, 0.56f),
                    darken(base, 0.28f),
                    lighten(base, 0.34f),
                    lighten(base, 0.66f),
                    base,
                    darken(base, 0.27f),
                    darken(base, 0.52f),
                ),
                floatArrayOf(0f, 0.12f, 0.25f, 0.33f, 0.53f, 0.79f, 1f),
                Shader.TileMode.CLAMP,
            )
        } else {
            LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(
                    lighten(base, 0.16f),
                    lighten(base, 0.055f),
                    base,
                    darken(base, 0.22f),
                ),
                floatArrayOf(0f, 0.27f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    private fun drawSideButtons(
        canvas: Canvas,
        body: RectF,
        bodyW: Float,
        bodyH: Float,
        unit: Float,
        state: EditorState,
        template: DeviceTemplate,
    ) {
        val protrusion = max(unit * 0.0085f, bodyW * 0.007f)
        val overlap = max(1.5f, unit * 0.007f)
        val rightX1 = body.right + protrusion
        val rightX0 = body.right - overlap
        val leftX0 = body.left - protrusion
        val leftX1 = body.left + overlap

        when (template) {
            DeviceTemplate.ISLAND, DeviceTemplate.IPHONE_15, DeviceTemplate.IPHONE_15_PRO_MAX -> {
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.265f, bodyH * 0.098f, state, unit)
                addButton(canvas, leftX0, leftX1, body.top + bodyH * 0.138f, bodyH * 0.032f, state, unit)
                addButton(canvas, leftX0, leftX1, body.top + bodyH * 0.193f, bodyH * 0.066f, state, unit)
                addButton(canvas, leftX0, leftX1, body.top + bodyH * 0.273f, bodyH * 0.066f, state, unit)
            }
            DeviceTemplate.TABLET -> {
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.055f, bodyH * 0.085f, state, unit)
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.158f, bodyH * 0.075f, state, unit)
            }
            DeviceTemplate.LONG -> {
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.145f, bodyH * 0.082f, state, unit)
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.252f, bodyH * 0.075f, state, unit)
            }
            else -> {
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.155f, bodyH * 0.118f, state, unit)
                addButton(canvas, rightX0, rightX1, body.top + bodyH * 0.292f, bodyH * 0.105f, state, unit)
            }
        }
    }

    private fun addButton(
        canvas: Canvas,
        x0: Float,
        x1: Float,
        top: Float,
        length: Float,
        state: EditorState,
        unit: Float,
    ) {
        val rect = RectF(x0, top, x1, top + length)
        val radius = min(rect.width(), rect.height()) * 0.5f
        val base = state.frameColor
        val isMetal = state.material == FrameMaterial.METAL
        val fill = Paint(paintFlags).apply {
            shader = if (isMetal) {
                LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(
                        darken(base, 0.38f),
                        lighten(base, 0.42f),
                        base,
                        darken(base, 0.42f),
                    ),
                    floatArrayOf(0f, 0.30f, 0.60f, 1f),
                    Shader.TileMode.CLAMP,
                )
            } else {
                LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(lighten(base, 0.10f), base, darken(base, 0.26f)),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(0.75f, unit * 0.0028f)
            color = Color.argb(if (isMetal) 80 else 42, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, radius, radius, edge)
    }

    private fun drawScreenContent(
        canvas: Canvas,
        screenRect: RectF,
        screenRadius: Float,
        state: EditorState,
        images: RenderInput,
        template: DeviceTemplate? = null,
        edgeOverlap: Float = 0f,
    ) {
        val clipRect = RectF(screenRect).apply { inset(-edgeOverlap, -edgeOverlap) }
        val clip = Path().apply {
            addRoundRect(clipRect, screenRadius, screenRadius, Path.Direction.CW)
        }
        val save = canvas.save()
        canvas.clipPath(clip)
        val backing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(6, 7, 10) }
        canvas.drawRect(clipRect, backing)
        val imagePaint = Paint(bitmapFlags)
        val imageRect = drawBitmapInRect(canvas, images.source, screenRect, state.fit, imagePaint)
        if (template != null && template != DeviceTemplate.LONG && imageRect != null) {
            drawHomeIndicator(canvas, screenRect, template.family, images.source, imageRect)
        }
        canvas.restoreToCount(save)
    }

    private fun drawHomeIndicator(
        canvas: Canvas,
        screen: RectF,
        family: DeviceFamily,
        source: Bitmap,
        imageRect: RectF,
    ) {
        val canSample = source.config != Bitmap.Config.HARDWARE
        if (canSample && hasVisibleHomeIndicator(source, screen, imageRect)) return

        val shortSide = min(screen.width(), screen.height())
        val widthFraction = when (family) {
            DeviceFamily.IPHONE -> 0.34f
            DeviceFamily.TABLET -> 0.19f
            else -> 0.27f
        }
        val halfWidth = shortSide * widthFraction * 0.5f
        val halfHeight = shortSide * (if (family == DeviceFamily.IPHONE) 0.0125f else 0.010f) * 0.5f
        val x = screen.centerX()
        val y = screen.bottom - shortSide * 0.02f - halfHeight
        val luminance = if (canSample) {
            (-2..2).sumOf { sample ->
                imageLuminanceAt(source, imageRect, x + halfWidth * sample * 0.4f, y).toDouble()
            } / 5.0
        } else 0.0
        val paint = Paint(paintFlags).apply {
            color = if (luminance > 0.19) Color.rgb(20, 20, 23) else Color.WHITE
        }
        canvas.drawRoundRect(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight, halfHeight, halfHeight, paint)
    }

    private fun imageLuminanceAt(bitmap: Bitmap, rect: RectF, x: Float, y: Float): Float {
        if (!rect.contains(x, y)) return 0f
        val px = ((x - rect.left) / rect.width() * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val py = ((y - rect.top) / rect.height() * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val color = bitmap.getPixel(px, py)
        return Color.luminance(color) * (Color.alpha(color) / 255f)
    }

    private fun hasVisibleHomeIndicator(source: Bitmap, screen: RectF, imageRect: RectF): Boolean {
        val edge = min(source.width, source.height)
        if (edge < 32) return false
        val center = source.width / 2
        val inner = (edge * 0.06f).roundToInt()
        val outer = (edge * 0.23f).roundToInt()
        val vertical = (edge * 0.018f).roundToInt()
        val firstRow = source.height - (edge * 0.06f).roundToInt()
        val visibleBottom = (screen.bottom - imageRect.top) / imageRect.height() * source.height
        val lastRow = min(source.height - 2, visibleBottom.toInt() - 1)

        // Look for a thin, neutral, centered shape near the bottom of the visible source.
        for (row in firstRow..lastRow step max(1, edge / 400)) {
            val color = source.getPixel(center, row)
            val red = Color.red(color)
            if (Color.alpha(color) < 200 || abs(red - Color.green(color)) > 24 || abs(red - Color.blue(color)) > 24) {
                continue
            }
            val luminance = Color.luminance(color)
            fun difference(x: Int, y: Int) = abs(Color.luminance(source.getPixel(x, y)) - luminance)
            if (difference(center, row - vertical) > 0.08f &&
                difference(center, min(row + vertical, source.height - 1)) > 0.08f &&
                difference(center - outer, row) > 0.08f && difference(center + outer, row) > 0.08f &&
                difference(center - inner, row) < 0.025f && difference(center + inner, row) < 0.025f
            ) return true
        }
        return false
    }

    private fun drawScreenEdge(
        canvas: Canvas,
        screenRect: RectF,
        screenRadius: Float,
        unit: Float,
        material: FrameMaterial,
    ) {
        val ringWidth = max(1.1f, unit * 0.0065f)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ringWidth
            color = Color.argb(218, 2, 3, 5)
        }
        canvas.drawRoundRect(screenRect, screenRadius, screenRadius, ring)

        val gap = max(1.0f, unit * 0.0045f)
        val highlightRect = RectF(
            screenRect.left - gap, screenRect.top - gap,
            screenRect.right + gap, screenRect.bottom + gap,
        )
        val highlightRadius = min(
            screenRadius + gap,
            min(highlightRect.width(), highlightRect.height()) * 0.5f,
        )
        val boost = if (material == FrameMaterial.METAL) 1.35f else 1f
        val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(0.75f, unit * 0.0032f)
            shader = LinearGradient(
                highlightRect.left, highlightRect.top,
                highlightRect.right, highlightRect.bottom,
                intArrayOf(
                    Color.argb((66 * boost).roundToInt().coerceAtMost(255), 255, 255, 255),
                    Color.argb(8, 255, 255, 255),
                    Color.argb(30, 0, 0, 0),
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(highlightRect, highlightRadius, highlightRadius, highlight)
    }

    private fun drawCutout(
        canvas: Canvas,
        screen: RectF,
        unit: Float,
        cutout: Cutout,
        template: DeviceTemplate,
    ) {
        when (cutout) {
            Cutout.NONE -> Unit
            Cutout.ISLAND -> drawDynamicIsland(canvas, screen, unit)
            Cutout.CENTER, Cutout.LEFT -> {
                val diameterScale = when (template) {
                    DeviceTemplate.GALAXY -> 0.068f
                    DeviceTemplate.PIXEL -> 0.074f
                    DeviceTemplate.PIXEL_9, DeviceTemplate.GALAXY_S24_ULTRA, DeviceTemplate.IQOO_NEO5,
                    DeviceTemplate.IQOO_NEO5_LITE, DeviceTemplate.VIVO_X100, DeviceTemplate.XIAOMI_14,
                    DeviceTemplate.ONEPLUS_12, DeviceTemplate.OPPO_FIND_X7_ULTRA -> 0.036f
                    DeviceTemplate.TABLET -> 0.062f
                    else -> 0.080f
                }
                val diameter = unit * diameterScale
                val radius = diameter * 0.5f
                val cy = screen.top + unit * 0.055f + radius
                val cx = if (cutout == Cutout.LEFT) {
                    screen.left + max(unit * 0.105f, radius * 2.4f)
                } else {
                    screen.centerX()
                }
                drawPunchHole(canvas, cx, cy, radius, unit)
            }
        }
    }

    private fun drawPunchHole(canvas: Canvas, cx: Float, cy: Float, radius: Float, unit: Float) {
        val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(3, 5, 8) }
        canvas.drawCircle(cx, cy, radius, glass)

        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(0.9f, unit * 0.0042f)
            color = Color.argb(82, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, radius, ring)

        val lens = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(10, 17, 30) }
        canvas.drawCircle(cx, cy, radius * 0.67f, lens)
        val iris = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(105, 62, 104, 184) }
        canvas.drawCircle(cx - radius * 0.18f, cy - radius * 0.18f, radius * 0.30f, iris)
        val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(168, 226, 238, 255) }
        canvas.drawCircle(cx - radius * 0.28f, cy - radius * 0.30f, max(0.65f, radius * 0.085f), glint)
    }

    private fun drawDynamicIsland(canvas: Canvas, screen: RectF, unit: Float) {
        val pillW = unit * 0.30f
        val pillH = unit * 0.085f
        val pill = RectF(
            screen.centerX() - pillW * 0.5f,
            screen.top + unit * 0.028f,
            screen.centerX() + pillW * 0.5f,
            screen.top + unit * 0.028f + pillH,
        )
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(2, 4, 7) }
        canvas.drawRoundRect(pill, pillH * 0.5f, pillH * 0.5f, fill)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(0.8f, unit * 0.003f)
            color = Color.argb(52, 255, 255, 255)
        }
        canvas.drawRoundRect(pill, pillH * 0.5f, pillH * 0.5f, rim)

        val lensCx = pill.right - pillH * 0.48f
        val lensCy = pill.centerY()
        val lensR = pillH * 0.22f
        val lens = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(10, 16, 29) }
        canvas.drawCircle(lensCx, lensCy, lensR, lens)
        val iris = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(118, 56, 96, 180) }
        canvas.drawCircle(lensCx - lensR * 0.18f, lensCy - lensR * 0.18f, lensR * 0.46f, iris)
        val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(155, 220, 234, 255) }
        canvas.drawCircle(lensCx - lensR * 0.30f, lensCy - lensR * 0.32f, max(0.55f, lensR * 0.15f), glint)
    }

    private fun drawReflection(
        canvas: Canvas,
        screenRect: RectF,
        screenRadius: Float,
        state: EditorState,
    ) {
        val amount = state.reflection.coerceIn(0f, 1f)
        if (amount <= 0.001f) return
        val clip = Path().apply {
            addRoundRect(screenRect, screenRadius, screenRadius, Path.Direction.CW)
        }
        val save = canvas.save()
        canvas.clipPath(clip)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            screenRect.left,
            screenRect.top,
            screenRect.right,
            screenRect.bottom,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb((106 * amount).roundToInt().coerceIn(0, 255), 255, 255, 255),
                Color.argb((22 * amount).roundToInt().coerceIn(0, 255), 255, 255, 255),
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb((46 * amount).roundToInt().coerceIn(0, 255), 255, 255, 255),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.24f, 0.33f, 0.43f, 0.67f, 0.79f, 0.91f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(screenRect, paint)

        val topSheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                screenRect.left,
                screenRect.top,
                screenRect.left + screenRect.width() * 0.72f,
                screenRect.top,
                Color.argb((34 * amount).roundToInt().coerceIn(0, 255), 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        val sheenHeight = max(1f, screenRect.height() * 0.014f)
        canvas.drawRect(
            screenRect.left + screenRadius * 0.65f,
            screenRect.top + max(1f, screenRect.width() * 0.006f),
            screenRect.left + screenRect.width() * 0.78f,
            screenRect.top + max(1f, screenRect.width() * 0.006f) + sheenHeight,
            topSheen,
        )
        canvas.restoreToCount(save)
    }

    // ---------------------------------------------------------------------------------------------
    // Shadow & bitmap helpers
    // ---------------------------------------------------------------------------------------------

    private fun drawSoftShadow(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        halfW: Float,
        halfH: Float,
        cornerRadius: Float,
        rotation: Float,
        state: EditorState,
        shortSide: Float,
    ) {
        val opacity = state.shadowOpacity.coerceIn(0f, 1f)
        val shadowColor = state.shadowColor
        val sourceAlpha = Color.alpha(shadowColor) / 255f
        val targetAlpha = opacity * sourceAlpha * 0.78f
        if (targetAlpha <= 0.001f || halfW <= 0f || halfH <= 0f) return

        val blur = state.shadowBlur.coerceAtLeast(0f) * 0.09f * shortSide
        val dx = state.shadowX * shortSide
        val dy = state.shadowY * shortSide
        val r = Color.red(shadowColor)
        val g = Color.green(shadowColor)
        val b = Color.blue(shadowColor)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val save = canvas.save()
        canvas.translate(centerX + dx, centerY + dy)
        canvas.rotate(rotation)
        if (blur < 0.75f) {
            paint.color = Color.argb((targetAlpha * 255f).roundToInt().coerceIn(0, 255), r, g, b)
            canvas.drawRoundRect(
                RectF(-halfW, -halfH, halfW, halfH), cornerRadius, cornerRadius, paint,
            )
        } else {
            // Layered rounded rects emulate a Gaussian falloff without BlurMaskFilter or
            // RenderScript, keeping hardware Compose preview and software export identical.
            val maxLayers = if (blur > shortSide * 0.055f) 32 else 24
            val effectiveTarget = targetAlpha.coerceAtMost(0.98f)
            // Very faint shadows cannot be represented by 1/255 alpha across 24 layers, so
            // reduce the layer count instead of clamping every layer up to one alpha step.
            val layers = min(
                maxLayers,
                max(1, (effectiveTarget * 255f).roundToInt()),
            )
            val perLayer = 1f - (1f - effectiveTarget).pow(1f / layers.toFloat())
            val layerAlpha = (perLayer * 255f).roundToInt().coerceIn(1, 255)
            paint.color = Color.argb(layerAlpha, r, g, b)
            for (i in layers - 1 downTo 0) {
                val t = (i + 0.5f) / layers.toFloat()
                val expansion = blur * t
                val hw = halfW + expansion
                val hh = halfH + expansion
                val radius = min(cornerRadius + expansion, min(hw, hh))
                canvas.drawRoundRect(RectF(-hw, -hh, hw, hh), radius, radius, paint)
            }
        }
        canvas.restoreToCount(save)
    }

    private fun drawBitmapInRect(
        canvas: Canvas,
        bitmap: Bitmap,
        dst: RectF,
        fit: ImageFit,
        paint: Paint,
    ): RectF? {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val dw = dst.width()
        val dh = dst.height()
        if (bw <= 0f || bh <= 0f || dw <= 0f || dh <= 0f) return null
        val scale = if (fit == ImageFit.FILL) {
            max(dw / bw, dh / bh)
        } else {
            min(dw / bw, dh / bh)
        }
        val targetW = bw * scale
        val targetH = bh * scale
        val left = dst.centerX() - targetW * 0.5f
        val top = dst.centerY() - targetH * 0.5f
        val target = RectF(left, top, left + targetW, top + targetH)
        val save = canvas.save()
        canvas.clipRect(dst)
        canvas.drawBitmap(bitmap, null, target, paint)
        canvas.restoreToCount(save)
        return target
    }

    private fun normalizedScreenEdges(state: EditorState): FloatArray {
        var left = state.screenLeft.coerceIn(0f, 1f)
        var top = state.screenTop.coerceIn(0f, 1f)
        var right = state.screenRight.coerceIn(0f, 1f)
        var bottom = state.screenBottom.coerceIn(0f, 1f)
        if (right - left < 0.02f) {
            left = 0.05f
            right = 0.95f
        }
        if (bottom - top < 0.02f) {
            top = 0.05f
            bottom = 0.95f
        }
        return floatArrayOf(left, top, right, bottom)
    }

    // ---------------------------------------------------------------------------------------------
    // Colour and blur utilities
    // ---------------------------------------------------------------------------------------------

    private fun stylizeBackdropColor(rgb: Int, darkRole: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(rgb, hsv)
        if (hsv[1] < 0.06f) {
            hsv[0] = if (darkRole) 252f else 334f
            hsv[1] = 0.17f + hsv[2] * 0.055f
        } else {
            hsv[1] = (hsv[1] * 0.86f + 0.11f).coerceIn(0.25f, 0.69f)
        }
        hsv[2] = if (darkRole) {
            (hsv[2] * 0.92f).coerceIn(0.34f, 0.74f)
        } else {
            (hsv[2] * 1.04f + 0.035f).coerceIn(0.50f, 0.88f)
        }
        return Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], hsv[2]))
    }

    private fun colorDistance(a: Int, b: Int): Int {
        return abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))
    }

    private fun mixRgb(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        return Color.argb(
            Color.alpha(from),
            lerp(Color.red(from), Color.red(to), f),
            lerp(Color.green(from), Color.green(to), f),
            lerp(Color.blue(from), Color.blue(to), f),
        )
    }

    private fun lighten(color: Int, amount: Float): Int = mixRgb(color, Color.WHITE, amount)

    private fun darken(color: Int, amount: Float): Int = mixRgb(color, Color.BLACK, amount)

    private fun lerp(from: Int, to: Int, t: Float): Int {
        return (from + (to - from) * t).roundToInt().coerceIn(0, 255)
    }

    private fun sq(value: Float): Float = value * value

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        val maxX = w - 1
        for (y in 0 until h) {
            val row = y * w
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            for (k in -radius..radius) {
                val c = src[row + k.coerceIn(0, maxX)]
                sumA += (c ushr 24) and 0xFF
                sumR += (c ushr 16) and 0xFF
                sumG += (c ushr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((sumA / window) shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)
                val outX = if (x >= radius) x - radius else 0
                val inX = if (x + radius + 1 < w) x + radius + 1 else maxX
                val out = src[row + outX]
                val entering = src[row + inX]
                sumA += ((entering ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
                sumR += ((entering ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
                sumG += ((entering ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
                sumB += (entering and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val window = radius * 2 + 1
        val maxY = h - 1
        for (x in 0 until w) {
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            for (k in -radius..radius) {
                val c = src[k.coerceIn(0, maxY) * w + x]
                sumA += (c ushr 24) and 0xFF
                sumR += (c ushr 16) and 0xFF
                sumG += (c ushr 8) and 0xFF
                sumB += c and 0xFF
            }
            for (y in 0 until h) {
                val index = y * w + x
                dst[index] = ((sumA / window) shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)
                val outY = if (y >= radius) y - radius else 0
                val inY = if (y + radius + 1 < h) y + radius + 1 else maxY
                val out = src[outY * w + x]
                val entering = src[inY * w + x]
                sumA += ((entering ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
                sumR += ((entering ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
                sumG += ((entering ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
                sumB += (entering and 0xFF) - (out and 0xFF)
            }
        }
    }

    private val DEFAULT_GRADIENT = intArrayOf(
        Color.rgb(186, 164, 255),
        Color.rgb(247, 185, 207),
    )
}
