package com.frameshot.app

import java.util.Locale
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

data class ScreenshotMatch(val template: DeviceTemplate, val basis: MatchBasis)

internal fun recognizeScreenshot(
    width: Int,
    height: Int,
    local: LocalDevice,
    metadata: CaptureMetadata = CaptureMetadata(),
): ScreenshotMatch {
    if (metadata.fromCamera) return ScreenshotMatch(DeviceTemplate.IPHONE_15, MatchBasis.GENERIC)

    val image = ScreenSize.from(width, height)
    if (height > width && image.aspect > 2.85f) {
        return ScreenshotMatch(DeviceTemplate.LONG, MatchBasis.LONG_SCREENSHOT)
    }
    if (image.aspect in 1.24f..1.61f) {
        return ScreenshotMatch(DeviceTemplate.TABLET, MatchBasis.TABLET)
    }
    val sourceFamily = matchFamily(metadata.make, null)?.family
    matchModel(metadata.model, null)?.takeIf { sourceFamily == null || it.family == sourceFamily }?.let {
        return ScreenshotMatch(it, MatchBasis.METADATA)
    }
    matchFamily(metadata.make, metadata.model)?.let { return ScreenshotMatch(it, MatchBasis.METADATA) }

    val localModel = matchModel(local.model, local.device)
    val localFrame = localModel ?: matchFamily(local.manufacturer, local.model)
    val native = localModel?.nativeSize
    if (image == native || image in local.displaySizes) {
        return ScreenshotMatch(localFrame ?: DeviceTemplate.ANDROID, MatchBasis.LOCAL)
    }

    val bySize = sharedResolutions[image] ?: DeviceTemplate.entries
        .filter { it.nativeSize == image }
        .singleOrNull()
    if (bySize != null) return ScreenshotMatch(bySize, MatchBasis.SIZE)

    val localShape = metadata.namedScreenshot && local.displaySizes.any { size ->
        abs(image.aspect - size.aspect) / size.aspect < 0.02f
    }
    if (localFrame != null && localShape) return ScreenshotMatch(localFrame, MatchBasis.LOCAL)

    return ScreenshotMatch(DeviceTemplate.IPHONE_15, MatchBasis.GENERIC)
}

private fun normalizedModel(name: String?) = name.orEmpty().lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

private fun matchModel(model: String?, device: String?): DeviceTemplate? {
    val name = normalizedModel(model)
    val code = normalizedModel(device)
    return modelAliases[name] ?: modelAliases[code] ?: when {
        name.startsWith("sms928") -> DeviceTemplate.GALAXY_S24_ULTRA
        else -> null
    }
}

private fun matchFamily(make: String?, model: String?): DeviceTemplate? {
    val brand = normalizedModel(make)
    val name = normalizedModel(model)
    return when {
        brand == "apple" || name.startsWith("iphone") -> DeviceTemplate.ISLAND
        brand in setOf("xiaomi", "redmi", "poco") || name.startsWith("redmi") -> DeviceTemplate.XIAOMI_STYLE
        brand in setOf("oppo", "oneplus") || name.startsWith("oneplus") -> DeviceTemplate.OPPO_STYLE
        brand in setOf("vivo", "iqoo") || name.startsWith("iqoo") -> DeviceTemplate.VIVO_STYLE
        brand in setOf("huawei", "honor") || name.startsWith("honor") -> DeviceTemplate.HUAWEI_STYLE
        brand == "samsung" || name.startsWith("galaxy") -> DeviceTemplate.GALAXY
        name.startsWith("pixel") -> DeviceTemplate.PIXEL
        else -> null
    }
}

private val modelAliases = mapOf(
    "iphone15" to DeviceTemplate.IPHONE_15,
    "iphone15promax" to DeviceTemplate.IPHONE_15_PRO_MAX,
    "xiaomi14" to DeviceTemplate.XIAOMI_14,
    "小米14" to DeviceTemplate.XIAOMI_14,
    "23127pn0cc" to DeviceTemplate.XIAOMI_14,
    "23127pn0cg" to DeviceTemplate.XIAOMI_14,
    "redminote13pro5g" to DeviceTemplate.REDMI_NOTE_13_PRO,
    "2312dra50g" to DeviceTemplate.REDMI_NOTE_13_PRO,
    "2312dra50i" to DeviceTemplate.REDMI_NOTE_13_PRO,
    "oppofindx7ultra" to DeviceTemplate.OPPO_FIND_X7_ULTRA,
    "findx7ultra" to DeviceTemplate.OPPO_FIND_X7_ULTRA,
    "phy110" to DeviceTemplate.OPPO_FIND_X7_ULTRA,
    "oneplus12" to DeviceTemplate.ONEPLUS_12,
    "一加12" to DeviceTemplate.ONEPLUS_12,
    "cph2581" to DeviceTemplate.ONEPLUS_12,
    "iqooneo5" to DeviceTemplate.IQOO_NEO5,
    "v2055a" to DeviceTemplate.IQOO_NEO5,
    "pd2055" to DeviceTemplate.IQOO_NEO5,
    "iqooneo5活力版" to DeviceTemplate.IQOO_NEO5_LITE,
    "iqooneo5lite" to DeviceTemplate.IQOO_NEO5_LITE,
    "vivox100" to DeviceTemplate.VIVO_X100,
    "v2309a" to DeviceTemplate.VIVO_X100,
    "pura70" to DeviceTemplate.HUAWEI_PURA_70,
    "huaweipura70" to DeviceTemplate.HUAWEI_PURA_70,
    "华为pura70" to DeviceTemplate.HUAWEI_PURA_70,
    "adyal00" to DeviceTemplate.HUAWEI_PURA_70,
    "honormagic6pro" to DeviceTemplate.HONOR_MAGIC6_PRO,
    "荣耀magic6pro" to DeviceTemplate.HONOR_MAGIC6_PRO,
    "bvlan16" to DeviceTemplate.HONOR_MAGIC6_PRO,
    "galaxys24ultra" to DeviceTemplate.GALAXY_S24_ULTRA,
    "pixel9" to DeviceTemplate.PIXEL_9,
    "tokay" to DeviceTemplate.PIXEL_9,
)

private val sharedResolutions = mapOf(
    ScreenSize(1080, 2400) to DeviceTemplate.ANDROID,
    ScreenSize(1080, 2408) to DeviceTemplate.ANDROID,
    ScreenSize(1080, 2424) to DeviceTemplate.PIXEL,
    ScreenSize(1179, 2556) to DeviceTemplate.ISLAND,
    ScreenSize(1290, 2796) to DeviceTemplate.ISLAND,
    ScreenSize(1220, 2712) to DeviceTemplate.XIAOMI_STYLE,
    ScreenSize(1440, 3120) to DeviceTemplate.GALAXY,
    ScreenSize(1440, 3168) to DeviceTemplate.OPPO_STYLE,
)
