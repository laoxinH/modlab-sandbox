package com.modlab.sample.guest

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File

private data class GuestProbeSnapshot(
    val packageName: String,
    val processName: String,
    val versionAndInstallCap: String,
    val persistedToken: String,
    val ioProbeResult: String,
    val statusBanner: String,
    val remoteProviderResult: String,
    val crossContainerStatus: String,
)

class MainActivity : ComponentActivity() {
    private var crossContainerStatus by mutableStateOf("IDLE")
    private var snapshotState by mutableStateOf<GuestProbeSnapshot?>(null)

    private val openDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        crossContainerStatus = if (uri != null) {
            val size = runCatching {
                contentResolver.openInputStream(uri)?.use { it.readBytes().size } ?: -1
            }.getOrDefault(-1)
            "PICKER_OK uri=$uri bytes=$size"
        } else {
            "PICKER_CANCELLED"
        }
        Log.i(TAG, "CrossContainerPicker: $crossContainerStatus")
        refreshSnapshot()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        inspectLaunchIntent(intent)
        refreshSnapshot()
        val initial = snapshotState ?: captureSnapshot()
        Log.i(
            TAG,
            "package=${initial.packageName} process=${initial.processName} " +
                "version=${initial.versionAndInstallCap} token=${initial.persistedToken} " +
                "banner=${initial.statusBanner} io=${initial.ioProbeResult} " +
                "remote=${initial.remoteProviderResult} cross=${initial.crossContainerStatus}",
        )
        setContent {
            MaterialTheme {
                GuestDemoScreen(
                    snapshot = snapshotState ?: initial,
                    onRefresh = ::refreshSnapshot,
                    onSendNotification = ::postClickThroughNotification,
                    onOpenPicker = ::launchSystemPicker,
                    onOpenBrowser = ::launchExternalBrowser,
                    onShareFile = ::launchFileProviderShare,
                    onIntentSelfUpdate = { runAsyncSelfUpdate(usePackageInstaller = false) },
                    onSessionSelfUpdate = { runAsyncSelfUpdate(usePackageInstaller = true) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        inspectLaunchIntent(intent)
        refreshSnapshot()
    }

    private fun inspectLaunchIntent(launchIntent: Intent?) {
        val fromNotif = launchIntent?.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false) == true
        if (fromNotif) {
            crossContainerStatus = "NOTIFICATION_CLICKED_OK (from_notification=true)"
            Log.i(TAG, "NotificationClickThrough: $crossContainerStatus")
        }
    }

    private fun refreshSnapshot() {
        snapshotState = captureSnapshot()
    }

    private fun captureSnapshot(): GuestProbeSnapshot = GuestProbeSnapshot(
        packageName = packageName,
        processName = Application.getProcessName(),
        versionAndInstallCap = SelfUpdateProbe.versionSummary(this),
        persistedToken = SelfUpdateProbe.ensurePersistedToken(this),
        ioProbeResult = GuestProbe.runFilesDirSelfTest(filesDir),
        statusBanner = GuestProbe.getStatusBanner(),
        remoteProviderResult = probeRemoteContentProvider(),
        crossContainerStatus = crossContainerStatus,
    )

    private fun runAsyncSelfUpdate(usePackageInstaller: Boolean) {
        crossContainerStatus = "DOWNLOADING_UPDATE..."
        refreshSnapshot()
        Thread {
            val result = runCatching {
                val apkFile = SelfUpdateProbe.downloadUpdateApk(this)
                if (usePackageInstaller) {
                    SelfUpdateProbe.launchPackageInstallerSessionUpdate(this, apkFile)
                } else {
                    SelfUpdateProbe.launchApkViewUpdate(this, apkFile)
                }
            }.getOrElse { err ->
                "UPDATE_ERR ${err.javaClass.simpleName}:${err.message}"
            }
            Log.i(TAG, "SelfUpdate: $result")
            runOnUiThread {
                crossContainerStatus = result
                refreshSnapshot()
            }
        }.start()
    }

    private fun postClickThroughNotification() {
        crossContainerStatus = runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ModLab Guest Demo Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            )
            manager.createNotificationChannel(channel)
            val clickIntent = Intent(this, MainActivity::class.java).apply {
                putExtra(EXTRA_FROM_NOTIFICATION, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingIntent = PendingIntent.getActivity(
                this,
                NOTIFICATION_ID,
                clickIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_guest_notif)
                .setContentTitle("ModLab Guest Demo Notification")
                .setContentText("Tap to verify sandbox PendingIntent click-through")
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
            "NOTIFICATION_POSTED_OK id=$NOTIFICATION_ID"
        }.getOrElse { err ->
            "NOTIFICATION_ERR ${err.javaClass.simpleName}:${err.message}"
        }
        Log.i(TAG, "NotificationPost: $crossContainerStatus")
        refreshSnapshot()
    }

    private fun launchSystemPicker() {
        runCatching {
            openDocumentLauncher.launch(arrayOf("*/*"))
            crossContainerStatus = "PICKER_LAUNCHED"
        }.onFailure { err ->
            crossContainerStatus = "PICKER_ERR ${err.javaClass.simpleName}:${err.message}"
        }
        Log.i(TAG, "SystemPickerLaunch: $crossContainerStatus")
        refreshSnapshot()
    }

    private fun launchExternalBrowser() {
        crossContainerStatus = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BROWSER_TEST_URL)))
            "BROWSER_LAUNCHED_OK ($BROWSER_TEST_URL)"
        }.getOrElse { err ->
            "BROWSER_ERR ${err.javaClass.simpleName}:${err.message}"
        }
        Log.i(TAG, "ExternalBrowserLaunch: $crossContainerStatus")
        refreshSnapshot()
    }

    private fun launchFileProviderShare() {
        crossContainerStatus = runCatching {
            val file = File(cacheDir, SHARE_PROBE_FILE_NAME).apply {
                writeText(SHARE_PROBE_CONTENT, Charsets.UTF_8)
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(sendIntent, "Share ModLab Probe"))
            "SHARE_LAUNCHED_OK uri=$uri"
        }.getOrElse { err ->
            "SHARE_ERR ${err.javaClass.simpleName}:${err.message}"
        }
        Log.i(TAG, "FileProviderShare: $crossContainerStatus")
        refreshSnapshot()
    }

    private fun probeRemoteContentProvider(): String {
        val mainPid = Process.myPid()
        val uri = Uri.parse(RemoteProbeProvider.CONTENT_URI_STRING)
        return runCatching {
            val reply = contentResolver.call(uri, RemoteProbeProvider.METHOD_PING, null, null)
                ?: return@runCatching "REMOTE_CP_NULL mainPid=$mainPid"
            val status = reply.getString(RemoteProbeProvider.KEY_STATUS) ?: "REMOTE_CP_NO_STATUS"
            val remotePid = reply.getInt(RemoteProbeProvider.KEY_PID, -1)
            val remoteProc = reply.getString(RemoteProbeProvider.KEY_PROCESS_NAME).orEmpty()
            "$status pid=$remotePid mainPid=$mainPid proc=$remoteProc"
        }.getOrElse { err ->
            "REMOTE_CP_ERR mainPid=$mainPid ${err.javaClass.simpleName}:${err.message}"
        }
    }

    companion object {
        private const val TAG = "ModLabGuestDemo"
        private const val CHANNEL_ID = "modlab_guest_demo_channel"
        private const val NOTIFICATION_ID = 1001
        const val EXTRA_FROM_NOTIFICATION = "from_notification"
        private const val BROWSER_TEST_URL = "https://example.com"
        private const val SHARE_PROBE_FILE_NAME = "modlab_share_probe.txt"
        private const val SHARE_PROBE_CONTENT = "ModLab FileProvider share probe OK\n"
    }
}

@Composable
private fun GuestDemoScreen(
    snapshot: GuestProbeSnapshot,
    onRefresh: () -> Unit,
    onSendNotification: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenBrowser: () -> Unit,
    onShareFile: () -> Unit,
    onIntentSelfUpdate: () -> Unit,
    onSessionSelfUpdate: () -> Unit,
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(SCREEN_PADDING),
            verticalArrangement = Arrangement.spacedBy(ITEM_SPACING),
        ) {
            Text(text = "ModLab Guest Demo", style = MaterialTheme.typography.headlineSmall)
            ProbeInfoCard(label = "Version & Install Cap", value = snapshot.versionAndInstallCap)
            ProbeInfoCard(label = "Persisted User Token", value = snapshot.persistedToken)
            ProbeInfoCard(label = "Package Name", value = snapshot.packageName)
            ProbeInfoCard(label = "Process Name", value = snapshot.processName)
            ProbeInfoCard(label = "FilesDir IO Probe", value = snapshot.ioProbeResult)
            ProbeInfoCard(label = "Hook Status Banner", value = snapshot.statusBanner)
            ProbeInfoCard(label = "Remote Provider Probe", value = snapshot.remoteProviderResult)
            ProbeInfoCard(label = "Cross-Container Probe", value = snapshot.crossContainerStatus)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ITEM_SPACING),
            ) {
                Button(onClick = onIntentSelfUpdate, modifier = Modifier.weight(1f)) {
                    Text(text = "Update (Intent)")
                }
                Button(onClick = onSessionSelfUpdate, modifier = Modifier.weight(1f)) {
                    Text(text = "Update (Session)")
                }
            }
            Button(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                Text(text = "Re-run Probe")
            }
            OutlinedButton(onClick = onSendNotification, modifier = Modifier.fillMaxWidth()) {
                Text(text = "Send Notification")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ITEM_SPACING),
            ) {
                OutlinedButton(onClick = onOpenPicker, modifier = Modifier.weight(1f)) {
                    Text(text = "Open SAF Picker")
                }
                OutlinedButton(onClick = onOpenBrowser, modifier = Modifier.weight(1f)) {
                    Text(text = "Open Browser")
                }
            }
            OutlinedButton(onClick = onShareFile, modifier = Modifier.fillMaxWidth()) {
                Text(text = "Share File (FileProvider)")
            }
        }
    }
}

@Composable
private fun ProbeInfoCard(label: String, value: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(CARD_PADDING),
            verticalArrangement = Arrangement.spacedBy(CARD_SPACING),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium)
            Text(text = value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private val SCREEN_PADDING = 16.dp
private val ITEM_SPACING = 12.dp
private val CARD_PADDING = 12.dp
private val CARD_SPACING = 4.dp
