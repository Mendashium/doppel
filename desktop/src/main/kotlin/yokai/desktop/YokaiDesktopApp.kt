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
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import kotlin.system.exitProcess
import yokai.desktop.ui.BrowseSourceScreen
import yokai.desktop.ui.ExtensionsScreen
import yokai.desktop.ui.LibraryScreen
import yokai.desktop.ui.MangaDetailScreen
import yokai.desktop.ui.ReaderScreen
import yokai.desktop.ui.SourcesScreen

fun main() = application {
    val container = remember { DesktopAppContainer() }
    val windowState = remember { WindowState(size = DpSize(1240.dp, 820.dp)) }

    DisposableEffect(Unit) {
        onDispose {
            container.close()
        }
    }

    Window(
        onCloseRequest = {
            container.close()
            exitApplication()
            exitProcess(0)
        },
        state = windowState,
        title = "YokaiWin",
    ) {
        YokaiDesktopRoot(container)
    }
}

@Composable
private fun YokaiDesktopRoot(container: DesktopAppContainer) {
    var darkTheme by remember { mutableStateOf(true) }
    val backStack = remember { mutableStateListOf<DesktopRoute>(DesktopRoute.Library) }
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
        Surface(modifier = Modifier.fillMaxSize()) {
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
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = { darkTheme = !darkTheme },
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
}
