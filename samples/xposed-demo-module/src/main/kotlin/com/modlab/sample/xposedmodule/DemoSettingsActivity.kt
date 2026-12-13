package com.modlab.sample.xposedmodule

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Interactive management page demonstrating `libxposed-service` API 102 activation and
 * cross-process `RemotePreferences` persistence inside ModLab Sandbox.
 */
class DemoSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                val service by DemoXposedServiceClient.serviceFlow.collectAsState()
                var snapshot by remember { mutableStateOf(DemoXposedServiceClient.readSnapshot()) }
                var statusNote by remember { mutableStateOf("") }

                LaunchedEffect(service) {
                    snapshot = DemoXposedServiceClient.readSnapshot()
                    Log.i(
                        TAG,
                        "DemoSettingsActivity connected=${snapshot.isConnected} " +
                            "framework=${snapshot.frameworkName} api=${snapshot.apiVersion} " +
                            "customBanner=${snapshot.customBannerEnabled}",
                    )
                }

                DemoSettingsScreen(
                    snapshot = snapshot,
                    statusNote = statusNote,
                    onToggleCustomBanner = { enabled ->
                        val saved = DemoXposedServiceClient.saveBannerPreference(
                            enabled = enabled,
                            customText = snapshot.customBannerText,
                        )
                        snapshot = DemoXposedServiceClient.readSnapshot()
                        statusNote = if (saved) {
                            "RemotePreferences 已保存：${
                                DemoXposedConfig.resolveEffectiveBanner(
                                    snapshot.customBannerEnabled,
                                    snapshot.customBannerText,
                                )
                            }"
                        } else {
                            "保存失败：尚未连接到 IXposedService"
                        }
                        Log.i(TAG, "Saved customBanner=$enabled ok=$saved")
                    },
                    onRefresh = {
                        snapshot = DemoXposedServiceClient.readSnapshot()
                        statusNote = "已刷新服务状态"
                    },
                )
            }
        }
    }

    companion object {
        private const val TAG = "ModLabXposedDemo"
    }
}

@Composable
private fun DemoSettingsScreen(
    snapshot: DemoServiceSnapshot,
    statusNote: String,
    onToggleCustomBanner: (Boolean) -> Unit,
    onRefresh: () -> Unit,
) {
    val activeTitle = if (snapshot.isConnected) {
        "${snapshot.frameworkName} (API ${snapshot.apiVersion}) · 已激活"
    } else {
        "未连接 Xposed 框架服务"
    }
    val effectiveBanner = DemoXposedConfig.resolveEffectiveBanner(
        customEnabled = snapshot.customBannerEnabled,
        customText = snapshot.customBannerText,
    )
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(SCREEN_PADDING),
            verticalArrangement = Arrangement.spacedBy(ITEM_SPACING),
        ) {
            Text(text = "ModLab Xposed Demo 管理页", style = MaterialTheme.typography.headlineSmall)
            DemoInfoCard(
                label = "IXposedService 连接状态",
                value = activeTitle,
                supporting = if (snapshot.isConnected) {
                    "框架版本：${snapshot.frameworkVersion.ifBlank { "1.0" }}\n" +
                        "当前作用域：${snapshot.scopes.joinToString().ifBlank { "未配置" }}"
                } else {
                    "请通过 ModLab 沙盒打开模块管理页以自动注入 IXposedService"
                },
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(CARD_PADDING),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(CARD_SPACING),
                    ) {
                        Text(text = "启用自定义 Banner 文案", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "生效文案：$effectiveBanner",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = snapshot.customBannerEnabled,
                        enabled = snapshot.isConnected,
                        onCheckedChange = onToggleCustomBanner,
                    )
                }
            }
            if (statusNote.isNotBlank()) {
                Text(text = statusNote, style = MaterialTheme.typography.bodyMedium)
            }
            Button(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                Text(text = "刷新服务与配置状态")
            }
        }
    }
}

@Composable
private fun DemoInfoCard(label: String, value: String, supporting: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(CARD_PADDING),
            verticalArrangement = Arrangement.spacedBy(CARD_SPACING),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium)
            Text(text = value, style = MaterialTheme.typography.titleMedium)
            Text(text = supporting, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val SCREEN_PADDING = 16.dp
private val ITEM_SPACING = 12.dp
private val CARD_PADDING = 14.dp
private val CARD_SPACING = 4.dp
