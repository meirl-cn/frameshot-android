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

internal data class ScreenshotCandidateDecision(
    val accepted: Boolean,
    val reason: String,
    val retryable: Boolean = false,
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
): Boolean = evaluateScreenshotCandidate(candidate, startedAtMillis, nowMillis).accepted

internal fun evaluateScreenshotCandidate(
    candidate: ScreenshotCandidate,
    startedAtMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
): ScreenshotCandidateDecision {
    if (startedAtMillis <= 0L || nowMillis <= 0L) {
        return ScreenshotCandidateDecision(false, "监听时间无效")
    }
    if (candidate.pending || candidate.width <= 0 || candidate.height <= 0 || candidate.size <= 0L) {
        return ScreenshotCandidateDecision(false, "媒体库仍在写入或尺寸信息未就绪", retryable = true)
    }
    if (minOf(candidate.width, candidate.height) < MIN_SCREENSHOT_SIDE_PIXELS) {
        return ScreenshotCandidateDecision(false, "图片边长过小，不像设备截图")
    }

    val fileName = normalizedFileName(candidate.name)
    if (fileName.isEmpty()) {
        return ScreenshotCandidateDecision(false, "文件名为空")
    }

    val directories = directorySegments(candidate.relativePath, fileName)
    if (isFrameShotOutput(directories)) {
        return ScreenshotCandidateDecision(false, "位于壳图成品目录")
    }
    val excludedDirectory = directories.firstOrNull(::isExcludedSourceDirectory)
    if (excludedDirectory != null) {
        return ScreenshotCandidateDecision(false, "位于排除目录：$excludedDirectory")
    }
    val fileSignal = screenshotFileSignal(fileName)
    val directorySignal = directories.firstNotNullOfOrNull(::screenshotDirectorySignal)
    if (fileSignal == null && directorySignal == null) {
        return ScreenshotCandidateDecision(false, "文件名和目录均无截图特征")
    }

    val capturedAtMillis = listOfNotNull(
        candidate.dateTakenMillis.takeIf { it > 0L },
        secondsToMillis(candidate.dateAddedSeconds),
    ).maxOrNull() ?: return ScreenshotCandidateDecision(false, "缺少有效截图时间")

    if (capturedAtMillis < startedAtMillis - BACKWARD_TOLERANCE_MILLIS) {
        return ScreenshotCandidateDecision(false, "截图时间早于本次监听开始")
    }
    if (capturedAtMillis > nowMillis &&
        capturedAtMillis - nowMillis > MAX_FUTURE_SKEW_MILLIS
    ) {
        return ScreenshotCandidateDecision(false, "截图时间明显晚于当前时间")
    }
    val signal = listOfNotNull(fileSignal, directorySignal).joinToString("；")
    return ScreenshotCandidateDecision(true, "识别通过：$signal")
}

private const val MIN_SCREENSHOT_SIDE_PIXELS = 200
private const val BACKWARD_TOLERANCE_MILLIS = 1_000L
private const val MAX_FUTURE_SKEW_MILLIS = 60_000L

private val screenshotTokens = setOf(
    "screenshot",
    "screenshots",
    "screencapture",
    "screencaptures",
    "screencap",
    "screencaps",
    "screencopy",
    "screenphoto",
)

private val screenshotTokenPairs = setOf(
    "screen shot",
    "screen shots",
    "screen capture",
    "screen captures",
    "screen cap",
    "screen caps",
    "screen photo",
    "screen dump",
)

private val localizedScreenshotMarkers = listOf(
    // Chinese, including Simplified, Traditional and common OEM wording.
    "截屏",
    "截图",
    "截圖",
    "屏幕截图",
    "屏幕截屏",
    "屏幕截圖",
    "屏幕快照",
    "螢幕截圖",
    "螢幕截屏",
    "螢幕擷取",
    "螢幕快照",
    "畫面擷取",
    "擷取畫面",
    "画面截图",
    // Japanese and Korean.
    "スクリーンショット",
    "スクリーンキャプチャ",
    "画面キャプチャ",
    "キャプチャ",
    "스크린샷",
    "스크린 캡처",
    "화면 캡처",
    "화면캡처",
    // European languages.
    "bildschirmfoto",
    "bildschirmfotos",
    "capture d'écran",
    "capture d’écran",
    "capture d écran",
    "capture d'ecran",
    "capture ecran",
    "captura de pantalla",
    "capturas de pantalla",
    "captura de tela",
    "captura da tela",
    "schermata",
    "cattura schermo",
    "schermata di cattura",
    "schermafbeelding",
    "zrzut ekranu",
    "zrzuty ekranu",
    "снимок экрана",
    "снимки экрана",
    "скриншот",
    "знімок екрана",
    "snimek obrazovky",
    "snímek obrazovky",
    // Turkish, Arabic, Southeast Asian languages.
    "ekran görüntüsü",
    "ekran resmi",
    "ekran görüntüleri",
    "لقطة شاشة",
    "لقطات الشاشة",
    "لقطة للشاشة",
    "tangkapan layar",
    "tangkap layar",
    "tangkapan skrin",
    "chụp màn hình",
    "ảnh chụp màn hình",
    "ภาพหน้าจอ",
    "จับภาพหน้าจอ",
    "แคปหน้าจอ",
)

private val excludedSourceDirectories = setOf(
    "download",
    "downloads",
    "下载",
    "下載",
    "camera",
    "相机",
    "相機",
    "screen record",
    "screen recorder",
    "screen recording",
    "screen recordings",
    "screen records",
    "screenrecord",
    "screenrecords",
    "screenrecorder",
    "录屏",
    "錄屏",
    "屏幕录制",
    "螢幕錄影",
    "螢幕錄製",
    "edited",
    "edits",
    "export",
    "exports",
    "frameshot",
    "trash",
    "recycle bin",
    "thumbnail",
    "thumbnails",
    "cache",
    "temp",
    "temporary",
)

private fun screenshotFileSignal(fileName: String): String? {
    val folded = fold(fileName)
    val filePhrase = searchablePhrase(fileName)
    val tokens = filePhrase.split(' ').filter(String::isNotEmpty)
    if (tokens.any(screenshotTokens::contains)) return "文件名含截图标记"
    if (tokens.zipWithNext().any { (first, second) -> "$first $second" in screenshotTokenPairs }) {
        return "文件名含截图短语"
    }
    if (localizedScreenshotMarkers.any { filePhrase.contains(it) || folded.contains(it) }) {
        return "文件名含本地化截图标记"
    }
    return null
}

private fun screenshotDirectorySignal(segment: String): String? {
    val folded = fold(segment)
    val phrase = searchablePhrase(segment)
    if (phrase in screenshotTokens) return "目录 $folded 为截图目录"
    if (phrase in screenshotTokenPairs) return "目录 $folded 为截图目录"
    if (localizedScreenshotMarkers.any { phrase.contains(it) || folded.contains(it) }) {
        return "目录 $folded 含本地化截图标记"
    }
    return null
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
