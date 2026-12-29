package com.anmusic.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.VideoResizeMode
import com.anmusic.player.model.VideoSortMode
import com.anmusic.player.ui.screens.AudioQuickFilter
import com.anmusic.player.ui.screens.VideoDurationFilter
import com.anmusic.player.ui.screens.VideoOrientationFilter
import com.anmusic.player.ui.screens.filterAndSortVideos
import com.anmusic.player.ui.screens.filterAudioByQuickFilter
import com.anmusic.player.ui.screens.toPlayerResizeMode
import com.anmusic.player.ui.screens.videoSpecBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontendV3UiTest {

    private fun sampleVideo(
        id: String,
        title: String = id,
        folderPath: String = "/movies/a",
        durationMs: Long = 120_000L,
        sizeBytes: Long = 10_000_000L,
        dateModifiedSec: Long = 1_700_000_000L,
        width: Int = 1920,
        height: Int = 1080,
        rotation: Int = 0
    ) = LocalMediaItem(
        id = id,
        uri = "content://media/video/$id",
        title = title,
        folderName = folderPath.substringAfterLast('/'),
        folderPath = folderPath,
        formatLabel = "MP4",
        durationMs = durationMs,
        sizeBytes = sizeBytes,
        dateModifiedSec = dateModifiedSec,
        kind = MediaKind.VIDEO,
        videoWidth = width,
        videoHeight = height,
        videoRotation = rotation
    )

    private fun sampleAudio(
        id: String,
        format: String = "MP3",
        durationMs: Long = 120_000L
    ) = LocalMediaItem(
        id = id,
        uri = "content://media/audio/$id",
        title = id,
        formatLabel = format,
        durationMs = durationMs,
        kind = MediaKind.AUDIO
    )

    @Test
    fun videoFilterHandlesOrientationDurationAndFolder() {
        val shortPortrait = sampleVideo(
            id = "v1",
            folderPath = "/movies/shorts",
            durationMs = 90_000L, // 1.5m
            width = 1080,
            height = 1920
        )
        val mediumRotatedPortrait = sampleVideo(
            id = "v2",
            folderPath = "/movies/shorts",
            durationMs = 10 * 60_000L, // 10m
            width = 1920,
            height = 1080,
            rotation = 90 // rotated -> effective 1080x1920 portrait
        )
        val longLandscape = sampleVideo(
            id = "v3",
            folderPath = "/movies/films",
            durationMs = 45 * 60_000L, // 45m
            width = 3840,
            height = 2160
        )
        val videos = listOf(shortPortrait, mediumRotatedPortrait, longLandscape)

        assertEquals(
            listOf("v1", "v2"),
            filterAndSortVideos(
                videos,
                VideoOrientationFilter.PORTRAIT,
                VideoDurationFilter.ALL,
                null,
                VideoSortMode.RECENT_MODIFIED
            ) { 0 }.map { it.id }
        )
        assertEquals(
            listOf("v3"),
            filterAndSortVideos(
                videos,
                VideoOrientationFilter.LANDSCAPE,
                VideoDurationFilter.ALL,
                null,
                VideoSortMode.RECENT_MODIFIED
            ) { 0 }.map { it.id }
        )
        assertEquals(
            listOf("v1"),
            filterAndSortVideos(
                videos,
                VideoOrientationFilter.ALL,
                VideoDurationFilter.SHORT,
                null,
                VideoSortMode.RECENT_MODIFIED
            ) { 0 }.map { it.id }
        )
        assertEquals(
            listOf("v2"),
            filterAndSortVideos(
                videos,
                VideoOrientationFilter.ALL,
                VideoDurationFilter.MEDIUM,
                null,
                VideoSortMode.RECENT_MODIFIED
            ) { 0 }.map { it.id }
        )
        assertEquals(
            listOf("v3"),
            filterAndSortVideos(
                videos,
                VideoOrientationFilter.ALL,
                VideoDurationFilter.LONG,
                "/movies/films",
                VideoSortMode.RECENT_MODIFIED
            ) { 0 }.map { it.id }
        )
    }

    @Test
    fun videoSortCoversModifiedDurationSizeAndLeastPlayed() {
        val a = sampleVideo("a", title = "Bravo", durationMs = 300_000L, sizeBytes = 500L, dateModifiedSec = 100L)
        val b = sampleVideo("b", title = "Alpha", durationMs = 900_000L, sizeBytes = 100L, dateModifiedSec = 300L)
        val c = sampleVideo("c", title = "Charlie", durationMs = 100_000L, sizeBytes = 900L, dateModifiedSec = 200L)
        val list = listOf(a, b, c)
        val plays = mapOf(a.uri to 5, b.uri to 0, c.uri to 0)

        assertEquals(
            listOf("b", "c", "a"),
            filterAndSortVideos(list, VideoOrientationFilter.ALL, VideoDurationFilter.ALL, null, VideoSortMode.RECENT_MODIFIED) { 0 }
                .map { it.id }
        )
        assertEquals(
            listOf("b", "a", "c"),
            filterAndSortVideos(list, VideoOrientationFilter.ALL, VideoDurationFilter.ALL, null, VideoSortMode.LONGEST_DURATION) { 0 }
                .map { it.id }
        )
        assertEquals(
            listOf("c", "a", "b"),
            filterAndSortVideos(list, VideoOrientationFilter.ALL, VideoDurationFilter.ALL, null, VideoSortMode.LARGEST_SIZE) { 0 }
                .map { it.id }
        )
        assertEquals(
            listOf("b", "c", "a"),
            filterAndSortVideos(list, VideoOrientationFilter.ALL, VideoDurationFilter.ALL, null, VideoSortMode.LEAST_PLAYED) {
                plays[it] ?: 0
            }.map { it.id }
        )
    }

    @Test
    fun videoSpecBadgeFormatsOrientationAndResolution() {
        val portrait1080 = sampleVideo("p", width = 1080, height = 1920)
        val rotatedPortrait1080 = sampleVideo("rp", width = 1920, height = 1080, rotation = 90)
        val landscape4k = sampleVideo("l", width = 3840, height = 2160)
        val unknown = sampleVideo("u", width = 0, height = 0)

        assertEquals("竖屏 · 1080P", videoSpecBadge(portrait1080))
        assertEquals("竖屏 · 1080P", videoSpecBadge(rotatedPortrait1080))
        assertEquals("横屏 · 4K", videoSpecBadge(landscape4k))
        assertNull(videoSpecBadge(unknown))
    }

    @Test
    fun audioQuickFilterMatchesDurationBucketsAndLossless() {
        val shortMp3 = sampleAudio("a1", format = "MP3", durationMs = 2 * 60_000L)
        val medFlac = sampleAudio("a2", format = "FLAC", durationMs = 15 * 60_000L)
        val longWav = sampleAudio("a3", format = "WAV", durationMs = 45 * 60_000L)
        val items = listOf(shortMp3, medFlac, longWav)

        assertEquals(listOf("a1", "a2", "a3"), filterAudioByQuickFilter(items, AudioQuickFilter.ALL).map { it.id })
        assertEquals(listOf("a1"), filterAudioByQuickFilter(items, AudioQuickFilter.SHORT).map { it.id })
        assertEquals(listOf("a2"), filterAudioByQuickFilter(items, AudioQuickFilter.MEDIUM).map { it.id })
        assertEquals(listOf("a3"), filterAudioByQuickFilter(items, AudioQuickFilter.LONG).map { it.id })
        assertEquals(listOf("a2", "a3"), filterAudioByQuickFilter(items, AudioQuickFilter.LOSSLESS).map { it.id })
    }

    @Test
    fun resolveFullscreenLandscapeUsesLiveSizeFallbackAndManualOverride() {
        // Landscape video -> landscape fullscreen
        assertTrue(resolveFullscreenLandscape(1920, 1080, 0, 0, null))
        // Portrait video -> portrait fullscreen
        assertFalse(resolveFullscreenLandscape(1080, 1920, 0, 0, null))
        // Square video -> landscape fullscreen (width >= height)
        assertTrue(resolveFullscreenLandscape(1080, 1080, 0, 0, null))
        // Unknown dimensions -> defaults to landscape
        assertTrue(resolveFullscreenLandscape(0, 0, 0, 0, null))
        // Missing live dimensions -> falls back to media dimensions
        assertFalse(resolveFullscreenLandscape(0, 0, 720, 1280, null))
        // Live dimensions win over fallback
        assertTrue(resolveFullscreenLandscape(1920, 1080, 720, 1280, null))
        // Manual override takes priority over everything
        assertTrue(resolveFullscreenLandscape(1080, 1920, 1080, 1920, true))
        assertFalse(resolveFullscreenLandscape(1920, 1080, 1920, 1080, false))
    }

    @OptIn(UnstableApi::class)
    @Test
    fun playerResizeModeMapsAllModesCleanly() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, toPlayerResizeMode(VideoResizeMode.FIT))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, toPlayerResizeMode(VideoResizeMode.ZOOM))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, toPlayerResizeMode(VideoResizeMode.FILL))
    }
}
