package com.anmusic.player

import android.content.pm.ActivityInfo
import androidx.annotation.OptIn
import androidx.compose.ui.input.key.Key
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.VideoResizeMode
import com.anmusic.player.model.VideoSortMode
import com.anmusic.player.ui.components.MAX_OVERLAY_TRACKS
import com.anmusic.player.ui.components.ThumbnailDecodeStatus
import com.anmusic.player.ui.components.isLegacyUnscaledVideoSafeToDecode
import com.anmusic.player.ui.components.planOverlayBatch
import com.anmusic.player.ui.components.shouldFallbackToRetriever
import com.anmusic.player.ui.screens.AudioQuickFilter
import com.anmusic.player.ui.screens.CanvasGestureKind
import com.anmusic.player.ui.screens.PendingTapRecord
import com.anmusic.player.ui.screens.VideoDurationFilter
import com.anmusic.player.ui.screens.VideoOrientationFilter
import com.anmusic.player.ui.screens.classifyDragGesture
import com.anmusic.player.ui.screens.filterAndSortVideos
import com.anmusic.player.ui.screens.filterAudioByQuickFilter
import com.anmusic.player.ui.screens.isCanvasOverlayToggleKey
import com.anmusic.player.ui.screens.isDoubleTapCandidate
import com.anmusic.player.ui.screens.speakerGuardDescription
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
        assertTrue(resolveFullscreenLandscape(1920, 1080, 0, 0, null))
        assertFalse(resolveFullscreenLandscape(1080, 1920, 0, 0, null))
        assertTrue(resolveFullscreenLandscape(1080, 1080, 0, 0, null))
        assertTrue(resolveFullscreenLandscape(0, 0, 0, 0, null))
        assertFalse(resolveFullscreenLandscape(0, 0, 720, 1280, null))
        assertTrue(resolveFullscreenLandscape(1920, 1080, 720, 1280, null))
        assertTrue(resolveFullscreenLandscape(1080, 1920, 1080, 1920, true))
        assertFalse(resolveFullscreenLandscape(1920, 1080, 1920, 1080, false))
    }

    @Test
    fun activityOrientationHonorsFullscreenOnLargeScreensAndPipException() {
        // Large screen in immersive fullscreen honors video orientation (not skipped to UNSPECIFIED)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            resolveActivityOrientation(
                isInPictureInPicture = false,
                isImmersiveFullscreen = true,
                wantLandscape = false,
                smallestScreenWidthDp = 800
            )
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            resolveActivityOrientation(
                isInPictureInPicture = false,
                isImmersiveFullscreen = true,
                wantLandscape = true,
                smallestScreenWidthDp = 800
            )
        )
        // PiP always stays UNSPECIFIED
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            resolveActivityOrientation(
                isInPictureInPicture = true,
                isImmersiveFullscreen = true,
                wantLandscape = true,
                smallestScreenWidthDp = 360
            )
        )
        // Non-fullscreen keeps tablet flexible and phone portrait
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            resolveActivityOrientation(false, false, true, 720)
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            resolveActivityOrientation(false, false, true, 360)
        )
    }

    @Test
    fun manualRotateFromNonFullscreenFlipsCurrentConfigOrientation() {
        // Portrait phone playing a landscape video -> first tap on rotate enters landscape fullscreen
        assertTrue(
            computeNextManualFullscreenLandscape(
                isCurrentlyFullscreen = false,
                isCurrentConfigLandscape = false,
                videoWidth = 1920,
                videoHeight = 1080,
                fallbackWidth = 1920,
                fallbackHeight = 1080,
                currentManualOverride = null
            )
        )
        // Landscape tablet -> first tap on rotate flips to portrait fullscreen
        assertFalse(
            computeNextManualFullscreenLandscape(
                isCurrentlyFullscreen = false,
                isCurrentConfigLandscape = true,
                videoWidth = 1920,
                videoHeight = 1080,
                fallbackWidth = 1920,
                fallbackHeight = 1080,
                currentManualOverride = null
            )
        )
        // Already fullscreen landscape -> flips to portrait
        assertFalse(
            computeNextManualFullscreenLandscape(
                isCurrentlyFullscreen = true,
                isCurrentConfigLandscape = true,
                videoWidth = 1920,
                videoHeight = 1080,
                fallbackWidth = 1920,
                fallbackHeight = 1080,
                currentManualOverride = null
            )
        )
    }

    @OptIn(UnstableApi::class)
    @Test
    fun playerResizeModeMapsAllModesCleanly() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, toPlayerResizeMode(VideoResizeMode.FIT))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, toPlayerResizeMode(VideoResizeMode.ZOOM))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, toPlayerResizeMode(VideoResizeMode.FILL))
    }

    @Test
    fun overlayBatchPlannerEnforcesHardCapOfEightTracks() {
        val candidates = (1..20).map { "track-$it" }

        val withinLimit = planOverlayBatch(candidates.take(3), existingOverlayCount = 2)
        assertEquals(6, withinLimit.remainingSlots)
        assertEquals(3, withinLimit.accepted.size)
        assertFalse(withinLimit.requiresWarning)
        assertFalse(withinLimit.isFull)

        val partialTruncate = planOverlayBatch(candidates, existingOverlayCount = 5)
        assertEquals(3, partialTruncate.remainingSlots)
        assertEquals(listOf("track-1", "track-2", "track-3"), partialTruncate.accepted)
        assertEquals(17, partialTruncate.truncatedCount)
        assertTrue(partialTruncate.requiresWarning)
        assertFalse(partialTruncate.isFull)

        val full = planOverlayBatch(candidates, existingOverlayCount = MAX_OVERLAY_TRACKS)
        assertEquals(0, full.remainingSlots)
        assertTrue(full.accepted.isEmpty())
        assertTrue(full.isFull)
        assertTrue(full.requiresWarning)
    }

    @Test
    fun doubleTapCandidateRejectsDistantOrOutOfWindowTaps() {
        val firstTap = PendingTapRecord(x = 120f, y = 200f, upTimeMs = 1_000L)

        // Nearby tap within window -> valid double-tap candidate
        assertTrue(
            isDoubleTapCandidate(
                previousTap = firstTap,
                downX = 140f,
                downY = 215f,
                downTimeMs = 1_180L,
                minIntervalMs = 40L,
                maxIntervalMs = 300L,
                maxDistancePx = 96f
            )
        )
        // Distant tap on opposite side of screen within window -> NOT a double tap
        assertFalse(
            isDoubleTapCandidate(
                previousTap = firstTap,
                downX = 820f,
                downY = 200f,
                downTimeMs = 1_150L,
                minIntervalMs = 40L,
                maxIntervalMs = 300L,
                maxDistancePx = 96f
            )
        )
        // Too late -> NOT a double tap
        assertFalse(
            isDoubleTapCandidate(
                previousTap = firstTap,
                downX = 125f,
                downY = 205f,
                downTimeMs = 1_450L,
                minIntervalMs = 40L,
                maxIntervalMs = 300L,
                maxDistancePx = 96f
            )
        )
        // Below min interval -> NOT a double tap
        assertFalse(
            isDoubleTapCandidate(
                previousTap = firstTap,
                downX = 120f,
                downY = 200f,
                downTimeMs = 1_010L,
                minIntervalMs = 40L,
                maxIntervalMs = 300L,
                maxDistancePx = 96f
            )
        )
        // No previous tap -> false
        assertFalse(isDoubleTapCandidate(null, 120f, 200f, 1_100L))
    }

    @Test
    fun dragClassifierRespectsSlopPointerCountAndHalves() {
        // Below touch slop -> NONE
        assertEquals(
            CanvasGestureKind.NONE,
            classifyDragGesture(downX = 100f, totalDx = 10f, totalDy = 10f, canvasWidth = 1000f, touchSlopPx = 24f, pointerCount = 1)
        )
        // Multi-touch -> NONE
        assertEquals(
            CanvasGestureKind.NONE,
            classifyDragGesture(downX = 100f, totalDx = 80f, totalDy = 0f, canvasWidth = 1000f, touchSlopPx = 24f, pointerCount = 2)
        )
        // Horizontal drag -> HORIZONTAL_SEEK
        assertEquals(
            CanvasGestureKind.HORIZONTAL_SEEK,
            classifyDragGesture(downX = 300f, totalDx = 60f, totalDy = 12f, canvasWidth = 1000f, touchSlopPx = 24f, pointerCount = 1)
        )
        // Left-half vertical -> VERTICAL_BRIGHTNESS
        assertEquals(
            CanvasGestureKind.VERTICAL_BRIGHTNESS,
            classifyDragGesture(downX = 200f, totalDx = 8f, totalDy = -50f, canvasWidth = 1000f, touchSlopPx = 24f, pointerCount = 1)
        )
        // Right-half vertical -> VERTICAL_VOLUME
        assertEquals(
            CanvasGestureKind.VERTICAL_VOLUME,
            classifyDragGesture(downX = 750f, totalDx = 8f, totalDy = -50f, canvasWidth = 1000f, touchSlopPx = 24f, pointerCount = 1)
        )
    }

    @Test
    fun keyboardCanvasToggleKeysCoverEnterDpadCenterAndSpace() {
        assertTrue(isCanvasOverlayToggleKey(Key.Enter))
        assertTrue(isCanvasOverlayToggleKey(Key.NumPadEnter))
        assertTrue(isCanvasOverlayToggleKey(Key.DirectionCenter))
        assertTrue(isCanvasOverlayToggleKey(Key.Spacebar))
        assertFalse(isCanvasOverlayToggleKey(Key.Escape))
        assertFalse(isCanvasOverlayToggleKey(Key.DirectionLeft))
    }

    @Test
    fun thumbnailFallbackStopsAfterOomOrCancelAndGuardsLegacy4kFrames() {
        assertTrue(shouldFallbackToRetriever(ThumbnailDecodeStatus.FALLBACK_ELIGIBLE))
        assertFalse(shouldFallbackToRetriever(ThumbnailDecodeStatus.OUT_OF_MEMORY))
        assertFalse(shouldFallbackToRetriever(ThumbnailDecodeStatus.CANCELLED))
        assertFalse(shouldFallbackToRetriever(ThumbnailDecodeStatus.SUCCESS))

        assertTrue(isLegacyUnscaledVideoSafeToDecode(1920, 1080))
        assertFalse(isLegacyUnscaledVideoSafeToDecode(3840, 2160))
        assertFalse(isLegacyUnscaledVideoSafeToDecode(0, 0))
    }

    @Test
    fun speakerGuardDescriptionMatchesEachModeAccurately() {
        val autoMute = speakerGuardDescription(SpeakerGuardMode.AUTO_MUTE)
        assertTrue(autoMute.contains("默认静音"))
        assertTrue(autoMute.contains("自动解除"))
        assertTrue(autoMute.contains("立即暂停"))
        assertTrue(autoMute.contains("手动恢复"))

        val headphonesOnly = speakerGuardDescription(SpeakerGuardMode.HEADPHONES_ONLY)
        assertTrue(headphonesOnly.contains("阻止起播"))
        assertTrue(headphonesOnly.contains("立即暂停"))

        val off = speakerGuardDescription(SpeakerGuardMode.OFF)
        assertTrue(off.contains("允许直接使用扬声器外放"))
    }
}
