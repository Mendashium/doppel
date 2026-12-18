package yokai.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.source.ConfigurableSource
import kotlinx.coroutines.launch
import yokai.desktop.DesktopAppContainer
import yokai.desktop.extensions.ExtensionDisplayItem
import yokai.desktop.extensions.ExtensionInstallState
import yokai.desktop.extensions.InstallResult
import yokai.desktop.extensions.SourcePrefUiItem
import yokai.desktop.extensions.SourcePreferencesSupport

private const val DEFAULT_KEIYOUSHI_REPO = "https://github.com/keiyoushi/extensions/raw/repo/index.pb"

@Composable
fun ExtensionsScreen(
    container: DesktopAppContainer,
    onOpenSourceBrowse: (Long) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val repos by container.repository.observeRepos().collectAsState(initial = emptyList())
    val installedRows by container.repository.observeInstalledExtensions().collectAsState(initial = emptyList())
    val remoteCatalog by container.repoManager.remoteCatalog.collectAsState()
    val loadedExtensions by container.repoManager.loadedExtensions.collectAsState()
    val showNsfw by container.appPreferences.showNsfwSources.changes()
        .collectAsState(container.appPreferences.showNsfwSources.get())

    val mergedItems = remember(installedRows, remoteCatalog, loadedExtensions) {
        container.repoManager.mergeDisplayItems(installedRows, remoteCatalog)
    }

    var repoInput by remember { mutableStateOf("") }
    var showAddRepoDialog by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var langFilter by remember { mutableStateOf("en") }
    var busyPkg by remember { mutableStateOf<String?>(null) }
    var isRefreshing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var pendingTrust by remember { mutableStateOf<InstallResult.NeedsTrustConfirmation?>(null) }
    var activeSettingsSource by remember { mutableStateOf<ConfigurableSource?>(null) }

    val filteredItems = remember(mergedItems, searchQuery, langFilter, showNsfw) {
        mergedItems.filter { item ->
            val matchesNsfw = showNsfw || !item.isNsfw || item.state != ExtensionInstallState.NOT_INSTALLED
            val matchesLang = langFilter == "all" ||
                item.state != ExtensionInstallState.NOT_INSTALLED ||
                item.languages.any { it.equals(langFilter, ignoreCase = true) || it.equals("all", ignoreCase = true) }
            val matchesQuery = searchQuery.isBlank() ||
                item.name.contains(searchQuery, ignoreCase = true) ||
                item.pkgName.contains(searchQuery, ignoreCase = true)
            matchesNsfw && matchesLang && matchesQuery
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Extensions & Repos", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "${repos.size} repo(s) • ${installedRows.size} installed • ${remoteCatalog.size} available",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !isRefreshing,
                    onClick = {
                        scope.launch {
                            isRefreshing = true
                            statusMessage = null
                            runCatching {
                                container.repoManager.refreshAllRepos()
                            }.onSuccess { list ->
                                statusMessage = "Synced ${list.size} extensions from ${repos.size} repo(s)."
                            }.onFailure { err ->
                                statusMessage = "Refresh failed: ${err.message}"
                            }
                            isRefreshing = false
                        }
                    },
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh")
                }
                Button(onClick = {
                    repoInput = if (repos.isEmpty()) DEFAULT_KEIYOUSHI_REPO else ""
                    showAddRepoDialog = true
                }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Repo")
                }
            }
        }

        if (statusMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                statusMessage!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (repos.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (repo in repos) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(repo.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${repo.base_url} • Key: ${repo.signing_key_fingerprint.take(16)}...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    container.repoManager.removeRepo(repo.base_url)
                                    container.repoManager.refreshAllRepos()
                                }
                            }) {
                                Icon(Icons.Outlined.Delete, contentDescription = "Remove repository")
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search extensions...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = langFilter == "en",
                onClick = { langFilter = "en" },
                label = { Text("English") },
            )
            FilterChip(
                selected = langFilter == "all",
                onClick = { langFilter = "all" },
                label = { Text("All Languages") },
            )
        }

        Spacer(Modifier.height(10.dp))

        if (filteredItems.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (repos.isEmpty()) "No extension repositories added yet." else "No matching extensions found.",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Click \"Add Repo\" to add a repository URL (for example Keiyoushi).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filteredItems.take(250), key = { it.pkgName }) { item ->
                    ExtensionRow(
                        item = item,
                        isBusy = busyPkg == item.pkgName,
                        onInstallOrUpdate = {
                            val remoteUrl = item.apkUrl ?: return@ExtensionRow
                            val remoteItem = remoteCatalog.firstOrNull { it.pkgName == item.pkgName }
                                ?: return@ExtensionRow
                            scope.launch {
                                busyPkg = item.pkgName
                                statusMessage = null
                                runCatching {
                                    container.repoManager.prepareInstallOrUpdate(remoteItem)
                                }.onSuccess { res ->
                                    when (res) {
                                        is InstallResult.Installed -> {
                                            statusMessage = "Installed ${res.extension.name} v${res.extension.versionName}."
                                        }
                                        is InstallResult.NeedsTrustConfirmation -> {
                                            pendingTrust = res
                                        }
                                    }
                                }.onFailure { err ->
                                    statusMessage = "Install failed for ${item.name}: ${err.message}"
                                }
                                busyPkg = null
                            }
                        },
                        onTrust = {
                            scope.launch {
                                busyPkg = item.pkgName
                                runCatching {
                                    container.repoManager.trustInstalledUntrusted(item.pkgName)
                                }.onSuccess { loaded ->
                                    if (loaded != null) {
                                        statusMessage = "Trusted and loaded ${loaded.name}."
                                    }
                                }.onFailure { err ->
                                    statusMessage = "Failed trusting ${item.name}: ${err.message}"
                                }
                                busyPkg = null
                            }
                        },
                        onUninstall = {
                            scope.launch {
                                busyPkg = item.pkgName
                                container.repoManager.uninstall(item.pkgName)
                                statusMessage = "Uninstalled ${item.name}."
                                busyPkg = null
                            }
                        },
                        onBrowse = { sourceId -> onOpenSourceBrowse(sourceId) },
                        onOpenSettings = { source -> activeSettingsSource = source },
                    )
                }
            }
        }
    }

    if (showAddRepoDialog) {
        AlertDialog(
            onDismissRequest = { showAddRepoDialog = false },
            title = { Text("Add Extension Repository") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter a repository URL (`index.pb`, `index.min.json`, or base repo URL):",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = { repoInput = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val url = repoInput.trim()
                    showAddRepoDialog = false
                    scope.launch {
                        isRefreshing = true
                        statusMessage = null
                        runCatching {
                            val repo = container.repoManager.addRepo(url)
                            val items = container.repoManager.refreshAllRepos()
                            repo to items
                        }.onSuccess { (repo, items) ->
                            statusMessage = "Added ${repo.name} (${items.size} extensions available)."
                        }.onFailure { err ->
                            statusMessage = "Failed adding repo: ${err.message}"
                        }
                        isRefreshing = false
                    }
                }) {
                    Text("Add & Sync")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddRepoDialog = false }) { Text("Cancel") }
            },
        )
    }

    pendingTrust?.let { trustReq ->
        AlertDialog(
            onDismissRequest = {
                container.repoManager.discardPendingInstall(trustReq)
                pendingTrust = null
            },
            icon = { Icon(Icons.Outlined.Security, contentDescription = null) },
            title = { Text("Trust Extension Signature?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Verify the APK signing key before loading ${trustReq.inspected.name} (${trustReq.inspected.pkgName} v${trustReq.inspected.versionName}):",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "APK SHA-256:\n${trustReq.inspected.signatureFingerprint}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (trustReq.previousFingerprint != null) {
                        Text(
                            "Warning: signature differs from previously trusted key (${trustReq.previousFingerprint}).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val req = trustReq
                    pendingTrust = null
                    scope.launch {
                        busyPkg = req.inspected.pkgName
                        runCatching {
                            container.repoManager.confirmTrustAndInstall(req)
                        }.onSuccess { loaded ->
                            statusMessage = "Trusted and loaded ${loaded.name} v${loaded.versionName}."
                        }.onFailure { err ->
                            statusMessage = "Failed loading ${req.inspected.name}: ${err.message}"
                        }
                        busyPkg = null
                    }
                }) {
                    Text("Trust & Install")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    container.repoManager.discardPendingInstall(trustReq)
                    pendingTrust = null
                }) {
                    Text("Cancel")
                }
            },
        )
    }

    activeSettingsSource?.let { src ->
        SourceSettingsDialog(
            container = container,
            source = src,
            onDismiss = { activeSettingsSource = null },
        )
    }
}

@Composable
private fun ExtensionRow(
    item: ExtensionDisplayItem,
    isBusy: Boolean,
    onInstallOrUpdate: () -> Unit,
    onTrust: () -> Unit,
    onUninstall: () -> Unit,
    onBrowse: (Long) -> Unit,
    onOpenSettings: (ConfigurableSource) -> Unit,
) {
    val configurable = remember(item.sources) {
        item.sources.filterIsInstance<ConfigurableSource>().firstOrNull()
    }
    val primarySourceId = remember(item.sources) {
        item.sources.firstOrNull { it.lang.equals("en", ignoreCase = true) }?.id ?: item.sources.firstOrNull()?.id
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    when (item.state) {
                        ExtensionInstallState.UPDATE_AVAILABLE -> AssistChip(
                            onClick = {},
                            label = { Text("Update: v${item.installedVersionName} -> v${item.remoteVersionName}") },
                        )
                        ExtensionInstallState.UNTRUSTED -> AssistChip(
                            onClick = {},
                            label = { Text("Untrusted") },
                        )
                        ExtensionInstallState.INSTALLED -> Text(
                            "v${item.installedVersionName ?: item.remoteVersionName.orEmpty()}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        ExtensionInstallState.NOT_INSTALLED -> Text(
                            "v${item.remoteVersionName.orEmpty()}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    "${item.pkgName} • [${item.languages.joinToString(", ")}]",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    if (configurable != null) {
                        IconButton(onClick = { onOpenSettings(configurable) }) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Source settings")
                        }
                    }
                    when (item.state) {
                        ExtensionInstallState.NOT_INSTALLED -> Button(onClick = onInstallOrUpdate) {
                            Text("Install")
                        }
                        ExtensionInstallState.UPDATE_AVAILABLE -> {
                            Button(onClick = onInstallOrUpdate) { Text("Update") }
                            if (primarySourceId != null) {
                                OutlinedButton(onClick = { onBrowse(primarySourceId) }) { Text("Browse") }
                            }
                            TextButton(onClick = onUninstall) { Text("Uninstall") }
                        }
                        ExtensionInstallState.UNTRUSTED -> {
                            Button(onClick = onTrust) { Text("Trust") }
                            TextButton(onClick = onUninstall) { Text("Remove") }
                        }
                        ExtensionInstallState.INSTALLED -> {
                            if (primarySourceId != null) {
                                OutlinedButton(onClick = { onBrowse(primarySourceId) }) { Text("Browse") }
                            }
                            TextButton(onClick = onUninstall) { Text("Uninstall") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SourceSettingsDialog(
    container: DesktopAppContainer,
    source: ConfigurableSource,
    onDismiss: () -> Unit,
) {
    val (screen, initialItems) = remember(source) {
        SourcePreferencesSupport.buildItems(container.context, source)
    }
    var items by remember(source) { mutableStateOf(initialItems) }
    var editingTextItem by remember { mutableStateOf<SourcePrefUiItem.TextInput?>(null) }
    var editingListItem by remember { mutableStateOf<SourcePrefUiItem.SingleList?>(null) }
    var editingMultiItem by remember { mutableStateOf<SourcePrefUiItem.MultiList?>(null) }

    fun refresh() {
        items = SourcePreferencesSupport.readItems(screen)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Source Settings (${(source as? eu.kanade.tachiyomi.source.Source)?.name ?: source::class.java.simpleName})") },
        text = {
            if (items.isEmpty()) {
                Text("This source exposes no configurable preferences.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items) { prefItem ->
                        when (prefItem) {
                            is SourcePrefUiItem.Switch -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(prefItem.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        prefItem.summary?.takeIf { it.isNotBlank() }?.let {
                                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Switch(
                                        checked = prefItem.checked,
                                        enabled = prefItem.enabled,
                                        onCheckedChange = { newVal ->
                                            if (SourcePreferencesSupport.updatePreference(prefItem.preference, newVal)) {
                                                refresh()
                                            }
                                        },
                                    )
                                }
                            }
                            is SourcePrefUiItem.SingleList -> {
                                val selectedLabel = prefItem.entries.firstOrNull { it.second == prefItem.selectedValue }?.first
                                    ?: prefItem.selectedValue
                                    ?: "Default"
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(prefItem.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(selectedLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    OutlinedButton(enabled = prefItem.enabled, onClick = { editingListItem = prefItem }) {
                                        Text("Choose")
                                    }
                                }
                            }
                            is SourcePrefUiItem.MultiList -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(prefItem.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(
                                            "${prefItem.selectedValues.size} selected",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    OutlinedButton(enabled = prefItem.enabled, onClick = { editingMultiItem = prefItem }) {
                                        Text("Select")
                                    }
                                }
                            }
                            is SourcePrefUiItem.TextInput -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(prefItem.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(
                                            prefItem.value.ifBlank { prefItem.summary ?: "(empty)" },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                        )
                                    }
                                    OutlinedButton(enabled = prefItem.enabled, onClick = { editingTextItem = prefItem }) {
                                        Text("Edit")
                                    }
                                }
                            }
                            is SourcePrefUiItem.Info -> {
                                Column {
                                    Text(prefItem.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    prefItem.summary?.takeIf { it.isNotBlank() }?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        },
    )

    editingListItem?.let { item ->
        AlertDialog(
            onDismissRequest = { editingListItem = null },
            title = { Text(item.title) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(item.entries) { (label, value) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        ) {
                            RadioButton(
                                selected = value == item.selectedValue,
                                onClick = {
                                    SourcePreferencesSupport.updatePreference(item.preference, value)
                                    editingListItem = null
                                    refresh()
                                },
                            )
                            Text(label, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { editingListItem = null }) { Text("Close") } },
        )
    }

    editingMultiItem?.let { item ->
        var currentSelection by remember(item) { mutableStateOf(item.selectedValues) }
        AlertDialog(
            onDismissRequest = { editingMultiItem = null },
            title = { Text(item.title) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(item.entries) { (label, value) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            Checkbox(
                                checked = value in currentSelection,
                                onCheckedChange = { checked ->
                                    currentSelection = if (checked) currentSelection + value else currentSelection - value
                                },
                            )
                            Text(label, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    SourcePreferencesSupport.updatePreference(item.preference, currentSelection)
                    editingMultiItem = null
                    refresh()
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingMultiItem = null }) { Text("Cancel") } },
        )
    }

    editingTextItem?.let { item ->
        var text by remember(item) { mutableStateOf(item.value) }
        AlertDialog(
            onDismissRequest = { editingTextItem = null },
            title = { Text(item.title) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    SourcePreferencesSupport.updatePreference(item.preference, text)
                    editingTextItem = null
                    refresh()
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingTextItem = null }) { Text("Cancel") } },
        )
    }
}
