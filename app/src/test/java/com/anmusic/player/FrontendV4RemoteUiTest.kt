package com.anmusic.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.ui.components.REMOTE_IMAGE_DOUBLE_TAP_SCALE
import com.anmusic.player.ui.components.REMOTE_IMAGE_MAX_SCALE
import com.anmusic.player.ui.components.REMOTE_IMAGE_MIN_SCALE
import com.anmusic.player.ui.components.clampImagePan
import com.anmusic.player.ui.components.isAuthErrorMessage
import com.anmusic.player.ui.components.nextDoubleTapScale
import com.anmusic.player.ui.screens.RemoteContentFilter
import com.anmusic.player.ui.screens.filterRemoteDirectoryContent
import com.anmusic.player.ui.screens.filterRemoteImages
import com.anmusic.player.ui.screens.findMatchingLanSource
import com.anmusic.player.ui.screens.formatFileSizeBytes
import com.anmusic.player.ui.screens.isLanSourceOnline
import com.anmusic.player.ui.screens.partitionRemoteSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontendV4RemoteUiTest {

    @Test
    fun clampImagePanResetsAtUnityAndClampsWithinZoomedBounds() {
        val viewport = IntSize(width = 1000, height = 2000)

        // At 1x scale, pan is always Zero
        assertEquals(Offset.Zero, clampImagePan(Offset(120f, -80f), 1f, viewport))
        assertEquals(Offset.Zero, clampImagePan(Offset(50f, 50f), 0.8f, viewport))

        // At 2x scale: maxX = 1000 * 1 / 2 = 500, maxY = 2000 * 1 / 2 = 1000
        assertEquals(Offset(250f, -400f), clampImagePan(Offset(250f, -400f), 2f, viewport))
        assertEquals(Offset(500f, -1000f), clampImagePan(Offset(900f, -1500f), 2f, viewport))
        assertEquals(Offset(-500f, 1000f), clampImagePan(Offset(-900f, 1500f), 2f, viewport))

        // Scale above MAX_SCALE clamps to MAX_SCALE (5x -> maxX = 2000, maxY = 4000)
        assertEquals(Offset(2000f, 4000f), clampImagePan(Offset(9999f, 9999f), 10f, viewport))

        // Invalid container or non-finite values return Zero safely
        assertEquals(Offset.Zero, clampImagePan(Offset(100f, 100f), 2f, IntSize.Zero))
        assertEquals(Offset.Zero, clampImagePan(Offset(Float.NaN, 10f), 2f, viewport))
        assertEquals(Offset.Zero, clampImagePan(Offset(10f, 10f), Float.POSITIVE_INFINITY, viewport))
    }

    @Test
    fun nextDoubleTapScaleTogglesCleanlyBetweenMinAndZoomed() {
        assertEquals(REMOTE_IMAGE_DOUBLE_TAP_SCALE, nextDoubleTapScale(1f), 0.0001f)
        assertEquals(REMOTE_IMAGE_DOUBLE_TAP_SCALE, nextDoubleTapScale(1.02f), 0.0001f)
        assertEquals(REMOTE_IMAGE_MIN_SCALE, nextDoubleTapScale(2.5f), 0.0001f)
        assertEquals(REMOTE_IMAGE_MIN_SCALE, nextDoubleTapScale(4.2f), 0.0001f)
        assertEquals(REMOTE_IMAGE_MAX_SCALE, nextDoubleTapScale(1f, zoomedScale = 9f), 0.0001f)
        assertEquals(REMOTE_IMAGE_MIN_SCALE, nextDoubleTapScale(Float.NaN), 0.0001f)
    }

    @Test
    fun isAuthErrorMessageDistinguishes401From429AndNetworkErrors() {
        // 401 and credential errors -> true
        assertTrue(isAuthErrorMessage("WebDAV HTTP 401"))
        assertTrue(isAuthErrorMessage("HTTP 401 Unauthorized"))
        assertTrue(isAuthErrorMessage("访问密钥错误"))
        assertTrue(isAuthErrorMessage("密钥已失效，请重新输入"))
        assertTrue(isAuthErrorMessage("无法读取已保存的凭据"))
        assertTrue(isAuthErrorMessage("认证失败"))

        // 429 rate-limit lockout -> false
        assertFalse(isAuthErrorMessage("WebDAV HTTP 429"))
        assertFalse(isAuthErrorMessage("429 Too Many Requests"))
        assertFalse(isAuthErrorMessage("尝试过于频繁，已暂时锁定 30 秒"))

        // Network & other HTTP errors -> false
        assertFalse(isAuthErrorMessage("目录连接失败"))
        assertFalse(isAuthErrorMessage("WebDAV HTTP 404"))
        assertFalse(isAuthErrorMessage("WebDAV HTTP 500"))
        assertFalse(isAuthErrorMessage(null))
        assertFalse(isAuthErrorMessage("   "))
    }

    @Test
    fun remoteFilterPartitioningSeparatesAllMediaAndImages() {
        val dir = WebDavEntry(
            name = "Album",
            path = "/Album/",
            fullUrl = "http://192.168.1.10:9836/Album/",
            isDirectory = true
        )
        val audio = LocalMediaItem(
            id = "webdav:a1",
            uri = "http://192.168.1.10:9836/track.flac",
            title = "track",
            kind = MediaKind.AUDIO,
            isWebDav = true
        )
        val img1 = WebDavEntry(
            name = "cover.jpg",
            path = "/cover.jpg",
            fullUrl = "http://192.168.1.10:9836/cover.jpg",
            isDirectory = false,
            sizeBytes = 204_800L,
            mimeType = "image/jpeg",
            mediaItem = null,
            isImage = true
        )
        val img2 = WebDavEntry(
            name = "booklet.png",
            path = "/booklet.png",
            fullUrl = "http://192.168.1.10:9836/booklet.png",
            isDirectory = false,
            sizeBytes = 1_572_864L,
            mimeType = "image/png",
            mediaItem = null,
            isImage = true
        )

        val allEntries = listOf(dir, img1, img2, img1)
        assertEquals(listOf("cover.jpg", "booklet.png"), filterRemoteImages(allEntries, "").map { it.name })
        assertEquals(listOf("booklet.png"), filterRemoteImages(allEntries, "BOOK").map { it.name })

        val allPart = filterRemoteDirectoryContent(listOf(dir), listOf(audio), listOf(img1, img2), RemoteContentFilter.ALL)
        assertEquals(1, allPart.directories.size)
        assertEquals(1, allPart.media.size)
        assertEquals(2, allPart.images.size)
        assertFalse(allPart.isEmpty)

        val mediaPart = filterRemoteDirectoryContent(listOf(dir), listOf(audio), listOf(img1, img2), RemoteContentFilter.MEDIA)
        assertTrue(mediaPart.directories.isEmpty())
        assertEquals(1, mediaPart.media.size)
        assertTrue(mediaPart.images.isEmpty())

        val imagesPart = filterRemoteDirectoryContent(listOf(dir), listOf(audio), listOf(img1, img2), RemoteContentFilter.IMAGES)
        assertTrue(imagesPart.directories.isEmpty())
        assertTrue(imagesPart.media.isEmpty())
        assertEquals(2, imagesPart.images.size)

        val emptyImagesPart = filterRemoteDirectoryContent(listOf(dir), listOf(audio), emptyList(), RemoteContentFilter.IMAGES)
        assertTrue(emptyImagesPart.isEmpty)
    }

    @Test
    fun partitionRemoteSourcesSeparatesLanPcAndCloudAndMatchesOnlinePeers() {
        val lanHome = WebDavSource(
            id = "lan-1",
            name = "DESKTOP-HOME",
            baseUrl = "http://192.168.1.10:9836/",
            username = "anmusic",
            allowInsecureHttp = true,
            isLanPc = true
        )
        val lanOffline = WebDavSource(
            id = "lan-2",
            name = "LAPTOP-OFFICE",
            baseUrl = "http://192.168.1.25:9836",
            username = "anmusic",
            allowInsecureHttp = true,
            isLanPc = true
        )
        val cloudNas = WebDavSource(
            id = "cloud-1",
            name = "My OpenList",
            baseUrl = "https://nas.example.com/dav",
            isLanPc = false
        )

        val partitioned = partitionRemoteSources(listOf(lanHome, cloudNas, lanOffline))
        assertEquals(listOf("lan-1", "lan-2"), partitioned.lanPcs.map { it.id })
        assertEquals(listOf("cloud-1"), partitioned.cloudDrives.map { it.id })

        val discoveredPeer = LanDiscoveredPeer(name = "DESKTOP-HOME", host = "192.168.1.10", port = 9836)
        val unknownPeer = LanDiscoveredPeer(name = "NEW-PC", host = "192.168.1.99", port = 9836)

        assertEquals("lan-1", findMatchingLanSource(discoveredPeer, listOf(lanHome, cloudNas, lanOffline))?.id)
        assertNull(findMatchingLanSource(unknownPeer, listOf(lanHome, cloudNas, lanOffline)))

        assertTrue(isLanSourceOnline(lanHome, listOf(discoveredPeer)))
        assertFalse(isLanSourceOnline(lanOffline, listOf(discoveredPeer)))
        assertFalse(isLanSourceOnline(cloudNas, listOf(discoveredPeer)))

        assertEquals("", formatFileSizeBytes(0L))
        assertEquals("512 B", formatFileSizeBytes(512L))
        assertEquals("200.0 KB", formatFileSizeBytes(204_800L))
        assertEquals("1.5 MB", formatFileSizeBytes(1_572_864L))
    }
}
