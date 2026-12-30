package com.anmusic.player.data

import com.anmusic.player.security.*
import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.AbLoopRange
import com.anmusic.player.model.MediaKind
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.anmusic.player.model.AppSettings
import com.anmusic.player.model.ExternalAudioFocusPolicy
import com.anmusic.player.model.ImportedFolder
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.MixPreset
import com.anmusic.player.model.MixTrackSnapshot
import com.anmusic.player.model.Playlist
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.ThemeMode
import com.anmusic.player.model.TimestampBookmark
import com.anmusic.player.model.WebDavSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID

/**
 * Lightweight, atomic JSON persistence with backup recovery for settings, privacy lock,
 * playlists, mix presets, SAF folders, WebDAV servers, resume positions, listening stats,
 * bookmarks, favorites, tags, and recommendation exclusions.
 */
class AppPersistenceRepository(private val storageDir: File, privateDir: File = File(storageDir, "private"),
    private val credentials: CredentialStore = EncryptedCredentialStore(File(privateDir, "dav-secrets"))
) {
    val browser = WebDavBrowser(::listDirectory)
    val security = SecurityStore(File(privateDir, "lock-v1.json"))
    private val remoteCatalog = RemoteAudioCatalogCache(File(storageDir, "remote_audio_catalog_v1.json"))
    val remoteAudioCatalog = remoteCatalog.catalog
    private val javMetadataCache = JavMetadataCache(File(storageDir, "jav_metadata_cache_v1.json"))
    val javMetadata = javMetadataCache.metadata
    data class RemoteCatalogSyncResult(
        val syncedSources: Int,
        val failedSources: Int,
        val totalAudioCount: Int
    )
    data class JavScrapeSummary(
        val requested: Int,
        val fetched: Int,
        val failed: Int,
        val totalCached: Int
    )
    data class PrivacyMask(val enabled: Boolean, val title: String)
    private val mask = MutableStateFlow(PrivacyMask(true, "专注白噪音"))
    val privacyMask = mask.asStateFlow()
    private val committedStats = MutableStateFlow<Map<String, MediaStat>>(emptyMap())
    val mediaStats = committedStats.asStateFlow()
    private fun publish(state: PersistedState): PersistedState {
        committedStats.value = state.mediaStats
        cached = state
        mask.value = PrivacyMask(state.settings.privacyMaskNotification, state.settings.privacyMaskTitle)
        remoteCatalog.pruneSources(state.webDavSources.mapTo(hashSetOf()) { it.id })
        return state
    }

    private val lock = Any()
    private val stateFile: File
        get() = File(storageDir, "anmusic_state_v1.json")

    data class PersistedState(
        val settings: AppSettings = AppSettings(),
        val playlists: List<Playlist> = emptyList(),
        val mixPresets: List<MixPreset> = emptyList(),
        val importedFolders: List<ImportedFolder> = emptyList(),
        val resumePositionsMs: Map<String, Long> = emptyMap(),
        val mediaStats: Map<String, MediaStat> = emptyMap(),
        val bookmarksByUri: Map<String, List<TimestampBookmark>> = emptyMap(),
        val favoriteUris: Set<String> = emptySet(),
        val tagsByUri: Map<String, List<String>> = emptyMap(),
        val excludedRecommendUris: Set<String> = emptySet(),
        val excludedRecommendFolders: Set<String> = emptySet(),
        val webDavSources: List<WebDavSource> = emptyList(),
        val remoteMedia: Map<String, LocalMediaItem> = emptyMap(),
        val aliases: Map<String, String> = emptyMap(),
        val hiddenMediaUris: Set<String> = emptySet(),
        val hiddenFolderPaths: Set<String> = emptySet(),
        val hiddenDisplayNames: Map<String, String> = emptyMap(),
        val customPreferenceKeywords: List<String> = emptyList(),
        val blockedPreferenceKeywords: Set<String> = emptySet(),
        val autoTagVersion: Int = 0,
        // Memory only. A later playlist, preset or playback write can promote these entries.
        internal val currentBrowsedRemoteMedia: Map<String, LocalMediaItem> = emptyMap()
    ) {
        fun canonicalUri(uri: String) = aliases[uri] ?: uri

        internal fun referencedUris() = buildSet {
            playlists.forEach { addAll(it.mediaUris) }
            mixPresets.forEach { preset -> preset.tracks.forEach { add(it.mediaUri); addAll(it.queueUris) } }
            addAll(favoriteUris)
            addAll(tagsByUri.keys)
            addAll(bookmarksByUri.keys)
            addAll(mediaStats.keys)
            addAll(excludedRecommendUris)
            addAll(resumePositionsMs.keys)
        }

        internal fun referencedRemoteMedia(): Map<String, LocalMediaItem> {
            if (remoteMedia.isEmpty() && currentBrowsedRemoteMedia.isEmpty()) return emptyMap()
            val sources = webDavSources.mapTo(hashSetOf()) { it.id }
            return buildMap {
                for (key in referencedUris()) {
                    val uri = canonicalUri(key)
                    val item = currentBrowsedRemoteMedia[uri] ?: remoteMedia[uri] ?: continue
                    if (item.webDavSourceId in sources) put(uri, item)
                }
            }
        }

        fun mediaLookup(local: List<LocalMediaItem>): Map<String, LocalMediaItem> {
            val items = remoteMedia + currentBrowsedRemoteMedia + local.associateBy { it.uri }
            return items + aliases.mapNotNull { (alias, canonical) -> items[canonical]?.let { alias to it } }.toMap()
        }
    }

    @Volatile
    private var cached: PersistedState? = null

    private val writer = Dispatchers.IO.limitedParallelism(1)
    private val playbackFile get() = File(storageDir, "anmusic_playback_v1.json")
    private var revision: String? = null
    private val revisions = mutableMapOf<File, String>()
    private val backup get() = File(storageDir, "anmusic_state_v1.json.bak")

    internal val loadedSettings: AppSettings? get() = cached?.settings

    fun load(): PersistedState = cached ?: synchronized(lock) {
        cached ?: initialize()
    }

    suspend fun awaitLoaded(): PersistedState = withContext(Dispatchers.IO) { load() }

    private val damaged = mutableSetOf<File>()
    private var requiresSecurityStore = false
    private val legacyFiles = mutableSetOf<File>()

    private fun initialize(): PersistedState {
        val primary = readValid(stateFile)
        val previous = readValid(backup)
        revision = revisions[if (primary != null) stateFile else backup]
        val chosen = (primary ?: previous ?: PersistedState()).let { base ->
            if (revision == null || !playbackFile.isFile) base else try {
                val json = JSONObject(playbackFile.readText())
                val rev = json.optString("revision", "")
                if (rev != revision) base else {
                    val statsObj = json.optJSONObject("mediaStats")
                    val resumeObj = json.optJSONObject("resumePositionsMs")
                    if (statsObj == null || resumeObj == null || !isValidPlaybackCheckpoint(statsObj, resumeObj)) {
                        damaged.add(playbackFile)
                        base
                    } else {
                        val playback = fromJson(json)
                        base.copy(mediaStats = playback.mediaStats, resumePositionsMs = playback.resumePositionsMs)
                    }
                }
            } catch (_: Exception) {
                damaged.add(playbackFile)
                base
            }
        }
        security.initialize(primary?.settings, requiresSecurityStore || stateFile in damaged || (primary == null && backup.exists()) ||
            (primary != null && !primary.settings.pinConfigured && previous?.settings?.pinConfigured == true))
        val status = security.status.value
        val loaded = chosen.copy(settings = chosen.settings.copy(pinConfigured = status.configured,
            securityQuestion = status.question, pinHash = "", pinSalt = "", securityAnswerHash = "", securityAnswerSalt = ""))
        var allCredentialsMigrated = true
        val sources = try {
            val migrated = loaded.webDavSources.map { source ->
                try {
                    secureSource(source)
                } catch (_: Exception) {
                    allCredentialsMigrated = false
                    // Keep the legacy disk copy untouched when Keystore write fails; block unauthenticated
                    // fallback in memory until a retry succeeds or the user re-enters the password.
                    source.copy(password = "", credentialRef = source.credentialRef ?: "unmigrated-${source.id}")
                }
            }
            if (allCredentialsMigrated) {
                for ((file, original) in listOf(stateFile to primary, backup to previous)) {
                    if (original == null) continue
                    if (file in legacyFiles && security.hasDurableState()) {
                        val sanitized = original.webDavSources.map { old ->
                            old.copy(password = "", credentialRef = migrated.find { it.id == old.id && it.baseUrl == old.baseUrl && it.rootPath == old.rootPath && it.username == old.username }?.credentialRef ?: old.credentialRef)
                        }
                        atomicWrite(file, toJson(original.copy(webDavSources = sanitized)).toString().toByteArray())
                    }
                }
            }
            migrated
        } catch (_: Exception) {
            allCredentialsMigrated = false
            loaded.webDavSources.map { it.copy(password = "", credentialRef = it.credentialRef ?: it.id) }
        }
        if (security.hasDurableState()) damaged.filter(File::isFile).forEach { file ->
            runCatching { quarantine(file); damaged.remove(file) }
        }
        listOf("anmusic_state_v1.tmp", "anmusic_backup.tmp").forEach { File(storageDir, it).takeIf(File::isFile)?.delete() }
        storageDir.listFiles()?.filter { it.name.startsWith("anmusic_state_v1.json") && ".corrupt-" in it.name }?.forEach { runCatching { quarantine(it) } }
        if (allCredentialsMigrated && (primary != null || previous != null)) runCatching { credentials.prune(sources.mapNotNull { it.credentialRef }.toSet()) }
        return publish(restoreLegacyRemoteRefs(loaded.copy(webDavSources = sources)))
    }

    private fun isValidPlaybackCheckpoint(statsObj: JSONObject, resumeObj: JSONObject): Boolean {
        val statsKeys = statsObj.keys()
        while (statsKeys.hasNext()) {
            val entry = statsObj.optJSONObject(statsKeys.next()) ?: return false
            if (entry.opt("playCount") !is Number ||
                entry.opt("totalListenMs") !is Number ||
                entry.opt("lastPlayedAtMs") !is Number
            ) return false
        }
        val resumeKeys = resumeObj.keys()
        while (resumeKeys.hasNext()) {
            if (resumeObj.opt(resumeKeys.next()) !is Number) return false
        }
        return true
    }

    // Damaged legacy bytes may still contain passwords. Archive them encrypted before removing the original.
    private fun quarantine(file: File) {
        require(file.isFile) { "无法读取损坏的状态文件" }
        val ref = "recovery-" + UUID.randomUUID()
        credentials.put(ref, java.util.Base64.getEncoder().encodeToString(file.readBytes()))
        Files.delete(file.toPath())
    }

    /** Old playlists stored absolute DAV URLs. Only unique, validated scopes prove a source association. */
    private fun restoreLegacyRemoteRefs(state: PersistedState): PersistedState {
        if (state.webDavSources.isEmpty()) return state
        val tracks = state.mixPresets.flatMap { it.tracks }
        val titles = tracks.associate { it.mediaUri to it.fallbackTitle }
        val keys = state.referencedUris()
        val aliases = mutableMapOf<String, String>()
        val remote = state.remoteMedia.toMutableMap()
        for (key in keys) {
            val url = key.toHttpUrlOrNull() ?: continue
            if (url.query != null) continue
            // Local identification sends no requests. Legacy HTTP still needs opt-in at playback.
            val src = state.webDavSources.singleOrNull { DavTransport.inScope(it.copy(allowInsecureHttp = true), url) } ?: continue
            val base = DavTransport.collection(src.baseUrl, "/").pathSegments.dropLastWhile(String::isEmpty)
            val path = "/" + url.encodedPathSegments.drop(base.size).joinToString("/")
            val uri = DavTransport.mediaUri(src.id, path)
            val name = url.pathSegments.last()
            val ext = name.substringAfterLast('.', "").lowercase()
            val kind = LocalMediaScanner.classifyKind(ext, "") ?: continue
            remote.putIfAbsent(uri, LocalMediaItem(uri, uri, titles[key] ?: name.substringBeforeLast('.'),
                folderName = url.pathSegments.dropLast(1).lastOrNull() ?: src.name, folderPath = uri.substringBeforeLast('/'),
                formatLabel = ext.uppercase(), kind = kind, isWebDav = true, webDavSourceId = src.id, webDavRemotePath = path))
            aliases[key] = uri
        }
        return if (aliases.isEmpty()) state else reconcileIdentity(state.copy(remoteMedia = remote), aliases, remote.keys)
    }

    private fun secureSource(source: WebDavSource): WebDavSource {
        if (source.password.isEmpty()) return source
        val ref = UUID.randomUUID().toString()
        credentials.put(ref, source.password)
        check(credentials.get(ref) == source.password) { "凭据存储回读校验失败" }
        return source.copy(password = "", credentialRef = ref)
    }

    @Volatile private var discoveredLanPeers: List<LanDiscoveredPeer> = emptyList()

    fun updateDiscoveredLanPeers(peers: List<LanDiscoveredPeer>) {
        discoveredLanPeers = peers
    }

    fun sourceForAccess(source: WebDavSource): WebDavSource {
        val live = load().webDavSources.firstOrNull { it.id == source.id } ?: source
        // An old stream snapshot must stay blocked even after the PC has moved elsewhere.
        if (source.endpointSuperseded || live.endpointSuperseded ||
            (live.isLanPc && live.baseUrl != source.baseUrl) ||
            LanPairing.findConflictingPeer(live, discoveredLanPeers) != null
        ) throw java.io.IOException(LanPairing.SUPERSEDED_MESSAGE)
        return resolveCredential(source)
    }

    private fun resolveCredential(source: WebDavSource): WebDavSource = source.credentialRef?.let { ref ->
        source.copy(password = credentials.get(ref) ?: throw java.io.IOException("请重新输入 WebDAV 密码"))
    } ?: source

    suspend fun listDirectory(source: WebDavSource, path: String): WebDavClient.ListResult = withContext(Dispatchers.IO) {
        val result = try { WebDavClient.listDirectory(sourceForAccess(source), path) }
            catch (e: java.security.GeneralSecurityException) { return@withContext WebDavClient.ListResult(emptyList(), "请重新输入 WebDAV 密码") }
            catch (e: java.io.IOException) { return@withContext WebDavClient.ListResult(emptyList(), e.message) }
        if (result.errorMessage == null) {
            remoteCatalog.mergeDirectory(
                sourceId = source.id,
                directoryPath = path,
                audioItems = result.entries.mapNotNull { it.mediaItem }
            )
            update { state ->
                if (source !in state.webDavSources) return@update state
                val recent = LinkedHashMap(state.currentBrowsedRemoteMedia)
                val referenced = state.referencedUris()
                val known = mutableMapOf<String, String>()
                for (entry in result.entries) {
                    val item = entry.mediaItem ?: continue
                    recent.remove(item.uri)
                    recent[item.uri] = item
                    // Only migrate real legacy references. An alias per browsed file would also grow unbounded.
                    if (entry.fullUrl !in referenced) continue
                    val origin = runCatching { DavTransport.resolveMedia(entry.fullUrl, state.webDavSources).first }.getOrNull()
                    if (origin?.id == source.id) known[entry.fullUrl] = item.uri
                }
                while (recent.size > MAX_RECENT_REMOTE) recent.remove(recent.keys.first())
                val sources = if (source.deviceId == null && result.deviceId != null) state.webDavSources.map {
                    if (it == source) it.copy(deviceId = result.deviceId) else it
                } else state.webDavSources
                val browsed = state.copy(webDavSources = sources, currentBrowsedRemoteMedia = recent)
                if (known.isEmpty()) browsed else reconcileIdentity(browsed, known, recent.keys)
            }
        }
        result
    }

    suspend fun syncRemoteAudioCatalog(sources: List<WebDavSource>): RemoteCatalogSyncResult = withContext(Dispatchers.IO) {
        var synced = 0
        var failed = 0
        val maxDepth = 5
        val maxDirsPerSource = 120
        val maxAudioPerSource = 3_000
        for (source in sources) {
            coroutineContext.ensureActive()
            val resolved = try {
                sourceForAccess(source)
            } catch (_: Exception) {
                failed++
                continue
            }
            val rootPath = source.rootPath.ifBlank { "/" }
            val queue = ArrayDeque<Pair<String, Int>>()
            val visited = hashSetOf<String>()
            val discovered = LinkedHashMap<String, LocalMediaItem>()
            queue.add(rootPath to 0)
            visited.add(rootPath.trimEnd('/').ifEmpty { "/" })
            var rootSucceeded = false
            var dirsVisited = 0

            while (queue.isNotEmpty() && dirsVisited < maxDirsPerSource && discovered.size < maxAudioPerSource) {
                coroutineContext.ensureActive()
                val (currentPath, depth) = queue.removeFirst()
                val res = try {
                    WebDavClient.listDirectory(resolved, currentPath)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (res == null || res.errorMessage != null) {
                    if (dirsVisited == 0) break
                    continue
                }
                if (dirsVisited == 0) rootSucceeded = true
                dirsVisited++
                for (entry in res.entries) {
                    if (entry.isDirectory) {
                        if (depth < maxDepth) {
                            val norm = entry.path.trimEnd('/').ifEmpty { "/" }
                            if (visited.add(norm)) queue.add(entry.path to (depth + 1))
                        }
                    } else {
                        val item = entry.mediaItem
                        if (item != null && discovered.size < maxAudioPerSource) {
                            discovered[item.uri] = item
                        }
                    }
                }
            }
            if (rootSucceeded) {
                remoteCatalog.replaceSource(source.id, discovered.values.toList())
                synced++
            } else {
                failed++
            }
        }
        RemoteCatalogSyncResult(
            syncedSources = synced,
            failedSources = failed,
            totalAudioCount = remoteCatalog.catalog.value.size
        )
    }

    suspend fun scrapeJavMetadata(
        codes: List<String>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): JavScrapeSummary = withContext(Dispatchers.IO) {
        val uniqueCodes = codes.map(JavMetadataCache::normalizeCodeKey)
            .filter { it.isNotEmpty() }
            .distinct()
        val existing = javMetadataCache.metadata.value
        val missing = uniqueCodes.filterNot { it in existing }
        if (missing.isEmpty()) {
            return@withContext JavScrapeSummary(
                requested = 0,
                fetched = 0,
                failed = 0,
                totalCached = existing.size
            )
        }
        val semaphore = Semaphore(3)
        val completed = AtomicInteger(0)
        val fetchedItems = java.util.Collections.synchronizedList(mutableListOf<JavVideoMetadata>())
        val failedCount = AtomicInteger(0)

        coroutineScope {
            missing.map { code ->
                async {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        val result = JavMetadataScraper.lookup(code)
                        if (result != null) {
                            fetchedItems.add(result)
                            javMetadataCache.putAll(listOf(result))
                        } else {
                            failedCount.incrementAndGet()
                        }
                        onProgress(completed.incrementAndGet(), missing.size)
                    }
                }
            }.awaitAll()
        }

        JavScrapeSummary(
            requested = missing.size,
            fetched = fetchedItems.size,
            failed = failedCount.get(),
            totalCached = javMetadataCache.metadata.value.size
        )
    }

    fun promoteCatalogRemoteMedia(item: LocalMediaItem) {
        if (!item.isWebDav) return
        val sourceId = item.webDavSourceId ?: return
        writeScope.launch {
            runCatching {
                update { state ->
                    if (state.webDavSources.none { it.id == sourceId }) return@update state
                    if (state.remoteMedia[item.uri] == item) return@update state
                    state.copy(
                        remoteMedia = state.remoteMedia + (item.uri to item),
                        currentBrowsedRemoteMedia = state.currentBrowsedRemoteMedia + (item.uri to item)
                    )
                }
            }
        }
    }

    private fun readValid(file: File): PersistedState? {
        if (!file.exists()) return null
        return try {
            val json = JSONObject(file.readText())
            if (json.has("schema") || json.optBoolean("requiresSecurityStore")) {
                require(json.optInt("schema", 2) == 2)
                for (key in listOf("settings","resumePositionsMs","mediaStats","bookmarksByUri","tagsByUri","aliases"))
                    require(json.optJSONObject(key) != null)
                for (key in listOf("playlists","mixPresets","importedFolders","favoriteUris","excludedRecommendUris",
                    "excludedRecommendFolders","webDavSources","remoteMedia")) require(json.optJSONArray(key) != null)
            } else {
                require(json.optJSONObject("settings")?.length()?.let { it > 0 } == true ||
                    (json.optJSONArray("playlists") != null && json.optJSONArray("mixPresets") != null))
                legacyFiles.add(file)
            }
            for (key in listOf("hiddenMediaUris", "hiddenFolderPaths")) {
                if (json.has(key)) require(json.optJSONArray(key) != null)
            }
            if (json.has("hiddenDisplayNames")) require(json.optJSONObject("hiddenDisplayNames") != null)
            if (json.has("revision")) revisions[file] = json.getString("revision")
            if (json.optBoolean("requiresSecurityStore")) requiresSecurityStore = true
            fromJson(json)
        } catch (_: Exception) {
            damaged.add(file)
            null
        }
    }

    internal suspend fun saveMixPreset(preset: MixPreset, activeRemote: Map<String, LocalMediaItem>) =
        update { state ->
            state.copy(mixPresets = listOf(preset) + state.mixPresets, remoteMedia = state.remoteMedia + activeRemote)
        }

    suspend fun update(transform: (PersistedState) -> PersistedState): PersistedState = mutate(false, transform = transform)

    internal suspend fun saveVerifiedLanSource(
        verifiedSourceId: String,
        transform: (PersistedState) -> PersistedState
    ): PersistedState = mutate(false, verifiedOwnerId = verifiedSourceId, transform = transform)

    /** Called only for the exact source and peer shown in the confirmation dialog. */
    internal suspend fun migrateLanPcEndpoint(original: WebDavSource, peer: LanDiscoveredPeer): PersistedState {
        require(original.isLanPc && original.allowInsecureHttp && original.baseUrl.startsWith("http://"))
        val expectedId = requireNotNull(LanPairing.deviceId(original.deviceId))
        require(expectedId.equals(peer.deviceId, ignoreCase = true))
        require(LanPairing.parse(peer.baseUrl).getOrNull()?.baseUrl == peer.baseUrl)
        val moved = original.copy(baseUrl = peer.baseUrl, rootPath = LanPairing.checkedRoot(peer.rootPath),
            endpointSuperseded = false)
        WebDavClient.validateSource(moved)
        val access = withContext(Dispatchers.IO) {
            check(original in load().webDavSources)
            // Only a confirmed same-device move can use the stored key before committing the new URL.
            if (LanPairing.isSupersededAddress(original, moved.baseUrl)) {
                throw java.io.IOException(LanPairing.SUPERSEDED_MESSAGE)
            }
            resolveCredential(moved)
        }
        val result = WebDavClient.listDirectory(access, moved.rootPath)
        result.errorMessage?.let { throw java.io.IOException(it) }
        if (result.deviceId == null || !result.deviceId.equals(expectedId, ignoreCase = true)) {
            throw java.io.IOException("电脑设备标识不匹配，请重新确认地址")
        }
        return mutate(playbackOnly = false, verifiedMove = moved) { state ->
            check(original in state.webDavSources)
            state.copy(webDavSources = state.webDavSources.map { if (it == original) moved else it })
        }
    }

    private fun reconcileLanEndpoints(
        previous: List<WebDavSource>,
        sources: List<WebDavSource>,
        verifiedOwnerId: String? = null
    ): List<WebDavSource> {
        if (sources == previous) return sources
        val oldById = previous.associateBy { it.id }
        val claims = mutableMapOf<String, WebDavSource>()
        val updated = sources.map { source ->
            val old = oldById[source.id]
            if (!source.isLanPc || source == old) return@map source
            val address = LanPairing.normalizedBaseUrl(source.baseUrl)
            val moved = old != null && address != LanPairing.normalizedBaseUrl(old.baseUrl)
            val reclaimed = verifiedOwnerId == source.id && !source.endpointSuperseded && !source.deviceId.isNullOrBlank()
            val current = when {
                moved || reclaimed -> source.copy(endpointSuperseded = false)
                old?.endpointSuperseded == true -> source.copy(endpointSuperseded = true)
                else -> source
            }
            if (!current.endpointSuperseded && !current.deviceId.isNullOrBlank()) claims[address] = current
            current
        }
        if (claims.isEmpty()) return updated
        return updated.map { source ->
            if (!source.isLanPc || source.endpointSuperseded) return@map source
            val owner = claims[LanPairing.normalizedBaseUrl(source.baseUrl)]
            if (owner != null && owner.id != source.id && !owner.deviceId.equals(source.deviceId, ignoreCase = true)) {
                source.copy(endpointSuperseded = true)
            } else source
        }
    }

    private suspend fun mutate(
        playbackOnly: Boolean,
        verifiedMove: WebDavSource? = null,
        verifiedOwnerId: String? = verifiedMove?.id,
        transform: (PersistedState) -> PersistedState
    ): PersistedState =
        withContext(writer) {
            synchronized(lock) {
                val previous = load()
                val updated = transform(previous)
                val draft = updated.copy(remoteMedia = updated.referencedRemoteMedia())
                if (playbackOnly) {
                    if (draft != previous) {
                        if (revision == null || !stateFile.isFile || draft.remoteMedia != previous.remoteMedia) saveAtomic(draft)
                        else atomicWrite(playbackFile, playbackJson(draft).put("revision", revision).toString().toByteArray())
                        publish(draft)
                    }
                    return@synchronized draft
                }
                val status = security.status.value
                val createdRefs = mutableListOf<String>()
                try {
                    val next = draft.copy(settings = draft.settings.copy(pinConfigured = status.configured, securityQuestion = status.question,
                        pinHash = "", pinSalt = "", securityAnswerHash = "", securityAnswerSalt = ""),
                        webDavSources = reconcileLanEndpoints(previous.webDavSources, draft.webDavSources, verifiedOwnerId).map { source ->
                            if (source in previous.webDavSources) source else {
                                WebDavClient.validateSource(source)
                                if (source.password.isEmpty() && source.credentialRef != null) {
                                    require(source == verifiedMove || previous.webDavSources.any { old ->
                                        old.id == source.id && old.baseUrl == source.baseUrl &&
                                            old.rootPath == source.rootPath && old.username == source.username &&
                                            old.credentialRef == source.credentialRef
                                    })
                                }
                                secureSource(source).also { secured -> if (source.password.isNotEmpty()) createdRefs.add(requireNotNull(secured.credentialRef)) }
                            }
                        }, currentBrowsedRemoteMedia = if (draft.webDavSources == previous.webDavSources) {
                            draft.currentBrowsedRemoteMedia
                        } else draft.currentBrowsedRemoteMedia.filterValues { media ->
                            draft.webDavSources.any { it.id == media.webDavSourceId }
                        })
                    if (next.copy(currentBrowsedRemoteMedia = previous.currentBrowsedRemoteMedia) != previous) {
                        saveAtomic(next)
                        publish(next)
                        createdRefs.clear()
                        val removedSources = previous.webDavSources.map { it.id }.toSet() - next.webDavSources.map { it.id }.toSet()
                        removedSources.forEach(browser::clear)
                        val live = next.webDavSources.mapNotNull { it.credentialRef }.toSet()
                        previous.webDavSources.mapNotNull { it.credentialRef }.filterNot(live::contains).forEach { ref -> runCatching { credentials.delete(ref) } }
                    } else if (next.currentBrowsedRemoteMedia !== previous.currentBrowsedRemoteMedia) {
                        publish(next)
                    }
                    next
                } catch (failure: Exception) {
                    createdRefs.forEach { ref -> runCatching { credentials.delete(ref) } }
                    throw failure
                }
            }
        }

    private val resumeLock = Any()
    private val pendingPositions = linkedMapOf<String, Long>()
    private val writeScope = CoroutineScope(writer + SupervisorJob())
    private var writingPositions = false

    fun getResumePosition(uri: String): Long = load().let { it.resumePositionsMs[it.aliases[uri] ?: uri] ?: 0L }

    fun playbackBookmark(uri: String): Long {
        val canonical = load().canonicalUri(uri)
        return synchronized(resumeLock) { pendingPositions[canonical] ?: pendingPositions[uri] }
            ?: getResumePosition(uri)
    }

    private val pendingStats = linkedMapOf<String, StatDelta>()
    private var committedListener: ((Map<String, MediaStat>) -> Unit)? = null

    fun enqueuePositions(positions: Map<String, Long>) = enqueuePlayback(positions, emptyMap())

    fun enqueuePlayback(positions: Map<String, Long>, deltas: Map<String, StatDelta>,
                        onCommitted: ((Map<String, MediaStat>) -> Unit)? = null) {
        if (positions.isEmpty() && deltas.isEmpty()) return
        synchronized(resumeLock) {
            // Never acquire the persistence lock while holding resumeLock. The writer
            // resolves keys again if the alias map changes before this batch commits.
            val state = cached
            positions.forEach { (uri, pos) -> pendingPositions[state?.canonicalUri(uri) ?: uri] = pos }
            deltas.forEach { (uri, value) -> pendingStats[uri] = pendingStats[uri]?.plus(value) ?: value }
            if (onCommitted != null) committedListener = onCommitted
            if (writingPositions) return
            writingPositions = true
        }
        writeScope.launch {
            var backoff = 250L
            while (true) {
                val (positionsBatch, statsBatch) = synchronized(resumeLock) {
                    if (pendingPositions.isEmpty() && pendingStats.isEmpty()) {
                        writingPositions = false
                        return@launch
                    }
                    pendingPositions.toMap() to pendingStats.toMap().also { pendingStats.clear() }
                }
                val committed = try {
                    mutate(true) { state ->
                        val stats = state.mediaStats.toMutableMap()
                        statsBatch.forEach { (key, value) ->
                            val uri = state.aliases[key] ?: key
                            val old = stats[uri] ?: MediaStat(uri)
                            stats[uri] = MediaStat(
                                mediaUri = uri,
                                playCount = old.playCount + value.playCountDelta,
                                totalListenMs = old.totalListenMs + value.listenMsDelta,
                                lastPlayedAtMs = maxOf(old.lastPlayedAtMs, value.playedAtMs),
                                openCount = old.openCount + value.openCountDelta
                            )
                        }
                        state.copy(mediaStats = stats, resumePositionsMs = mergePositions(state, positionsBatch))
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    synchronized(resumeLock) {
                        statsBatch.forEach { (uri, value) -> pendingStats[uri] = pendingStats[uri]?.plus(value) ?: value }
                    }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000L)
                    continue
                }
                backoff = 250
                val listener = synchronized(resumeLock) {
                    positionsBatch.forEach { (uri, pos) -> if (pendingPositions[uri] == pos) pendingPositions.remove(uri) }
                    committedListener
                }
                listener?.invoke(committed.mediaStats)
            }
        }
    }

    private fun StatDelta.plus(value: StatDelta) = StatDelta(
        playCountDelta + value.playCountDelta,
        listenMsDelta + value.listenMsDelta,
        maxOf(playedAtMs, value.playedAtMs),
        openCountDelta + value.openCountDelta
    )

    fun enqueueStatUpdates(deltas: Map<String, StatDelta>, onCommitted: ((Map<String, MediaStat>) -> Unit)? = null) =
        enqueuePlayback(emptyMap(), deltas, onCommitted)

    data class StatDelta(
        val playCountDelta: Int,
        val listenMsDelta: Long,
        val playedAtMs: Long,
        val openCountDelta: Int = 0
    )

    suspend fun saveResumePosition(uri: String, positionMs: Long) =
        saveResumePositions(mapOf(uri to positionMs))

    suspend fun saveResumePositions(positions: Map<String, Long>) {
        update { state -> state.copy(resumePositionsMs = mergePositions(state, positions)) }
    }

    private fun mergePositions(state: PersistedState, positions: Map<String, Long>): Map<String, Long> {
        val updated = LinkedHashMap(state.resumePositionsMs)
        positions.forEach { (key, pos) ->
            val uri = state.aliases[key] ?: key
            updated.remove(uri)
            if (pos > 0) updated[uri] = pos
        }
        while (updated.size > 500) updated.remove(updated.keys.first())
        return updated
    }

    private fun saveAtomic(state: PersistedState) {
        Files.createDirectories(storageDir.toPath())
        val tmp = File(storageDir, "anmusic_state_v1.tmp")
        val newRevision = UUID.randomUUID().toString()
        FileOutputStream(tmp).use {
            it.write(toJson(state).put("revision", newRevision).toString().toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        for (file in damaged.toList()) {
            quarantine(file)
            damaged.remove(file)
        }
        if (stateFile.exists()) {
            val backupTmp = File(storageDir, "anmusic_backup.tmp")
            FileOutputStream(backupTmp).use { out ->
                stateFile.inputStream().use { it.copyTo(out) }
                out.fd.sync()
            }
            Files.move(backupTmp.toPath(), backup.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        }
        Files.move(tmp.toPath(), stateFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        revision = newRevision
    }

    companion object {
        private const val MAX_RECENT_REMOTE = 10_002 // Two maximum-sized directory listings.

        private fun playbackJson(state: PersistedState): JSONObject {
            val root = JSONObject()
            val resumeObj = JSONObject()
            state.resumePositionsMs.forEach { (uri, pos) -> resumeObj.put(uri, pos) }
            root.put("resumePositionsMs", resumeObj)

            val statsObj = JSONObject()
            state.mediaStats.forEach { (uri, st) ->
                statsObj.put(
                    uri,
                    JSONObject()
                        .put("playCount", st.playCount)
                        .put("totalListenMs", st.totalListenMs)
                        .put("lastPlayedAtMs", st.lastPlayedAtMs)
                        .put("openCount", st.openCount)
                )
            }
            root.put("mediaStats", statsObj)

            return root
        }

        fun toJson(state: PersistedState): JSONObject {
            val root = JSONObject().put("schema", 2).put("requiresSecurityStore", true)
            val s = state.settings
            root.put(
                "settings",
                JSONObject()
                    .put("themeMode", s.themeMode.name)
                    .put("audioFocusPolicy", s.audioFocusPolicy.name)
                    .put("keepVideoAudioInBackground", s.keepVideoAudioInBackground)
                    .put("minAudioDurationSec", s.minAudioDurationSec)
                    .put("relockTimeoutSec", s.relockTimeoutSec)
                    .put("speakerGuardMode", s.speakerGuardMode.name)
                    .put("privacyMaskNotification", s.privacyMaskNotification)
                    .put("privacyMaskTitle", s.privacyMaskTitle)
                    .put("flagSecureEnabled", s.flagSecureEnabled)
                    .put("recommendDirectPlay", s.recommendDirectPlay)
            )

            val playlistsArr = JSONArray()
            state.playlists.forEach { pl ->
                playlistsArr.put(
                    JSONObject()
                        .put("id", pl.id)
                        .put("name", pl.name)
                        .put("mediaUris", JSONArray(pl.mediaUris))
                        .put("createdAtMs", pl.createdAtMs)
                )
            }
            root.put("playlists", playlistsArr)

            val presetsArr = JSONArray()
            state.mixPresets.forEach { preset ->
                val tracksArr = JSONArray()
                preset.tracks.forEach { tr ->
                    tracksArr.put(
                        JSONObject()
                            .put("mediaUri", tr.mediaUri)
                            .put("fallbackTitle", tr.fallbackTitle)
                            .put("isPrimary", tr.isPrimary)
                            .put("volumePercent", tr.volumePercent)
                            .put("speed", tr.speed.toDouble())
                            .put("loopMode", tr.loopMode.name)
                            .put("muted", tr.muted)
                            .put("solo", tr.solo)
                            .put("positionMs", tr.positionMs)
                            .put("queueUris", JSONArray(tr.queueUris))
                            .put("queueIndex", tr.queueIndex)
                            .put("wasPlaying", tr.wasPlaying)
                            .put("inPauseSnapshot", tr.inPauseSnapshot)
                            .put("pausedBySolo", tr.pausedBySolo)
                            .put("a", tr.abLoop?.startMs).put("b", tr.abLoop?.endMs)
                    )
                }
                presetsArr.put(
                    JSONObject()
                        .put("id", preset.id)
                        .put("name", preset.name)
                        .put("tracks", tracksArr)
                        .put("createdAtMs", preset.createdAtMs)
                )
            }
            root.put("mixPresets", presetsArr)

            val foldersArr = JSONArray()
            state.importedFolders.forEach { folder ->
                foldersArr.put(
                    JSONObject()
                        .put("treeUri", folder.treeUri)
                        .put("displayName", folder.displayName)
                )
            }
            root.put("importedFolders", foldersArr)

            val playback = playbackJson(state)
            root.put("resumePositionsMs", playback.getJSONObject("resumePositionsMs"))
            root.put("mediaStats", playback.getJSONObject("mediaStats"))

            val bmObj = JSONObject()
            state.bookmarksByUri.forEach { (uri, list) ->
                val arr = JSONArray()
                list.forEach { bm ->
                    arr.put(
                        JSONObject()
                            .put("id", bm.id)
                            .put("positionMs", bm.positionMs)
                            .put("label", bm.label)
                            .put("createdAtMs", bm.createdAtMs)
                    )
                }
                bmObj.put(uri, arr)
            }
            root.put("bookmarksByUri", bmObj)

            root.put("favoriteUris", JSONArray(state.favoriteUris.toList()))

            val tagsObj = JSONObject()
            state.tagsByUri.forEach { (uri, tags) ->
                tagsObj.put(uri, JSONArray(tags))
            }
            root.put("tagsByUri", tagsObj)

            root.put("excludedRecommendUris", JSONArray(state.excludedRecommendUris.toList()))
            root.put("excludedRecommendFolders", JSONArray(state.excludedRecommendFolders.toList()))

            val davArr = JSONArray()
            state.webDavSources.forEach { src ->
                davArr.put(
                    JSONObject()
                        .put("id", src.id)
                        .put("name", src.name)
                        .put("baseUrl", src.baseUrl)
                        .put("username", src.username)
                        .put("credentialRef", src.credentialRef)
                        .put("allowInsecureHttp", src.allowInsecureHttp)
                        .put("isLanPc", src.isLanPc)
                        .put("endpointSuperseded", src.endpointSuperseded)
                        .put("deviceId", LanPairing.deviceId(src.deviceId))
                        .put("rootPath", src.rootPath)
                )
            }
            root.put("webDavSources", davArr)

            root.put("hiddenMediaUris", JSONArray(state.hiddenMediaUris.toList()))
            root.put("hiddenFolderPaths", JSONArray(state.hiddenFolderPaths.toList()))
            root.put("hiddenDisplayNames", JSONObject(state.hiddenDisplayNames))
            root.put("customPreferenceKeywords", JSONArray(state.customPreferenceKeywords))
            root.put("blockedPreferenceKeywords", JSONArray(state.blockedPreferenceKeywords.toList()))
            root.put("autoTagVersion", state.autoTagVersion)
            root.put("aliases", JSONObject(state.aliases))
            val remote = JSONArray()
            state.referencedRemoteMedia().values.forEach { m -> remote.put(JSONObject().put("uri", m.uri).put("source", m.webDavSourceId)
                .put("remotePath", m.webDavRemotePath).put("title", m.title).put("folder", m.folderPath).put("folderName", m.folderName).put("mime", m.mimeType)
                .put("size", m.sizeBytes).put("format", m.formatLabel).put("kind", m.kind.name)) }
            root.put("remoteMedia", remote)
            return root
        }

        fun fromJson(root: JSONObject): PersistedState {
            val sObj = root.optJSONObject("settings")
            val settings = if (sObj != null) {
                AppSettings(
                    themeMode = runCatching {
                        ThemeMode.valueOf(sObj.optString("themeMode", ThemeMode.SYSTEM.name))
                    }.getOrDefault(ThemeMode.SYSTEM),
                    audioFocusPolicy = runCatching {
                        ExternalAudioFocusPolicy.valueOf(
                            sObj.optString("audioFocusPolicy", ExternalAudioFocusPolicy.AUTO_PAUSE.name)
                        )
                    }.getOrDefault(ExternalAudioFocusPolicy.AUTO_PAUSE),
                    keepVideoAudioInBackground = sObj.optBoolean("keepVideoAudioInBackground", true),
                    minAudioDurationSec = sObj.optInt("minAudioDurationSec", 10).coerceIn(0, 120),
                    pinConfigured = sObj.optBoolean("pinConfigured", false),
                    pinHash = sObj.optString("pinHash", ""),
                    pinSalt = sObj.optString("pinSalt", ""),
                    securityQuestion = sObj.optString("securityQuestion", ""),
                    securityAnswerHash = sObj.optString("securityAnswerHash", ""),
                    securityAnswerSalt = sObj.optString("securityAnswerSalt", ""),
                    relockTimeoutSec = sObj.optInt("relockTimeoutSec", 0).coerceAtLeast(0),
                    speakerGuardMode = runCatching {
                        val raw = sObj.optString("speakerGuardMode", SpeakerGuardMode.AUTO_MUTE.name)
                        if (raw == "CONFIRM") SpeakerGuardMode.AUTO_MUTE else SpeakerGuardMode.valueOf(raw)
                    }.getOrDefault(SpeakerGuardMode.AUTO_MUTE),
                    privacyMaskNotification = sObj.optBoolean("privacyMaskNotification", true),
                    privacyMaskTitle = sObj.optString("privacyMaskTitle", "专注白噪音"),
                    flagSecureEnabled = sObj.optBoolean("flagSecureEnabled", false),
                    recommendDirectPlay = sObj.optBoolean("recommendDirectPlay", false)
                )
            } else {
                AppSettings()
            }

            val playlists = mutableListOf<Playlist>()
            root.optJSONArray("playlists")?.let { plArr ->
                for (i in 0 until plArr.length()) {
                    val o = plArr.optJSONObject(i) ?: continue
                    val uris = mutableListOf<String>()
                    o.optJSONArray("mediaUris")?.let { uArr ->
                        for (j in 0 until uArr.length()) {
                            uArr.optString(j)?.takeIf { it.isNotBlank() }?.let { uris.add(it) }
                        }
                    }
                    playlists.add(
                        Playlist(
                            id = o.optString("id"),
                            name = o.optString("name", "未命名歌单"),
                            mediaUris = uris,
                            createdAtMs = o.optLong("createdAtMs", 0L)
                        )
                    )
                }
            }

            val presets = mutableListOf<MixPreset>()
            root.optJSONArray("mixPresets")?.let { prArr ->
                for (i in 0 until prArr.length()) {
                    val o = prArr.optJSONObject(i) ?: continue
                    val tracks = mutableListOf<MixTrackSnapshot>()
                    o.optJSONArray("tracks")?.let { tArr ->
                        for (j in 0 until tArr.length()) {
                            val t = tArr.optJSONObject(j) ?: continue
                            tracks.add(
                                MixTrackSnapshot(
                                    mediaUri = t.optString("mediaUri"),
                                    fallbackTitle = t.optString("fallbackTitle", "未知音轨"),
                                    isPrimary = t.optBoolean("isPrimary", false),
                                    volumePercent = t.optInt("volumePercent", 100),
                                    speed = t.optDouble("speed", 1.0).let { raw ->
                                        if (raw.isFinite()) raw.toFloat().coerceIn(com.anmusic.player.audio.MixerMath.MIN_SPEED, com.anmusic.player.audio.MixerMath.MAX_SPEED)
                                        else 1.0f
                                    },
                                    loopMode = runCatching {
                                        LoopMode.valueOf(t.optString("loopMode", LoopMode.ONE.name))
                                    }.getOrDefault(LoopMode.ONE),
                                    muted = t.optBoolean("muted", false),
                                    solo = t.optBoolean("solo", false),
                                    positionMs = t.optLong("positionMs", 0L),
                                    queueUris = t.optJSONArray("queueUris")?.let { arr ->
                                        List(arr.length()) { idx -> arr.getString(idx) }
                                    } ?: listOf(t.optString("mediaUri")),
                                    queueIndex = t.optInt("queueIndex", 0),
                                    wasPlaying = t.optBoolean("wasPlaying", true),
                                    inPauseSnapshot = t.optBoolean("inPauseSnapshot"),
                                    pausedBySolo = t.optBoolean("pausedBySolo", false),
                                    abLoop = if (t.isNull("a")) null else AbLoopRange(
                                        t.getLong("a"), if (t.isNull("b")) null else t.getLong("b")
                                    )
                                )
                            )
                        }
                    }
                    presets.add(
                        MixPreset(
                            id = o.optString("id"),
                            name = o.optString("name", "混音场景"),
                            tracks = tracks,
                            createdAtMs = o.optLong("createdAtMs", 0L)
                        )
                    )
                }
            }

            val folders = mutableListOf<ImportedFolder>()
            root.optJSONArray("importedFolders")?.let { fArr ->
                for (i in 0 until fArr.length()) {
                    val o = fArr.optJSONObject(i) ?: continue
                    val uri = o.optString("treeUri")
                    if (uri.isNotBlank()) {
                        folders.add(ImportedFolder(uri, o.optString("displayName", "已导入文件夹")))
                    }
                }
            }

            val resumeMap = mutableMapOf<String, Long>()
            root.optJSONObject("resumePositionsMs")?.let { rObj ->
                val keys = rObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val pos = rObj.optLong(key, 0L)
                    if (pos > 0L) resumeMap[key] = pos
                }
            }

            val statsMap = mutableMapOf<String, MediaStat>()
            root.optJSONObject("mediaStats")?.let { sMapObj ->
                val keys = sMapObj.keys()
                while (keys.hasNext()) {
                    val uri = keys.next()
                    val o = sMapObj.optJSONObject(uri) ?: continue
                    statsMap[uri] = MediaStat(
                        mediaUri = uri,
                        playCount = o.optInt("playCount", 0).coerceAtLeast(0),
                        totalListenMs = o.optLong("totalListenMs", 0L).coerceAtLeast(0L),
                        lastPlayedAtMs = o.optLong("lastPlayedAtMs", 0L).coerceAtLeast(0L),
                        openCount = o.optInt("openCount", 0).coerceAtLeast(0)
                    )
                }
            }

            val bookmarksMap = mutableMapOf<String, List<TimestampBookmark>>()
            root.optJSONObject("bookmarksByUri")?.let { bmObj ->
                val keys = bmObj.keys()
                while (keys.hasNext()) {
                    val uri = keys.next()
                    val arr = bmObj.optJSONArray(uri) ?: continue
                    val list = mutableListOf<TimestampBookmark>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        list.add(
                            TimestampBookmark(
                                id = o.optString("id", UUID.randomUUID().toString()),
                                positionMs = o.optLong("positionMs", 0L).coerceAtLeast(0L),
                                label = o.optString("label", "书签"),
                                createdAtMs = o.optLong("createdAtMs", 0L)
                            )
                        )
                    }
                    if (list.isNotEmpty()) bookmarksMap[uri] = list.sortedBy { it.positionMs }
                }
            }

            fun readStringSet(key: String): Set<String> {
                val out = linkedSetOf<String>()
                root.optJSONArray(key)?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optString(i)?.takeIf { it.isNotBlank() }?.let { out.add(it) }
                    }
                }
                return out
            }

            val tagsMap = mutableMapOf<String, List<String>>()
            root.optJSONObject("tagsByUri")?.let { tObj ->
                val keys = tObj.keys()
                while (keys.hasNext()) {
                    val uri = keys.next()
                    val arr = tObj.optJSONArray(uri) ?: continue
                    val list = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        arr.optString(i)?.takeIf { it.isNotBlank() }?.let { list.add(it) }
                    }
                    if (list.isNotEmpty()) tagsMap[uri] = list
                }
            }

            val webDavList = mutableListOf<WebDavSource>()
            root.optJSONArray("webDavSources")?.let { dArr ->
                for (i in 0 until dArr.length()) {
                    val o = dArr.optJSONObject(i) ?: continue
                    val baseUrl = o.optString("baseUrl")
                    if (baseUrl.isNotBlank()) {
                        webDavList.add(
                            WebDavSource(
                                id = o.optString("id", UUID.randomUUID().toString()),
                                name = o.optString("name", "WebDAV 网盘"),
                                baseUrl = baseUrl,
                                username = o.optString("username", ""),
                                password = o.optString("password", ""),
                                credentialRef = o.optString("credentialRef").takeIf(String::isNotEmpty),
                                allowInsecureHttp = o.optBoolean("allowInsecureHttp"),
                                isLanPc = o.optBoolean("isLanPc", false),
                                endpointSuperseded = o.optBoolean("endpointSuperseded", false),
                                deviceId = LanPairing.deviceId(o.opt("deviceId") as? String),
                                rootPath = o.optString("rootPath", "/")
                            )
                        )
                    }
                }
            }

            return PersistedState(
                settings = settings,
                playlists = playlists,
                mixPresets = presets,
                importedFolders = folders,
                resumePositionsMs = resumeMap,
                mediaStats = statsMap,
                bookmarksByUri = bookmarksMap,
                favoriteUris = readStringSet("favoriteUris"),
                tagsByUri = tagsMap,
                excludedRecommendUris = readStringSet("excludedRecommendUris"),
                excludedRecommendFolders = readStringSet("excludedRecommendFolders"),
                hiddenMediaUris = readStringSet("hiddenMediaUris"),
                hiddenFolderPaths = readStringSet("hiddenFolderPaths"),
                hiddenDisplayNames = root.optJSONObject("hiddenDisplayNames")?.let { obj ->
                    obj.keys().asSequence().associateWith { obj.getString(it) }
                }.orEmpty(),
                customPreferenceKeywords = readStringSet("customPreferenceKeywords").toList(),
                blockedPreferenceKeywords = readStringSet("blockedPreferenceKeywords"),
                autoTagVersion = root.optInt("autoTagVersion", 0).coerceAtLeast(0),
                aliases = root.optJSONObject("aliases")?.let { obj -> obj.keys().asSequence().associateWith { obj.getString(it) } }.orEmpty(),
                remoteMedia = buildMap {
                    val arr = root.optJSONArray("remoteMedia") ?: return@buildMap
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val uri = obj.getString("uri")
                        put(uri, LocalMediaItem(uri, uri, obj.getString("title"), folderName = obj.optString("folderName"),
                            folderPath = obj.optString("folder"), mimeType = obj.optString("mime"), formatLabel = obj.optString("format"),
                            sizeBytes = obj.optLong("size"), kind = MediaKind.valueOf(obj.getString("kind")),
                            isWebDav = true, webDavSourceId = obj.getString("source"),
                            webDavRemotePath = obj.optString("remotePath").takeIf(String::isNotEmpty)))
                    }
                },
                webDavSources = webDavList
            )
        }
    }
}
