package com.modlab.sandbox.core.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing
import com.modlab.sandbox.core.error.ModLabError

@Composable
fun ModLabErrorBanner(
    error: ModLabError,
    modifier: Modifier = Modifier,
    onInspectDiagnostics: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(ModLabSpacing.Medium),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                )
                Text(
                    text = "${ModLabErrorFormatter.toCategoryTitle(error)} (${error.code})",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(
                text = error.message,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (onInspectDiagnostics != null || onDismiss != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (onDismiss != null) {
                        TextButton(onClick = onDismiss) {
                            Text(text = "Dismiss")
                        }
                    }
                    if (onInspectDiagnostics != null) {
                        TextButton(onClick = onInspectDiagnostics) {
                            Text(text = "Diagnostics")
                        }
                    }
                }
            }
        }
    }
}
