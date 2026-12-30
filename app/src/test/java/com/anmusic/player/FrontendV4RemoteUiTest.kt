package com.anmusic.player

import androidx.compose.ui.geometry.Offset
import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LanPairingInput
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.ui.components.REMOTE_IMAGE_DOUBLE_TAP_SCALE
import com.anmusic.player.ui.components.REMOTE_IMAGE_MAX_SCALE
import com.anmusic.player.ui.components.REMOTE_IMAGE_MIN_SCALE
import com.anmusic.player.ui.components.accumulatePinchScale
import com.anmusic.player.ui.components.clampImagePan
import com.anmusic.player.ui.components.finalizePinchScale
import com.anmusic.player.ui.components.isAuthErrorMessage
import com.anmusic.player.ui.components.isRateLimitErrorMessage
import com.anmusic.player.ui.components.nextDoubleTapScale
import com.anmusic.player.ui.screens.LanPairFormState
import com.anmusic.player.ui.screens.RemoteContentFilter
import com.anmusic.player.ui.screens.filterRemoteDirectoryContent
import com.anmusic.player.ui.screens.filterRemoteImages
import com.anmusic.player.ui.screens.findMatchingLanSource
import com.anmusic.player.ui.screens.formatFileSizeBytes
import com.anmusic.player.ui.screens.isLanSourceOnline
import com.anmusic.player.ui.screens.onLanManualAddressChanged
import com.anmusic.player.ui.screens.onLanPairingCodeChanged
import com.anmusic.player.ui.screens.partitionRemoteSources
import com.anmusic.player.ui.screens.resolveLanPairSubmission
import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontendV4RemoteUiTest {

    private fun testLanParser(raw: String): Result<LanPairingInput> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("地址不能为空"))
        val normalized = when {
            trimmed.startsWith("anmusic-lan://", ignoreCase = true) ->
                "http://" + trimmed.substring("anmusic-lan://".length)
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            !trimmed.contains("://") && !trimmed.contains(" ") -> "http://$trimmed"
            else -> return Result.failure(IllegalArgumentException("配对码格式无效"))
        }
        val uri = runCatching { URI(normalized) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("配对码格式无效"))
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalArgumentException("缺少有效主机地址"))
        val port = if (uri.port > 0) uri.port else 9836
        val params = uri.rawQuery.orEmpty()
            .split('&')
            .filter { it.isNotEmpty() }
            .associate { pair ->
                val k = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                k to v
            }
        val pathFromUri = uri.path?.takeIf { it.isNotBlank() } ?: "/"
        val rootPath = params["root"]?.takeIf { it.isNotBlank() } ?: pathFromUri
        val name = params["name"]?.takeIf { it.isNotBlank() } ?: host
        val key = params["key"] ?: ""
        return Result.success(
            LanPairingInput(
                name = name,
                baseUrl = "http://$host:$port",
                rootPath = rootPath,
                key = key,
                host = host,
                port = port
            )
        )
    }

    @Test
    fun clampImagePanUsesFittedBitmapBoundsForMismatchedAspectRatios() {
        val vw = 1000f
        val vh = 2000f

        // 1. Landscape 4:1 bitmap (4000x1000) in 1000x2000 portrait viewport
        // Fitted size at 1x is 1000x250. Even at 5x, fitted height is 1250 <= 2000 -> maxY = 0!
        assertEquals(Offset.Zero, clampImagePan(4000, 1000, vw, vh, 1f, Offset(120f, -80f)))
        assertEquals(
            Offset(500f, 0f),
            clampImagePan(4000, 1000, vw, vh, 2f, Offset(900f, 900f))
        )
        assertEquals(
            Offset(2000f, 0f),
            clampImagePan(4000, 1000, vw, vh, 5f, Offset(5000f, -4000f))
        )

        // 2. Portrait 1:4 bitmap (1000x4000) in 1000x2000 viewport
        // Fitted size at 1x is 500x2000.
        // At 2x: 1000x4000 -> maxX = 0, maxY = 1000
        assertEquals(
            Offset(0f, -1000f),
            clampImagePan(1000, 4000, vw, vh, 2f, Offset(400f, -1500f))
        )
        // At 3x: 1500x6000 -> maxX = 250, maxY = 2000
        assertEquals(
            Offset(-250f, 2000f),
            clampImagePan(1000, 4000, vw, vh, 3f, Offset(-600f, 3000f))
        )

        // 3. Square bitmap (1000x1000) in 1000x2000 portrait viewport
        // Fitted size at 1x is 1000x1000.
        // At 2x: 2000x2000 -> maxX = 500, maxY = 0
        assertEquals(
            Offset(500f, 0f),
            clampImagePan(1000, 1000, vw, vh, 2f, Offset(800f, 800f))
        )
        // At 3x: 3000x3000 -> maxX = 1000, maxY = 500
        assertEquals(
            Offset(-1000f, 500f),
            clampImagePan(1000, 1000, vw, vh, 3f, Offset(-1500f, 1500f))
        )

        // 4. Viewport-matched bitmap (1000x2000) at 2x -> maxX = 500, maxY = 1000
        assertEquals(
            Offset(250f, -400f),
            clampImagePan(1000, 2000, vw, vh, 2f, Offset(250f, -400f))
        )
        assertEquals(
            Offset(2000f, 4000f),
            clampImagePan(1000, 2000, vw, vh, 10f, Offset(9999f, 9999f))
        )

        // 5. Invalid dimensions / non-finite values return Zero safely
        assertEquals(Offset.Zero, clampImagePan(0, 1000, vw, vh, 2f, Offset(100f, 100f)))
        assertEquals(Offset.Zero, clampImagePan(1000, 1000, 0f, vh, 2f, Offset(100f, 100f)))
        assertEquals(Offset.Zero, clampImagePan(1000, 1000, vw, vh, 2f, Offset(Float.NaN, 10f)))
        assertEquals(Offset.Zero, clampImagePan(1000, 1000, vw, vh, Float.POSITIVE_INFINITY, Offset(10f, 10f)))
    }

    @Test
    fun slowPinchAccumulatesAcrossSmallDeltasAndOnlySnapsOnFinalize() {
        var scale = REMOTE_IMAGE_MIN_SCALE
        repeat(30) {
            scale = accumulatePinchScale(scale, 1.007f)
        }
        assertTrue("Expected slow pinch to exceed 1.2x, got $scale", scale > 1.2f)
        assertEquals(scale, finalizePinchScale(scale), 0.0001f)

        // Near-unity scale snaps to 1x on gesture end
        assertEquals(REMOTE_IMAGE_MIN_SCALE, finalizePinchScale(1.015f), 0.0001f)
        assertEquals(REMOTE_IMAGE_MIN_SCALE, finalizePinchScale(Float.NaN), 0.0001f)
        assertEquals(REMOTE_IMAGE_MAX_SCALE, accumulatePinchScale(4.9f, 1.5f), 0.0001f)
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
    fun isAuthErrorMessageDistinguishes401And429AndMissingCredentialFromNetworkErrors() {
        // 401 and credential errors -> auth=true, rateLimit=false
        assertTrue(isAuthErrorMessage("WebDAV HTTP 401"))
        assertTrue(isAuthErrorMessage("HTTP 401 Unauthorized"))
        assertTrue(isAuthErrorMessage("密钥或账号密码错误 (HTTP 401)"))
        assertTrue(isAuthErrorMessage("请重新输入 WebDAV 密码"))
        assertTrue(isAuthErrorMessage("访问密钥错误"))
        assertTrue(isAuthErrorMessage("密钥已失效，请重新输入"))
        assertTrue(isAuthErrorMessage("无法读取已保存的凭据"))
        assertTrue(isAuthErrorMessage("认证失败"))
        assertFalse(isRateLimitErrorMessage("WebDAV HTTP 401"))
        assertFalse(isRateLimitErrorMessage("密钥或账号密码错误 (HTTP 401)"))

        // 429 rate-limit lockout -> rateLimit=true, auth=false (distinguished from invalid key)
        assertTrue(isRateLimitErrorMessage("WebDAV HTTP 429"))
        assertTrue(isRateLimitErrorMessage("429 Too Many Requests"))
        assertTrue(isRateLimitErrorMessage("尝试次数过多，请稍后重试 (HTTP 429)"))
        assertTrue(isRateLimitErrorMessage("尝试过于频繁，已暂时锁定 30 秒"))
        assertFalse(isAuthErrorMessage("WebDAV HTTP 429"))
        assertFalse(isAuthErrorMessage("429 Too Many Requests"))
        assertFalse(isAuthErrorMessage("尝试过于频繁，已暂时锁定 30 秒"))

        // Network & other HTTP errors -> both false
        assertFalse(isAuthErrorMessage("目录连接失败"))
        assertFalse(isAuthErrorMessage("WebDAV HTTP 404"))
        assertFalse(isAuthErrorMessage("WebDAV HTTP 500"))
        assertFalse(isAuthErrorMessage(null))
        assertFalse(isAuthErrorMessage("   "))
        assertFalse(isRateLimitErrorMessage("目录连接失败"))
        assertFalse(isRateLimitErrorMessage("WebDAV HTTP 404"))
        assertFalse(isRateLimitErrorMessage("WebDAV HTTP 500"))
        assertFalse(isRateLimitErrorMessage(null))
        assertFalse(isRateLimitErrorMessage("   "))
    }

    @Test
    fun lanPairFormTransitionsClearStaleKeyAndPreserveRootAndKeyWhitespace() {
        // 1. Paste keyed code for PC A with ?root=%2FMusic and whitespace-padded key
        val keyedCodeA = "anmusic-lan://192.168.1.10:9836?name=PC-A&key=%20SECRET-A%20&root=%2FMusic"
        val afterA = onLanPairingCodeChanged(LanPairFormState(), keyedCodeA, ::testLanParser)
        assertNull(afterA.parseError)
        assertEquals("http://192.168.1.10:9836", afterA.address)
        assertEquals("PC-A", afterA.pcName)
        assertEquals("/Music", afterA.rootPath)
        assertEquals(" SECRET-A ", afterA.accessKey)
        assertTrue(afterA.canSubmit)

        val submitA = resolveLanPairSubmission(afterA, ::testLanParser).getOrThrow()
        assertEquals("PC-A", submitA.name)
        assertEquals("http://192.168.1.10:9836", submitA.baseUrl)
        assertEquals("/Music", submitA.rootPath)
        assertEquals(" SECRET-A ", submitA.accessKey)

        // 2. Keyed -> keyless code for PC B MUST clear PC A's key and disable submission
        val keylessCodeB = "anmusic-lan://192.168.1.20:9836?name=PC-B"
        val afterB = onLanPairingCodeChanged(afterA, keylessCodeB, ::testLanParser)
        assertNull(afterB.parseError)
        assertEquals("http://192.168.1.20:9836", afterB.address)
        assertEquals("PC-B", afterB.pcName)
        assertEquals("/", afterB.rootPath)
        assertEquals("", afterB.accessKey)
        assertFalse(afterB.canSubmit)
        assertTrue(resolveLanPairSubmission(afterB, ::testLanParser).isFailure)

        // 3. Keyed -> invalid code MUST clear key/derived fields, show error, and disable submission
        val afterInvalid = onLanPairingCodeChanged(afterA, "bad:// invalid code", ::testLanParser)
        assertNotNull(afterInvalid.parseError)
        assertNull(afterInvalid.parsedFromCode)
        assertEquals("", afterInvalid.address)
        assertEquals("", afterInvalid.accessKey)
        assertFalse(afterInvalid.canSubmit)
        assertTrue(resolveLanPairSubmission(afterInvalid, ::testLanParser).isFailure)

        // 4. Keyed -> blank code MUST clear derived fields and key
        val afterBlank = onLanPairingCodeChanged(afterA, "", ::testLanParser)
        assertNull(afterBlank.parseError)
        assertEquals("", afterBlank.address)
        assertEquals("", afterBlank.accessKey)
        assertFalse(afterBlank.canSubmit)

        // 5. Keyed -> manual host/port change MUST clear stale key and reset rootPath
        val afterManualHost = onLanManualAddressChanged(afterA, "http://192.168.1.99:9836/Music", ::testLanParser)
        assertNull(afterManualHost.parsedFromCode)
        assertEquals("", afterManualHost.accessKey)
        assertEquals("", afterManualHost.pcName)
        assertEquals("/", afterManualHost.rootPath)
        assertFalse(afterManualHost.canSubmit)

        // 6. Manual entry with /Music path + whitespace key preserves both /Music and exact key
        val manualWithKey = afterManualHost.copy(accessKey = "  key-B  ")
        assertTrue(manualWithKey.canSubmit)
        val submitManual = resolveLanPairSubmission(manualWithKey, ::testLanParser).getOrThrow()
        assertEquals("http://192.168.1.99:9836", submitManual.baseUrl)
        assertEquals("/Music", submitManual.rootPath)
        assertEquals("  key-B  ", submitManual.accessKey)
        assertEquals("192.168.1.99", submitManual.name)

        // 7. Invalid manual address returns parser failure
        val invalidManual = LanPairFormState(address = "not a valid host://", accessKey = "k")
        assertTrue(resolveLanPairSubmission(invalidManual, ::testLanParser).isFailure)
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
