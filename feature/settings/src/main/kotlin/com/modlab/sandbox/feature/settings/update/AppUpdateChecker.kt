package com.modlab.sandbox.feature.settings.update

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModLabVersion
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val publishedAt: String?,
)

sealed interface UpdateCheckOutcome {
    data class UpToDate(val currentVersion: String, val latestTag: String) : UpdateCheckOutcome

    data class UpdateAvailable(val currentVersion: String, val release: GitHubReleaseInfo) : UpdateCheckOutcome
}

fun interface AppUpdateChecker {
    suspend fun checkLatestRelease(currentVersion: String): AppResult<UpdateCheckOutcome>
}

class GitHubReleaseUpdateChecker(
    private val endpointUrl: String = GITHUB_LATEST_RELEASE_API,
    private val fetcher: (String) -> HttpResponsePayload = ::fetchViaHttpUrlConnection,
) : AppUpdateChecker {
    override suspend fun checkLatestRelease(currentVersion: String): AppResult<UpdateCheckOutcome> {
        val response = try {
            fetcher(endpointUrl)
        } catch (ex: IOException) {
            return AppResult.Failure(
                AppError.Storage(
                    location = endpointUrl,
                    code = CODE_UPDATE_NETWORK_ERROR,
                    message = "无法连接 GitHub，请检查网络连接或稍后重试",
                    cause = ex,
                ),
            )
        }
        return parseResponse(currentVersion, response)
    }

    internal fun parseResponse(currentVersion: String, response: HttpResponsePayload): AppResult<UpdateCheckOutcome> =
        when (response.statusCode) {
            HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS -> AppResult.Failure(
                AppError.Storage(
                    location = endpointUrl,
                    code = CODE_UPDATE_RATE_LIMITED,
                    message = "GitHub 接口请求受限（HTTP ${response.statusCode}），请稍后再试",
                ),
            )

            HTTP_NOT_FOUND -> AppResult.Success(
                UpdateCheckOutcome.UpToDate(currentVersion = currentVersion, latestTag = "v$currentVersion"),
            )

            in HTTP_OK_MIN..HTTP_OK_MAX -> decodeAndCompare(currentVersion, response.body)

            else -> AppResult.Failure(
                AppError.Storage(
                    location = endpointUrl,
                    code = CODE_UPDATE_HTTP_ERROR,
                    message = "检查更新失败（HTTP ${response.statusCode}）",
                ),
            )
        }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeAndCompare(currentVersion: String, body: String): AppResult<UpdateCheckOutcome> {
        val dto = try {
            JSON.decodeFromString<GitHubReleaseDto>(body)
        } catch (ex: Exception) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "release_json",
                    code = CODE_UPDATE_PARSE_ERROR,
                    message = "解析版本发布信息失败",
                    cause = ex,
                ),
            )
        }
        val latestSemVer = SemVer.parseOrNull(dto.tagName)
        val currentSemVer = SemVer.parseOrNull(currentVersion)
        if (latestSemVer == null || currentSemVer == null) {
            return AppResult.Failure(
                AppError.Validation(
                    field = "tag_name",
                    code = CODE_UPDATE_PARSE_ERROR,
                    message = "无法识别版本号：${dto.tagName}",
                ),
            )
        }
        return if (latestSemVer.isNewerThan(currentSemVer)) {
            AppResult.Success(
                UpdateCheckOutcome.UpdateAvailable(
                    currentVersion = currentVersion,
                    release = dto.toReleaseInfo(latestSemVer.toString()),
                ),
            )
        } else {
            AppResult.Success(
                UpdateCheckOutcome.UpToDate(
                    currentVersion = currentVersion,
                    latestTag = dto.tagName,
                ),
            )
        }
    }

    companion object {
        const val GITHUB_REPO_URL = "https://github.com/laoxinH/modlab-sandbox"
        const val GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/laoxinH/modlab-sandbox/releases/latest"
        const val CODE_UPDATE_NETWORK_ERROR = "APP_UPDATE_NET_001"
        const val CODE_UPDATE_RATE_LIMITED = "APP_UPDATE_RATE_002"
        const val CODE_UPDATE_HTTP_ERROR = "APP_UPDATE_HTTP_003"
        const val CODE_UPDATE_PARSE_ERROR = "APP_UPDATE_PARSE_004"

        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val HTTP_OK_MIN = 200
        private const val HTTP_OK_MAX = 299
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429

        private val JSON = Json { ignoreUnknownKeys = true }

        private fun fetchViaHttpUrlConnection(url: String): HttpResponsePayload {
            val connection = (URI.create(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "ModLabSandbox/${ModLabVersion.VERSION_NAME}")
            }
            return try {
                val code = connection.responseCode
                val stream = if (code in HTTP_OK_MIN..HTTP_OK_MAX) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpResponsePayload(statusCode = code, body = body)
            } finally {
                connection.disconnect()
            }
        }
    }
}

data class HttpResponsePayload(val statusCode: Int, val body: String)

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("name") val name: String? = null,
    @SerialName("body") val body: String? = null,
    @SerialName("html_url") val htmlUrl: String = GitHubReleaseUpdateChecker.GITHUB_REPO_URL,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("assets") val assets: List<GitHubReleaseAssetDto> = emptyList(),
) {
    fun toReleaseInfo(normalizedVersion: String): GitHubReleaseInfo {
        val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val signedReleaseApks = apkAssets.filterNot {
            it.name.contains("releaseVerify", ignoreCase = true) || it.name.contains("debug", ignoreCase = true)
        }
        val preferredApk = signedReleaseApks.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
            ?: signedReleaseApks.firstOrNull()
            ?: apkAssets.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
            ?: apkAssets.firstOrNull()
        return GitHubReleaseInfo(
            tagName = tagName,
            versionName = normalizedVersion,
            title = name?.takeIf { it.isNotBlank() } ?: "ModLab Sandbox $tagName",
            releaseNotes = body?.trim().orEmpty().ifBlank { "本次发布包含功能改进与稳定性优化，点击下方按钮前往发布页查看详情。" },
            htmlUrl = htmlUrl.ifBlank { GitHubReleaseUpdateChecker.GITHUB_REPO_URL },
            apkDownloadUrl = preferredApk?.downloadUrl?.takeIf { it.isNotBlank() },
            publishedAt = publishedAt?.takeIf { it.isNotBlank() },
        )
    }
}

@Serializable
private data class GitHubReleaseAssetDto(
    @SerialName("name") val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
)
