package yokai.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import yokai.desktop.DesktopAppContainer
import yokai.desktop.downloads.DownloadTaskStatus
import yokai.desktop.downloads.DownloadedChapterManifest

@Composable
fun DownloadsScreen(
    container: DesktopAppContainer,
) {
    val scope = rememberCoroutineScope()
    val queue by container.downloadManager.queueState.collectAsState()
    val downloadedKeys by container.downloadManager.downloadedKeys.collectAsState()
    val isPaused by container.downloadManager.isPaused.collectAsState()

    var downloadedEntries by remember { mutableStateOf<List<DownloadedChapterManifest>>(emptyList()) }

    LaunchedEffect(downloadedKeys) {
        downloadedEntries = container.downloadManager.listAllDownloadedEntries()
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Offline Downloads", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Local to this Windows PC only — never synced across devices. Folder: ${container.downloadManager.effectiveDownloadsRoot()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (isPaused) container.downloadManager.resume() else container.downloadManager.pause()
                    },
                ) {
                    Icon(
                        if (isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isPaused) "Resume Queue" else "Pause Queue")
                }
                OutlinedButton(
                    enabled = queue.any {
                        it.status == DownloadTaskStatus.COMPLETED || it.status == DownloadTaskStatus.FAILED
                    },
                    onClick = { container.downloadManager.clearCompletedOrFailed() },
                ) {
                    Icon(Icons.Outlined.ClearAll, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Clear Finished")
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (queue.isNotEmpty()) {
            Text("Download Queue (${queue.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().height(200.dp),
            ) {
                items(queue, key = { "${it.key.sourceId}|${it.key.mangaUrl}|${it.key.chapterUrl}" }) { task ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${task.mangaTitle} — ${task.chapterName}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val detail = when (task.status) {
                                        DownloadTaskStatus.QUEUED -> "Queued"
                                        DownloadTaskStatus.DOWNLOADING -> if (task.totalPages > 0) {
                                            "Downloading ${task.downloadedPages} / ${task.totalPages} pages"
                                        } else {
                                            "Fetching page list..."
                                        }
                                        DownloadTaskStatus.COMPLETED -> "Completed (${task.totalPages} pages)"
                                        DownloadTaskStatus.FAILED -> "Failed: ${task.error ?: "Unknown error"}"
                                    }
                                    Text(
                                        detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (task.status == DownloadTaskStatus.FAILED) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                Row {
                                    if (task.status == DownloadTaskStatus.FAILED) {
                                        IconButton(onClick = { container.downloadManager.retryTask(task.key) }) {
                                            Icon(Icons.Outlined.Refresh, contentDescription = "Retry")
                                        }
                                    }
                                    IconButton(onClick = { container.downloadManager.cancelTask(task.key) }) {
                                        Icon(Icons.Outlined.Delete, contentDescription = "Remove from queue")
                                    }
                                }
                            }
                            if (task.status == DownloadTaskStatus.DOWNLOADING && task.totalPages > 0) {
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { task.downloadedPages.toFloat() / task.totalPages.toFloat() },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
        }

        Text(
            "Downloaded Chapters (${downloadedEntries.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))

        if (downloadedEntries.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "No chapters downloaded on this PC yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    downloadedEntries,
                    key = { "${it.sourceId}|${it.mangaUrl}|${it.chapterUrl}" },
                ) { entry ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${entry.mangaTitle} — ${entry.chapterName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val mb = entry.totalBytes.toDouble() / (1024.0 * 1024.0)
                                Text(
                                    "${entry.pageFiles.size} pages • ${"%.1f".format(mb)} MB",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        container.downloadManager.deleteChapterDownload(
                                            entry.sourceId,
                                            entry.mangaUrl,
                                            entry.chapterUrl,
                                        )
                                    }
                                },
                            ) {
                                Icon(Icons.Outlined.Delete, contentDescription = "Delete download")
                            }
                        }
                    }
                }
            }
        }
    }
}
