package com.frameshot.app

import java.text.Normalizer
import java.util.Locale

/** A manufacturer or sub-brand that can be mapped onto the existing frame templates. */
internal enum class DeviceBrand(
    val family: DeviceFamily,
    val genericTemplate: DeviceTemplate,
    val displayName: String,
) {
    APPLE(DeviceFamily.IPHONE, DeviceTemplate.ISLAND, "Apple"),
    XIAOMI(DeviceFamily.XIAOMI_REDMI, DeviceTemplate.XIAOMI_STYLE, "小米"),
    REDMI(DeviceFamily.XIAOMI_REDMI, DeviceTemplate.XIAOMI_STYLE, "Redmi"),
    POCO(DeviceFamily.XIAOMI_REDMI, DeviceTemplate.XIAOMI_STYLE, "POCO"),
    OPPO(DeviceFamily.OPPO_ONEPLUS, DeviceTemplate.OPPO_STYLE, "OPPO"),
    ONEPLUS(DeviceFamily.OPPO_ONEPLUS, DeviceTemplate.OPPO_STYLE, "一加"),
    REALME(DeviceFamily.OPPO_ONEPLUS, DeviceTemplate.OPPO_STYLE, "realme"),
    VIVO(DeviceFamily.VIVO_IQOO, DeviceTemplate.VIVO_STYLE, "vivo"),
    IQOO(DeviceFamily.VIVO_IQOO, DeviceTemplate.VIVO_STYLE, "iQOO"),
    HUAWEI(DeviceFamily.HUAWEI_HONOR, DeviceTemplate.HUAWEI_STYLE, "华为"),
    HONOR(DeviceFamily.HUAWEI_HONOR, DeviceTemplate.HUAWEI_STYLE, "荣耀"),
    SAMSUNG(DeviceFamily.GALAXY, DeviceTemplate.GALAXY, "三星 Galaxy"),
    GOOGLE(DeviceFamily.PIXEL, DeviceTemplate.PIXEL, "Google Pixel"),
    ANDROID(DeviceFamily.ANDROID, DeviceTemplate.ANDROID, "通用 Android"),
    TABLET(DeviceFamily.TABLET, DeviceTemplate.TABLET, "平板电脑"),
}

internal data class DeviceIdentity(
    val brand: DeviceBrand? = null,
    val exactTemplate: DeviceTemplate? = null,
    val tablet: Boolean = false,
    val matchedBy: String? = null,
) {
    val family: DeviceFamily? get() = brand?.family
}

internal data class ModelAlias(
    val template: DeviceTemplate,
    val brand: DeviceBrand,
)

/**
 * A resolution recommendation. [families] restricts which brand families the dimensions can
 * reasonably represent; [byBrand] resolves cases where two templates share the same display.
 */
internal data class ResolutionProfile(
    val families: Set<DeviceFamily> = emptySet(),
    val byBrand: Map<DeviceBrand, DeviceTemplate> = emptyMap(),
    val byFamily: Map<DeviceFamily, DeviceTemplate> = emptyMap(),
    val fallback: DeviceTemplate? = null,
) {
    fun templateFor(brand: DeviceBrand?): DeviceTemplate? {
        if (brand == null) return fallback
        if (families.isNotEmpty() && brand.family !in families) return null
        byBrand[brand]?.let { return it }
        byFamily[brand.family]?.let { return it }
        return if (families.isEmpty()) null else fallback
    }
}

/**
 * Pure lookup helpers shared by runtime recognition and unit tests.
 *
 * Recognition precedence is intentionally observable here: exact model/code aliases first, then
 * brand/sub-series inference, then conservative device-family patterns. Unknown tokens stay
 * unknown instead of being forced into a concrete template.
 */
internal object DeviceCatalog {
    fun identify(
        manufacturer: String?,
        model: String?,
        device: String? = null,
    ): DeviceIdentity {
        val modelText = model.orEmpty().trim()
        val deviceText = device.orEmpty().trim()
        if (isTabletModel(modelText) || isTabletModel(deviceText)) {
            return DeviceIdentity(
                brand = DeviceBrand.TABLET,
                tablet = true,
                matchedBy = "平板型号",
            )
        }

        val makeBrand = brandFromManufacturer(manufacturer)
        val modelExact = exactAliasFor(normalizeDeviceToken(modelText))
        val deviceExact = exactAliasFor(normalizeDeviceToken(deviceText))
        val modelBrand = modelExact?.brand ?: brandFromModel(modelText)
        val deviceBrand = deviceExact?.brand ?: brandFromDeviceCode(deviceText)
        val brand = mergeBrand(makeBrand, modelBrand ?: deviceBrand)

        val exact = when {
            modelExact != null && compatible(modelExact.brand, brand) -> modelExact
            deviceExact != null && compatible(deviceExact.brand, brand) -> deviceExact
            else -> null
        }
        return DeviceIdentity(
            brand = exact?.brand ?: brand,
            exactTemplate = exact?.template,
            matchedBy = when {
                exact != null -> "型号"
                brand != null -> "品牌"
                else -> null
            },
        )
    }

    /** Reads model, code and brand hints from a screenshot display name. */
    fun identifyFileName(displayName: String?): DeviceIdentity {
        if (displayName.isNullOrBlank()) return DeviceIdentity()
        val normalized = normalizeFileName(displayName)
        val tokens = normalized.split(TOKEN_SEPARATOR).filter(String::isNotEmpty)
        if (tokens.isEmpty()) return DeviceIdentity()
        val compact = tokens.joinToString(separator = "")
        if (isTabletModel(normalized) || isTabletModel(compact)) {
            return DeviceIdentity(
                brand = DeviceBrand.TABLET,
                tablet = true,
                matchedBy = "文件名平板线索",
            )
        }

        matchAliasInText(compact)?.let { alias ->
            return DeviceIdentity(
                brand = alias.brand,
                exactTemplate = alias.template,
                matchedBy = "文件名型号",
            )
        }

        val codeBrand = tokens.asSequence()
            .mapNotNull { token -> genericModelBrands[token] ?: brandFromCodeToken(token) }
            .firstOrNull()
        val brand = codeBrand ?: brandFromText(compact, tokens)
        return DeviceIdentity(
            brand = brand,
            matchedBy = if (brand != null) "文件名品牌" else null,
        )
    }

    fun resolution(size: ScreenSize): ResolutionProfile? = resolutionProfiles[size]

    private val exactAliases: Map<String, ModelAlias> = buildMap {
        fun register(template: DeviceTemplate, brand: DeviceBrand, vararg tokens: String) {
            for (token in tokens) put(normalizeDeviceToken(token), ModelAlias(template, brand))
        }

        // Existing concrete iPhone templates and their Apple hardware identifiers.
        register(
            DeviceTemplate.IPHONE_15, DeviceBrand.APPLE,
            "iPhone 15", "Apple iPhone 15", "iPhone15,4", "苹果15",
        )
        register(
            DeviceTemplate.IPHONE_15_PRO_MAX, DeviceBrand.APPLE,
            "iPhone 15 Pro Max", "Apple iPhone 15 Pro Max", "iPhone16,2", "苹果15 Pro Max",
        )

        // Xiaomi / Redmi concrete templates and regional model codes.
        register(
            DeviceTemplate.XIAOMI_14, DeviceBrand.XIAOMI,
            "Xiaomi 14", "小米14", "23127PN0CC", "23127PN0CG", "houji",
        )
        register(
            DeviceTemplate.REDMI_NOTE_13_PRO, DeviceBrand.REDMI,
            "Redmi Note 13 Pro 5G", "Redmi Note 13 Pro", "红米 Note 13 Pro 5G",
            "红米 Note 13 Pro", "2312DRA50G", "2312DRA50I", "2312DRA50C", "garnet",
        )

        // OPPO / OnePlus concrete templates.
        register(
            DeviceTemplate.OPPO_FIND_X7_ULTRA, DeviceBrand.OPPO,
            "OPPO Find X7 Ultra", "Find X7 Ultra", "PHY110", "PHY120",
        )
        register(
            DeviceTemplate.ONEPLUS_12, DeviceBrand.ONEPLUS,
            "OnePlus 12", "一加12", "CPH2581", "CPH2573", "CPH2583", "PJD110",
            "waffle", "OP595DL1", "OP595EL1",
        )

        // vivo / iQOO concrete templates.
        register(
            DeviceTemplate.IQOO_NEO5, DeviceBrand.IQOO,
            "iQOO Neo5", "iQOO Neo 5", "V2055A", "PD2055",
        )
        register(
            DeviceTemplate.IQOO_NEO5_LITE, DeviceBrand.IQOO,
            "iQOO Neo5 Lite", "iQOO Neo5 活力版", "V2118A", "PD2118",
        )
        register(
            DeviceTemplate.VIVO_X100, DeviceBrand.VIVO,
            "vivo X100", "V2309A", "PD2309",
        )

        // Huawei / HONOR concrete templates.
        register(
            DeviceTemplate.HUAWEI_PURA_70, DeviceBrand.HUAWEI,
            "HUAWEI Pura 70", "Pura 70", "华为 Pura 70", "ADY-AL00", "ADY-AL10", "ADY-TL00",
        )
        register(
            DeviceTemplate.HONOR_MAGIC6_PRO, DeviceBrand.HONOR,
            "HONOR Magic6 Pro", "Magic6 Pro", "荣耀 Magic6 Pro", "BVL-AN16",
        )

        // Samsung Galaxy concrete template. SM-S928* regional variants share the same prefix.
        register(
            DeviceTemplate.GALAXY_S24_ULTRA, DeviceBrand.SAMSUNG,
            "Galaxy S24 Ultra", "Samsung Galaxy S24 Ultra", "Samsung S24 Ultra",
            "Galaxy S24 Ultra 5G", "Eureka",
        )

        // Google Pixel concrete template and hardware identifiers.
        register(
            DeviceTemplate.PIXEL_9, DeviceBrand.GOOGLE,
            "Pixel 9", "Google Pixel 9", "tokay", "GUR25",
        )
    }

    private val exactPrefixAliases: List<Pair<String, ModelAlias>> = listOf(
        "sms928" to ModelAlias(DeviceTemplate.GALAXY_S24_ULTRA, DeviceBrand.SAMSUNG),
    )

    /** Common codes and codenames that identify the family/sub-series but not a concrete frame. */
    private val genericModelBrands: Map<String, DeviceBrand> = buildMap {
        fun register(brand: DeviceBrand, vararg tokens: String) {
            for (token in tokens) put(normalizeDeviceToken(token), brand)
        }

        register(
            DeviceBrand.XIAOMI,
            // Xiaomi 14 Pro / 14 Ultra, Xiaomi 13, Redmi K70 series region codes.
            "23116PN5BC", "23116PN5BG", "2405CPX3DC", "2405CPX3DG",
            "2211133C", "2211133G", "2311DRK48C", "2311DRK48G", "23117RK66C",
            // Public device codenames for Xiaomi / Redmi flagships.
            "shennong", "aurora", "nuwa", "fuxi", "ishtar", "mondrian",
            "rembrandt", "corot", "marble", "vermeer", "manet", "peridot",
        )
        register(
            DeviceBrand.REDMI,
            "23021RAA2C", "23021RAA2G", "23049RAD8C", "23049RAD8G",
        )
        register(
            DeviceBrand.OPPO,
            // Find X6 / X7 / N2 / N3 / X8 series regulatory codes.
            "PHZ110", "PGFM10", "PGEM10", "PGU110", "PHN110", "PHT110",
            "PKB110", "PKC110", "PKC130",
        )
        register(
            DeviceBrand.ONEPLUS,
            // OnePlus 11 / 12R / Ace 3 / 13 / 13R / Open variants.
            "PHB110", "CPH2447", "CPH2449", "CPH2451", "PJE110", "CPH2585",
            "CPH2609", "CPH2551", "PJZ110", "CPH2653", "CPH2645", "salami",
        )
        register(
            DeviceBrand.VIVO,
            // X90 / X100 Pro / X100 Ultra and iQOO 12 / Neo 9 / 13 model codes.
            "V2241A", "PD2241", "V2307A", "PD2307", "V2324A", "PD2324",
            "V2338A", "PD2338", "V2366GA", "PD2366", "V2408A", "PD2408",
        )
        register(
            DeviceBrand.HUAWEI,
            // Pura 70 Pro / Pro+ / Ultra and Mate 60 family codes.
            "HBN-AL00", "HBN-AL10", "HBN-AL80", "HBP-AL00", "ALN-AL00", "ALN-AL80", "BRA-AL00",
        )
        register(
            DeviceBrand.HONOR,
            "BVL-AN00",
        )
    }

    private val sortedExactAliases = exactAliases.entries.sortedByDescending { it.key.length }
    private val sortedGenericCodes = genericModelBrands.entries
        .filter { it.key.length >= 5 }
        .sortedByDescending { it.key.length }

    private val pixelCodenames = setOf(
        "sailfish", "marlin", "walleye", "taimen", "blueline", "crosshatch",
        "bonito", "sargo", "coral", "flame", "sunfish", "redfin", "bramble",
        "barbet", "oriole", "raven", "panther", "cheetah", "lynx", "bluejay",
        "felix", "shiba", "husky", "akita", "caiman", "komodo", "comet", "tegu",
    )

    private val tabletModelCodes = setOf(
        "tangor", "tangorpro",
        "23043rp34c", "23043rp34g", "23043rp34i", "23046rp50c", "2307brpdcc",
    )

    private val iphoneFamily = mapOf(DeviceFamily.IPHONE to DeviceTemplate.ISLAND)
    private val pixelFamily = mapOf(DeviceFamily.PIXEL to DeviceTemplate.PIXEL)
    private val galaxyFamily = mapOf(DeviceFamily.GALAXY to DeviceTemplate.GALAXY)

    private val commonAndroidSizes = listOf(
        720 to 1280,
        720 to 1600,
        720 to 1640,
        1080 to 1920,
        1080 to 2160,
        1080 to 2220,
        1080 to 2280,
        1080 to 2310,
        1080 to 2340,
        1080 to 2352,
        1080 to 2376,
        1080 to 2400,
        1080 to 2408,
        1080 to 2412,
        1080 to 2460,
        1216 to 2640,
        1240 to 2772,
        1440 to 2560,
        1440 to 3200,
    )

    private val resolutionProfiles: Map<ScreenSize, ResolutionProfile> = buildMap {
        fun rule(
            shortEdge: Int,
            longEdge: Int,
            families: Set<DeviceFamily> = emptySet(),
            byBrand: Map<DeviceBrand, DeviceTemplate> = emptyMap(),
            byFamily: Map<DeviceFamily, DeviceTemplate> = emptyMap(),
            fallback: DeviceTemplate? = null,
        ) {
            put(
                ScreenSize(shortEdge, longEdge),
                ResolutionProfile(
                    families = families,
                    byBrand = byBrand,
                    byFamily = byFamily,
                    fallback = fallback,
                ),
            )
        }

        // iPhone families remain generic because several models share each logical resolution.
        rule(750, 1334, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(828, 1792, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1125, 2436, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1170, 2532, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1179, 2556, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1206, 2622, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1242, 2688, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1284, 2778, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1290, 2796, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)
        rule(1320, 2868, setOf(DeviceFamily.IPHONE), byFamily = iphoneFamily, fallback = DeviceTemplate.ISLAND)

        // Widely shared Android phone sizes stay generic when no brand resolves the ambiguity.
        for ((shortEdge, longEdge) in commonAndroidSizes) {
            rule(shortEdge, longEdge, fallback = DeviceTemplate.ANDROID)
        }

        rule(
            1200, 2670,
            families = setOf(DeviceFamily.XIAOMI_REDMI),
            byBrand = mapOf(DeviceBrand.XIAOMI to DeviceTemplate.XIAOMI_14),
            byFamily = mapOf(DeviceFamily.XIAOMI_REDMI to DeviceTemplate.XIAOMI_STYLE),
            fallback = DeviceTemplate.XIAOMI_14,
        )
        rule(
            1220, 2712,
            families = setOf(DeviceFamily.XIAOMI_REDMI),
            byFamily = mapOf(DeviceFamily.XIAOMI_REDMI to DeviceTemplate.XIAOMI_STYLE),
            fallback = DeviceTemplate.XIAOMI_STYLE,
        )
        rule(
            1256, 2760,
            families = setOf(DeviceFamily.HUAWEI_HONOR),
            byBrand = mapOf(DeviceBrand.HUAWEI to DeviceTemplate.HUAWEI_PURA_70),
            byFamily = mapOf(DeviceFamily.HUAWEI_HONOR to DeviceTemplate.HUAWEI_STYLE),
            fallback = DeviceTemplate.HUAWEI_PURA_70,
        )
        rule(
            1260, 2800,
            families = setOf(DeviceFamily.VIVO_IQOO),
            byBrand = mapOf(DeviceBrand.VIVO to DeviceTemplate.VIVO_X100),
            byFamily = mapOf(DeviceFamily.VIVO_IQOO to DeviceTemplate.VIVO_STYLE),
            fallback = DeviceTemplate.VIVO_X100,
        )
        rule(
            1264, 2800,
            families = setOf(DeviceFamily.HUAWEI_HONOR),
            byFamily = mapOf(DeviceFamily.HUAWEI_HONOR to DeviceTemplate.HUAWEI_STYLE),
            fallback = DeviceTemplate.HUAWEI_STYLE,
        )
        rule(
            1280, 2800,
            families = setOf(DeviceFamily.HUAWEI_HONOR),
            byBrand = mapOf(DeviceBrand.HONOR to DeviceTemplate.HONOR_MAGIC6_PRO),
            byFamily = mapOf(DeviceFamily.HUAWEI_HONOR to DeviceTemplate.HUAWEI_STYLE),
            fallback = DeviceTemplate.HONOR_MAGIC6_PRO,
        )

        // Pixel 9 series resolutions; only Pixel 9 itself has a concrete template.
        rule(
            1080, 2424,
            families = setOf(DeviceFamily.PIXEL),
            byFamily = pixelFamily,
            fallback = DeviceTemplate.PIXEL,
        )
        rule(
            1280, 2856,
            families = setOf(DeviceFamily.PIXEL),
            byFamily = pixelFamily,
            fallback = DeviceTemplate.PIXEL,
        )
        rule(
            1344, 2992,
            families = setOf(DeviceFamily.PIXEL),
            byFamily = pixelFamily,
            fallback = DeviceTemplate.PIXEL,
        )

        // Galaxy Ultra displays shared by several generations use the Galaxy style, not S24 Ultra.
        rule(
            1440, 2960,
            families = setOf(DeviceFamily.GALAXY),
            byFamily = galaxyFamily,
            fallback = DeviceTemplate.GALAXY,
        )
        rule(
            1440, 3040,
            families = setOf(DeviceFamily.GALAXY),
            byFamily = galaxyFamily,
            fallback = DeviceTemplate.GALAXY,
        )
        rule(
            1440, 3088,
            families = setOf(DeviceFamily.GALAXY),
            byFamily = galaxyFamily,
            fallback = DeviceTemplate.GALAXY,
        )
        rule(
            1440, 3120,
            families = setOf(DeviceFamily.GALAXY),
            byFamily = galaxyFamily,
            fallback = DeviceTemplate.GALAXY,
        )

        // 1440x3168 is shared by OPPO Find X7 Ultra and OnePlus 12: brand resolves the tie.
        rule(
            1440, 3168,
            families = setOf(DeviceFamily.OPPO_ONEPLUS),
            byBrand = mapOf(
                DeviceBrand.OPPO to DeviceTemplate.OPPO_FIND_X7_ULTRA,
                DeviceBrand.ONEPLUS to DeviceTemplate.ONEPLUS_12,
            ),
            byFamily = mapOf(DeviceFamily.OPPO_ONEPLUS to DeviceTemplate.OPPO_STYLE),
            fallback = DeviceTemplate.OPPO_STYLE,
        )
        rule(
            1440, 3216,
            families = setOf(DeviceFamily.OPPO_ONEPLUS),
            byFamily = mapOf(DeviceFamily.OPPO_ONEPLUS to DeviceTemplate.OPPO_STYLE),
            fallback = DeviceTemplate.OPPO_STYLE,
        )
    }

    private fun exactAliasFor(token: String): ModelAlias? {
        if (token.isEmpty()) return null
        exactAliases[token]?.let { return it }
        return exactPrefixAliases.firstOrNull { (prefix, _) -> token.startsWith(prefix) }?.second
    }

    private fun matchAliasInText(compact: String): ModelAlias? {
        if (compact.isEmpty()) return null
        for ((key, alias) in sortedExactAliases) {
            val index = compact.indexOf(key)
            if (index < 0) continue
            val remainder = compact.substring(index + key.length)
            if (!hasConflictingVariantSuffix(key, remainder)) return alias
        }
        for ((prefix, alias) in exactPrefixAliases) {
            if (compact.contains(prefix)) return alias
        }
        return null
    }

    /**
     * Prevents "Xiaomi 14 Ultra" or "Pixel 9 Pro" being read as the shorter concrete alias
     * merely because the filename contains no separator between the base name and suffix.
     */
    private fun hasConflictingVariantSuffix(aliasKey: String, remainder: String): Boolean {
        if (remainder.isEmpty()) return false
        if (variantSuffixes.any { remainder.startsWith(it) }) return true
        if (remainder.first().isDigit()) return false
        if (aliasKey.lastOrNull()?.isDigit() != true) return false
        val first = remainder.first()
        if (first !in singleLetterVariantSuffixes) return false
        if (remainder.length == 1 || remainder[1].isDigit()) return true
        val afterSingle = remainder.drop(1)
        return variantSuffixes.any { afterSingle.startsWith(it) }
    }

    private fun brandFromManufacturer(manufacturer: String?): DeviceBrand? {
        val value = normalizeDeviceToken(manufacturer)
        if (value.isEmpty()) return null
        return when {
            "apple" in value || "苹果" in value -> DeviceBrand.APPLE
            "redmi" in value || "红米" in value -> DeviceBrand.REDMI
            "poco" in value -> DeviceBrand.POCO
            "xiaomi" in value || "小米" in value -> DeviceBrand.XIAOMI
            "oneplus" in value || "一加" in value -> DeviceBrand.ONEPLUS
            "oppo" in value || "欧珀" in value -> DeviceBrand.OPPO
            "realme" in value || "真我" in value -> DeviceBrand.REALME
            "iqoo" in value -> DeviceBrand.IQOO
            "vivo" in value || "维沃" in value || "步步高" in value -> DeviceBrand.VIVO
            "honor" in value || "荣耀" in value -> DeviceBrand.HONOR
            "huawei" in value || "华为" in value -> DeviceBrand.HUAWEI
            "samsung" in value || "三星" in value -> DeviceBrand.SAMSUNG
            "google" in value || "谷歌" in value -> DeviceBrand.GOOGLE
            genericManufacturers.any { it in value } -> DeviceBrand.ANDROID
            else -> null
        }
    }

    private fun brandFromModel(model: String): DeviceBrand? {
        val token = normalizeDeviceToken(model)
        if (token.isEmpty()) return null
        brandFromCodeToken(token)?.let { return it }
        return when {
            token.startsWith("iphone") -> DeviceBrand.APPLE
            token.startsWith("pixel") || token.startsWith("googlepixel") -> DeviceBrand.GOOGLE
            token.startsWith("redmi") || token.startsWith("红米") -> DeviceBrand.REDMI
            token.startsWith("poco") -> DeviceBrand.POCO
            token.startsWith("xiaomi") || token.startsWith("小米") ||
                token.startsWith("mix") || token.startsWith("blackshark") ||
                XIAOMI_LEGACY_MODEL.matches(token) -> DeviceBrand.XIAOMI
            token.startsWith("oneplus") || token.startsWith("一加") -> DeviceBrand.ONEPLUS
            token.startsWith("realme") || token.startsWith("真我") -> DeviceBrand.REALME
            token.startsWith("oppo") || token.startsWith("findx") ||
                token.startsWith("findn") || token.startsWith("reno") -> DeviceBrand.OPPO
            token.startsWith("iqoo") -> DeviceBrand.IQOO
            token.startsWith("vivo") -> DeviceBrand.VIVO
            token.startsWith("honor") || token.startsWith("荣耀") ||
                token.startsWith("magic") -> DeviceBrand.HONOR
            token.startsWith("huawei") || token.startsWith("华为") ||
                token.startsWith("pura") || token.startsWith("mate") ||
                token.startsWith("nova") -> DeviceBrand.HUAWEI
            token.startsWith("galaxy") || token.startsWith("samsung") -> DeviceBrand.SAMSUNG
            else -> null
        }
    }

    private fun brandFromDeviceCode(device: String): DeviceBrand? {
        val token = normalizeDeviceToken(device)
        if (token.isEmpty()) return null
        brandFromCodeToken(token)?.let { return it }
        if (token in pixelCodenames) return DeviceBrand.GOOGLE
        return null
    }

    private fun brandFromCodeToken(token: String): DeviceBrand? {
        if (token.isEmpty()) return null
        exactAliases[token]?.let { return it.brand }
        exactPrefixAliases.firstOrNull { (prefix, _) -> token.startsWith(prefix) }?.let {
            return it.second.brand
        }
        genericModelBrands[token]?.let { return it }
        if (token in pixelCodenames) return DeviceBrand.GOOGLE
        return when {
            SAMSUNG_TABLET_CODE.matches(token) -> DeviceBrand.TABLET
            SAMSUNG_CODE.matches(token) -> DeviceBrand.SAMSUNG
            CPH_CODE.matches(token) -> DeviceBrand.OPPO
            ONEPLUS_OP_CODE.matches(token) -> DeviceBrand.ONEPLUS
            REALME_CODE.matches(token) -> DeviceBrand.REALME
            VIVO_CODE.matches(token) -> DeviceBrand.VIVO
            XIAOMI_GLOBAL_CODE.matches(token) -> DeviceBrand.XIAOMI
            HONOR_BVL_CODE.matches(token) -> DeviceBrand.HONOR
            else -> null
        }
    }

    private fun brandFromText(compact: String, tokens: List<String>): DeviceBrand? {
        for (token in tokens) {
            genericModelBrands[token]?.let { return it }
        }
        for ((code, brand) in sortedGenericCodes) {
            if (compact.contains(code)) return brand
        }
        return when {
            "iphone" in compact || "apple" in compact || "苹果" in compact -> DeviceBrand.APPLE
            "redmi" in compact || "红米" in compact -> DeviceBrand.REDMI
            "poco" in compact -> DeviceBrand.POCO
            "xiaomi" in compact || "小米" in compact || "blackshark" in compact -> DeviceBrand.XIAOMI
            "oneplus" in compact || "一加" in compact -> DeviceBrand.ONEPLUS
            "realme" in compact || "真我" in compact -> DeviceBrand.REALME
            "oppo" in compact || "findx" in compact || "findn" in compact ||
                "reno" in compact -> DeviceBrand.OPPO
            "iqoo" in compact -> DeviceBrand.IQOO
            "vivo" in compact -> DeviceBrand.VIVO
            "honor" in compact || "荣耀" in compact || "magic" in compact -> DeviceBrand.HONOR
            "huawei" in compact || "华为" in compact || "pura" in compact ||
                "mate" in compact || "nova" in compact -> DeviceBrand.HUAWEI
            "samsung" in compact || "galaxy" in compact -> DeviceBrand.SAMSUNG
            "pixel" in compact || "googlepixel" in compact -> DeviceBrand.GOOGLE
            else -> null
        }
    }

    private fun mergeBrand(manufacturer: DeviceBrand?, inferred: DeviceBrand?): DeviceBrand? = when {
        manufacturer == null -> inferred
        inferred == null -> manufacturer
        manufacturer == DeviceBrand.TABLET || inferred == DeviceBrand.TABLET -> DeviceBrand.TABLET
        manufacturer.family == inferred.family -> inferred
        else -> manufacturer
    }

    private fun compatible(aliasBrand: DeviceBrand, resolvedBrand: DeviceBrand?): Boolean =
        resolvedBrand == null || resolvedBrand.family == aliasBrand.family

    private fun isTabletModel(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        val folded = fold(value)
        val compact = normalizeDeviceToken(folded)
        if (compact.isEmpty()) return false
        if (compact in tabletModelCodes) return true
        if (compact.startsWith("ipad") ||
            compact.startsWith("pixeltablet") ||
            compact.startsWith("matepad") ||
            compact.startsWith("mediapad") ||
            compact.startsWith("honorpad") ||
            compact.startsWith("magicpad") ||
            compact.startsWith("xiaomipad") ||
            compact.startsWith("redmipad") ||
            compact.startsWith("pocopad") ||
            compact.startsWith("oppopad") ||
            compact.startsWith("onepluspad") ||
            compact.startsWith("realmepad") ||
            compact.startsWith("vivopad") ||
            compact.startsWith("iqoopad") ||
            compact.startsWith("legiony700")
        ) {
            return true
        }
        if (compact.contains("matepad") ||
            compact.contains("mediapad") ||
            compact.contains("magicpad") ||
            compact.contains("xiaomipad") ||
            compact.contains("redmipad") ||
            compact.contains("pocopad") ||
            compact.contains("oppopad") ||
            compact.contains("onepluspad") ||
            compact.contains("vivopad") ||
            compact.contains("iqoopad") ||
            compact.contains("legiony700")
        ) {
            return true
        }
        if (SAMSUNG_TABLET_CODE.matches(compact) || LENOVO_TABLET_CODE.matches(compact)) {
            return true
        }
        val tokens = folded.split(TOKEN_SEPARATOR)
        return tokens.any {
            it == "ipad" || it == "pad" || it == "tab" || it == "tablet" || it == "平板"
        }
    }

    private fun normalizeFileName(displayName: String): String {
        val bare = displayName.substringAfterLast('/').substringAfterLast('\\').let { name ->
            val dot = name.lastIndexOf('.')
            if (dot > 0 && name.length - dot <= 6) name.substring(0, dot) else name
        }
        val folded = fold(bare).replace("+", " plus ").replace(SCREENSHOT_MARKERS, " ")
        return folded
            .split(TOKEN_SEPARATOR)
            .filter { it.isNotEmpty() && it !in screenshotNoiseTokens }
            .joinToString(separator = " ")
    }

    private fun fold(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

    private fun normalizeDeviceToken(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val plusSafe = fold(value).replace("+", "plus")
        return buildString(plusSafe.length) {
            for (character in plusSafe) {
                if (character.isLetterOrDigit()) append(character)
            }
        }
    }

    private val genericManufacturers = listOf(
        "motorola", "moto", "sony", "nothing", "zte", "nubia", "redmagic",
        "meizu", "asus", "lenovo", "nokia", "hmd", "tcl", "alcatel", "infinix",
        "tecno", "itel", "ulefone", "doogee", "oukitel", "cubot", "fairphone",
        "essential", "lg", "htc", "sharp", "kyocera", "fujitsu", "blackshark",
    )

    private val variantSuffixes = listOf(
        "promax", "pro", "plus", "max", "ultra", "mini", "lite", "turbo",
        "fold", "flip", "neo", "note", "se", "fe", "4g", "gt",
    )

    private val singleLetterVariantSuffixes = setOf('a', 'c', 'e', 'i', 'r', 's', 't', 'x')

    private val screenshotNoiseTokens = setOf(
        "screenshot", "screenshots", "screencap", "screencaps", "screen", "shot", "capture", "captures",
    )

    private val TOKEN_SEPARATOR = Regex("[^\\p{L}\\p{N}]+")
    private val SCREENSHOT_MARKERS = Regex(
        "(?:screen[\\s_-]*(?:shot|capture|cap)s?|截[图圖屏]|屏幕快照|螢幕擷取|畫面擷取|スクリーンショット|스크린샷)",
        RegexOption.IGNORE_CASE,
    )
    private val SAMSUNG_CODE = Regex("^sm[a-z]\\d{2,}.*")
    private val SAMSUNG_TABLET_CODE = Regex("^(?:samsung)?sm[xtp]\\d.*")
    private val LENOVO_TABLET_CODE = Regex("^(?:lenovo)?tb[a-z]?\\d.*")
    private val CPH_CODE = Regex("^cph\\d{4}.*")
    private val ONEPLUS_OP_CODE = Regex("^op\\d{3}[a-z0-9]+$")
    private val REALME_CODE = Regex("^rmx\\d{4}.*")
    private val VIVO_CODE = Regex("^(?:v\\d{4}[a-z0-9]{0,3}|pd\\d{4}[a-z0-9]*)$")
    private val XIAOMI_GLOBAL_CODE = Regex("^m\\d{4}[a-z]\\d[a-z0-9]*$")
    private val XIAOMI_LEGACY_MODEL = Regex("^mi\\d+[a-z0-9]*$")
    private val HONOR_BVL_CODE = Regex("^bvl[a-z]{0,3}\\d.*")
}
