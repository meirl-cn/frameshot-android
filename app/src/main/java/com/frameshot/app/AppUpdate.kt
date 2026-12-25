package com.frameshot.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException

data class UpdateRelease(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val changelog: List<String>,
)

data class UpdateUiState(
    val checking: Boolean = false,
    val available: UpdateRelease? = null,
    val statusMessage: String? = null,
)

internal class UpdateCheckException(message: String) : Exception(message)

internal object AppUpdateRepository {
    private const val MaxManifestCharacters = 64 * 1024
    private const val MaxVersionNameLength = 32
    private const val MaxChangelogItems = 20
    private const val MaxChangelogItemLength = 240

    suspend fun fetch(manifestUrl: String): Result<UpdateRelease> = withContext(Dispatchers.IO) {
        runCatching {
            val safeManifestUrl = requireHttpsUrl(manifestUrl, "更新通道地址")
            val connection = (URL(safeManifestUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 7_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty(
                    "User-Agent",
                    "FrameShot/${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                )
            }
            try {
                val status = connection.responseCode
                if (status !in 200..299) {
                    throw UpdateCheckException("更新服务返回异常（$status）")
                }
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val result = StringBuilder()
                    val buffer = CharArray(4_096)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        if (result.length + count > MaxManifestCharacters) {
                            throw UpdateCheckException("版本清单内容过大")
                        }
                        result.append(buffer, 0, count)
                    }
                    result.toString().removePrefix("\uFEFF")
                }
                parseManifest(body)
            } finally {
                connection.disconnect()
            }
        }
    }

    internal fun parseManifest(raw: String): UpdateRelease {
        try {
            val json = JSONObject(raw)
            val versionCode = json.optInt("versionCode", -1)
            if (versionCode !in 1..2_100_000_000) {
                throw UpdateCheckException("版本清单缺少有效的 versionCode")
            }
            val versionName = json.optString("versionName").trim()
            if (versionName.isEmpty() || versionName.length > MaxVersionNameLength) {
                throw UpdateCheckException("版本清单缺少有效的 versionName")
            }
            val downloadUrl = requireHttpsUrl(
                json.optString("downloadUrl"),
                "网盘下载地址",
            )
            val changelog = parseChangelog(json.opt("changelog"))
            return UpdateRelease(
                versionCode = versionCode,
                versionName = versionName,
                downloadUrl = downloadUrl,
                changelog = changelog,
            )
        } catch (failure: UpdateCheckException) {
            throw failure
        } catch (_: JSONException) {
            throw UpdateCheckException("版本清单格式不正确")
        }
    }

    internal fun userMessage(failure: Throwable): String = when (failure) {
        is UpdateCheckException -> failure.message ?: "检查更新失败，请稍后重试"
        is UnknownHostException -> "网络不可用，请稍后重试"
        is SocketTimeoutException -> "检查更新超时，请稍后重试"
        is IOException -> "网络连接失败，请稍后重试"
        else -> "检查更新失败，请稍后重试"
    }

    private fun parseChangelog(value: Any?): List<String> {
        if (value == null) return emptyList()
        if (value !is JSONArray) {
            throw UpdateCheckException("版本清单的 changelog 必须是数组")
        }
        if (value.length() > MaxChangelogItems) {
            throw UpdateCheckException("版本清单的更新内容过多")
        }
        return buildList {
            for (index in 0 until value.length()) {
                val item = value.opt(index) as? String
                    ?: throw UpdateCheckException("版本清单包含无效的更新内容")
                val line = item.trim()
                if (line.length > MaxChangelogItemLength) {
                    throw UpdateCheckException("版本清单的更新内容过长")
                }
                if (line.isNotEmpty()) add(line)
            }
        }
    }

    private fun requireHttpsUrl(value: String, label: String): String {
        val trimmed = value.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw UpdateCheckException("$label 格式不正确")
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            throw UpdateCheckException("$label 必须使用 HTTPS 地址")
        }
        return uri.toASCIIString()
    }
}

internal fun openUpdateDownloadLink(context: Context, url: String): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
