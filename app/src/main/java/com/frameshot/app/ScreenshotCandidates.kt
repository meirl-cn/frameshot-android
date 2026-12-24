package com.frameshot.app

import java.text.Normalizer
import java.util.Locale

internal data class ScreenshotCandidate(
    val id: Long,
    val name: String,
    val relativePath: String,
    val dateAddedSeconds: Long,
    val dateTakenMillis: Long,
    val width: Int,
    val height: Int,
    val size: Long,
    val pending: Boolean,
)

/**
 * Accepts a completed, non-empty screenshot captured at or after [startedAtMillis].
 * One second of backwards tolerance covers second-precision provider timestamps. Timestamps
 * ahead of [nowMillis] are accepted for at most one minute.
 */
internal fun isNewScreenshot(
    candidate: ScreenshotCandidate,
    startedAtMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
): Boolean {
    if (startedAtMillis <= 0L || nowMillis <= 0L) return false
    if (candidate.pending || candidate.width <= 0 || candidate.height <= 0 || candidate.size <= 0L) {
        return false
    }

    val fileName = normalizedFileName(candidate.name)
    if (fileName.isEmpty()) return false

    val directories = directorySegments(candidate.relativePath, fileName)
    if (isFrameShotOutput(directories)) return false
    if (directories.any(::isExcludedSourceDirectory)) return false
    if (!hasScreenshotSignal(fileName, directories)) return false

    val capturedAtMillis = candidate.dateTakenMillis.takeIf { it > 0L }
        ?: secondsToMillis(candidate.dateAddedSeconds)
        ?: return false

    if (capturedAtMillis < startedAtMillis - BACKWARD_TOLERANCE_MILLIS) return false
    if (capturedAtMillis > nowMillis &&
        capturedAtMillis - nowMillis > MAX_FUTURE_SKEW_MILLIS
    ) {
        return false
    }
    return true
}

private const val BACKWARD_TOLERANCE_MILLIS = 1_000L
private const val MAX_FUTURE_SKEW_MILLIS = 60_000L

private val screenshotTokens = setOf(
    "screenshot",
    "screenshots",
    "screencapture",
    "screencaptures",
    "screencap",
    "screencaps",
)

private val screenshotTokenPairs = setOf(
    "screen shot",
    "screen shots",
    "screen capture",
    "screen captures",
    "screen cap",
    "screen caps",
)

private val localizedScreenshotMarkers = listOf(
    "截屏",
    "截图",
    "截圖",
    "屏幕截图",
    "屏幕截屏",
    "螢幕截圖",
    "螢幕截屏",
    "螢幕擷取",
    "畫面擷取",
    "画面截图",
    "スクリーンショット",
    "스크린샷",
)

private val excludedSourceDirectories = setOf(
    "download",
    "downloads",
    "下载",
    "下載",
    "camera",
    "相机",
    "相機",
)

private fun hasScreenshotSignal(fileName: String, directories: List<String>): Boolean {
    val filePhrase = searchablePhrase(fileName)
    val tokens = filePhrase.split(' ').filter(String::isNotEmpty)
    if (tokens.any(screenshotTokens::contains)) return true
    if (tokens.zipWithNext().any { (first, second) -> "$first $second" in screenshotTokenPairs }) {
        return true
    }
    if (localizedScreenshotMarkers.any(filePhrase::contains)) return true
    return directories.any(::isScreenshotDirectory)
}

private fun isScreenshotDirectory(segment: String): Boolean {
    val phrase = searchablePhrase(segment)
    return phrase in screenshotTokens ||
        phrase in screenshotTokenPairs ||
        localizedScreenshotMarkers.any(segment::contains)
}

private fun isExcludedSourceDirectory(segment: String): Boolean {
    val phrase = searchablePhrase(segment)
    return phrase in excludedSourceDirectories
}

private fun isFrameShotOutput(directories: List<String>): Boolean =
    directories.zipWithNext().any { (parent, child) ->
        parent == "pictures" && child == "frameshot"
    }

private fun normalizedFileName(name: String): String {
    val lastSeparator = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
    return fold(name.substring(lastSeparator + 1))
}

private fun directorySegments(relativePath: String, normalizedFileName: String): List<String> {
    val segments = relativePath
        .replace('\\', '/')
        .split('/')
        .map(::fold)
        .filter { it.isNotEmpty() && it != "." }
    return if (segments.isNotEmpty() && segments.last() == normalizedFileName) {
        segments.dropLast(1)
    } else {
        segments
    }
}

private fun searchablePhrase(value: String): String {
    val folded = fold(value)
    val result = StringBuilder(folded.length)
    var separatorPending = false
    for (character in folded) {
        if (character.isLetterOrDigit()) {
            if (separatorPending && result.isNotEmpty()) result.append(' ')
            result.append(character)
            separatorPending = false
        } else {
            separatorPending = true
        }
    }
    return result.toString()
}

private fun fold(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

private fun secondsToMillis(seconds: Long): Long? {
    if (seconds <= 0L || seconds > Long.MAX_VALUE / 1_000L) return null
    return seconds * 1_000L
}
