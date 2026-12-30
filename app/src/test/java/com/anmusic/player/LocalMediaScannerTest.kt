package com.anmusic.player

import com.anmusic.player.data.LocalMediaScanner
import com.anmusic.player.data.SafMetadataCache
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalMediaScannerTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun folderPathsRetainDottedAndExtensionlessNames() {
        assertEquals("Music/Live.2024", LocalMediaScanner.normalizeFolderPath("Music/Live.2024/", true))
        assertEquals("/sdcard/Music.1", LocalMediaScanner.normalizeFolderPath("/sdcard/Music.1/track", false))
    }

    @Test
    fun recognizesContainersAndMimeFallback() {
        assertEquals(MediaKind.VIDEO, LocalMediaScanner.classifyKind("mov", ""))
        assertEquals(MediaKind.AUDIO, LocalMediaScanner.classifyKind("flac", ""))
        assertEquals(MediaKind.AUDIO, LocalMediaScanner.classifyKind("", "audio/ogg"))
        assertNull(LocalMediaScanner.classifyKind("txt", "text/plain"))
    }

    @Test fun safCacheReusesOnlyProbeFieldsAcrossScansAndRestarts() {
        val file = File(temp.root, "cache.json")
        val cache = SafMetadataCache(file)
        val base = LocalMediaItem("u", "u", "old", sizeBytes = 20L, isFromSaf = true)
        val probed = base.copy(durationMs = 9000, artist = "a", album = "b", genre = "g",
            videoWidth = 1920, videoHeight = 1080, videoRotation = 90)
        assertEquals(probed, cache.resolve(base, 1001) { probed })
        val renamed = base.copy(title = "new", folderPath = "current")
        val expected = probed.copy(title = "new", folderPath = "current")
        assertEquals(expected, cache.resolve(renamed, 1001) { error("memory miss") })
        assertEquals(false, file.exists())
        cache.flush()
        val reopened = SafMetadataCache(file)
        assertEquals(expected, reopened.resolve(renamed, 1001) { error("disk miss") })
        // Simulate OS cache eviction. A hit alone must not trigger a rewrite.
        assertEquals(true, file.delete())
        reopened.flush()
        assertEquals(false, file.exists())
        var probes = 0
        fun checkMiss(item: LocalMediaItem, modified: Long) {
            val result = reopened.resolve(item, modified) { probes++; item.copy(durationMs = 1) }
            assertEquals(1L, result.durationMs)
        }
        checkMiss(base, 1002)
        val bigger = base.copy(sizeBytes = 21)
        checkMiss(bigger, 1002)
        val video = bigger.copy(kind = MediaKind.VIDEO)
        checkMiss(video, 1002)
        checkMiss(video.copy(uri = "other"), 1002)
        assertEquals(4, probes)
    }

    @Test fun safCacheIsBoundedAndCorruptionOrFailedProbesAreRecoverable() {
        val file = temp.newFile().apply { writeText("[{bad") }
        val cache = SafMetadataCache(file, limit = 2)
        fun item(uri: String) = LocalMediaItem(uri, uri, uri, sizeBytes = 10)
        val a = item("a")
        assertEquals(a, cache.resolve(a, 1) { null })
        for (uri in listOf("a", "b", "c")) {
            val media = item(uri)
            assertEquals(99L, cache.resolve(media, 1) { media.copy(durationMs = 99) }.durationMs)
        }
        cache.flush()
        val reopened = SafMetadataCache(file)
        assertEquals(99L, reopened.resolve(item("b"), 1) { error("b lost") }.durationMs)
        assertEquals(99L, reopened.resolve(item("c"), 1) { error("c lost") }.durationMs)
        assertEquals(a, reopened.resolve(a, 1) { a })
        val unwritable = SafMetadataCache(temp.newFolder())
        unwritable.resolve(a, 1) { a }
        unwritable.flush()
        assertEquals(a, unwritable.resolve(a, 1) { error("memory cache lost") })
    }
}
