package com.frameshot.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ScreenSize(val shortEdge: Int, val longEdge: Int) {
    val aspect: Float get() = longEdge.toFloat() / shortEdge.coerceAtLeast(1)

    companion object {
        fun from(width: Int, height: Int) = ScreenSize(min(width, height), max(width, height))
    }
}

internal data class CaptureMetadata(
    val displayName: String? = null,
    val make: String? = null,
    val model: String? = null,
    val fromCamera: Boolean = false,
) {
    val namedScreenshot: Boolean
        get() = displayName?.let(screenshotName::containsMatchIn) == true

    private companion object {
        val screenshotName = Regex("screen[ _-]?(?:shot|capture)|截[图圖屏]|螢幕擷取|屏幕快照", RegexOption.IGNORE_CASE)
    }
}

internal data class LocalDevice(
    val manufacturer: String,
    val model: String,
    val device: String = "",
    val displaySizes: Set<ScreenSize> = emptySet(),
)

enum class MatchBasis(val label: String?) {
    METADATA("按截图设备信息"),
    LOCAL("按本机选壳"),
    SIZE("按截图尺寸推荐"),
    LONG_SCREENSHOT("识别到长截图"),
    TABLET("按宽高比推荐"),
    GENERIC(null),
}

data class ScreenshotMatch(
    val template: DeviceTemplate,
    val basis: MatchBasis,
    val detail: String = basis.label.orEmpty(),
)

private const val LONG_SCREENSHOT_ASPECT = 2.85f
private val TABLET_ASPECT_RANGE = 1.24f..1.64f

// Evidence weights. Explicit metadata remains the strongest signal, while an exact local model
// plus a matching display can corroborate without overriding EXIF data from another device.
private const val WEIGHT_METADATA_EXACT = 300
private const val WEIGHT_METADATA_BRAND = 130
private const val WEIGHT_FILENAME_EXACT = 110
private const val WEIGHT_FILENAME_BRAND = 30
private const val WEIGHT_LOCAL_EXACT = 135
private const val WEIGHT_LOCAL_BRAND = 55
private const val WEIGHT_LOCAL_DISPLAY_EXACT = 115
private const val WEIGHT_LOCAL_DISPLAY_NEAR = 55
private const val WEIGHT_LOCAL_ASPECT = 25
private const val WEIGHT_RESOLUTION_CONCRETE = 90
private const val WEIGHT_RESOLUTION_STYLE = 58
private const val WEIGHT_RESOLUTION_GENERIC = 38
private const val WEIGHT_SIZE_CONFIRMATION = 25

internal fun recognizeScreenshot(
    width: Int,
    height: Int,
    local: LocalDevice,
    metadata: CaptureMetadata = CaptureMetadata(),
): ScreenshotMatch {
    if (metadata.fromCamera) {
        return ScreenshotMatch(DeviceTemplate.IPHONE_15, MatchBasis.GENERIC, "相机照片，使用默认模板")
    }
    if (width <= 0 || height <= 0) {
        return ScreenshotMatch(DeviceTemplate.IPHONE_15, MatchBasis.GENERIC, "图片尺寸无效")
    }
    val image = ScreenSize.from(width, height)
    val orientation = when {
        width > height -> "横屏"
        height > width -> "竖屏"
        else -> "方形"
    }

    // Stitched captures can also be tall tablets, so long screenshots win before tablet checks.
    if (height > width && image.aspect > LONG_SCREENSHOT_ASPECT) {
        return ScreenshotMatch(
            DeviceTemplate.LONG,
            MatchBasis.LONG_SCREENSHOT,
            "长截图 · ${width}×${height}",
        )
    }

    val metadataIdentity = DeviceCatalog.identify(metadata.make, metadata.model)
    val filenameIdentity = DeviceCatalog.identifyFileName(metadata.displayName)
    val localIdentity = DeviceCatalog.identify(local.manufacturer, local.model, local.device)

    val tabletByAspect = image.aspect in TABLET_ASPECT_RANGE
    val tabletByMetadata = metadataIdentity.tablet
    val hasPhoneMetadataModel = metadataIdentity.exactTemplate != null
    val tabletByFilename = !hasPhoneMetadataModel && filenameIdentity.tablet
    val tabletByLocal = !hasPhoneMetadataModel && localIdentity.tablet
    if (tabletByAspect || tabletByMetadata || tabletByFilename || tabletByLocal) {
        val reasons = buildList<String> {
            if (tabletByMetadata) add("平板设备信息")
            if (tabletByFilename) add("文件名平板线索")
            if (tabletByLocal) add("本机为平板")
            if (tabletByAspect) add("平板比例")
        }
        return ScreenshotMatch(
            DeviceTemplate.TABLET,
            MatchBasis.TABLET,
            "${reasons.joinToString(" + ")} · $orientation ${width}×${height}",
        )
    }

    val profile = DeviceCatalog.resolution(image)
    val preferredBrand = metadataIdentity.brand
        ?: filenameIdentity.brand?.takeIf { filenameIdentity.exactTemplate != null }
        ?: localIdentity.brand
        ?: filenameIdentity.brand
    val resolutionTemplate = profile?.templateFor(preferredBrand)
    val evidence = EvidenceAccumulator()

    metadataIdentity.exactTemplate?.let { template ->
        evidence.add(template, MatchBasis.METADATA, WEIGHT_METADATA_EXACT, "设备信息：${template.label}")
    } ?: metadataIdentity.brand?.let { brand ->
        evidence.add(
            template = profile?.templateFor(brand) ?: brand.genericTemplate,
            basis = MatchBasis.METADATA,
            weight = WEIGHT_METADATA_BRAND,
            reason = "设备品牌：${brand.displayName}",
        )
    }

    filenameIdentity.exactTemplate?.let { template ->
        evidence.add(template, MatchBasis.METADATA, WEIGHT_FILENAME_EXACT, "文件名型号：${template.label}")
    } ?: filenameIdentity.brand?.let { brand ->
        evidence.add(
            template = profile?.templateFor(brand) ?: brand.genericTemplate,
            basis = MatchBasis.METADATA,
            weight = WEIGHT_FILENAME_BRAND,
            reason = "文件名线索：${brand.displayName}",
        )
    }

    val localTemplate = localIdentity.exactTemplate
        ?: localIdentity.brand?.let { profile?.templateFor(it) ?: it.genericTemplate }
    localIdentity.exactTemplate?.let { template ->
        evidence.add(template, MatchBasis.LOCAL, WEIGHT_LOCAL_EXACT, "本机型号：${template.label}")
    } ?: localIdentity.brand?.let { brand ->
        evidence.add(
            template = profile?.templateFor(brand) ?: brand.genericTemplate,
            basis = MatchBasis.LOCAL,
            weight = WEIGHT_LOCAL_BRAND,
            reason = "本机品牌：${brand.displayName}",
        )
    }

    val validDisplaySizes = local.displaySizes.filter { it.shortEdge > 0 && it.longEdge > 0 }
    val nativeDisplayMatch = localIdentity.exactTemplate?.nativeSize == image
    val exactDisplayMatch = nativeDisplayMatch || image in validDisplaySizes
    val nearDisplayMatch = validDisplaySizes.any { size ->
        abs(image.shortEdge - size.shortEdge) <= 24 && abs(image.longEdge - size.longEdge) <= 36
    }
    val aspectDisplayMatch = image.aspect > 0f && validDisplaySizes.any { size ->
        size.aspect > 0f && abs(image.aspect - size.aspect) / size.aspect < 0.02f
    }
    when {
        exactDisplayMatch -> {
            evidence.add(
                template = localTemplate ?: DeviceTemplate.ANDROID,
                basis = MatchBasis.LOCAL,
                weight = WEIGHT_LOCAL_DISPLAY_EXACT,
                reason = "本机屏幕尺寸",
            )
        }
        nearDisplayMatch -> {
            evidence.add(
                template = localTemplate ?: DeviceTemplate.ANDROID,
                basis = MatchBasis.LOCAL,
                weight = WEIGHT_LOCAL_DISPLAY_NEAR,
                reason = "接近本机屏幕尺寸",
            )
        }
        aspectDisplayMatch && metadata.namedScreenshot && localTemplate != null -> {
            evidence.add(
                template = localTemplate,
                basis = MatchBasis.LOCAL,
                weight = WEIGHT_LOCAL_ASPECT,
                reason = "本机屏幕比例",
            )
        }
    }

    if (resolutionTemplate != null) {
        val weight = when {
            resolutionTemplate.nativeSize != null -> WEIGHT_RESOLUTION_CONCRETE
            resolutionTemplate == DeviceTemplate.ANDROID -> WEIGHT_RESOLUTION_GENERIC
            else -> WEIGHT_RESOLUTION_STYLE
        }
        val brandSuffix = preferredBrand?.let { " · ${it.displayName}" }.orEmpty()
        evidence.add(
            template = resolutionTemplate,
            basis = MatchBasis.SIZE,
            weight = weight,
            reason = "分辨率 ${image.shortEdge}×${image.longEdge}$brandSuffix",
        )
    }

    evidence.templates().forEach { template ->
        if (template.nativeSize == image) {
            evidence.add(template, MatchBasis.SIZE, WEIGHT_SIZE_CONFIRMATION, "尺寸吻合")
        }
    }

    evidence.best()?.let { match ->
        return ScreenshotMatch(match.template, match.basis, match.detail)
    }
    return ScreenshotMatch(
        DeviceTemplate.IPHONE_15,
        MatchBasis.GENERIC,
        "未识别到可靠设备线索",
    )
}

private class EvidenceAccumulator {
    private data class Entry(
        var score: Int = 0,
        var strongestWeight: Int = 0,
        var basis: MatchBasis = MatchBasis.GENERIC,
        val reasons: LinkedHashMap<String, Int> = linkedMapOf(),
    )

    private val entries = linkedMapOf<DeviceTemplate, Entry>()

    fun add(template: DeviceTemplate, basis: MatchBasis, weight: Int, reason: String) {
        val entry = entries.getOrPut(template) { Entry() }
        entry.score += weight
        if (weight > entry.strongestWeight ||
            (weight == entry.strongestWeight && basisPriority(basis) > basisPriority(entry.basis))
        ) {
            entry.strongestWeight = weight
            entry.basis = basis
        }
        entry.reasons[reason] = maxOf(entry.reasons[reason] ?: 0, weight)
    }

    fun templates(): List<DeviceTemplate> = entries.keys.toList()

    fun best(): Match? {
        val winner = entries.entries.maxWithOrNull(
            compareBy<MutableMap.MutableEntry<DeviceTemplate, Entry>> { it.value.score }
                .thenBy { basisPriority(it.value.basis) }
                .thenBy { if (it.key.nativeSize != null) 0 else 1 },
        ) ?: return null
        val detail = winner.value.reasons.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .distinct()
            .take(3)
            .joinToString(" + ")
            .ifEmpty { winner.value.basis.label.orEmpty() }
        return Match(winner.key, winner.value.basis, detail)
    }

    data class Match(val template: DeviceTemplate, val basis: MatchBasis, val detail: String)
}

private fun basisPriority(basis: MatchBasis): Int = when (basis) {
    MatchBasis.METADATA -> 5
    MatchBasis.LOCAL -> 4
    MatchBasis.SIZE -> 3
    MatchBasis.TABLET -> 2
    MatchBasis.LONG_SCREENSHOT -> 1
    MatchBasis.GENERIC -> 0
}
