package com.frameshot.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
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
    val fromCache: Boolean = false,
)

enum class UpdateFailureType(val preferenceValue: String) {
    NETWORK("network"),
    TIMEOUT("timeout"),
    HTTP("http"),
    INVALID_MANIFEST("invalid_manifest"),
    INVALID_URL("invalid_url"),
    UNKNOWN("unknown");

    val label: String
        get() = when (this) {
            NETWORK -> "网络连接失败"
            TIMEOUT -> "检查更新超时"
            HTTP -> "更新服务异常"
            INVALID_MANIFEST -> "更新清单无效"
            INVALID_URL -> "更新地址无效"
            UNKNOWN -> "检查更新失败"
        }

    companion object {
        fun fromPreferenceValue(value: String?): UpdateFailureType? =
            entries.firstOrNull { it.preferenceValue == value }
    }
}

data class UpdateUiState(
    val checking: Boolean = false,
    val available: UpdateRelease? = null,
    val statusMessage: String? = null,
    val usingCachedManifest: Boolean = false,
    val lastCheckedAt: Long? = null,
    val lastSuccessVersionCode: Int? = null,
    val lastSuccessVersionName: String? = null,
    val failureType: UpdateFailureType? = null,
    val failureAt: Long? = null,
)

internal class UpdateCheckException(
    message: String,
    val failureType: UpdateFailureType = UpdateFailureType.INVALID_MANIFEST,
    cause: Throwable? = null,
) : Exception(message, cause)

internal object AppUpdateRepository {
    private const val ConnectTimeoutMs = 4_000
    private const val ReadTimeoutMs = 5_000
    private const val MaxRedirects = 3
    private const val MaxManifestBytes = 64 * 1024
    private const val MaxVersionNameLength = 32
    private const val MaxChangelogItems = 20
    private const val MaxChangelogItemLength = 240

    suspend fun fetch(manifestUrl: String): Result<UpdateRelease> = withContext(Dispatchers.IO) {
        try {
            Result.success(fetchFirstAvailable(updateManifestUrls(manifestUrl)))
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Result.failure(normalizeFailure(failure))
        }
    }

    suspend fun fetch(manifestUrls: Collection<String>): Result<UpdateRelease> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(fetchFirstAvailable(manifestUrls))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Result.failure(normalizeFailure(failure))
            }
        }

    internal fun updateManifestUrls(primaryUrl: String): List<String> {
        val primary = runCatching { requireHttpsUrl(primaryUrl, "更新通道地址") }.getOrNull()
            ?: return listOfNotNull(primaryUrl.trim().takeIf { it.isNotEmpty() })
        val candidates = linkedSetOf(primary)
        val uri = URI(primary)
        val host = uri.host.orEmpty().lowercase()
        val parts = uri.rawPath.orEmpty()
            .trim('/')
            .split('/')
            .filter { it.isNotEmpty() }

        when (host) {
            "raw.githubusercontent.com" -> {
                if (parts.size >= 4) {
                    val owner = parts[0]
                    val repo = parts[1]
                    val ref = parts[2]
                    val path = parts.drop(3).joinToString("/")
                    candidates += jsDelivrUrl(owner, repo, ref, path)
                    candidates += githubRawUrl(owner, repo, ref, path)
                }
            }

            "github.com" -> {
                if (parts.size >= 5 && parts[2] in setOf("raw", "blob")) {
                    val owner = parts[0]
                    val repo = parts[1]
                    val refSections = parts.drop(3)
                    val isHeadsRef = refSections.size >= 3 &&
                        refSections[0] == "refs" &&
                        refSections[1] == "heads"
                    val ref = if (isHeadsRef) refSections[2] else refSections[0]
                    val path = refSections.drop(if (isHeadsRef) 3 else 1).joinToString("/")
                    if (path.isNotEmpty()) {
                        candidates += jsDelivrUrl(owner, repo, ref, path)
                        candidates += rawGitHubUrl(owner, repo, ref, path)
                    }
                }
            }

            "cdn.jsdelivr.net" -> {
                if (parts.size >= 4 && parts[0] == "gh") {
                    val repoSections = parts[2].split('@', limit = 2)
                    if (repoSections.size == 2 && repoSections[1].isNotEmpty()) {
                        val owner = parts[1]
                        val repo = repoSections[0]
                        val ref = repoSections[1]
                        val path = parts.drop(3).joinToString("/")
                        candidates += rawGitHubUrl(owner, repo, ref, path)
                        candidates += githubRawUrl(owner, repo, ref, path)
                    }
                }
            }
        }

        return candidates.toList()
    }

    private fun rawGitHubUrl(owner: String, repo: String, ref: String, path: String): String =
        "https://raw.githubusercontent.com/$owner/$repo/$ref/$path"

    private fun githubRawUrl(owner: String, repo: String, ref: String, path: String): String =
        "https://github.com/$owner/$repo/raw/$ref/$path"

    private fun jsDelivrUrl(owner: String, repo: String, ref: String, path: String): String =
        "https://cdn.jsdelivr.net/gh/$owner/$repo@$ref/$path"

    private fun fetchFirstAvailable(manifestUrls: Collection<String>): UpdateRelease {
        val candidates = manifestUrls
            .mapNotNull { runCatching { requireHttpsUrl(it, "更新通道地址") }.getOrNull() }
            .distinct()
        if (candidates.isEmpty()) {
            throw UpdateCheckException(
                "更新通道地址必须使用 HTTPS",
                UpdateFailureType.INVALID_URL,
            )
        }

        var firstFailure: UpdateCheckException? = null
        for (candidate in candidates) {
            try {
                return fetchFromUrl(candidate)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                val normalized = normalizeFailure(failure)
                if (firstFailure == null) firstFailure = normalized
            }
        }
        throw firstFailure ?: UpdateCheckException(
            "检查更新失败，请稍后重试",
            UpdateFailureType.UNKNOWN,
        )
    }

    private fun fetchFromUrl(url: String): UpdateRelease {
        var currentUrl = url
        var redirectCount = 0

        while (true) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = ConnectTimeoutMs
                readTimeout = ReadTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty(
                    "User-Agent",
                    "FrameShot/${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                )
            }
            try {
                val status = connection.responseCode
                if (status in RedirectStatuses) {
                    if (redirectCount >= MaxRedirects) {
                        throw UpdateCheckException(
                            "更新通道跳转次数过多",
                            UpdateFailureType.HTTP,
                        )
                    }
                    val location = connection.getHeaderField("Location")
                        ?.takeIf { it.isNotBlank() }
                        ?: throw UpdateCheckException(
                            "更新通道跳转地址无效",
                            UpdateFailureType.HTTP,
                        )
                    currentUrl = resolveHttpsRedirect(currentUrl, location)
                    redirectCount += 1
                    continue
                }
                if (status !in 200..299) {
                    throw UpdateCheckException(
                        "更新服务返回异常（$status）",
                        UpdateFailureType.HTTP,
                    )
                }
                if (connection.contentLengthLong > MaxManifestBytes) {
                    throw UpdateCheckException(
                        "版本清单内容过大",
                        UpdateFailureType.INVALID_MANIFEST,
                    )
                }
                val body = connection.inputStream.use { stream ->
                    readLimitedManifest(stream)
                }
                return parseManifest(body)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun resolveHttpsRedirect(baseUrl: String, location: String): String {
        val resolved = try {
            URI(baseUrl).resolve(location).toASCIIString()
        } catch (_: Exception) {
            throw UpdateCheckException(
                "更新通道跳转地址无效",
                UpdateFailureType.HTTP,
            )
        }
        return requireHttpsUrl(resolved, "更新通道跳转地址")
    }

    private fun readLimitedManifest(stream: java.io.InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4_096)
        var total = 0
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            total += count
            if (total > MaxManifestBytes) {
                throw UpdateCheckException(
                    "版本清单内容过大",
                    UpdateFailureType.INVALID_MANIFEST,
                )
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }

    internal fun encodeManifest(release: UpdateRelease): String = JSONObject().apply {
        put("versionCode", release.versionCode)
        put("versionName", release.versionName)
        put("downloadUrl", release.downloadUrl)
        put("changelog", JSONArray(release.changelog))
    }.toString()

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
                UpdateFailureType.INVALID_MANIFEST,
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

    internal fun failureType(failure: Throwable): UpdateFailureType = when (failure) {
        is UpdateCheckException -> failure.failureType
        is SocketTimeoutException -> UpdateFailureType.TIMEOUT
        is UnknownHostException, is IOException -> UpdateFailureType.NETWORK
        else -> UpdateFailureType.UNKNOWN
    }

    private fun normalizeFailure(failure: Exception): UpdateCheckException = when (failure) {
        is UpdateCheckException -> failure
        is SocketTimeoutException -> UpdateCheckException(
            "检查更新超时，请稍后重试",
            UpdateFailureType.TIMEOUT,
            failure,
        )
        is UnknownHostException -> UpdateCheckException(
            "网络不可用，请稍后重试",
            UpdateFailureType.NETWORK,
            failure,
        )
        is IOException -> UpdateCheckException(
            "网络连接失败，请稍后重试",
            UpdateFailureType.NETWORK,
            failure,
        )
        else -> UpdateCheckException(
            "检查更新失败，请稍后重试",
            UpdateFailureType.UNKNOWN,
            failure,
        )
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

    private fun requireHttpsUrl(
        value: String,
        label: String,
        failureType: UpdateFailureType = UpdateFailureType.INVALID_URL,
    ): String {
        val trimmed = value.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw UpdateCheckException("$label 格式不正确", failureType)
        }
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            throw UpdateCheckException("$label 必须使用 HTTPS 地址", failureType)
        }
        return uri.toASCIIString()
    }

    private val RedirectStatuses = setOf(301, 302, 303, 307, 308)
}

internal fun openUpdateDownloadLink(context: Context, url: String): Boolean {
    val uri = Uri.parse(url)
    val defaultBrowser = defaultBrowserPackage(context)
    if (defaultBrowser != null) {
        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(defaultBrowser)
        }
        if (startActivitySafely(context, browserIntent)) return true
    }
    val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return startActivitySafely(context, fallbackIntent)
}

private fun defaultBrowserPackage(context: Context): String? {
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
    }
    val resolved = context.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
        ?: return null
    val activityInfo = resolved.activityInfo ?: return null
    val packageName = activityInfo.packageName
    val activityName = activityInfo.name.orEmpty()
    if (packageName == "android" ||
        packageName == "com.android.intentresolver" ||
        activityName.contains("Resolver")
    ) {
        return null
    }
    return packageName
}

private fun startActivitySafely(context: Context, intent: Intent): Boolean {
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
