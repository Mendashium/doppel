@file:OptIn(ExperimentalSerializationApi::class)

package yokai.desktop.extensions

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okio.BufferedSource
import okio.buffer
import okio.gzip
import yokai.desktop.DesktopExtensionLoader
import yokai.desktop.InspectedApk
import yokai.desktop.ExtensionIndexDto
import yokai.desktop.ExtensionIndexFetcher
import yokai.desktop.LoadedExtension
import yokai.desktop.data.DesktopRepository
import yokai.desktop.db.Extension_repo
import yokai.desktop.db.Trusted_extension
import yokai.domain.extension.repo.service.ExtensionRepoMetaDto

data class RemoteExtensionItem(
    val pkgName: String,
    val name: String,
    val versionName: String,
    val versionCode: Long,
    val libVersionRaw: String,
    val languages: List<String>,
    val apkUrl: String,
    val iconUrl: String?,
    val repoUrl: String,
    val repoName: String,
    val repoSigningKeyFingerprint: String,
    val isNsfw: Boolean = false,
)

enum class ExtensionInstallState {
    NOT_INSTALLED,
    INSTALLED,
    UPDATE_AVAILABLE,
    UNTRUSTED,
}

data class ExtensionDisplayItem(
    val pkgName: String,
    val name: String,
    val installedVersionName: String?,
    val installedVersionCode: Long?,
    val remoteVersionName: String?,
    val remoteVersionCode: Long?,
    val languages: List<String>,
    val signatureFingerprint: String?,
    val repoUrl: String?,
    val apkUrl: String?,
    val iconUrl: String?,
    val state: ExtensionInstallState,
    val sources: List<Source>,
    val isNsfw: Boolean = false,
)

sealed interface InstallResult {
    data class Installed(val extension: LoadedExtension) : InstallResult
    data class NeedsTrustConfirmation(
        val inspected: InspectedApk,
        val stagedApk: File,
        val repoUrl: String,
        val repoFingerprint: String,
        val previousFingerprint: String?,
    ) : InstallResult
}

@Serializable
private data class JsonIndexExtension(
    val name: String = "",
    val pkg: String = "",
    val apk: String = "",
    val lang: String = "",
    val code: Long = 0,
    val version: String = "",
    val sources: List<JsonIndexSource> = emptyList(),
)

@Serializable
private data class JsonIndexSource(
    val name: String = "",
    val lang: String = "",
    val id: Long = 0,
)

class DesktopRepoManager(
    private val network: NetworkHelper,
    private val protoBuf: ProtoBuf,
    private val json: Json,
    private val loader: DesktopExtensionLoader,
    private val repository: DesktopRepository,
) {
    private val indexFetcher = ExtensionIndexFetcher(network, protoBuf)
    private val mutex = Mutex()
    private val loadedByPkg = ConcurrentHashMap<String, LoadedExtension>()

    private val _remoteCatalog = MutableStateFlow<List<RemoteExtensionItem>>(emptyList())
    val remoteCatalog: StateFlow<List<RemoteExtensionItem>> = _remoteCatalog.asStateFlow()

    private val _loadedSources = MutableStateFlow<List<CatalogueSource>>(emptyList())
    val loadedSources: StateFlow<List<CatalogueSource>> = _loadedSources.asStateFlow()

    private val _loadedExtensions = MutableStateFlow<Map<String, LoadedExtension>>(emptyMap())
    val loadedExtensions: StateFlow<Map<String, LoadedExtension>> = _loadedExtensions.asStateFlow()

    suspend fun initializeFromDisk() = withContext(Dispatchers.IO) {
        val installed = repository.getInstalledExtensions()
        for (ext in installed) {
            val pkgDir = loader.packageDir(ext.pkg_name)
            val apkFile = File(pkgDir, "package.apk")
            val jarFile = File(pkgDir, "translated.jar")
            if (!apkFile.exists()) continue

            val verifiedFingerprint = runCatching {
                loader.verifyAndGetSignatureFingerprint(apkFile)
            }.getOrNull()

            if (verifiedFingerprint != null && verifiedFingerprint.equals(ext.signature_fingerprint, ignoreCase = true)) {
                runCatching {
                    val loaded = loader.loadFromApk(apkFile, jarFile)
                    loadedByPkg[ext.pkg_name] = loaded
                }.onFailure { err ->
                    System.err.println("Failed to load installed extension ${ext.pkg_name}: ${err.message}")
                }
            }
        }
        publishLoadedState()
    }

    suspend fun addRepo(rawUrl: String): Extension_repo = mutex.withLock {
        val normalized = rawUrl.trim().trimEnd('/')
        require(normalized.startsWith("http://") || normalized.startsWith("https://")) {
            "Repository URL must start with http:// or https://"
        }

        val repoRoot = normalizeRepoRoot(normalized)
        val meta = runCatching {
            val resp = network.client.newCall(GET("$repoRoot/repo.json")).awaitSuccess()
            json.decodeFromString<ExtensionRepoMetaDto>(resp.body.string())
        }.getOrNull()

        val pbMeta = if (normalized.endsWith(".pb", ignoreCase = true) || meta == null) {
            val pbUrl = if (normalized.endsWith(".pb", ignoreCase = true)) normalized else "$repoRoot/index.pb"
            runCatching {
                val resp = network.client.newCall(GET(pbUrl)).awaitSuccess()
                val bytes = resp.body.source().decompressIfGzipped().use { it.readByteArray() }
                protoBuf.decodeFromByteArray<ExtensionIndexDto>(bytes)
            }.getOrNull()
        } else {
            null
        }

        val name = meta?.meta?.name
            ?: pbMeta?.name?.takeIf { it.isNotBlank() }
            ?: normalized.removePrefix("https://").removePrefix("http://").substringBefore("/")
        val shortName = meta?.meta?.shortName ?: pbMeta?.badgeLabel?.takeIf { it.isNotBlank() }
        val website = meta?.meta?.website
            ?: pbMeta?.contact?.website?.takeIf { it.isNotBlank() }
            ?: repoRoot
        val fingerprint = meta?.meta?.signingKeyFingerprint
            ?: pbMeta?.signingKey?.takeIf { it.isNotBlank() }
            ?: "unverified:${normalized.hashCode().toUInt().toString(16)}"

        // Store the exact URL provided (or root) so both custom .pb URLs and standard base repo URLs refresh cleanly.
        val storedUrl = if (normalized.endsWith(".pb", ignoreCase = true) || normalized.endsWith(".json", ignoreCase = true)) {
            normalized
        } else {
            repoRoot
        }

        repository.upsertRepo(
            baseUrl = storedUrl,
            name = name,
            shortName = shortName,
            website = website,
            signingKeyFingerprint = fingerprint.lowercase(),
        )
        repository.getRepos().first { it.base_url == storedUrl }
    }

    suspend fun removeRepo(baseUrl: String) = mutex.withLock {
        repository.deleteRepo(baseUrl)
    }

    suspend fun refreshAllRepos(): List<RemoteExtensionItem> = withContext(Dispatchers.IO) {
        val repos = repository.getRepos()
        val items = ArrayList<RemoteExtensionItem>()
        for (repo in repos) {
            runCatching {
                items += fetchRepoExtensions(repo)
            }.onFailure { err ->
                System.err.println("Failed refreshing repo ${repo.base_url}: ${err.message}")
            }
        }
        val deduplicated = items.distinctBy { "${it.repoUrl}|${it.pkgName}" }
        _remoteCatalog.value = deduplicated
        deduplicated
    }

    private suspend fun fetchRepoExtensions(repo: Extension_repo): List<RemoteExtensionItem> {
        val url = repo.base_url.trimEnd('/')
        val repoRoot = normalizeRepoRoot(url)

        if (url.endsWith(".json", ignoreCase = true)) {
            return fetchJsonIndex(url, repoRoot, repo)
        }

        val pbUrl = if (url.endsWith(".pb", ignoreCase = true)) url else "$repoRoot/index.pb"
        val pbResult = runCatching {
            val resp = network.client.newCall(GET(pbUrl)).awaitSuccess()
            val bytes = resp.body.source().decompressIfGzipped().use { it.readByteArray() }
            protoBuf.decodeFromByteArray<ExtensionIndexDto>(bytes)
        }.getOrNull()

        if (pbResult != null && pbResult.extensionList != null) {
            val repoFp = pbResult.signingKey.ifBlank { repo.signing_key_fingerprint }
            return pbResult.extensionList.extensions.map { ext ->
                val rawIcon = ext.resources?.iconUrl.orEmpty()
                val resolvedIcon = when {
                    rawIcon.isBlank() -> null
                    rawIcon.startsWith("http://") || rawIcon.startsWith("https://") -> rawIcon
                    else -> "$repoRoot/${rawIcon.trimStart('/')}"
                }
                RemoteExtensionItem(
                    pkgName = ext.packageName,
                    name = ext.name,
                    versionName = ext.versionName,
                    versionCode = ext.versionCode,
                    libVersionRaw = ext.extensionLib,
                    languages = ext.sources.map { it.language }.distinct(),
                    apkUrl = indexFetcher.resolveApkUrl(repoRoot, ext),
                    iconUrl = resolvedIcon,
                    repoUrl = repo.base_url,
                    repoName = repo.name,
                    repoSigningKeyFingerprint = repoFp.lowercase(),
                    isNsfw = ext.contentWarning == ExtensionIndexDto.ContentWarning.NSFW,
                )
            }
        }

        return fetchJsonIndex("$repoRoot/index.min.json", repoRoot, repo)
    }

    private suspend fun fetchJsonIndex(
        indexUrl: String,
        repoRoot: String,
        repo: Extension_repo,
    ): List<RemoteExtensionItem> {
        val resp = network.client.newCall(GET(indexUrl)).awaitSuccess()
        val list = json.decodeFromString<List<JsonIndexExtension>>(resp.body.string())
        return list.map { ext ->
            RemoteExtensionItem(
                pkgName = ext.pkg,
                name = ext.name.removePrefix("Tachiyomi: "),
                versionName = ext.version,
                versionCode = ext.code,
                libVersionRaw = ext.version.substringBeforeLast('.'),
                languages = ext.sources.map { it.lang }.ifEmpty { listOf(ext.lang) }.distinct(),
                apkUrl = if (ext.apk.startsWith("http")) ext.apk else "$repoRoot/apk/${ext.apk}",
                iconUrl = "$repoRoot/icon/${ext.pkg}.png",
                repoUrl = repo.base_url,
                repoName = repo.name,
                repoSigningKeyFingerprint = repo.signing_key_fingerprint.lowercase(),
            )
        }
    }

    suspend fun prepareInstallOrUpdate(item: RemoteExtensionItem): InstallResult = mutex.withLock {
        val stagedApk = File(loader.packageDir(item.pkgName), "staged.apk")
        withContext(Dispatchers.IO) {
            loader.downloadApkToFile(item.apkUrl, stagedApk)
        }
        val inspected = withContext(Dispatchers.IO) {
            loader.inspectApk(stagedApk)
        }
        val existingTrust = repository.getInstalledExtension(item.pkgName)
        val trustedRepos = repository.getRepos()

        val alreadyTrustedPkg = existingTrust != null &&
            existingTrust.signature_fingerprint.equals(inspected.signatureFingerprint, ignoreCase = true)
        val matchesTrustedRepoKey = item.repoSigningKeyFingerprint.length == 64 &&
            item.repoSigningKeyFingerprint.equals(inspected.signatureFingerprint, ignoreCase = true) &&
            trustedRepos.any { it.signing_key_fingerprint.equals(inspected.signatureFingerprint, ignoreCase = true) }

        if (alreadyTrustedPkg || matchesTrustedRepoKey) {
            val loaded = finalizeTrustedInstall(inspected, stagedApk, item.repoUrl)
            InstallResult.Installed(loaded)
        } else {
            InstallResult.NeedsTrustConfirmation(
                inspected = inspected,
                stagedApk = stagedApk,
                repoUrl = item.repoUrl,
                repoFingerprint = item.repoSigningKeyFingerprint,
                previousFingerprint = existingTrust?.signature_fingerprint,
            )
        }
    }

    suspend fun confirmTrustAndInstall(pending: InstallResult.NeedsTrustConfirmation): LoadedExtension =
        mutex.withLock {
            finalizeTrustedInstall(pending.inspected, pending.stagedApk, pending.repoUrl)
        }

    fun discardPendingInstall(pending: InstallResult.NeedsTrustConfirmation) {
        pending.stagedApk.delete()
    }

    suspend fun trustInstalledUntrusted(pkgName: String): LoadedExtension? = mutex.withLock {
        val pkgDir = loader.packageDir(pkgName)
        val apkFile = File(pkgDir, "package.apk")
        if (!apkFile.exists()) return null
        val inspected = withContext(Dispatchers.IO) { loader.inspectApk(apkFile) }
        val existing = repository.getInstalledExtension(pkgName)
        finalizeTrustedInstall(inspected, apkFile, existing?.repo_url ?: "local")
    }

    suspend fun uninstall(pkgName: String) = mutex.withLock {
        loadedByPkg.remove(pkgName)?.close()
        publishLoadedState()
        withContext(Dispatchers.IO) {
            loader.uninstallPackage(pkgName)
        }
        repository.deleteInstalledExtension(pkgName)
    }

    fun sourceById(sourceId: Long): CatalogueSource? =
        _loadedSources.value.firstOrNull { it.id == sourceId }

    fun extensionForSource(sourceId: Long): LoadedExtension? =
        loadedByPkg.values.firstOrNull { ext -> ext.sources.any { it.id == sourceId } }

    fun mergeDisplayItems(
        installedRows: List<Trusted_extension>,
        remoteItems: List<RemoteExtensionItem>,
    ): List<ExtensionDisplayItem> {
        val installedMap = installedRows.associateBy { it.pkg_name }
        val remoteByPkg = remoteItems.groupBy { it.pkgName }.mapValues { it.value.first() }
        val allPkgs = (installedMap.keys + remoteByPkg.keys).distinct()

        return allPkgs.map { pkg ->
            val inst = installedMap[pkg]
            val remote = remoteByPkg[pkg]
            val loaded = loadedByPkg[pkg]
            val state = when {
                inst == null -> ExtensionInstallState.NOT_INSTALLED
                loaded == null -> ExtensionInstallState.UNTRUSTED
                remote != null && remote.versionCode > inst.version_code -> ExtensionInstallState.UPDATE_AVAILABLE
                else -> ExtensionInstallState.INSTALLED
            }
            ExtensionDisplayItem(
                pkgName = pkg,
                name = loaded?.name ?: remote?.name ?: inst?.name ?: pkg,
                installedVersionName = inst?.version_name,
                installedVersionCode = inst?.version_code,
                remoteVersionName = remote?.versionName,
                remoteVersionCode = remote?.versionCode,
                languages = loaded?.sources?.map { it.lang }?.distinct()
                    ?: remote?.languages.orEmpty(),
                signatureFingerprint = inst?.signature_fingerprint ?: remote?.repoSigningKeyFingerprint,
                repoUrl = remote?.repoUrl ?: inst?.repo_url,
                apkUrl = remote?.apkUrl,
                iconUrl = remote?.iconUrl,
                state = state,
                sources = loaded?.sources.orEmpty(),
                isNsfw = remote?.isNsfw ?: false,
            )
        }.sortedWith(
            compareBy<ExtensionDisplayItem> {
                when (it.state) {
                    ExtensionInstallState.UPDATE_AVAILABLE -> 0
                    ExtensionInstallState.UNTRUSTED -> 1
                    ExtensionInstallState.INSTALLED -> 2
                    ExtensionInstallState.NOT_INSTALLED -> 3
                }
            }.thenBy { it.name.lowercase() },
        )
    }

    private suspend fun finalizeTrustedInstall(
        inspected: InspectedApk,
        stagedApk: File,
        repoUrl: String,
    ): LoadedExtension = withContext(Dispatchers.IO) {
        val pkgName = inspected.pkgName
        val pkgDir = loader.packageDir(pkgName).apply { mkdirs() }
        val finalApk = File(pkgDir, "package.apk")
        val jarFile = File(pkgDir, "translated.jar")

        loadedByPkg.remove(pkgName)?.close()
        publishLoadedState()

        if (stagedApk.absolutePath != finalApk.absolutePath) {
            Files.move(stagedApk.toPath(), finalApk.toPath(), StandardCopyOption.REPLACE_EXISTING)
            if (jarFile.exists()) jarFile.delete()
        }

        val loaded = loader.loadFromApk(finalApk, jarFile)
        loadedByPkg[pkgName] = loaded
        repository.upsertInstalledExtension(
            pkgName = pkgName,
            name = loaded.name,
            versionName = loaded.versionName,
            versionCode = loaded.versionCode,
            libVersion = loaded.libVersion,
            signatureFingerprint = inspected.signatureFingerprint,
            repoUrl = repoUrl,
        )
        publishLoadedState()
        loaded
    }

    private fun publishLoadedState() {
        _loadedExtensions.value = loadedByPkg.toMap()
        _loadedSources.value = loadedByPkg.values
            .flatMap { it.sources }
            .filterIsInstance<CatalogueSource>()
            .sortedBy { it.name.lowercase() }
    }

    private fun normalizeRepoRoot(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/index.pb", ignoreCase = true) -> trimmed.removeSuffix("/index.pb")
            trimmed.endsWith("/index.min.json", ignoreCase = true) -> trimmed.removeSuffix("/index.min.json")
            trimmed.endsWith("/repo.json", ignoreCase = true) -> trimmed.removeSuffix("/repo.json")
            else -> trimmed
        }
    }

    private fun BufferedSource.decompressIfGzipped(): BufferedSource {
        val isGzip = peek().use { peeked ->
            runCatching { peeked.readShort().toInt() and 0xFFFF == 0x1f8b }.getOrDefault(false)
        }
        return if (isGzip) gzip().buffer() else this
    }
}
