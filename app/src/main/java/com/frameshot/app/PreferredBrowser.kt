package com.frameshot.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.util.Locale

private val CommonBuiltInBrowserPackages = listOf(
    "com.vivo.browser",
    "com.android.browser",
    "com.heytap.browser",
    "com.huawei.browser",
    "com.hihonor.browser",
    "com.hihonor.baidu.browser",
    "com.sec.android.app.sbrowser",
    "com.transsion.phoenix",
    "com.asus.browser",
)

internal fun openBuiltInBrowser(context: Context, url: String): Boolean {
    val uri = Uri.parse(url)
    for (packageName in preferredBuiltInBrowserPackages()) {
        if (startBrowser(context, browserIntent(context, uri, packageName))) return true
    }
    return startBrowser(context, browserIntent(context, uri))
}

private fun preferredBuiltInBrowserPackages(): List<String> {
    val device = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
    val primary = when {
        device.contains("vivo") || device.contains("iqoo") ->
            listOf("com.vivo.browser")
        device.contains("xiaomi") || device.contains("redmi") || device.contains("poco") ->
            listOf("com.android.browser")
        device.contains("oppo") || device.contains("oneplus") || device.contains("realme") ->
            listOf("com.heytap.browser", "com.oppo.browser", "com.android.browser")
        device.contains("honor") || device.contains("hihonor") ->
            listOf("com.hihonor.browser", "com.hihonor.baidu.browser", "com.huawei.browser")
        device.contains("huawei") ->
            listOf("com.huawei.browser")
        device.contains("samsung") ->
            listOf("com.sec.android.app.sbrowser")
        device.contains("google") ->
            listOf("com.android.chrome")
        device.contains("asus") ->
            listOf("com.asus.browser")
        device.contains("transsion") || device.contains("infinix") ||
            device.contains("tecno") || device.contains("itel") ->
            listOf("com.transsion.phoenix")
        else -> emptyList()
    }
    return (primary + CommonBuiltInBrowserPackages).distinct()
}

private fun browserIntent(context: Context, uri: Uri, packageName: String? = null) =
    Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        if (packageName != null) setPackage(packageName)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

private fun startBrowser(context: Context, intent: Intent): Boolean = try {
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
