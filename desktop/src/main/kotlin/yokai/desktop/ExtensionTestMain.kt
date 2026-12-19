package yokai.desktop

import android.app.Application
import android.content.Context
import eu.kanade.tachiyomi.core.preference.DesktopPreferenceStore
import eu.kanade.tachiyomi.core.preference.PreferenceStore
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.interceptor.DesktopCloudflareSolverRegistry
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.online.HttpSource
import java.io.File
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import xyz.nulldev.androidcompat.AndroidCompat
import xyz.nulldev.androidcompat.AndroidCompatInitializer
import xyz.nulldev.androidcompat.androidCompatModule
import xyz.nulldev.androidcompat.io.AndroidFiles

class DesktopApplication : Application()

@OptIn(ExperimentalSerializationApi::class)
fun main(args: Array<String>) {
    val testRoot = Paths.get("build", "stage1-androidcompat").toAbsolutePath()
    val cefRoot = Paths.get("build", "jcef").toAbsolutePath()
    val cefCache = Paths.get("build", "jcef-cache").toAbsolutePath()
    val outputDir = File("build", "stage1-pages").apply { mkdirs() }

    val cefManager = DesktopCefManager(cefRoot, cefCache).apply {
        registerHooks()
        if (!args.contains("--list")) {
            ensureInitialized()
        }
    }
    DesktopCloudflareSolverRegistry.solver = DesktopCloudflareSolverImpl(cefManager)

    runBlocking {
        AndroidCompatInitializer(testRoot).init()

    val app = DesktopApplication()
    val koinApp = startKoin {
        modules(
            androidCompatModule(),
            module {
                single<Application> { app }
                single<PreferenceStore> {
                    DesktopPreferenceStore(
                        get<Context>().getSharedPreferences("yokai_desktop", Context.MODE_PRIVATE),
                    )
                }
                single { NetworkPreferences(get(), verboseLogging = false) }
                single { NetworkHelper(get(), get()) }
                single { JavaScriptEngine(get()) }
                single {
                    Json {
                        ignoreUnknownKeys = true
                        explicitNulls = false
                    }
                }
                single<ProtoBuf> { ProtoBuf }
            },
        )
    }

    try {
        AndroidCompat().startApp(app)
        val koin = koinApp.koin
        val network = koin.get<NetworkHelper>()
        val protoBuf = koin.get<ProtoBuf>()
        val androidFiles = koin.get<AndroidFiles>()

        val indexUrl = parseRepoUrl(args)
            ?: System.getenv("DOPPEL_TEST_REPO")?.takeIf { it.isNotBlank() }
            ?: error("Pass --repo <index.pb URL> (or set DOPPEL_TEST_REPO)")
        val repoRoot = normalizeRepoRoot(indexUrl)

        val indexFetcher = ExtensionIndexFetcher(network, protoBuf)
        val loader = DesktopExtensionLoader(androidFiles, network)

        println("Fetching extension index from $indexUrl ...")
        val index = indexFetcher.fetchIndex(indexUrl)
        println("Loaded ${index.size} extensions from index.pb")

        if (args.contains("--list")) {
            val filters = args.dropWhile { it != "--list" }.drop(1)
            index.filter { ext ->
                filters.isEmpty() || filters.any { f ->
                    ext.name.contains(f, ignoreCase = true) ||
                        ext.packageName.contains(f, ignoreCase = true)
                }
            }.take(40).forEach { ext ->
                val langs = ext.sources.map { it.language }.distinct().joinToString(",")
                println("  ${ext.packageName} | ${ext.name} | v${ext.versionName} | langs=[$langs]")
            }
            return@runBlocking
        }

        // Allow passing custom pairs via --test <pkg> <query>, otherwise run default non-CF + CF tests.
        val targets = parseTargets(args, index)

        for ((label, pkgName, query) in targets) {
            println()
            println("============================================================")
            println("TEST [$label]: pkg=$pkgName query=\"$query\"")
            println("============================================================")

            val entry = index.find { it.packageName == pkgName }
            if (entry == null) {
                println("  SKIP: Package $pkgName not found in index.pb")
                continue
            }

            try {
                val apkUrl = indexFetcher.resolveApkUrl(repoRoot, entry)
                val loaded = loader.downloadAndLoad(pkgName, apkUrl)
                println("  Loaded extension: ${loaded.name} v${loaded.versionName} (lib ${loaded.libVersion}), ${loaded.sources.size} source(s)")

                val source = loaded.sources
                    .filterIsInstance<CatalogueSource>()
                    .firstOrNull { it.lang.equals("en", ignoreCase = true) }
                    ?: loaded.sources.filterIsInstance<CatalogueSource>().firstOrNull()
                    ?: error("No CatalogueSource found in $pkgName")

                println("  Using source: ${source.name} (${source.lang}) [id=${source.id}]")

                val searchPage = if (query.isNotBlank()) {
                    println("  Searching for \"$query\" ...")
                    source.getSearchManga(1, query, source.getFilterList())
                } else {
                    println("  Fetching popular manga ...")
                    source.getPopularManga(1)
                }
                println("  Search returned ${searchPage.mangas.size} manga(s) (hasNextPage=${searchPage.hasNextPage})")
                val manga = searchPage.mangas.firstOrNull() ?: error("No manga results returned")
                println("  First manga: \"${manga.title}\" (${manga.url})")

                val update = source.getMangaUpdate(
                    manga = manga.copy(),
                    chapters = emptyList(),
                    fetchDetails = true,
                    fetchChapters = true,
                )
                val details = update.manga
                val chapters = update.chapters
                println("  Details: title=\"${details.title}\", status=${details.status}, author=${details.author}")
                println("  Chapter list: ${chapters.size} chapter(s)")
                val chapter = chapters.lastOrNull() ?: error("No chapters returned")
                println("  Selected chapter: \"${chapter.name}\" (${chapter.url})")

                val pages = source.getPageList(chapter)
                println("  Page list: ${pages.size} page(s)")
                val page = pages.firstOrNull() ?: error("No pages returned")
                println("  Page 1: url=${page.url}, imageUrl=${page.imageUrl}")

                if (source is HttpSource) {
                    if (page.imageUrl.isNullOrBlank()) {
                        page.imageUrl = source.getImageUrl(page)
                    }
                    println("  Downloading page 1 image via source.getImage(): ${page.imageUrl}")
                    val imgResponse = source.getImage(page)
                    val contentType = imgResponse.header("Content-Type")
                    val imgBytes = imgResponse.body.bytes()
                    val ext = when {
                        contentType?.contains("png", ignoreCase = true) == true -> "png"
                        contentType?.contains("webp", ignoreCase = true) == true -> "webp"
                        else -> "jpg"
                    }
                    val outFile = File(outputDir, "${pkgName.substringAfterLast('.')}_page1.$ext")
                    outFile.writeBytes(imgBytes)
                    println("  PASS [$label]: Saved ${imgBytes.size} bytes ($contentType) to ${outFile.absolutePath}")
                } else {
                    println("  PASS [$label]: Source is not HttpSource (${source::class.java.name}), skipping HTTP image download")
                }
            } catch (t: Throwable) {
                println("  FAIL [$label]: ${t::class.java.name}: ${t.message}")
                t.printStackTrace(System.out)
            }
        }
    } finally {
        DesktopCloudflareSolverRegistry.solver = null
        cefManager.shutdown()
        runCatching {
            val client = koinApp.koin.get<NetworkHelper>().client
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            client.cache?.close()
        }
        stopKoin()
    }
    }
    exitProcess(0)
}

private data class TestTarget(val label: String, val pkgName: String, val query: String)

private fun parseRepoUrl(args: Array<String>): String? {
    var i = 0
    while (i < args.size) {
        if (args[i] == "--repo" && i + 1 < args.size) {
            return args[i + 1].trim()
        }
        i++
    }
    return null
}

private fun normalizeRepoRoot(url: String): String {
    val trimmed = url.trim().trimEnd('/')
    return when {
        trimmed.endsWith("/index.pb", ignoreCase = true) -> trimmed.dropLast("/index.pb".length)
        trimmed.endsWith("/index.min.json", ignoreCase = true) -> trimmed.dropLast("/index.min.json".length)
        trimmed.endsWith("/index.json", ignoreCase = true) -> trimmed.dropLast("/index.json".length)
        trimmed.endsWith("/repo.json", ignoreCase = true) -> trimmed.dropLast("/repo.json".length)
        else -> trimmed
    }
}

private fun parseTargets(
    args: Array<String>,
    index: List<ExtensionIndexDto.ExtensionEntry>,
): List<TestTarget> {
    val custom = mutableListOf<TestTarget>()
    var i = 0
    while (i < args.size) {
        if (args[i] == "--test" && i + 2 < args.size) {
            custom += TestTarget("Custom", args[i + 1], args[i + 2])
            i += 3
        } else {
            i++
        }
    }
    if (custom.isNotEmpty()) return custom

    val nonCfPkg = listOf(
        "eu.kanade.tachiyomi.extension.en.weebcentral",
        "eu.kanade.tachiyomi.extension.en.mangapill",
    ).firstOrNull { pkg -> index.any { it.packageName == pkg } }
        ?: "eu.kanade.tachiyomi.extension.en.weebcentral"

    val nonCfQuery = "naruto"

    val cfPkg = listOf(
        "eu.kanade.tachiyomi.extension.en.aquamanga",
        "eu.kanade.tachiyomi.extension.en.asurascans",
        "eu.kanade.tachiyomi.extension.en.manhuaus",
    ).firstOrNull { pkg -> index.any { it.packageName == pkg } }
        ?: "eu.kanade.tachiyomi.extension.en.aquamanga"

    return listOf(
        TestTarget("No-Cloudflare", nonCfPkg, nonCfQuery),
        TestTarget("FilterGroup-And-Madara", cfPkg, "martial"),
    )
}
