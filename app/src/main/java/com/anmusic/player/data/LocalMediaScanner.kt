package com.anmusic.player.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.IOException
import com.anmusic.player.model.ImportedFolder
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaFolder
import com.anmusic.player.model.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Hybrid local media scanner:
 * 1. Scans Android MediaStore Audio & Video collections (with short-audio noise filtering)
 * 2. Recursively scans user-imported SAF folders (persisted DocumentTree URIs)
 * Supports mp3, m4a, aac, ogg, opus, wav, flac, mp4, mov, mkv, webm, 3gp, etc.
 */
class LocalMediaScanner(private val context: Context) {

    private val safMetadata by lazy { SafMetadataCache(File(context.cacheDir, "saf_metadata_cache_v1.json")) }

    enum class SourceStatus { COMPLETE, PARTIAL, PERMISSION_DENIED, UNAVAILABLE }

    data class ScanResult(
        val allMedia: List<LocalMediaItem>,
        val folders: List<MediaFolder>,
        val sourceStatus: Map<String, SourceStatus>,
        val revokedSafFolders: Set<String>,
        val aliases: Map<String, String>,
        val folderMembers: Map<String, Set<String>>,
        val safParents: Map<String, String> = emptyMap(),
        val audioFileNames: Map<String, String> = emptyMap()
    )

    suspend fun scanAll(
        importedFolders: List<ImportedFolder>,
        minAudioDurationSec: Int
    ): ScanResult = withContext(Dispatchers.IO) {
        val itemsByUri = LinkedHashMap<String, LocalMediaItem>()
        val statuses = linkedMapOf<String, SourceStatus>()
        val aliases = mutableMapOf<String, String>()
        val safMembers = mutableMapOf<String, MutableSet<String>>()
        val safParents = mutableMapOf<String, String>()
        val safNames = mutableMapOf<String, String>()
        val minAudioMs = minAudioDurationSec * 1000L
        fun scan(source: String, read: () -> List<LocalMediaItem>) {
            try {
                read().forEach { itemsByUri[it.uri] = it }
                statuses[source] = SourceStatus.COMPLETE
            } catch (e: SecurityException) {
                statuses[source] = SourceStatus.PERMISSION_DENIED
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                statuses[source] = SourceStatus.UNAVAILABLE
            }
        }
        val mediaIndex = mutableMapOf<Pair<String, Long>, String>()
        val audioFileNames = mutableMapOf<String, String>()
        scan("MediaStore.Audio") { scanMediaStoreAudio(minAudioMs, mediaIndex, audioFileNames) }
        scan("MediaStore.Video") { scanMediaStoreVideo(mediaIndex) }
        if (Build.VERSION.SDK_INT >= 29) {
            for ((id, matches) in mediaIndex.entries.groupBy { it.key.second }) {
                val item = matches.singleOrNull()?.value?.let(itemsByUri::get) ?: continue
                mediaIndex["external" to id] = item.uri
                val oldCollection = if (item.kind == MediaKind.AUDIO) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val old = ContentUris.withAppendedId(oldCollection, id).toString()
                if (old != item.uri) aliases[old] = item.uri
            }
        }
        val documentIndex = mutableMapOf<Pair<String?, String>, String>()
        // Older releases only expose the MediaStore -> DocumentsProvider mapping.
        if (Build.VERSION.SDK_INT < 29 && importedFolders.isNotEmpty()) {
            for (item in itemsByUri.values) {
                coroutineContext.ensureActive()
                val document = runCatching { MediaStore.getDocumentUri(context, Uri.parse(item.uri)) }.getOrNull()
                if (document != null && DocumentsContract.isDocumentUri(context, document)) {
                    documentIndex[document.authority to DocumentsContract.getDocumentId(document)] = item.uri
                }
            }
        }
        for (folder in importedFolders) {
            statuses[folder.treeUri] = scanSafFolder(folder, minAudioMs, safParents) { item, uri ->
                val mapped = if (Build.VERSION.SDK_INT >= 29) {
                    runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
                } else null
                val mediaId = mapped?.lastPathSegment?.toLongOrNull()
                val volume = mapped?.pathSegments?.firstOrNull()
                val document = uri.authority to DocumentsContract.getDocumentId(uri)
                val existing = if (mediaId != null && volume != null) mediaIndex[volume to mediaId] else null
                val canonical = existing?.takeIf { it in itemsByUri } ?: documentIndex[document] ?: item.uri
                documentIndex[document] = canonical
                safNames[item.folderPath] = item.folderName
                safMembers.getOrPut(item.folderPath) { linkedSetOf() }.add(canonical)
                if (canonical == item.uri) itemsByUri.putIfAbsent(item.uri, item)
                else aliases[item.uri] = canonical
            }
        }
        if (importedFolders.isNotEmpty()) safMetadata.flush()
        val sorted = itemsByUri.values.sortedByDescending { it.dateModifiedSec }
        val byPath = sorted.groupBy { it.folderPath }
        val folderMembers = byPath.mapValuesTo(mutableMapOf()) { (_, items) -> items.map { it.uri }.toSet() }
        folderMembers.putAll(safMembers)
        val folders = folderMembers.map { (path, members) ->
            MediaFolder(path, safNames[path] ?: byPath.getValue(path).first().folderName,
                members.size, isSaf = path in safNames)
        }.sortedBy { it.name.lowercase(Locale.getDefault()) }
        val revoked = importedFolders.map { it.treeUri }.filter { statuses[it] == SourceStatus.PERMISSION_DENIED }.toSet()
        ScanResult(sorted, folders, statuses, revoked, aliases, folderMembers, safParents, audioFileNames)
    }

    fun hasSelectedVideoAccess(): Boolean = Build.VERSION.SDK_INT >= 34 &&
        context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun releaseReadGrant(treeUri: String) {
        val uri = Uri.parse(treeUri)
        if (context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
            context.contentResolver.releasePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun scanMediaStoreAudio(
        minAudioMs: Long,
        index: MutableMap<Pair<String, Long>, String>,
        audioFileNames: MutableMap<String, String>
    ): List<LocalMediaItem> {
        val results = mutableListOf<LocalMediaItem>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val relativeCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Audio.Media.DATA
        }
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            relativeCol
        ) + (if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.MediaColumns.VOLUME_NAME) else emptyArray()) +
            (if (Build.VERSION.SDK_INT >= 30) arrayOf(MediaStore.Audio.Media.GENRE) else emptyArray())

        context.contentResolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val albumIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val genreIdx = if (Build.VERSION.SDK_INT >= 30) cursor.getColumnIndex(MediaStore.Audio.Media.GENRE) else -1
            val artistIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val modIdx = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val pathIdx = cursor.getColumnIndex(relativeCol)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val displayName = cursor.getString(nameIdx) ?: continue
                val titleRaw = cursor.getString(titleIdx)
                val artistRaw = cursor.getString(artistIdx)
                val duration = cursor.getLong(durIdx)
                if (!includeDuration(duration, minAudioMs)) continue
                val size = cursor.getLong(sizeIdx)
                val mime = cursor.getString(mimeIdx) ?: "audio/*"
                val modified = cursor.getLong(modIdx)
                val rawPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else ""

                val volume = if (Build.VERSION.SDK_INT >= 29) cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)) else null
                val scoped = if (Build.VERSION.SDK_INT >= 29 && volume != null) MediaStore.Audio.Media.getContentUri(volume) else collection
                val uri = ContentUris.withAppendedId(scoped, id).toString()
                if (volume != null) index[volume to id] = uri
                val folderPath = volumeFolderPath(volume, normalizeFolderPath(rawPath, Build.VERSION.SDK_INT >= 29))
                val folderName = folderPath.substringAfterLast('/').ifBlank { "音频" }
                val cleanTitle = cleanDisplayTitle(titleRaw, displayName)
                // A tagged title can omit the work number present in the actual file name.
                if (cleanTitle != displayName.substringBeforeLast('.')) audioFileNames[uri] = displayName
                val cleanArtist = if (artistRaw.isNullOrBlank() || artistRaw == "<unknown>") "" else artistRaw

                results.add(
                    LocalMediaItem(
                        id = uri,
                        uri = uri,
                        title = cleanTitle,
                        artist = cleanArtist,
                        album = if (albumIdx >= 0) cursor.getString(albumIdx).orEmpty() else "",
                        genre = if (genreIdx >= 0) cursor.getString(genreIdx).orEmpty() else "",
                        folderName = folderName,
                        folderPath = folderPath,
                        mimeType = mime,
                        formatLabel = extractFormatLabel(displayName, mime),
                        durationMs = duration,
                        sizeBytes = size,
                        dateModifiedSec = modified,
                        kind = MediaKind.AUDIO
                    )
                )
            }
        } ?: throw IOException("MediaStore query unavailable")
        return results
    }

    private fun scanMediaStoreVideo(index: MutableMap<Pair<String, Long>, String>): List<LocalMediaItem> {
        val results = mutableListOf<LocalMediaItem>()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val relativeCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Video.Media.DATA
        }
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATE_MODIFIED,
            relativeCol
        ) + if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.ORIENTATION)
            else emptyArray()

        context.contentResolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val titleIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.TITLE)
            val widthIdx = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val heightIdx = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val rotationIdx = if (Build.VERSION.SDK_INT >= 29) cursor.getColumnIndex(MediaStore.MediaColumns.ORIENTATION) else -1
            val durIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val modIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val pathIdx = cursor.getColumnIndex(relativeCol)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val displayName = cursor.getString(nameIdx) ?: continue
                val titleRaw = cursor.getString(titleIdx)
                val duration = cursor.getLong(durIdx)
                val size = cursor.getLong(sizeIdx)
                val mime = cursor.getString(mimeIdx) ?: "video/*"
                val modified = cursor.getLong(modIdx)
                val rawPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else ""

                val volume = if (Build.VERSION.SDK_INT >= 29) cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)) else null
                val scoped = if (Build.VERSION.SDK_INT >= 29 && volume != null) MediaStore.Video.Media.getContentUri(volume) else collection
                val uri = ContentUris.withAppendedId(scoped, id).toString()
                if (volume != null) index[volume to id] = uri
                val folderPath = volumeFolderPath(volume, normalizeFolderPath(rawPath, Build.VERSION.SDK_INT >= 29))
                val folderName = folderPath.substringAfterLast('/').ifBlank { "视频" }
                val cleanTitle = cleanDisplayTitle(titleRaw, displayName)

                results.add(
                    LocalMediaItem(
                        id = uri,
                        uri = uri,
                        title = cleanTitle,
                        artist = "",
                        folderName = folderName,
                        folderPath = folderPath,
                        mimeType = mime,
                        formatLabel = extractFormatLabel(displayName, mime),
                        durationMs = duration,
                        sizeBytes = size,
                        dateModifiedSec = modified,
                        videoWidth = if (widthIdx >= 0) cursor.getInt(widthIdx) else 0,
                        videoHeight = if (heightIdx >= 0) cursor.getInt(heightIdx) else 0,
                        videoRotation = if (rotationIdx >= 0) cursor.getInt(rotationIdx) else 0,
                        kind = MediaKind.VIDEO
                    )
                )
            }
        } ?: throw IOException("MediaStore query unavailable")
        return results
    }

    private suspend fun scanSafFolder(
        folder: ImportedFolder,
        minAudioMs: Long,
        safParents: MutableMap<String, String>,
        accept: (LocalMediaItem, Uri) -> Unit
    ): SourceStatus {
        val tree = Uri.parse(folder.treeUri)
        if (context.contentResolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) {
            return SourceStatus.PERMISSION_DENIED
        }
        val root = try {
            DocumentsContract.getTreeDocumentId(tree)
        } catch (e: IllegalArgumentException) {
            return SourceStatus.UNAVAILABLE
        }
        val pending = ArrayDeque<Pair<String, String>>()
        pending.add(root to folder.displayName)
        val visited = mutableSetOf<String>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        var status = SourceStatus.COMPLETE
        while (pending.isNotEmpty()) {
            coroutineContext.ensureActive()
            val (parent, name) = pending.removeFirst()
            if (!visited.add(parent)) continue
            try {
                val parentPath = DocumentsContract.buildDocumentUriUsingTree(tree, parent).toString()
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
                context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                    val extras = runCatching { cursor.extras }.getOrNull()
                    if (extras?.getBoolean(DocumentsContract.EXTRA_LOADING, false) == true ||
                        !extras?.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()
                    ) {
                        status = SourceStatus.PARTIAL
                    }
                    val idIdx = cursor.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(Document.COLUMN_SIZE)
                    val modIdx = cursor.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                    if (idIdx < 0 || nameIdx < 0) {
                        status = SourceStatus.PARTIAL
                        return@use
                    }
                    while (cursor.moveToNext()) {
                        coroutineContext.ensureActive()
                        val id = cursor.getString(idIdx) ?: continue
                        val title = cursor.getString(nameIdx) ?: continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        if (mime == Document.MIME_TYPE_DIR) {
                            safParents[DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()] = parentPath
                            pending.add(id to title)
                            continue
                        }
                        val ext = title.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        val kind = classifyKind(ext, mime) ?: continue
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        val sizeMissing = sizeIdx < 0 || cursor.isNull(sizeIdx)
                        val modMissing = modIdx < 0 || cursor.isNull(modIdx)
                        val sizeBytes = if (sizeMissing) 0L else cursor.getLong(sizeIdx)
                        val modifiedMs = if (modMissing) 0L else cursor.getLong(modIdx)
                        val base = LocalMediaItem(
                            id = uri.toString(), uri = uri.toString(), title = title.substringBeforeLast('.'),
                            folderName = name, folderPath = parentPath,
                            mimeType = mime, formatLabel = extractFormatLabel(title, mime),
                            sizeBytes = sizeBytes, dateModifiedSec = modifiedMs / 1000,
                            kind = kind, isFromSaf = true
                        )
                        val item = if (sizeMissing || modMissing) {
                            probeMetadata(uri, base) ?: base
                        } else safMetadata.resolve(base, modifiedMs) { probeMetadata(uri, base) }
                        if (kind == MediaKind.AUDIO && !includeDuration(item.durationMs, minAudioMs)) continue
                        accept(item, uri)
                    }
                } ?: throw IOException("Document provider unavailable")
            } catch (e: SecurityException) {
                if (parent == root) return SourceStatus.PERMISSION_DENIED
                status = SourceStatus.PARTIAL
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (parent == root) return SourceStatus.UNAVAILABLE
                status = SourceStatus.PARTIAL
            }
        }
        return status
    }

    private fun probeMetadata(uri: Uri, item: LocalMediaItem): LocalMediaItem? {
        val retriever = MediaMetadataRetriever()
        fun read(key: Int) = retriever.extractMetadata(key).orEmpty()
        return try {
            retriever.setDataSource(context, uri)
            val duration = read(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0L
            if (item.kind == MediaKind.VIDEO) item.copy(
                durationMs = duration,
                videoWidth = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toIntOrNull() ?: 0,
                videoHeight = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toIntOrNull() ?: 0,
                videoRotation = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toIntOrNull() ?: 0
            ) else item.copy(
                durationMs = duration,
                artist = read(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = read(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                genre = read(MediaMetadataRetriever.METADATA_KEY_GENRE)
            )
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    companion object {
        private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "oga", "amr", "3ga", "weba")
        private val VIDEO_EXTS = setOf("mp4", "mov", "mkv", "webm", "m4v", "3gp", "ts")

        fun classifyKind(ext: String, mime: String): MediaKind? {
            if (ext in VIDEO_EXTS || mime.startsWith("video/")) return MediaKind.VIDEO
            if (ext in AUDIO_EXTS || mime.startsWith("audio/")) return MediaKind.AUDIO
            return null
        }

        fun includeDuration(duration: Long, minimum: Long) = duration <= 0 || duration >= minimum

        fun volumeFolderPath(volume: String?, path: String) = if (volume == null) path else "mediastore://$volume/$path"

        fun normalizeFolderPath(raw: String, relative: Boolean): String {
            val path = if (relative) raw.trimEnd('/') else raw.substringBeforeLast('/', "")
            return path.ifBlank { "内部存储" }
        }

        private fun cleanDisplayTitle(title: String?, displayName: String): String {
            val fromFile = displayName.substringBeforeLast('.').ifBlank { displayName }
            return if (title.isNullOrBlank() || title.equals("unknown", ignoreCase = true)) {
                fromFile
            } else {
                title
            }
        }

        private fun extractFormatLabel(displayName: String, mime: String): String {
            val ext = displayName.substringAfterLast('.', "")
            if (ext.isNotBlank() && ext.length <= 5) return ext.uppercase(Locale.US)
            return mime.substringAfter('/').uppercase(Locale.US).take(5)
        }
    }
}
