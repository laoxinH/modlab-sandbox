package com.modlab.sample.guest

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal object SelfUpdateProbe {
    private const val PREFS_NAME = "guest_demo_update_prefs"
    private const val KEY_PERSISTED_TOKEN = "persisted_user_token"
    private const val UPDATE_FILE_NAME = "downloaded_update.apk"
    private const val FILE_PROVIDER_AUTHORITY = "com.modlab.sample.guest.fileprovider"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val LOCAL_UPDATE_URL = "http://127.0.0.1:18080/update.apk"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 15_000

    fun versionSummary(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        val canInstall = context.packageManager.canRequestPackageInstalls()
        "v${info.versionName} (${info.longVersionCode}) · canInstall=$canInstall"
    }.getOrElse { "ERR:${it.javaClass.simpleName}" }

    fun ensurePersistedToken(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_PERSISTED_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "token-${UUID.randomUUID().toString().take(8)}"
        prefs.edit().putString(KEY_PERSISTED_TOKEN, created).apply()
        return created
    }

    fun downloadUpdateApk(context: Context, urlString: String = LOCAL_UPDATE_URL): File {
        val target = File(context.cacheDir, UPDATE_FILE_NAME)
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "HTTP ${connection.responseCode} downloading update APK"
            }
            connection.inputStream.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        } finally {
            connection.disconnect()
        }
        return target
    }

    fun launchApkViewUpdate(context: Context, apkFile: File): String {
        val uri = FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return "INTENT_UPDATE_LAUNCHED bytes=${apkFile.length()} uri=$uri"
    }

    fun launchPackageInstallerSessionUpdate(context: Context, apkFile: File): String {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0L, apkFile.length()).use { out ->
                apkFile.inputStream().use { input -> input.copyTo(out) }
                session.fsync(out)
            }
            val callbackIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                sessionId,
                callbackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pendingIntent.intentSender)
        }
        return "PI_SESSION_COMMITTED id=$sessionId bytes=${apkFile.length()}"
    }
}
