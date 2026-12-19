package yokai.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import java.nio.file.Files
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yokai.desktop.DesktopAppContainer
import yokai.desktop.DesktopAppPreferences
import yokai.desktop.DesktopLibrarySort
import yokai.desktop.DesktopReaderBackground
import yokai.desktop.DesktopReaderMode
import yokai.desktop.DesktopReaderPreferences
import yokai.desktop.DesktopStartupTab
import yokai.desktop.DesktopThemeMode
import yokai.desktop.downloads.DesktopDownloadManager

@Composable
fun SettingsScreen(
    container: DesktopAppContainer,
    onOpenSyncSettings: () -> Unit,
    onGoExtensions: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val appPrefs = container.appPreferences
    val readerPrefs = container.readerPreferences

    val startupTab by appPrefs.startupTab.changes().collectAsState(appPrefs.startupTab.get())
    val confirmExit by appPrefs.confirmExit.changes().collectAsState(appPrefs.confirmExit.get())
    val themeMode by appPrefs.themeMode.changes().collectAsState(appPrefs.themeMode.get())
    val compactCards by appPrefs.compactLibraryCards.changes().collectAsState(appPrefs.compactLibraryCards.get())

    val librarySort by appPrefs.librarySort.changes().collectAsState(appPrefs.librarySort.get())
    val sortAsc by appPrefs.librarySortAscending.changes().collectAsState(appPrefs.librarySortAscending.get())
    val downloadedOnly by appPrefs.downloadedOnly.changes().collectAsState(appPrefs.downloadedOnly.get())
    val showUnreadBadge by appPrefs.showUnreadBadge.changes().collectAsState(appPrefs.showUnreadBadge.get())
    val showDownloadedBadge by appPrefs.showDownloadedBadge.changes().collectAsState(appPrefs.showDownloadedBadge.get())
    val updateOnStartup by appPrefs.updateLibraryOnStartup.changes().collectAsState(appPrefs.updateLibraryOnStartup.get())

    val readerMode by readerPrefs.readerMode.changes().collectAsState(readerPrefs.readerMode.get())
    val stripWidthDp by readerPrefs.longStripMaxWidthDp.changes().collectAsState(readerPrefs.longStripMaxWidthDp.get())
    val readerBg by readerPrefs.readerBackground.changes().collectAsState(readerPrefs.readerBackground.get())

    val customDownloadDir by appPrefs.customDownloadDir.changes().collectAsState(appPrefs.customDownloadDir.get())
    val concurrency by appPrefs.downloadConcurrency.changes().collectAsState(appPrefs.downloadConcurrency.get())
    val removeAfterRead by appPrefs.removeAfterRead.changes().collectAsState(appPrefs.removeAfterRead.get())
    val removeAfterMarkedRead by appPrefs.removeAfterMarkedAsRead.changes().collectAsState(appPrefs.removeAfterMarkedAsRead.get())

    val showNsfw by appPrefs.showNsfwSources.changes().collectAsState(appPrefs.showNsfwSources.get())
    val syncStatus by container.syncEngine.status.collectAsState()

    var downloadPathInput by remember(customDownloadDir) { mutableStateOf(customDownloadDir) }
    var storageSummary by remember { mutableStateOf("Calculating disk usage...") }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    suspend fun refreshStorageSummary() {
        storageSummary = withContext(Dispatchers.IO) {
            val dbMb = (runCatching { Files.size(container.paths.databaseFile) }.getOrDefault(0L) +
                runCatching { Files.size(container.paths.syncDatabaseFile) }.getOrDefault(0L)) / (1024.0 * 1024.0)
            val cacheMb = DesktopDownloadManager.calculateDirectorySizeBytes(container.paths.imageCacheDir) / (1024.0 * 1024.0)
            val dlMb = DesktopDownloadManager.calculateDirectorySizeBytes(container.downloadManager.effectiveDownloadsRoot()) / (1024.0 * 1024.0)
            "Databases: %.2f MB  |  Image Cache: %.1f MB  |  Offline Downloads: %.1f MB".format(dbMb, cacheMb, dlMb)
        }
    }

    LaunchedEffect(Unit) {
        refreshStorageSummary()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column {
                Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Desktop preferences for Doppel (modeled after Yokai Android)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                statusBanner?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    Text(msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            SettingsSectionCard("General & Appearance") {
                Text("Starting Tab", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopStartupTab.entries.forEach { tab ->
                        FilterChip(
                            selected = startupTab == tab,
                            onClick = { appPrefs.startupTab.set(tab) },
                            label = { Text(tab.label) },
                        )
                    }
                }
                HorizontalDivider()
                Text("Theme", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = themeMode == mode,
                            onClick = { appPrefs.themeMode.set(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
                SettingSwitchRow(
                    title = "Compact library cards",
                    subtitle = "Slightly smaller grid tiles to fit more series on screen",
                    checked = compactCards,
                    onCheckedChange = { appPrefs.compactLibraryCards.set(it) },
                )
                SettingSwitchRow(
                    title = "Confirm before closing window",
                    subtitle = "Ask confirmation before exiting Doppel",
                    checked = confirmExit,
                    onCheckedChange = { appPrefs.confirmExit.set(it) },
                )
            }
        }

        item {
            SettingsSectionCard("Library") {
                Text("Default Sort", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopLibrarySort.entries.forEach { sort ->
                        FilterChip(
                            selected = librarySort == sort,
                            onClick = { appPrefs.librarySort.set(sort) },
                            label = { Text(sort.label) },
                        )
                    }
                }
                SettingSwitchRow(
                    title = "Sort ascending",
                    subtitle = "A→Z or lowest to highest",
                    checked = sortAsc,
                    onCheckedChange = { appPrefs.librarySortAscending.set(it) },
                )
                SettingSwitchRow(
                    title = "Downloaded only",
                    subtitle = "Show only series that have at least one downloaded chapter",
                    checked = downloadedOnly,
                    onCheckedChange = { appPrefs.downloadedOnly.set(it) },
                )
                SettingSwitchRow(
                    title = "Show unread count badges",
                    checked = showUnreadBadge,
                    onCheckedChange = { appPrefs.showUnreadBadge.set(it) },
                )
                SettingSwitchRow(
                    title = "Show downloaded count badges",
                    checked = showDownloadedBadge,
                    onCheckedChange = { appPrefs.showDownloadedBadge.set(it) },
                )
                SettingSwitchRow(
                    title = "Update library on startup",
                    subtitle = "Refresh favorite series metadata and chapters when opening Doppel",
                    checked = updateOnStartup,
                    onCheckedChange = { appPrefs.updateLibraryOnStartup.set(it) },
                )
            }
        }

        item {
            SettingsSectionCard("Reader") {
                Text("Default Reading Mode", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopReaderMode.entries.forEach { mode ->
                        FilterChip(
                            selected = readerMode == mode,
                            onClick = { readerPrefs.readerMode.set(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
                val isFullWidth = stripWidthDp == DesktopReaderPreferences.UNLIMITED_STRIP_WIDTH_DP
                SettingSwitchRow(
                    title = "Full window width (Long Strip)",
                    checked = isFullWidth,
                    onCheckedChange = { full ->
                        readerPrefs.longStripMaxWidthDp.set(
                            if (full) {
                                DesktopReaderPreferences.UNLIMITED_STRIP_WIDTH_DP
                            } else {
                                DesktopReaderPreferences.DEFAULT_STRIP_MAX_WIDTH_DP
                            },
                        )
                    },
                )
                if (!isFullWidth) {
                    Text("Long Strip max width: $stripWidthDp dp", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = stripWidthDp.toFloat(),
                        onValueChange = { readerPrefs.longStripMaxWidthDp.set(it.roundToInt()) },
                        valueRange = DesktopReaderPreferences.MIN_STRIP_MAX_WIDTH_DP.toFloat()..
                            DesktopReaderPreferences.MAX_STRIP_MAX_WIDTH_DP.toFloat(),
                    )
                }
                Text("Reader Background", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopReaderBackground.entries.forEach { bg ->
                        FilterChip(
                            selected = readerBg == bg,
                            onClick = { readerPrefs.readerBackground.set(bg) },
                            label = { Text(bg.label) },
                        )
                    }
                }
            }
        }

        item {
            SettingsSectionCard("Offline Downloads (Local-Only)") {
                Text(
                    "Downloads stay strictly on this PC and are never synced across devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = downloadPathInput,
                        onValueChange = { downloadPathInput = it },
                        label = { Text("Custom download folder (blank = default)") },
                        placeholder = { Text(container.paths.downloadsDir.toString()) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            appPrefs.customDownloadDir.set(downloadPathInput.trim())
                            scope.launch {
                                container.downloadManager.refreshDownloadedIndex()
                                refreshStorageSummary()
                            }
                            statusBanner = "Download folder updated: ${container.downloadManager.effectiveDownloadsRoot()}"
                        },
                    ) {
                        Text("Apply")
                    }
                }
                Text("Concurrent chapter downloads: $concurrency", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (DesktopAppPreferences.MIN_DOWNLOAD_CONCURRENCY..DesktopAppPreferences.MAX_DOWNLOAD_CONCURRENCY).forEach { n ->
                        FilterChip(
                            selected = concurrency == n,
                            onClick = { appPrefs.downloadConcurrency.set(n) },
                            label = { Text("$n") },
                        )
                    }
                }
                SettingSwitchRow(
                    title = "Delete chapter download after reading",
                    subtitle = "Automatically remove local chapter images when you reach the end",
                    checked = removeAfterRead,
                    onCheckedChange = { appPrefs.removeAfterRead.set(it) },
                )
                SettingSwitchRow(
                    title = "Delete download when marked read manually",
                    checked = removeAfterMarkedRead,
                    onCheckedChange = { appPrefs.removeAfterMarkedAsRead.set(it) },
                )
            }
        }

        item {
            SettingsSectionCard("Browse, Extensions & Sync") {
                SettingSwitchRow(
                    title = "Show 18+ / NSFW sources",
                    subtitle = "Hide or show explicit extensions in the Extensions catalog",
                    checked = showNsfw,
                    onCheckedChange = { appPrefs.showNsfwSources.set(it) },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onGoExtensions) {
                        Text("Manage Extensions & Repos")
                    }
                    OutlinedButton(onClick = onOpenSyncSettings) {
                        Text("Progress & Library Sync (seq ${syncStatus.lastSeq}, pending ${syncStatus.pendingOutboxCount})")
                    }
                }
            }
        }

        item {
            SettingsSectionCard("Data & Storage") {
                Text(
                    "App data folder: ${container.paths.rootDir}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(storageSummary, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                container.clearImageCache()
                                refreshStorageSummary()
                                statusBanner = "Image cache cleared."
                            }
                        },
                    ) {
                        Text("Clear Image Cache")
                    }
                    OutlinedButton(
                        onClick = {
                            container.clearCookies()
                            statusBanner = "OkHttp cookie jar cleared."
                        },
                    ) {
                        Text("Clear Cookies")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val count = container.refreshLibraryFromSources()
                                statusBanner = "Refreshed $count library series."
                            }
                        },
                    ) {
                        Text("Update Library Now")
                    }
                }
            }
        }

        item {
            SettingsSectionCard("About Doppel") {
                Text(
                    "Doppel v1.0.0 — Personal Windows + Android manga reader with Cloudflare D1 sync. Built on Yokai (null2264) and Suwayomi-Server AndroidCompat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
