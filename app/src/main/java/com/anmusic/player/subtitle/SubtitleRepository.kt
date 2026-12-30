package com.anmusic.player.subtitle

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.anmusic.player.data.JavMetadataCache
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.security.atomicWrite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs

data class SubtitleRecord(
    val mediaKey: String,
    val fileName: String,
    val label: String,
    val source: String, // "online", "imported", "sidecar", "pc-share"
    val javCode: String? = null,
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val offsetMs: Long = 0L,
    val enabled: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class LoadedSubtitle(
    val record: SubtitleRecord,
    val cues: List<SubtitleCue>
)

/**
 * Persistent local cache for video subtitles (UTF-8 normalized SRT files under filesDir/subtitles/).
 * Supports canonical URI lookup, guarded JAV code fallback lookup (checking duration compatibility),
 * per-video offset & toggle persistence, and bounded sidecar .srt/.vtt discovery next to local/SAF videos.
 */
class SubtitleRepository(private val rootDir: File) {

    private val lock = Any()
    private val indexFile = File(rootDir, "index_v1.json")
    private val entries = LinkedHashMap<String, SubtitleRecord>()

    init {
        loadIndexLocked()
    }

    private fun loadIndexLocked() {
        if (!indexFile.isFile || indexFile.length() > SrtParser.MAX_SUBTITLE_BYTES.toLong()) return
        try {
            val arr = JSONArray(indexFile.readText())
            entries.clear()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val mediaKey = obj.optString("mediaKey").trim()
                val fileName = obj.optString("fileName").trim()
                if (mediaKey.isEmpty() || fileName.isEmpty() || '/' in fileName || '\\' in fileName || ".." in fileName) {
                    continue
                }
                entries[mediaKey] = SubtitleRecord(
                    mediaKey = mediaKey,
                    fileName = fileName,
                    label = obj.optString("label", "中文字幕"),
                    source = obj.optString("source", "imported"),
                    javCode = obj.optString("javCode").takeIf { it.isNotBlank() },
                    durationMs = obj.optLong("durationMs", 0L),
                    fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                    offsetMs = obj.optLong("offsetMs", 0L),
                    enabled = obj.optBoolean("enabled", true),
                    updatedAtMs = obj.optLong("updatedAtMs", 0L)
                )
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    private fun persistIndexLocked(): Boolean {
        return try {
            if (!rootDir.exists() && !rootDir.mkdirs()) return false
            val arr = JSONArray()
            entries.values.forEach { rec ->
                arr.put(
                    JSONObject()
                        .put("mediaKey", rec.mediaKey)
                        .put("fileName", rec.fileName)
                        .put("label", rec.label)
                        .put("source", rec.source)
                        .put("javCode", rec.javCode ?: "")
                        .put("durationMs", rec.durationMs)
                        .put("fileSizeBytes", rec.fileSizeBytes)
                        .put("offsetMs", rec.offsetMs)
                        .put("enabled", rec.enabled)
                        .put("updatedAtMs", rec.updatedAtMs)
                )
            }
            atomicWrite(indexFile, arr.toString().toByteArray(Charsets.UTF_8))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getRecord(
        canonicalUri: String,
        javCode: String? = null,
        durationMs: Long = 0L
    ): SubtitleRecord? = synchronized(lock) {
        entries[canonicalUri]?.takeIf { File(rootDir, it.fileName).isFile }
            ?: javCode?.let(JavMetadataCache::normalizeCodeKey)?.takeIf { it.isNotEmpty() }?.let { normCode ->
                entries.values.lastOrNull { rec ->
                    rec.javCode?.equals(normCode, ignoreCase = true) == true &&
                        File(rootDir, rec.fileName).isFile &&
                        isCompatibleDuration(rec.durationMs, durationMs)
                }
            }
    }

    fun readCuesForRecord(record: SubtitleRecord): List<SubtitleCue> {
        val file = File(rootDir, record.fileName)
        if (!file.isFile || file.length() > SrtParser.MAX_SUBTITLE_BYTES.toLong()) return emptyList()
        return runCatching {
            val parsed = SrtParser.parseAndNormalize(SrtParser.decodeBytes(file.readBytes()))
            parsed.cues
        }.getOrDefault(emptyList())
    }

    fun saveNormalizedSubtitle(
        canonicalUri: String,
        javCode: String?,
        label: String,
        source: String,
        normalizedSrt: String,
        durationMs: Long = 0L,
        fileSizeBytes: Long = 0L,
        keepOffset: Boolean = false
    ): SubtitleRecord? {
        val normCode = javCode?.let(JavMetadataCache::normalizeCodeKey)?.takeIf { it.isNotEmpty() }
        val fileName = subtitleFileName(canonicalUri, normCode)
        val targetFile = File(rootDir, fileName)
        val wrote = runCatching {
            if (!rootDir.exists() && !rootDir.mkdirs()) return null
            atomicWrite(targetFile, normalizedSrt.toByteArray(Charsets.UTF_8))
            true
        }.getOrDefault(false)
        if (!wrote) return null

        return synchronized(lock) {
            val previous = entries[canonicalUri]
            val record = SubtitleRecord(
                mediaKey = canonicalUri,
                fileName = fileName,
                label = label,
                source = source,
                javCode = normCode,
                durationMs = durationMs,
                fileSizeBytes = fileSizeBytes,
                offsetMs = if (keepOffset) previous?.offsetMs ?: 0L else 0L,
                enabled = true,
                updatedAtMs = System.currentTimeMillis()
            )
            entries[canonicalUri] = record
            if (!persistIndexLocked()) {
                if (previous != null) entries[canonicalUri] = previous else entries.remove(canonicalUri)
                if (previous?.fileName != fileName) runCatching { targetFile.delete() }
                return@synchronized null
            }
            if (previous != null && previous.fileName != fileName) {
                val stillUsed = entries.values.any { it.mediaKey != canonicalUri && it.fileName == previous.fileName }
                if (!stillUsed) runCatching { File(rootDir, previous.fileName).delete() }
            }
            record
        }
    }

    fun updateOffset(canonicalUri: String, offsetMs: Long): SubtitleRecord? = synchronized(lock) {
        val existing = entries[canonicalUri] ?: return null
        val updated = existing.copy(offsetMs = offsetMs.coerceIn(-600_000L, 600_000L))
        entries[canonicalUri] = updated
        persistIndexLocked()
        updated
    }

    fun updateEnabled(canonicalUri: String, enabled: Boolean): SubtitleRecord? = synchronized(lock) {
        val existing = entries[canonicalUri] ?: return null
        val updated = existing.copy(enabled = enabled)
        entries[canonicalUri] = updated
        persistIndexLocked()
        updated
    }

    fun remove(canonicalUri: String) {
        synchronized(lock) {
            val removed = entries.remove(canonicalUri) ?: return
            val stillUsed = entries.values.any { it.fileName == removed.fileName }
            if (!stillUsed) {
                runCatching { File(rootDir, removed.fileName).delete() }
            }
            persistIndexLocked()
        }
    }

    /**
     * Resolves subtitle for a video in priority order:
     * 1. Cached entry for [canonicalUri] (or compatible same-[javCode] entry)
     * 2. Sidecar .srt/.vtt in the video's actual directory (SAF parent folder, MediaStore Files, or direct File)
     */
    suspend fun loadOrDiscover(
        item: LocalMediaItem,
        canonicalUri: String,
        javCode: String?,
        contentResolver: ContentResolver,
        safParentDocId: String? = null
    ): LoadedSubtitle? = withContext(Dispatchers.IO) {
        val existing = getRecord(canonicalUri, javCode, item.durationMs)
        if (existing != null) {
            val cues = readCuesForRecord(existing)
            if (cues.isNotEmpty()) {
                val bound = if (existing.mediaKey != canonicalUri) {
                    synchronized(lock) {
                        val copy = existing.copy(
                            mediaKey = canonicalUri,
                            durationMs = item.durationMs.takeIf { it > 0L } ?: existing.durationMs,
                            fileSizeBytes = item.sizeBytes.takeIf { it > 0L } ?: existing.fileSizeBytes,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        entries[canonicalUri] = copy
                        persistIndexLocked()
                        copy
                    }
                } else existing
                return@withContext LoadedSubtitle(bound, cues)
            }
        }

        if (!item.isWebDav) {
            val discovered = discoverSidecarSubtitle(item, contentResolver, safParentDocId)
            if (discovered != null) {
                val (fileName, rawBytes) = discovered
                val parsed = SrtParser.parseAndNormalize(SrtParser.decodeBytes(rawBytes))
                if (parsed.cues.isNotEmpty()) {
                    val saved = saveNormalizedSubtitle(
                        canonicalUri = canonicalUri,
                        javCode = javCode,
                        label = "同目录字幕 · $fileName",
                        source = "sidecar",
                        normalizedSrt = parsed.normalizedSrt,
                        durationMs = item.durationMs,
                        fileSizeBytes = item.sizeBytes
                    )
                    if (saved != null) {
                        return@withContext LoadedSubtitle(saved, parsed.cues)
                    }
                }
            }
        }
        null
    }

    private fun discoverSidecarSubtitle(
        item: LocalMediaItem,
        contentResolver: ContentResolver,
        safParentDocId: String?
    ): Pair<String, ByteArray>? {
        val uri = runCatching { Uri.parse(item.uri) }.getOrNull() ?: return null
        if (item.isFromSaf) {
            findSafSidecar(uri, item.folderPath, safParentDocId, contentResolver)?.let { return it }
        }
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            findMediaStoreSidecar(uri, contentResolver)?.let { return it }
        }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            findFileSidecar(File(uri.path!!))?.let { return it }
        }
        return null
    }

    private fun findFileSidecar(videoFile: File): Pair<String, ByteArray>? {
        val parent = videoFile.parentFile ?: return null
        val base = videoFile.nameWithoutExtension
        if (base.isBlank()) return null
        for (ext in SIDECAR_EXTENSIONS) {
            val candidate = File(parent, "$base.$ext")
            if (candidate.isFile && candidate.canRead() && candidate.length() in 1L..SrtParser.MAX_SUBTITLE_BYTES.toLong()) {
                val bytes = runCatching {
                    candidate.inputStream().use { SrtParser.readBoundedBytes(it, SrtParser.MAX_SUBTITLE_BYTES) }
                }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) return candidate.name to bytes
            }
        }
        return null
    }

    private fun findMediaStoreSidecar(videoUri: Uri, contentResolver: ContentResolver): Pair<String, ByteArray>? {
        val projection = buildList {
            add(MediaStore.Video.Media.DISPLAY_NAME)
            @Suppress("DEPRECATION")
            add(MediaStore.Video.Media.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Video.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        var displayName: String? = null
        var dataPath: String? = null
        var relativePath: String? = null
        runCatching {
            contentResolver.query(videoUri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                    if (nameIdx >= 0) displayName = c.getString(nameIdx)
                    @Suppress("DEPRECATION")
                    val dataIdx = c.getColumnIndex(MediaStore.Video.Media.DATA)
                    if (dataIdx >= 0) dataPath = c.getString(dataIdx)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val relIdx = c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                        if (relIdx >= 0) relativePath = c.getString(relIdx)
                    }
                }
            }
        }

        dataPath?.takeIf { it.isNotBlank() }?.let { path ->
            findFileSidecar(File(path))?.let { return it }
        }

        val baseName = displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return null
        val targetNames = SIDECAR_EXTENSIONS.map { "$baseName.$it" }
        val relPath = relativePath
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !relPath.isNullOrBlank()) {
            val filesUri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            val placeholders = targetNames.joinToString(",") { "?" }
            val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} IN ($placeholders)"
            val args = arrayOf(relPath) + targetNames.toTypedArray()
            runCatching {
                contentResolver.query(
                    filesUri,
                    arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME),
                    selection,
                    args,
                    null
                )?.use { c ->
                    val idIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameIdx = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    while (c.moveToNext()) {
                        val docId = c.getLong(idIdx)
                        val name = c.getString(nameIdx) ?: continue
                        val fileUri = ContentUris.withAppendedId(filesUri, docId)
                        val bytes = runCatching {
                            contentResolver.openInputStream(fileUri)?.use {
                                SrtParser.readBoundedBytes(it, SrtParser.MAX_SUBTITLE_BYTES)
                            }
                        }.getOrNull()
                        if (bytes != null && bytes.isNotEmpty()) return name to bytes
                    }
                }
            }
        }
        return null
    }

    private fun findSafSidecar(
        videoUri: Uri,
        folderPath: String,
        safParentDocId: String?,
        contentResolver: ContentResolver
    ): Pair<String, ByteArray>? {
        val treeUri = runCatching { Uri.parse(folderPath) }.getOrNull() ?: return null
        val videoName = runCatching {
            contentResolver.query(videoUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: return null
        val base = videoName.substringBeforeLast('.').takeIf { it.isNotBlank() } ?: return null
        val wantedLower = SIDECAR_EXTENSIONS.mapTo(hashSetOf()) { "${base.lowercase(Locale.ROOT)}.$it" }

        // Resolve the video's true parent directory (handles nested SAF subfolders), falling back to tree root only if needed.
        val parentDocId = safParentDocId?.takeIf { it.isNotBlank() }
            ?: runCatching {
                val docId = DocumentsContract.getDocumentId(videoUri)
                deriveParentSafDocId(docId)
            }.getOrNull()
            ?: runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        runCatching {
            contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (c.moveToNext()) {
                    val name = c.getString(nameIdx) ?: continue
                    if (name.lowercase(Locale.ROOT) in wantedLower) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(idIdx))
                        val bytes = runCatching {
                            contentResolver.openInputStream(docUri)?.use {
                                SrtParser.readBoundedBytes(it, SrtParser.MAX_SUBTITLE_BYTES)
                            }
                        }.getOrNull()
                        if (bytes != null && bytes.isNotEmpty()) return name to bytes
                    }
                }
            }
        }
        return null
    }

    companion object {
        private val SIDECAR_EXTENSIONS = listOf("srt", "vtt", "zh.srt", "chs.srt", "zh-CN.srt")
        private const val CODE_FALLBACK_MAX_DURATION_DIFF_MS = 15_000L

        internal fun isCompatibleDuration(cachedDurationMs: Long, targetDurationMs: Long): Boolean {
            if (cachedDurationMs <= 0L || targetDurationMs <= 0L) return true
            return abs(cachedDurationMs - targetDurationMs) <= CODE_FALLBACK_MAX_DURATION_DIFF_MS
        }

        internal fun deriveParentSafDocId(documentId: String): String? {
            val slash = documentId.lastIndexOf('/')
            if (slash > 0) return documentId.substring(0, slash)
            val colon = documentId.indexOf(':')
            if (colon >= 0 && colon < documentId.lastIndex) return documentId.substring(0, colon + 1)
            return null
        }

        internal fun subtitleFileName(canonicalUri: String, normCode: String?): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonicalUri.toByteArray(Charsets.UTF_8))
                .take(8)
                .joinToString("") { "%02x".format(it) }
            val safePrefix = normCode?.replace(Regex("[^A-Za-z0-9_-]"), "")?.take(16)
            return if (!safePrefix.isNullOrEmpty()) "${safePrefix}_$digest.srt" else "sub_$digest.srt"
        }
    }
}
