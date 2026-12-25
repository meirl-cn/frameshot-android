package com.frameshot.app


/** Maximum absolute pitch/yaw tilt in degrees for [EditorState.tiltX] and [EditorState.tiltY]. */
const val TILT_LIMIT_DEGREES = 45f

internal fun normalizedTiltDegrees(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-TILT_LIMIT_DEGREES, TILT_LIMIT_DEGREES) else 0f

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色")
}

data class UserSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val previewGlass: PreviewGlassSettings = PreviewGlassSettings(),
)

enum class Cutout(val label: String) {
    CENTER("居中"), LEFT("左侧"), ISLAND("胶囊"), NONE("无")
}

enum class FrameMaterial(val label: String) {
    METAL("金属"), MATTE("磨砂")
}

enum class ImageFit(val label: String) {
    FIT("完整显示"), FILL("填充裁剪")
}

enum class Backdrop(val label: String) {
    SOLID("纯色"), GRADIENT("渐变"), PHOTO("图片"), BLUR("模糊"), TRANSPARENT("透明")
}

enum class DeviceFamily(val label: String) {
    IPHONE("iPhone"),
    XIAOMI_REDMI("小米 / 红米"),
    OPPO_ONEPLUS("OPPO / 一加"),
    VIVO_IQOO("vivo / iQOO"),
    HUAWEI_HONOR("华为 / 荣耀"),
    GALAXY("三星 Galaxy"),
    PIXEL("Google Pixel"),
    ANDROID("通用 Android"),
    TABLET("平板电脑");
}

enum class DeviceTemplate(
    val label: String,
    val family: DeviceFamily,
    val screenAspect: Float,
    val defaultCutout: Cutout,
    val nativeSize: ScreenSize? = null,
) {
    IPHONE_15("iPhone 15", DeviceFamily.IPHONE, 1179, 2556, Cutout.ISLAND),
    IPHONE_15_PRO_MAX("iPhone 15 Pro Max", DeviceFamily.IPHONE, 1290, 2796, Cutout.ISLAND),
    ISLAND("iPhone 胶囊屏", DeviceFamily.IPHONE, 9f / 19.5f, Cutout.ISLAND),

    XIAOMI_14("小米 14", DeviceFamily.XIAOMI_REDMI, 1200, 2670, Cutout.CENTER),
    REDMI_NOTE_13_PRO("Redmi Note 13 Pro 5G", DeviceFamily.XIAOMI_REDMI, 1220, 2712, Cutout.CENTER),
    XIAOMI_STYLE("小米 / 红米通用", DeviceFamily.XIAOMI_REDMI, 9f / 20f, Cutout.CENTER),

    OPPO_FIND_X7_ULTRA("OPPO Find X7 Ultra", DeviceFamily.OPPO_ONEPLUS, 1440, 3168, Cutout.CENTER),
    ONEPLUS_12("一加 12", DeviceFamily.OPPO_ONEPLUS, 1440, 3168, Cutout.CENTER),
    OPPO_STYLE("OPPO / 一加通用", DeviceFamily.OPPO_ONEPLUS, 9f / 20f, Cutout.CENTER),

    IQOO_NEO5("iQOO Neo5", DeviceFamily.VIVO_IQOO, 1080, 2400, Cutout.CENTER),
    IQOO_NEO5_LITE("iQOO Neo5 活力版", DeviceFamily.VIVO_IQOO, 1080, 2408, Cutout.CENTER),
    VIVO_X100("vivo X100", DeviceFamily.VIVO_IQOO, 1260, 2800, Cutout.CENTER),
    VIVO_STYLE("vivo / iQOO 通用", DeviceFamily.VIVO_IQOO, 9f / 20f, Cutout.CENTER),

    HUAWEI_PURA_70("华为 Pura 70", DeviceFamily.HUAWEI_HONOR, 1256, 2760, Cutout.CENTER),
    HONOR_MAGIC6_PRO("荣耀 Magic6 Pro", DeviceFamily.HUAWEI_HONOR, 1280, 2800, Cutout.ISLAND),
    HUAWEI_STYLE("华为 / 荣耀通用", DeviceFamily.HUAWEI_HONOR, 9f / 20f, Cutout.CENTER),

    GALAXY_S24_ULTRA("Galaxy S24 Ultra", DeviceFamily.GALAXY, 1440, 3120, Cutout.CENTER),
    GALAXY("Galaxy 风格", DeviceFamily.GALAXY, 9f / 19.3f, Cutout.CENTER),
    PIXEL_9("Pixel 9", DeviceFamily.PIXEL, 1080, 2424, Cutout.CENTER),
    PIXEL("Pixel 风格", DeviceFamily.PIXEL, 9f / 20f, Cutout.CENTER),

    ANDROID("通用 Android", DeviceFamily.ANDROID, 9f / 19.5f, Cutout.CENTER),
    LONG("长截图", DeviceFamily.ANDROID, 9f / 24f, Cutout.NONE),
    CUSTOM("自定义 PNG", DeviceFamily.ANDROID, 9f / 19.5f, Cutout.NONE),
    TABLET("横版平板", DeviceFamily.TABLET, 4f / 3f, Cutout.NONE);

    constructor(
        label: String, family: DeviceFamily, width: Int, height: Int, defaultCutout: Cutout,
    ) : this(label, family, width.toFloat() / height, defaultCutout, ScreenSize(width, height))

    fun orientedScreenAspect(sourceAspect: Float): Float = when (this) {
        TABLET -> screenAspect
        LONG -> sourceAspect.coerceIn(0.08f, 8f)
        else -> if (sourceAspect > 1.05f) 1f / screenAspect else screenAspect
    }
}

enum class CanvasRatio(val label: String, val aspect: Float? = null) {
    AUTO("自适应"), SQUARE("1:1", 1f), PORTRAIT("4:5", 4f / 5f), STORY("9:16", 9f / 16f),
    WIDE("16:9", 16f / 9f), THREE_FOUR("3:4", 3f / 4f), FOUR_THREE("4:3", 4f / 3f), CUSTOM("自定义")
}

data class EditorState(
    val template: DeviceTemplate = DeviceTemplate.IPHONE_15,
    val realisticFrame: Boolean = true,
    val frameColor: Int = 0xFF262630.toInt(),
    val bezel: Float = 1f,
    val screenCorner: Float = 1f,
    val bodyCorner: Float = 1f,
    val cutout: Cutout = template.defaultCutout,
    val material: FrameMaterial = FrameMaterial.METAL,
    val showButtons: Boolean = true,
    val reflection: Float = 0.08f,
    val fit: ImageFit = ImageFit.FILL,
    val background: Backdrop = Backdrop.GRADIENT,
    val color: Int = 0xFFF2EDF7.toInt(),
    val gradientStart: Int = 0xFFDDE1FF.toInt(),
    val gradientEnd: Int = 0xFFFFDAD6.toInt(),
    val gradientAngle: Float = 39f,
    val backgroundUri: String? = null,
    val blur: Float = 0.57f,
    val brightness: Float = 0f,
    val saturation: Float = 1f,
    val grain: Float = 0f,
    val ratio: CanvasRatio = CanvasRatio.AUTO,
    val canvasWidth: Int = 1600,
    val canvasHeight: Int = 2000,
    val padding: Float = 0.24f,
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val rotation: Float = 0f,
    val tiltX: Float = 0f,
    val tiltY: Float = 0f,
    val shadowColor: Int = 0xFF211739.toInt(),
    val shadowOpacity: Float = 0.26f,
    val shadowBlur: Float = 0.42f,
    val shadowX: Float = 0.01f,
    val shadowY: Float = 0.039f,
    val customFrameUri: String? = null,
    val screenLeft: Float = 0.07f,
    val screenTop: Float = 0.035f,
    val screenRight: Float = 0.93f,
    val screenBottom: Float = 0.965f
) {
    fun canvasAspect(sourceWidth: Int, sourceHeight: Int): Float = when (ratio) {
        CanvasRatio.CUSTOM -> canvasWidth.coerceAtLeast(1).toFloat() / canvasHeight.coerceAtLeast(1)
        CanvasRatio.AUTO -> {
            val sourceAspect = sourceWidth.coerceAtLeast(1).toFloat() / sourceHeight.coerceAtLeast(1)
            val frameAspect = when (template) {
                DeviceTemplate.CUSTOM, DeviceTemplate.LONG -> sourceAspect
                else -> template.orientedScreenAspect(sourceAspect)
            }
            frameAspect.coerceIn(0.16f, 6f)
        }
        else -> requireNotNull(ratio.aspect)
    }

    fun usingTemplate(template: DeviceTemplate): EditorState = copy(
        template = template,
        realisticFrame = template != this.template || realisticFrame,
        cutout = template.defaultCutout,
        fit = when (template) {
            DeviceTemplate.LONG, DeviceTemplate.TABLET -> ImageFit.FIT
            else -> fit
        },
        ratio = if (template == DeviceTemplate.TABLET && ratio == CanvasRatio.PORTRAIT) {
            CanvasRatio.FOUR_THREE
        } else {
            ratio
        },
    )
}

enum class EditorTool(val label: String) {
    PRESET("模板"), DEVICE("机型"), BACKGROUND("背景"), CANVAS("画布"), SHADOW("阴影"), ADJUST("调节")
}

data class GradientPreset(val label: String, val start: Int, val end: Int, val angle: Float = 39f)

val gradientPresets = listOf(
    GradientPreset("云霞", 0xFFDDE1FF.toInt(), 0xFFFFDAD6.toInt()),
    GradientPreset("海雾", 0xFFBAE9FA.toInt(), 0xFFB9BFFE.toInt(), 54f),
    GradientPreset("鸢尾", 0xFFF0CBE9.toInt(), 0xFFC5B2F8.toInt(), 56f),
    GradientPreset("薄荷", 0xFFB0DFDE.toInt(), 0xFFE1F1CC.toInt(), 52f),
    GradientPreset("桃日", 0xFFFFE4B5.toInt(), 0xFFF4BBC8.toInt(), 38f),
    GradientPreset("蓝夜", 0xFF252440.toInt(), 0xFF52649A.toInt(), 65f)
)
