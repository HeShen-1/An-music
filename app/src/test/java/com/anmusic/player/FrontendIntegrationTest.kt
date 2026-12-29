package com.anmusic.player

import com.anmusic.player.audio.LoopResult
import com.anmusic.player.data.DirectoryListing
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.ui.components.playbackStateLabel
import com.anmusic.player.ui.screens.loopFeedback
import com.anmusic.player.ui.screens.parseSleepMinutes
import com.anmusic.player.ui.screens.queueRowKeys
import com.anmusic.player.ui.screens.remainingSeconds
import com.anmusic.player.viewmodel.AppUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontendIntegrationTest {
    @Test
    fun lockStartsClosedAndCountdownRoundsUp() {
        val initial = AppUiState()
        assertTrue(initial.isAppLocked)
        assertFalse(initial.loaded)
        assertEquals(2L, remainingSeconds(2001L, 1000L))
        assertEquals(1L, remainingSeconds(2000L, 1000L))
        assertEquals(0L, remainingSeconds(1000L, 1001L))
    }

    @Test
    fun webDavUiRejectsRowsFromOldSourceOrPathAndHidesRowsWhileLoading() {
        val entry = WebDavEntry("A+B", "/music/A+B", "https://example.com/music/A+B", true)
        val listing = DirectoryListing("dav-1", "/music", 4, loading = false, entries = listOf(entry))
        val ui = AppUiState(
            activeWebDavSourceId = "dav-1",
            webDavPathStack = listOf("/music"),
            directoryListing = listing
        )
        assertEquals(listOf("/music/A+B"), ui.webDavEntries.map { it.path })
        assertTrue(ui.copy(activeWebDavSourceId = "dav-2").webDavEntries.isEmpty())
        assertTrue(ui.copy(webDavPathStack = listOf("/music", "/music/sub")).webDavEntries.isEmpty())
        assertTrue(ui.copy(directoryListing = listing.copy(loading = true)).webDavEntries.isEmpty())
        assertTrue(ui.copy(activeWebDavSourceId = null).webDavEntries.isEmpty())
    }

    @Test
    fun customSleepTimerAcceptsOnlyWholeMinutesInRange() {
        assertEquals(1, parseSleepMinutes("1"))
        assertEquals(360, parseSleepMinutes("360"))
        listOf("", "0", "361", "999", "05.5", "-5", "+5", " 5", "123456789001").forEach {
            assertNull("Unexpectedly accepted $it", parseSleepMinutes(it))
        }
    }

    @Test
    fun queueKeysRetainIdentityAcrossMovesAndDistinguishDuplicates() {
        val a = LocalMediaItem("a", "content://provider/a", "A")
        val b = LocalMediaItem("b", "content://provider/b", "B")
        val initial = queueRowKeys(listOf(a, b, a))
        assertEquals(3, initial.toSet().size)
        assertEquals(listOf(initial[1], initial[0], initial[2]), queueRowKeys(listOf(b, a, a)))
    }

    @Test
    fun accessibilityDescribesActualPlaybackAndLoopFailures() {
        assertEquals("播放中", playbackStateLabel(true, false, true))
        assertEquals("缓冲中", playbackStateLabel(false, true, true))
        assertEquals("等待焦点", playbackStateLabel(false, false, true))
        assertEquals("已暂停", playbackStateLabel(false, false, false))
        assertEquals(5, LoopResult.entries.map(::loopFeedback).toSet().size)
    }
}
