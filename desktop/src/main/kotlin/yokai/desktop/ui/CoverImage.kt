package yokai.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.SubcomposeAsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.tachiyomi.source.online.HttpSource
import yokai.desktop.extensions.DesktopRepoManager

@Composable
fun MangaCoverImage(
    url: String?,
    sourceId: Long,
    repoManager: DesktopRepoManager,
    imageLoader: ImageLoader,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val platformContext = LocalPlatformContext.current
    val request = remember(url, sourceId) {
        val builder = ImageRequest.Builder(platformContext)
            .data(url)
            .crossfade(true)
        val source = repoManager.sourceById(sourceId) as? HttpSource
        if (source != null) {
            val headers = NetworkHeaders.Builder()
            val headerMap = source.headers
            for (i in 0 until headerMap.size) {
                headers.add(headerMap.name(i), headerMap.value(i))
            }
            builder.httpHeaders(headers.build())
        }
        builder.build()
    }

    if (url.isNullOrBlank()) {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.BrokenImage,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    SubcomposeAsyncImage(
        model = request,
        imageLoader = imageLoader,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier,
        loading = {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
        },
        error = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.BrokenImage,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
