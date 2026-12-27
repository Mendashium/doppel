package yokai.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import yokai.desktop.DesktopAppContainer
import yokai.sync.SyncConfig
import yokai.sync.SyncConfigStore

@Composable
fun SyncSettingsDialog(
    container: DesktopAppContainer,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val status by container.syncEngine.status.collectAsState()
    val initialConfig = remember { container.syncConfigStore.load() }

    var enabled by remember { mutableStateOf(initialConfig.enabled) }
    var serverUrl by remember { mutableStateOf(initialConfig.serverUrl.ifBlank { "http://127.0.0.1:8787" }) }
    var bearerToken by remember { mutableStateOf(initialConfig.bearerToken) }
    var actionNote by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Progress Sync") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Enable Sync", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }

                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("Worker URL") },
                    placeholder = { Text("http://127.0.0.1:8787 or https://...workers.dev") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = bearerToken,
                    onValueChange = { bearerToken = it },
                    label = { Text("Device Bearer Key") },
                    placeholder = { Text("From server/scripts/register-device.mjs") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    "Stored locally at: ${SyncConfigStore.defaultDesktopConfigFile()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val lastSyncText = if (status.lastSyncAt > 0L) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(status.lastSyncAt))
                } else {
                    "Never"
                }
                Text(
                    "Pending queue: ${status.pendingOutboxCount} | Server seq: ${status.lastSeq} | Last sync: $lastSyncText",
                    style = MaterialTheme.typography.bodySmall,
                )

                status.lastError?.let { err ->
                    Text(
                        "Sync error: $err",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                actionNote?.let { note ->
                    Text(
                        note,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !status.isSyncing,
                    onClick = {
                        container.updateSyncConfig(
                            SyncConfig(
                                serverUrl = serverUrl.trim(),
                                bearerToken = bearerToken.trim(),
                                enabled = enabled,
                            ),
                        )
                        actionNote = "Saved config and triggered sync."
                    },
                ) {
                    if (status.isSyncing) {
                        CircularProgressIndicator(strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Save & Sync")
                }

                Button(
                    onClick = {
                        scope.launch {
                            container.syncConfigStore.save(
                                SyncConfig(
                                    serverUrl = serverUrl.trim(),
                                    bearerToken = bearerToken.trim(),
                                    enabled = enabled,
                                ),
                            )
                            container.syncEngine.syncNow()
                                .onSuccess { onDismiss() }
                                .onFailure { actionNote = it.message ?: "Sync failed" }
                        }
                    },
                ) {
                    Text("Done")
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = !status.isSyncing,
                    onClick = {
                        scope.launch {
                            container.syncEngine.resetLocalSyncState()
                            actionNote = "Cleared local sync queue and cursors."
                        }
                    },
                ) {
                    Text("Reset Queue")
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        },
    )
}
