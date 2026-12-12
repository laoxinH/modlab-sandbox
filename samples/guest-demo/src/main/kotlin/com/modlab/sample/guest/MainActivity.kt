package com.modlab.sample.guest

import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private data class GuestProbeSnapshot(
    val packageName: String,
    val processName: String,
    val ioProbeResult: String,
    val statusBanner: String,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initial = captureSnapshot()
        Log.i(
            TAG,
            "package=${initial.packageName} process=${initial.processName} " +
                "banner=${initial.statusBanner} io=${initial.ioProbeResult}",
        )
        setContent {
            MaterialTheme {
                var snapshot by remember { mutableStateOf(initial) }
                GuestDemoScreen(
                    snapshot = snapshot,
                    onRefresh = { snapshot = captureSnapshot() },
                )
            }
        }
    }

    private fun captureSnapshot(): GuestProbeSnapshot = GuestProbeSnapshot(
        packageName = packageName,
        processName = Application.getProcessName(),
        ioProbeResult = GuestProbe.runFilesDirSelfTest(filesDir),
        statusBanner = GuestProbe.getStatusBanner(),
    )

    companion object {
        private const val TAG = "ModLabGuestDemo"
    }
}

@Composable
private fun GuestDemoScreen(snapshot: GuestProbeSnapshot, onRefresh: () -> Unit) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(SCREEN_PADDING),
            verticalArrangement = Arrangement.spacedBy(ITEM_SPACING),
        ) {
            Text(text = "ModLab Guest Demo", style = MaterialTheme.typography.headlineSmall)
            ProbeInfoCard(label = "Package Name", value = snapshot.packageName)
            ProbeInfoCard(label = "Process Name", value = snapshot.processName)
            ProbeInfoCard(label = "FilesDir IO Probe", value = snapshot.ioProbeResult)
            ProbeInfoCard(label = "Hook Status Banner", value = snapshot.statusBanner)
            Button(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                Text(text = "Re-run Probe")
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
