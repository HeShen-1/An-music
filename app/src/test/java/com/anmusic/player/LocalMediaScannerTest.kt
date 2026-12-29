package com.anmusic.player

import com.anmusic.player.data.LocalMediaScanner
import com.anmusic.player.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalMediaScannerTest {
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
}
