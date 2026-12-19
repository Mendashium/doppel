package yokai.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import kotlin.system.exitProcess
import org.jetbrains.skia.Image as SkiaImage
import yokai.desktop.downloads.DownloadTaskStatus
import yokai.desktop.ui.BrowseSourceScreen
import yokai.desktop.ui.DownloadsScreen
import yokai.desktop.ui.ExtensionsScreen
import yokai.desktop.ui.LibraryScreen
import yokai.desktop.ui.MangaDetailScreen
import yokai.desktop.ui.ReaderScreen
import yokai.desktop.ui.SettingsScreen
import yokai.desktop.ui.SourcesScreen
import yokai.desktop.ui.SyncSettingsDialog

fun main() = application {
    val container = remember { DesktopAppContainer() }
    val windowState = remember { WindowState(size = DpSize(1240.dp, 820.dp)) }
    var showConfirmExit by remember { mutableStateOf(false) }
    val appIcon = remember { loadAppWindowIcon() }

    DisposableEffect(Unit) {
        onDispose {
            container.close()
        }
    }

    fun exitNow() {
        container.close()
        exitApplication()
        exitProcess(0)
    }

    Window(
        onCloseRequest = {
            if (container.appPreferences.confirmExit.get()) {
                showConfirmExit = true
            } else {
                exitNow()
            }
        },
        state = windowState,
        title = "Doppel",
        icon = appIcon,
    ) {
        DisposableEffect(window) {
            var lastFocusSyncAt = 0L
            val listener = object : WindowFocusListener {
                override fun windowGainedFocus(e: WindowEvent?) {
                    val now = System.currentTimeMillis()
                    if (now - lastFocusSyncAt >= 5_000L || container.syncEngine.status.value.pendingOutboxCount > 0L) {
                        lastFocusSyncAt = now
                        container.triggerSyncAsync()
                    }
                }

                override fun windowLostFocus(e: WindowEvent?) = Unit
            }
            window.addWindowFocusListener(listener)
            onDispose { window.removeWindowFocusListener(listener) }
        }
        YokaiDesktopRoot(container)
        if (showConfirmExit) {
            AlertDialog(
                onDismissRequest = { showConfirmExit = false },
                title = { Text("Exit Doppel?") },
                text = { Text("Any active downloads will pause until next launch.") },
                confirmButton = {
                    Button(onClick = { exitNow() }) { Text("Exit") }
                },
                dismissButton = {
                    TextButton(onClick = { showConfirmExit = false }) { Text("Cancel") }
                },
            )
        }
    }
}

@Composable
private fun YokaiDesktopRoot(container: DesktopAppContainer) {
    val themeMode by container.appPreferences.themeMode.changes()
        .collectAsState(initial = container.appPreferences.themeMode.get())
    val darkTheme = themeMode == DesktopThemeMode.DARK
    var showSyncDialog by remember { mutableStateOf(false) }
    val syncStatus by container.syncEngine.status.collectAsState()
    val downloadQueue by container.downloadManager.queueState.collectAsState()
    val activeDownloadCount = remember(downloadQueue) {
        downloadQueue.count {
            it.status == DownloadTaskStatus.QUEUED || it.status == DownloadTaskStatus.DOWNLOADING
        }
    }
    val initialRoute = remember {
        when (container.appPreferences.startupTab.get()) {
            DesktopStartupTab.LIBRARY -> DesktopRoute.Library
            DesktopStartupTab.SOURCES -> DesktopRoute.Sources
            DesktopStartupTab.EXTENSIONS -> DesktopRoute.Extensions
            DesktopStartupTab.DOWNLOADS -> DesktopRoute.Downloads
        }
    }
    val backStack = remember { mutableStateListOf<DesktopRoute>(initialRoute) }
    val currentRoute = backStack.last()

    fun navigateToTab(tab: DesktopRoute) {
        backStack.clear()
        backStack.add(tab)
    }

    fun pushRoute(route: DesktopRoute) {
        backStack.add(route)
    }

    fun popRoute() {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    MaterialTheme(colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown || currentRoute is DesktopRoute.Reader) {
                        return@onPreviewKeyEvent false
                    }
                    when {
                        ev.key == Key.Escape && showSyncDialog -> {
                            showSyncDialog = false
                            true
                        }
                        ev.key == Key.Escape && backStack.size > 1 -> {
                            popRoute()
                            true
                        }
                        ev.isCtrlPressed && ev.key == Key.One -> {
                            navigateToTab(DesktopRoute.Library)
                            true
                        }
                        ev.isCtrlPressed && ev.key == Key.Two -> {
                            navigateToTab(DesktopRoute.Sources)
                            true
                        }
                        ev.isCtrlPressed && ev.key == Key.Three -> {
                            navigateToTab(DesktopRoute.Extensions)
                            true
                        }
                        ev.isCtrlPressed && ev.key == Key.Four -> {
                            navigateToTab(DesktopRoute.Downloads)
                            true
                        }
                        ev.isCtrlPressed && (ev.key == Key.Five || ev.key == Key.Comma) -> {
                            navigateToTab(DesktopRoute.Settings)
                            true
                        }
                        else -> false
                    }
                },
        ) {
            if (currentRoute is DesktopRoute.Reader) {
                ReaderScreen(
                    container = container,
                    mangaId = currentRoute.mangaId,
                    chapterId = currentRoute.chapterId,
                    initialPage = currentRoute.initialPage,
                    onBack = { popRoute() },
                    onSwitchChapter = { nextChapterId, startPage ->
                        backStack[backStack.lastIndex] = DesktopRoute.Reader(
                            mangaId = currentRoute.mangaId,
                            chapterId = nextChapterId,
                            initialPage = startPage,
                        )
                    },
                )
            } else {
                Row(modifier = Modifier.fillMaxSize()) {
                    NavigationRail {
                        NavigationRailItem(
                            selected = currentRoute is DesktopRoute.Library,
                            onClick = { navigateToTab(DesktopRoute.Library) },
                            icon = { Icon(Icons.Outlined.CollectionsBookmark, contentDescription = null) },
                            label = { Text("Library") },
                        )
                        NavigationRailItem(
                            selected = currentRoute is DesktopRoute.Sources || currentRoute is DesktopRoute.BrowseSource,
                            onClick = { navigateToTab(DesktopRoute.Sources) },
                            icon = { Icon(Icons.Outlined.Explore, contentDescription = null) },
                            label = { Text("Sources") },
                        )
                        NavigationRailItem(
                            selected = currentRoute is DesktopRoute.Extensions,
                            onClick = { navigateToTab(DesktopRoute.Extensions) },
                            icon = { Icon(Icons.Outlined.Extension, contentDescription = null) },
                            label = { Text("Extensions") },
                        )
                        NavigationRailItem(
                            selected = currentRoute is DesktopRoute.Downloads,
                            onClick = { navigateToTab(DesktopRoute.Downloads) },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (activeDownloadCount > 0) {
                                            Badge { Text("$activeDownloadCount") }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.Download, contentDescription = "Downloads")
                                }
                            },
                            label = { Text("Downloads") },
                        )
                        NavigationRailItem(
                            selected = currentRoute is DesktopRoute.Settings,
                            onClick = { navigateToTab(DesktopRoute.Settings) },
                            icon = { Icon(Icons.Outlined.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") },
                        )
                        Spacer(Modifier.weight(1f))
                        NavigationRailItem(
                            selected = showSyncDialog,
                            onClick = { showSyncDialog = true },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (syncStatus.pendingOutboxCount > 0L) {
                                            Badge { Text("${syncStatus.pendingOutboxCount}") }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.Sync, contentDescription = "Sync")
                                }
                            },
                            label = { Text("Sync") },
                        )
                        IconButton(
                            onClick = {
                                container.appPreferences.themeMode.set(
                                    if (darkTheme) DesktopThemeMode.LIGHT else DesktopThemeMode.DARK,
                                )
                            },
                            modifier = Modifier.padding(bottom = 12.dp),
                        ) {
                            Icon(
                                if (darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                contentDescription = "Toggle theme",
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                        val cefStatus by container.cefManager.statusMessage.collectAsState()
                        if (cefStatus != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    Text(cefStatus!!, style = MaterialTheme.typography.bodySmall)
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                }
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                        when (currentRoute) {
                            DesktopRoute.Library -> LibraryScreen(
                                container = container,
                                onOpenManga = { mangaId -> pushRoute(DesktopRoute.MangaDetail(mangaId)) },
                                onGoSources = { navigateToTab(DesktopRoute.Sources) },
                                onGoExtensions = { navigateToTab(DesktopRoute.Extensions) },
                            )
                            DesktopRoute.Sources -> SourcesScreen(
                                container = container,
                                onOpenSource = { sourceId -> pushRoute(DesktopRoute.BrowseSource(sourceId)) },
                                onGoExtensions = { navigateToTab(DesktopRoute.Extensions) },
                            )
                            DesktopRoute.Extensions -> ExtensionsScreen(
                                container = container,
                                onOpenSourceBrowse = { sourceId -> pushRoute(DesktopRoute.BrowseSource(sourceId)) },
                            )
                            DesktopRoute.Downloads -> DownloadsScreen(container = container)
                            DesktopRoute.Settings -> SettingsScreen(
                                container = container,
                                onOpenSyncSettings = { showSyncDialog = true },
                                onGoExtensions = { navigateToTab(DesktopRoute.Extensions) },
                            )
                            is DesktopRoute.BrowseSource -> BrowseSourceScreen(
                                container = container,
                                sourceId = currentRoute.sourceId,
                                initialQuery = currentRoute.initialQuery,
                                onBack = { popRoute() },
                                onOpenManga = { mangaId -> pushRoute(DesktopRoute.MangaDetail(mangaId)) },
                            )
                            is DesktopRoute.MangaDetail -> MangaDetailScreen(
                                container = container,
                                mangaId = currentRoute.mangaId,
                                onBack = { popRoute() },
                                onOpenChapter = { mId, chId, page ->
                                    pushRoute(DesktopRoute.Reader(mId, chId, page))
                                },
                            )
                            is DesktopRoute.Reader -> Unit
                        }
                        }
                    }
                }
            }
        }
    }

    if (showSyncDialog) {
        SyncSettingsDialog(
            container = container,
            onDismiss = { showSyncDialog = false },
        )
    }
}

private fun loadAppWindowIcon(): Painter? = runCatching {
    val stream = Thread.currentThread().contextClassLoader?.getResourceAsStream("doppel.png")
        ?: ClassLoader.getSystemResourceAsStream("doppel.png")
        ?: return null
    val bytes = stream.use { it.readBytes() }
    BitmapPainter(SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap())
}.getOrNull()
