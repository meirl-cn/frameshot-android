package com.frameshot.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.FileNotFoundException
import java.io.IOException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class DecodedImage(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
)

data class Artwork(
    val uri: Uri,
    val title: String,
    val width: Int,
    val height: Int,
)

enum class ExportFormat(val label: String, val mime: String) {
    PNG("PNG", "image/png"),
    JPEG("JPEG", "image/jpeg"),
    WEBP("WebP", "image/webp"),
}

data class ExportOptions(
    val format: ExportFormat = ExportFormat.PNG,
    val longEdge: Int = 1920,
    val quality: Int = 95,
    val customWidth: Int? = null,
    val customHeight: Int? = null,
    val sourceLongEdge: Boolean = false,
)

data class ExportResult(
    val artworks: List<Artwork>,
    val failed: Int,
    val originalCleanup: SourceCleanupResult = SourceCleanupResult.NOT_ATTEMPTED,
    val pendingCleanupUri: Uri? = null,
)

enum class SourceCleanupResult {
    NOT_ATTEMPTED,
    DELETED,
    RETAINED_NO_PERMISSION,
    RETAINED_FAILED,
}

class ImageFiles(private val context: Context) {
    private val resolver = (context.applicationContext ?: context).contentResolver
    private val deviceFrames by lazy { DeviceFrames(context.assets) }

    internal fun demoUri(template: DeviceTemplate): Uri {
        val resource = if (template == DeviceTemplate.TABLET) {
            R.drawable.demo_tablet_wallpaper
        } else {
            R.drawable.demo_wallpaper
        }
        return Uri.parse("android.resource://${context.packageName}/$resource")
    }

    internal suspend fun loadDeviceFrames(): DeviceFrames = withContext(Dispatchers.IO) { deviceFrames }

    internal suspend fun captureMetadata(uri: Uri): CaptureMetadata = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") return@withContext CaptureMetadata()
        val displayName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment
        val exif = runCatching {
            resolver.openInputStream(uri)?.use { stream -> ExifInterface(stream) }
        }.getOrNull()
        CaptureMetadata(
            displayName = displayName?.take(256),
            make = exif?.getAttribute(ExifInterface.TAG_MAKE)?.take(128),
            model = exif?.getAttribute(ExifInterface.TAG_MODEL)?.take(128),
            fromCamera = exif?.hasAttribute(ExifInterface.TAG_EXPOSURE_TIME) == true ||
                exif?.hasAttribute(ExifInterface.TAG_FOCAL_LENGTH) == true,
        )
    }

    internal suspend fun exportAutomatic(uri: Uri, state: EditorState, sourceKey: String): Artwork =
        withContext(Dispatchers.IO) {
            val title = "FrameShot_Auto_${sourceKey}"
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            resolver.query(
                collection,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT),
                "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=? " +
                    "AND ${MediaStore.Images.Media.IS_PENDING}=0",
                arrayOf("${title}.png", "${Environment.DIRECTORY_PICTURES}/FrameShot/"),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    return@withContext Artwork(
                        ContentUris.withAppendedId(collection, cursor.getLong(0)),
                        title, cursor.getInt(1), cursor.getInt(2),
                    )
                }
            }
            exportOne(uri, state, ExportOptions(), title)
        }

    /**
     * Removes an exported artwork from MediaStore. Returns false when the provider rejects the
     * delete or the item is still present afterwards, so callers do not report a false success.
     */
    internal suspend fun deleteArtwork(artwork: Artwork): Boolean = withContext(Dispatchers.IO) {
        try {
            if (resolver.delete(artwork.uri, null, null) > 0) {
                true
            } else {
                artworkExistsBlocking(artwork.uri) == false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w(TAG, "Could not delete artwork ${artwork.uri}", failure)
            false
        }
    }

    /**
     * Returns true when the artwork is readable, false when the provider confirms it is gone,
     * and null when permission or a transient provider failure leaves the answer unknown.
     */
    internal suspend fun artworkExists(uri: Uri): Boolean? = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        artworkExistsBlocking(uri)
    }

    internal suspend fun deleteOriginalScreenshot(uri: Uri): SourceCleanupResult =
        deleteOriginalScreenshotDirect(uri)

    /**
     * Attempts an immediate delete without requiring all-files access first. Some providers
     * permit direct deletion; when they do not, callers can fall back to system confirmation.
     */
    internal suspend fun deleteOriginalScreenshotDirect(uri: Uri): SourceCleanupResult =
        withContext(Dispatchers.IO) {
            try {
                if (resolver.delete(uri, null, null) > 0) {
                    SourceCleanupResult.DELETED
                } else {
                    // Nothing was deleted: the screenshot is already gone or still present.
                    when (artworkExistsBlocking(uri)) {
                        false -> SourceCleanupResult.DELETED
                        true, null -> retainedAfterFailedDelete()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                SourceCleanupResult.RETAINED_NO_PERMISSION
            } catch (failure: Exception) {
                Log.w(TAG, "Could not delete original screenshot; keeping it", failure)
                SourceCleanupResult.RETAINED_FAILED
            }
        }

    private fun retainedAfterFailedDelete(): SourceCleanupResult =
        if (AutoScreenshotMonitor.canDeleteOriginalScreenshots(context)) {
            SourceCleanupResult.RETAINED_FAILED
        } else {
            SourceCleanupResult.RETAINED_NO_PERMISSION
        }

    private fun artworkExistsBlocking(uri: Uri): Boolean? = try {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            uri.path?.takeIf { it.isNotBlank() }?.let { File(it) }?.exists() ?: false
        } else {
            resolver.openAssetFileDescriptor(uri, "r")?.use { true }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: FileNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: SecurityException) {
        null
    } catch (_: Exception) {
        null
    }

    internal suspend fun renderAutomaticPreview(
        uri: Uri,
        state: EditorState,
        longEdge: Int = 720,
    ): Bitmap? = withContext(Dispatchers.IO) {
        var source: DecodedImage? = null
        var background: Bitmap? = null
        var customFrame: Bitmap? = null
        var blurred: Bitmap? = null
        var output: Bitmap? = null
        var completed = false
        try {
            currentCoroutineContext().ensureActive()
            val previewLongEdge = longEdge.coerceIn(256, 1024)
            source = decodeWithOriginalSize(uri, previewLongEdge, 1_600_000)
            val aspect = state.canvasAspect(source.width, source.height)
            val outputWidth: Int
            val outputHeight: Int
            if (aspect >= 1f) {
                outputWidth = previewLongEdge
                outputHeight = (previewLongEdge / aspect).roundToInt().coerceAtLeast(1)
            } else {
                outputHeight = previewLongEdge
                outputWidth = (previewLongEdge * aspect).roundToInt().coerceAtLeast(1)
            }
            val outputPixels = (outputWidth.toLong() * outputHeight.toLong())
                .coerceIn(1L, 1_600_000L)
                .toInt()
            when (state.background) {
                Backdrop.PHOTO -> state.backgroundUri
                    ?.takeIf { it.isNotBlank() }
                    ?.let { background = decodeWithOriginalSize(Uri.parse(it), previewLongEdge, outputPixels).bitmap }
                Backdrop.BLUR -> blurred = FrameRenderer.blurSource(source.bitmap, state.blur)
                else -> Unit
            }
            if (state.template == DeviceTemplate.CUSTOM) {
                state.customFrameUri
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        customFrame = decodeWithOriginalSize(
                            Uri.parse(it),
                            previewLongEdge,
                            outputPixels,
                        ).bitmap
                    }
            }
            currentCoroutineContext().ensureActive()
            output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
            FrameRenderer.draw(
                canvas = Canvas(output),
                width = outputWidth.toFloat(),
                height = outputHeight.toFloat(),
                state = state,
                images = RenderInput(
                    source = source.bitmap,
                    background = background,
                    customFrame = customFrame,
                    blurredSource = blurred,
                    deviceFrames = deviceFrames,
                ),
            )
            completed = true
            output
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (outOfMemory: OutOfMemoryError) {
            Log.w(TAG, "Not enough memory to render automatic preview", outOfMemory)
            null
        } catch (failure: Exception) {
            Log.w(TAG, "Could not render automatic preview", failure)
            null
        } finally {
            if (!completed) output?.recycle()
            listOfNotNull(
                blurred,
                customFrame,
                background,
                source?.bitmap,
            ).distinct().forEach { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    internal suspend fun cacheAutomaticEditSource(uri: Uri, sourceKey: String): Uri? =
        withContext(Dispatchers.IO) {
            val key = cacheFileKey(sourceKey)
            if (key.isEmpty()) return@withContext null
            val directory = File(context.cacheDir, AUTOMATIC_SOURCE_CACHE_DIR)
            val target = File(directory, "$key.source")
            try {
                directory.mkdirs()
                if (!target.isFile || target.length() == 0L) {
                    val temporary = File(directory, "$key.tmp")
                    val copied = runCatching {
                        resolver.openInputStream(uri)?.use { input ->
                            temporary.outputStream().use { output -> input.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                    if (!copied || temporary.length() == 0L) {
                        temporary.delete()
                        return@withContext null
                    }
                    if (target.exists()) target.delete()
                    if (!temporary.renameTo(target)) {
                        temporary.copyTo(target, overwrite = true)
                        temporary.delete()
                    }
                }
                target.setLastModified(System.currentTimeMillis())
                directory.listFiles()
                    ?.filter { it != target && it.isFile }
                    ?.sortedByDescending(File::lastModified)
                    ?.drop(MAX_CACHED_EDIT_SOURCES - 1)
                    ?.forEach(File::delete)
                Uri.fromFile(target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Could not cache original screenshot for editing", failure)
                null
            }
        }

    internal suspend fun deleteCachedEditSource(sourceKey: String) = withContext(Dispatchers.IO) {
        val key = cacheFileKey(sourceKey)
        if (key.isEmpty()) return@withContext
        runCatching {
            File(File(context.cacheDir, AUTOMATIC_SOURCE_CACHE_DIR), "$key.source").delete()
        }
    }

    private fun cacheFileKey(sourceKey: String): String =
        sourceKey.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)

    /**
     * Decodes [uri] into a software ARGB bitmap bounded by both [longEdge] and [maxPixels].
     * [DecodedImage.width] and [DecodedImage.height] describe the original, EXIF-oriented image.
     */
    suspend fun decode(
        uri: Uri,
        longEdge: Int = 1600,
        maxPixels: Int = 4_000_000,
    ): DecodedImage = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val decoded = decodeBlocking(uri, longEdge, maxPixels)
        try {
            currentCoroutineContext().ensureActive()
        } catch (cancelled: CancellationException) {
            if (!decoded.bitmap.isRecycled) decoded.bitmap.recycle()
            throw cancelled
        }
        decoded
    }

    /** Best-effort persistence for document/photo-picker URIs that carry a persistable grant. */
    fun retainAccess(uri: Uri) {
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Renders and publishes each source through MediaStore with IS_PENDING. Per-item failures are
     * counted in [ExportResult.failed]; cancellation removes an unpublished item and propagates.
     */
    suspend fun export(
        uris: List<Uri>,
        state: EditorState,
        options: ExportOptions,
        onProgress: (Int, Int) -> Unit,
    ): ExportResult {
        validateOptions(options)
        val total = uris.size
        if (total == 0) return ExportResult(emptyList(), 0)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val exported = ArrayList<Artwork>(total)
        var failed = 0

        for ((index, uri) in uris.withIndex()) {
            currentCoroutineContext().ensureActive()
            val title = "FrameShot_${stamp}_${index + 1}"
            val artwork = withContext(Dispatchers.IO) {
                try {
                    exportOne(uri, state, options, title)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(TAG, "Export failed for $uri: ${error.message}", error)
                    null
                } catch (error: OutOfMemoryError) {
                    Log.e(TAG, "Export ran out of memory for $uri", error)
                    null
                }
            }

            if (artwork != null) exported += artwork else failed += 1
            onProgress(index + 1, total)
            yield()
        }

        return ExportResult(artworks = exported, failed = failed)
    }

    companion object {
        private const val TAG = "FrameShot"
        private const val MAX_EXPORT_DIMENSION = 12_000
        private const val MAX_EXPORT_PIXELS = 24_000_000L
        private const val SOURCE_LONG_EDGE_LIMIT = 4096
        private const val AUTOMATIC_SOURCE_CACHE_DIR = "automatic_edit_sources"
        private const val MAX_CACHED_EDIT_SOURCES = 8
    }

    private fun validateOptions(options: ExportOptions) {
        require(options.quality in 0..100) {
            "导出质量必须在 0 到 100 之间，当前为 ${options.quality}"
        }
        val customWidth = options.customWidth
        val customHeight = options.customHeight
        if (customWidth != null) {
            require(customWidth in 1..MAX_EXPORT_DIMENSION) {
                "自定义导出宽度必须在 1 到 $MAX_EXPORT_DIMENSION 像素之间，当前为 $customWidth"
            }
        }
        if (customHeight != null) {
            require(customHeight in 1..MAX_EXPORT_DIMENSION) {
                "自定义导出高度必须在 1 到 $MAX_EXPORT_DIMENSION 像素之间，当前为 $customHeight"
            }
        }
        if (customWidth == null && customHeight == null && !options.sourceLongEdge) {
            require(options.longEdge in 1..MAX_EXPORT_DIMENSION) {
                "导出长边必须在 1 到 $MAX_EXPORT_DIMENSION 像素之间，当前为 ${options.longEdge}"
            }
        }
        if (customWidth != null && customHeight != null) {
            val pixels = customWidth.toLong() * customHeight.toLong()
            require(pixels <= MAX_EXPORT_PIXELS) {
                "自定义导出尺寸 ${customWidth}×${customHeight} 超过安全像素上限，请降低尺寸"
            }
        }
    }

    private fun decodeBlocking(uri: Uri, longEdge: Int, maxPixels: Int): DecodedImage {
        require(longEdge > 0) { "解码长边上限必须大于 0，当前为 $longEdge" }
        require(maxPixels > 0) { "解码像素上限必须大于 0，当前为 $maxPixels" }

        val source = try {
            val resourceId = uri.lastPathSegment?.toIntOrNull()
            if (uri.scheme == ContentResolver.SCHEME_ANDROID_RESOURCE &&
                uri.authority == context.packageName && resourceId != null
            ) {
                ImageDecoder.createSource(context.resources, resourceId)
            } else {
                ImageDecoder.createSource(resolver, uri)
            }
        } catch (error: SecurityException) {
            throw IOException("没有读取该图片的权限：$uri", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("图片地址无效：$uri", error)
        } catch (error: IOException) {
            throw IOException("找不到或无法打开图片：$uri（${error.message ?: "读取失败"}）", error)
        }

        var originalWidth = 0
        var originalHeight = 0
        val bitmap = try {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                originalWidth = info.size.width
                originalHeight = info.size.height
                if (originalWidth <= 0 || originalHeight <= 0) return@decodeBitmap
                val (targetWidth, targetHeight) = boundedSize(
                    width = originalWidth,
                    height = originalHeight,
                    longEdge = longEdge,
                    maxPixels = maxPixels,
                )
                if (targetWidth != originalWidth || targetHeight != originalHeight) {
                    decoder.setTargetSize(targetWidth, targetHeight)
                }
            } ?: throw IOException("解码器未返回图片：$uri")
        } catch (error: ImageDecoder.DecodeException) {
            throw IOException("无法解码图片，文件可能已损坏或格式不受支持：$uri", error)
        } catch (error: SecurityException) {
            throw IOException("没有读取该图片的权限：$uri", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("无法解码或缩放图片：$uri（${error.message ?: "参数无效"}）", error)
        } catch (error: IOException) {
            throw IOException("读取图片失败：$uri（${error.message ?: "解码失败"}）", error)
        } catch (error: OutOfMemoryError) {
            throw IOException("内存不足，无法解码图片，请选择较小的图片或降低预览尺寸", error)
        }

        if (originalWidth <= 0 || originalHeight <= 0) {
            originalWidth = bitmap.width
            originalHeight = bitmap.height
        }
        return DecodedImage(bitmap = bitmap, width = originalWidth, height = originalHeight)
    }

    private fun decodeWithOriginalSize(
        uri: Uri,
        longEdge: Int,
        maxPixels: Int,
    ): DecodedImage = decodeBlocking(uri, longEdge, maxPixels)

    private suspend fun exportOne(
        uri: Uri,
        state: EditorState,
        options: ExportOptions,
        title: String,
    ): Artwork {
        val usesSourceLongEdge =
            options.sourceLongEdge && options.customWidth == null && options.customHeight == null
        val requestedLongEdge = if (usesSourceLongEdge) {
            SOURCE_LONG_EDGE_LIMIT
        } else {
            maxOf(
                options.customWidth ?: 0,
                options.customHeight ?: 0,
                if (options.customWidth == null && options.customHeight == null) options.longEdge else 0,
            ).coerceAtLeast(1)
        }
        val requestedMaxPixels = min(
            requestedLongEdge.toLong() * requestedLongEdge.toLong(),
            MAX_EXPORT_PIXELS,
        ).coerceAtLeast(1L).toInt()

        var source = decodeWithOriginalSize(uri, requestedLongEdge, requestedMaxPixels)
        var ownedSource: Bitmap? = source.bitmap
        var background: Bitmap? = null
        var customFrame: Bitmap? = null
        var blurred: Bitmap? = null
        var rendered: Bitmap? = null
        var pendingUri: Uri? = null

        try {
            currentCoroutineContext().ensureActive()
            val (outputWidth, outputHeight) = resolveOutputSize(
                state = state,
                sourceWidth = source.width,
                sourceHeight = source.height,
                options = options,
            )
            validateOutputSize(outputWidth, outputHeight)

            // Re-decode once when the first pass either undershot a derived single-edge size or
            // decoded far more pixels than the source can actually occupy inside this canvas.
            val fitScale = min(
                1.0,
                min(
                    outputWidth.toDouble() / source.width.toDouble(),
                    outputHeight.toDouble() / source.height.toDouble(),
                ),
            )
            val neededWidth = max(1, floor(source.width * fitScale).toInt())
            val neededHeight = max(1, floor(source.height * fitScale).toInt())
            val neededLongEdge = max(neededWidth, neededHeight)
            val neededPixels = (neededWidth.toLong() * neededHeight.toLong())
                .coerceIn(1L, MAX_EXPORT_PIXELS)
            val decodedPixels = source.bitmap.width.toLong() * source.bitmap.height.toLong()
            val attainableLongEdge = min(neededLongEdge, max(source.width, source.height))
            val underResolved = max(source.bitmap.width, source.bitmap.height) < attainableLongEdge
            val overResolved = !usesSourceLongEdge && decodedPixels > neededPixels * 2L
            if (underResolved || overResolved) {
                val replacement = decodeWithOriginalSize(
                    uri,
                    neededLongEdge,
                    neededPixels.toInt(),
                )
                source.bitmap.recycle()
                source = replacement
                ownedSource = replacement.bitmap
            }

            currentCoroutineContext().ensureActive()
            val outputLongEdge = max(outputWidth, outputHeight)
            val outputPixels = (outputWidth.toLong() * outputHeight.toLong())
                .coerceAtMost(MAX_EXPORT_PIXELS)
                .toInt()

            when (state.background) {
                Backdrop.PHOTO -> {
                    state.backgroundUri
                        ?.takeIf { it.isNotBlank() }
                        ?.let { background = decodeWithOriginalSize(Uri.parse(it), outputLongEdge, outputPixels).bitmap }
                }
                Backdrop.BLUR -> {
                    blurred = FrameRenderer.blurSource(source.bitmap, state.blur)
                }
                else -> Unit
            }

            if (state.template == DeviceTemplate.CUSTOM) {
                state.customFrameUri
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        customFrame = decodeWithOriginalSize(Uri.parse(it), outputLongEdge, outputPixels).bitmap
                    }
            }

            currentCoroutineContext().ensureActive()
            val canvasBitmap = try {
                Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
            } catch (error: OutOfMemoryError) {
                throw IOException(
                    "内存不足，无法创建 ${outputWidth}×${outputHeight} 导出画布，请降低导出尺寸",
                    error,
                )
            }
            rendered = canvasBitmap
            val canvas = Canvas(canvasBitmap)
            if (options.format == ExportFormat.JPEG) canvas.drawColor(Color.WHITE)
            FrameRenderer.draw(
                canvas = canvas,
                width = outputWidth.toFloat(),
                height = outputHeight.toFloat(),
                state = state,
                images = RenderInput(
                    source = source.bitmap,
                    background = background,
                    customFrame = customFrame,
                    blurredSource = blurred,
                    deviceFrames = deviceFrames,
                ),
            )

            currentCoroutineContext().ensureActive()
            val displayName = "$title.${options.format.extension}"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, options.format.mime)
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/FrameShot",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val target = try {
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            } catch (error: SecurityException) {
                throw IOException("没有写入系统相册的权限，无法导出图片", error)
            } ?: throw IOException("无法在系统相册中创建导出文件")
            pendingUri = target

            val compressFormat = selectCompressFormat(options.format, state)
            val stream = resolver.openOutputStream(target, "w")
                ?: throw IOException("无法打开导出文件的写入流")
            stream.use { output ->
                val compressed = canvasBitmap.compress(compressFormat, options.quality, output)
                if (!compressed) throw IOException("图片编码失败（${options.format.label}）")
                output.flush()
            }

            currentCoroutineContext().ensureActive()
            val published = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            val updated = resolver.update(target, published, null, null)
            if (updated <= 0) throw IOException("无法完成导出文件的发布")
            pendingUri = null

            return Artwork(
                uri = target,
                title = title,
                width = outputWidth,
                height = outputHeight,
            )
        } finally {
            pendingUri?.let { orphan ->
                runCatching { resolver.delete(orphan, null, null) }
            }
            listOfNotNull(
                rendered,
                blurred,
                customFrame,
                background,
                ownedSource,
            ).distinct().forEach { bitmap ->
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    private fun resolveOutputSize(
        state: EditorState,
        sourceWidth: Int,
        sourceHeight: Int,
        options: ExportOptions,
    ): Pair<Int, Int> {
        val aspect = state.canvasAspect(sourceWidth, sourceHeight)
        if (!aspect.isFinite() || aspect <= 0f) {
            throw IOException("无法计算画布比例（源图 ${sourceWidth}×${sourceHeight}）")
        }
        val customWidth = options.customWidth
        val customHeight = options.customHeight
        return when {
            customWidth != null && customHeight != null -> customWidth to customHeight
            customWidth != null -> {
                val height = (customWidth.toDouble() / aspect.toDouble()).roundToInt().coerceAtLeast(1)
                customWidth to height
            }
            customHeight != null -> {
                val width = (customHeight.toDouble() * aspect.toDouble()).roundToInt().coerceAtLeast(1)
                width to customHeight
            }
            else -> {
                val longEdge = if (options.sourceLongEdge) {
                    min(max(sourceWidth, sourceHeight), SOURCE_LONG_EDGE_LIMIT)
                } else {
                    options.longEdge
                }
                if (aspect >= 1f) {
                    val width = longEdge
                    val height = (width.toDouble() / aspect.toDouble()).roundToInt().coerceAtLeast(1)
                    width to height
                } else {
                    val height = longEdge
                    val width = (height.toDouble() * aspect.toDouble()).roundToInt().coerceAtLeast(1)
                    width to height
                }
            }
        }
    }

    private fun validateOutputSize(width: Int, height: Int) {
        require(width in 1..MAX_EXPORT_DIMENSION && height in 1..MAX_EXPORT_DIMENSION) {
            "导出尺寸 ${width}×${height} 超出支持范围（单边最多 $MAX_EXPORT_DIMENSION 像素）"
        }
        require(width.toLong() * height.toLong() <= MAX_EXPORT_PIXELS) {
            "导出尺寸 ${width}×${height} 过大，请降低画布分辨率后重试"
        }
    }

    @Suppress("DEPRECATION")
    private fun selectCompressFormat(format: ExportFormat, state: EditorState): Bitmap.CompressFormat {
        return when (format) {
            ExportFormat.PNG -> Bitmap.CompressFormat.PNG
            ExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
            ExportFormat.WEBP -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (state.background == Backdrop.TRANSPARENT) {
                        Bitmap.CompressFormat.WEBP_LOSSLESS
                    } else {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    }
                } else {
                    Bitmap.CompressFormat.WEBP
                }
            }
        }
    }

    private fun boundedSize(
        width: Int,
        height: Int,
        longEdge: Int,
        maxPixels: Int,
    ): Pair<Int, Int> {
        val longest = max(width, height).toDouble()
        val pixelScale = sqrt(maxPixels.toDouble() / (width.toDouble() * height.toDouble()))
        val scale = min(1.0, min(longEdge.toDouble() / longest, pixelScale))
        if (scale >= 1.0) return width to height
        val targetWidth = floor(width.toDouble() * scale).toInt().coerceAtLeast(1)
        val targetHeight = floor(height.toDouble() * scale).toInt().coerceAtLeast(1)
        return targetWidth to targetHeight
    }

    private val ExportFormat.extension: String
        get() = when (this) {
            ExportFormat.PNG -> "png"
            ExportFormat.JPEG -> "jpg"
            ExportFormat.WEBP -> "webp"
        }
}

internal suspend fun ImageFiles.decodeForDisplay(uri: Uri, longEdge: Int): DecodedImage? = try {
    decode(uri, longEdge)
} catch (failure: CancellationException) {
    throw failure
} catch (_: Exception) {
    null
}

/** Standard system share sheet: ACTION_SEND for one image and ACTION_SEND_MULTIPLE for many. */
fun share(context: Context, artworks: List<Artwork>) = shareArtworks(context, artworks)

private fun shareArtworks(context: Context, artworks: List<Artwork>) {
    if (artworks.isEmpty()) {
        throw IllegalArgumentException("没有可分享的作品")
    }
    val uris = artworks.map { it.uri }
    val clip = ClipData(
        ClipDescription("FrameShot", arrayOf("image/*")),
        ClipData.Item(uris.first()),
    ).apply {
        for (index in 1 until uris.size) {
            addItem(ClipData.Item(uris[index]))
        }
    }

    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uris.first())
            clipData = clip
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = clip
        }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    val chooser = Intent.createChooser(send, "分享作品").apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = clip
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(chooser)
    } catch (error: ActivityNotFoundException) {
        throw IllegalStateException("未找到可用于分享图片的应用", error)
    }
}
