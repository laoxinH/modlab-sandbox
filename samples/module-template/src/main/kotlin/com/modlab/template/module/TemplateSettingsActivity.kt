package com.modlab.template.module

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Minimal M3 Compose settings UI for the external `libxposed 102` module template. */
class TemplateSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                TemplateSettingsScreen()
            }
        }
    }
}

@Composable
private fun TemplateSettingsScreen() {
    val service by TemplateServiceBridge.serviceFlow.collectAsState()
    var snapshot by remember(service) { mutableStateOf(TemplateServiceBridge.readState()) }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "ModLab Module Template",
                style = MaterialTheme.typography.headlineSmall,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val statusText = if (snapshot.connected) {
                        val verPart = snapshot.frameworkVersion.takeIf { it.isNotBlank() }?.let { "$it / " }.orEmpty()
                        "${snapshot.frameworkName} (${verPart}API ${snapshot.apiVersion}) · 已激活"
                    } else {
                        "等待 IXposedService 握手"
                    }
                    Text(text = statusText, style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "启用 RemotePreferences 自定义 Banner",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(
                            checked = snapshot.overrideEnabled,
                            enabled = snapshot.connected,
                            onCheckedChange = { checked ->
                                if (TemplateServiceBridge.saveOverrideEnabled(checked)) {
                                    snapshot = TemplateServiceBridge.readState()
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
