package yokai.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import yokai.desktop.DesktopAppContainer

@Composable
fun LibraryScreen(
    container: DesktopAppContainer,
    onOpenManga: (Long) -> Unit,
    onGoSources: () -> Unit,
    onGoExtensions: () -> Unit,
) {
    val libraryMangas by container.repository.observeLibraryMangas().collectAsState(initial = emptyList())
    val stats by container.repository.observeLibraryStats().collectAsState(initial = emptyList())
    val statsMap = remember(stats) { stats.associateBy { it.manga_id } }
    var filterQuery by remember { mutableStateOf("") }

    val filtered = remember(libraryMangas, filterQuery) {
        if (filterQuery.isBlank()) {
            libraryMangas
        } else {
            libraryMangas.filter { it.title.contains(filterQuery, ignoreCase = true) }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "${libraryMangas.size} saved series",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                placeholder = { Text("Filter library...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.width(280.dp),
            )
        }

        Spacer(Modifier.height(16.dp))

        if (libraryMangas.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Your library is empty", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Add an extension repo, install a source, and bookmark manga to read on Windows.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onGoExtensions) {
                            Icon(Icons.Outlined.Extension, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Extensions & Repos")
                        }
                        OutlinedButton(onClick = onGoSources) {
                            Icon(Icons.Outlined.Explore, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Browse Sources")
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 155.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(filtered, key = { it._id }) { manga ->
                    val mangaStats = statsMap[manga._id]
                    val unreadCount = mangaStats?.unread_count ?: 0L
                    val sourceName = container.repoManager.sourceById(manga.source)?.name ?: "Source #${manga.source}"
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenManga(manga._id) },
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Box {
                                MangaCoverImage(
                                    url = manga.thumbnail_url,
                                    sourceId = manga.source,
                                    repoManager = container.repoManager,
                                    imageLoader = container.imageLoader,
                                    contentDescription = manga.title,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(0.7f)
                                        .clip(RoundedCornerShape(8.dp)),
                                )
                                if (unreadCount > 0) {
                                    Badge(
                                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                                    ) {
                                        Text(unreadCount.toString())
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = manga.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = sourceName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
