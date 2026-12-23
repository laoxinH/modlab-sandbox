package com.modlab.sandbox.feature.settings.update

import com.modlab.sandbox.core.error.AppResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class SemVerAndUpdateCheckerTest {
    @Test
    fun `SemVer parses v-prefixed versions and orders pre-release identifiers correctly`() {
        val v121 = SemVer.parseOrNull("v1.2.1")!!
        val v130Rc1 = SemVer.parseOrNull("1.3.0-rc.1")!!
        val v130Rc2 = SemVer.parseOrNull("v1.3.0-rc.2")!!
        val v130 = SemVer.parseOrNull("v1.3.0")!!

        assertTrue(v130.isNewerThan(v121))
        assertTrue(v130.isNewerThan(v130Rc2))
        assertTrue(v130Rc2.isNewerThan(v130Rc1))
        assertTrue(v130Rc1.isNewerThan(v121))
        assertFalse(v121.isNewerThan(v130))
        assertEquals(0, v130.compareTo(SemVer.parseOrNull("1.3.0")!!))
        assertNull(SemVer.parseOrNull("not-a-version"))
        assertNull(SemVer.parseOrNull(""))
    }

    @Test
    fun `GitHubReleaseUpdateChecker detects newer release and prefers arm64 apk asset`() = runTest {
        val payload = """
            {
              "tag_name": "v1.3.0",
              "name": "ModLab Sandbox v1.3.0",
              "body": "### What's New\n- Global motion system",
              "html_url": "https://github.com/laoxinH/modlab-sandbox/releases/tag/v1.3.0",
              "published_at": "2026-12-23T00:00:00Z",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://example.com/checksums.txt"
                },
                {
                  "name": "modlab-sandbox-v1.3.0-arm64-v8a-release.apk",
                  "browser_download_url": "https://example.com/modlab-arm64.apk"
                }
              ]
            }
        """.trimIndent()
        val checker = GitHubReleaseUpdateChecker(
            fetcher = { HttpResponsePayload(statusCode = 200, body = payload) },
        )

        val result = checker.checkLatestRelease("1.2.1")
        val success = assertInstanceOf(AppResult.Success::class.java, result)
        val available = assertInstanceOf(UpdateCheckOutcome.UpdateAvailable::class.java, success.data)
        assertEquals("1.3.0", available.release.versionName)
        assertEquals("https://example.com/modlab-arm64.apk", available.release.apkDownloadUrl)
        assertTrue(available.release.releaseNotes.contains("Global motion system"))

        val sameResult = checker.checkLatestRelease("1.3.0") as AppResult.Success
        assertInstanceOf(UpdateCheckOutcome.UpToDate::class.java, sameResult.data)
    }

    @Test
    fun `GitHubReleaseUpdateChecker prefers formally signed release apk over releaseVerify`() = runTest {
        val payload = """
            {
              "tag_name": "v1.3.1",
              "name": "ModLab Sandbox v1.3.1",
              "body": "Signed release",
              "html_url": "https://github.com/laoxinH/modlab-sandbox/releases/tag/v1.3.1",
              "assets": [
                {
                  "name": "modlab-sandbox-v1.3.1-arm64-v8a-releaseVerify.apk",
                  "browser_download_url": "https://example.com/verify.apk"
                },
                {
                  "name": "modlab-sandbox-v1.3.1-arm64-v8a-release.apk",
                  "browser_download_url": "https://example.com/release.apk"
                }
              ]
            }
        """.trimIndent()
        val checker = GitHubReleaseUpdateChecker(
            fetcher = { HttpResponsePayload(statusCode = 200, body = payload) },
        )

        val result = checker.checkLatestRelease("1.3.0") as AppResult.Success
        val available = assertInstanceOf(UpdateCheckOutcome.UpdateAvailable::class.java, result.data)
        assertEquals("https://example.com/release.apk", available.release.apkDownloadUrl)
    }

    @Test
    fun `GitHubReleaseUpdateChecker maps network errors, rate limits, 404, and bad json cleanly`() = runTest {
        val offlineChecker = GitHubReleaseUpdateChecker(fetcher = { throw IOException("No route to host") })
        val offlineRes = offlineChecker.checkLatestRelease("1.3.0") as AppResult.Failure
        assertEquals(GitHubReleaseUpdateChecker.CODE_UPDATE_NETWORK_ERROR, offlineRes.error.code)

        val rateLimitChecker = GitHubReleaseUpdateChecker(
            fetcher = { HttpResponsePayload(statusCode = 403, body = """{"message":"rate limit"}""") },
        )
        val rateRes = rateLimitChecker.checkLatestRelease("1.3.0") as AppResult.Failure
        assertEquals(GitHubReleaseUpdateChecker.CODE_UPDATE_RATE_LIMITED, rateRes.error.code)

        val notFoundChecker = GitHubReleaseUpdateChecker(
            fetcher = { HttpResponsePayload(statusCode = 404, body = "{}") },
        )
        val notFoundRes = notFoundChecker.checkLatestRelease("1.3.0") as AppResult.Success
        assertInstanceOf(UpdateCheckOutcome.UpToDate::class.java, notFoundRes.data)

        val badJsonChecker = GitHubReleaseUpdateChecker(
            fetcher = { HttpResponsePayload(statusCode = 200, body = "not json") },
        )
        val badJsonRes = badJsonChecker.checkLatestRelease("1.3.0") as AppResult.Failure
        assertEquals(GitHubReleaseUpdateChecker.CODE_UPDATE_PARSE_ERROR, badJsonRes.error.code)
    }
}
