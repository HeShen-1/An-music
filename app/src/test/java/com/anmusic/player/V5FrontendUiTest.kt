package com.anmusic.player

import androidx.compose.material3.SnackbarDuration
import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LanPairingInput
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.TrackState
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.ui.SHORT_SNACKBAR_TIMEOUT_MS
import com.anmusic.player.ui.UNDO_SNACKBAR_TIMEOUT_MS
import com.anmusic.player.ui.snackbarTimeoutMs
import com.anmusic.player.ui.components.MAX_OVERLAY_TRACKS
import com.anmusic.player.ui.components.isAuthErrorMessage
import com.anmusic.player.ui.components.isRateLimitErrorMessage
import com.anmusic.player.ui.components.planOverlayBatch
import com.anmusic.player.ui.screens.LanPairFormState
import com.anmusic.player.ui.screens.LanScanState
import com.anmusic.player.ui.screens.WebDavFormDraft
import com.anmusic.player.ui.screens.lanEndpointChange
import com.anmusic.player.ui.screens.lanEndpointConflict
import com.anmusic.player.ui.screens.onWebDavBaseUrlChanged
import com.anmusic.player.ui.screens.buildTrackRoleBadges
import com.anmusic.player.ui.screens.findMatchingLanSource
import com.anmusic.player.ui.screens.formatExcludedFolderLabel
import com.anmusic.player.ui.screens.isLanSourceOnline
import com.anmusic.player.ui.screens.normalizeSystemBrightness
import com.anmusic.player.ui.screens.onLanManualAddressChanged
import com.anmusic.player.ui.screens.onLanPairingCodeChanged
import com.anmusic.player.ui.screens.resolveLanPairSubmission
import com.anmusic.player.ui.screens.shouldAutoStartLanDiscovery
import com.anmusic.player.ui.shouldConsumeFeedbackOnCancel
import com.anmusic.player.ui.shouldPreemptFeedback
import com.anmusic.player.ui.snackbarDurationFor
import com.anmusic.player.viewmodel.UserFeedbackEvent
import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V5FrontendUiTest {

    private fun testV5LanParser(raw: String): Result<LanPairingInput> {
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
        val deviceId = params["id"]?.takeIf { it.isNotBlank() }
        return Result.success(
            LanPairingInput(
                name = name,
                baseUrl = "http://$host:$port",
                rootPath = rootPath,
                key = key,
                host = host,
                port = port,
                deviceId = deviceId
            )
        )
    }

    private fun sampleAudio(id: String, uri: String = "content://audio/$id") = LocalMediaItem(
        id = id,
        uri = uri,
        title = "Track $id",
        kind = MediaKind.AUDIO
    )

    @Test
    fun shouldAutoStartLanDiscoveryOnlyWhenNoSavedPcsOrUserRequestedScan() {
        assertTrue(shouldAutoStartLanDiscovery(hasSavedLanPcs = false, userRequestedScan = false))
        assertTrue(shouldAutoStartLanDiscovery(hasSavedLanPcs = false, userRequestedScan = true))
        assertFalse(shouldAutoStartLanDiscovery(hasSavedLanPcs = true, userRequestedScan = false))
        assertTrue(shouldAutoStartLanDiscovery(hasSavedLanPcs = true, userRequestedScan = true))
    }

    @Test
    fun stoppingManualScanRequiresAnotherTapWhenSavedPcsExist() {
        val scan = LanScanState()
        scan.userRequestedScan = true
        scan.started = true
        scan.stop()
        assertFalse(scan.started)
        assertFalse(shouldAutoStartLanDiscovery(true, scan.userRequestedScan))
        assertTrue(shouldAutoStartLanDiscovery(false, scan.userRequestedScan))
    }

    @Test
    fun lanMatchingPrefersDeviceIdEvenWhenIpOrPortChanged() {
        val deviceA = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val deviceB = "0f9e8d7c6b5a4938271605f4e3d2c1b0"

        val savedPcA = WebDavSource(
            id = "lan-a",
            name = "Home-PC",
            baseUrl = "http://192.168.1.10:9836",
            allowInsecureHttp = true,
            isLanPc = true,
            deviceId = deviceA
        )
        val legacySavedPc = WebDavSource(
            id = "lan-legacy",
            name = "Legacy-PC",
            baseUrl = "http://192.168.1.50:9836",
            allowInsecureHttp = true,
            isLanPc = true,
            deviceId = null
        )
        val cloudDrive = WebDavSource(
            id = "cloud-1",
            name = "Cloud",
            baseUrl = "http://192.168.1.22:9836",
            isLanPc = false,
            deviceId = deviceA
        )
        val sources = listOf(cloudDrive, savedPcA, legacySavedPc)

        // Same deviceId with changed DHCP IP and port still matches savedPcA
        val movedPeerA = LanDiscoveredPeer(
            name = "Home-PC",
            host = "192.168.1.88",
            port = 9999,
            deviceId = deviceA.uppercase()
        )
        val match = requireNotNull(findMatchingLanSource(movedPeerA, sources))
        assertEquals("lan-a", match.id)
        val change = requireNotNull(lanEndpointChange(match, movedPeerA))
        assertEquals("http://192.168.1.10:9836", change.source.baseUrl)
        assertEquals("http://192.168.1.88:9999", change.peer.baseUrl)
        assertEquals(savedPcA, sources[1])
        val sameAddress = movedPeerA.copy(host = "192.168.1.10", port = 9836)
        assertEquals(savedPcA, findMatchingLanSource(sameAddress, sources))
        assertNull(lanEndpointChange(match, sameAddress))
        assertTrue(isLanSourceOnline(savedPcA, listOf(movedPeerA)))
        assertFalse(isLanSourceOnline(cloudDrive, listOf(movedPeerA)))

        // Different deviceId that inherited savedPcA's old IP MUST NOT match savedPcA
        val differentPcOnOldIp = LanDiscoveredPeer(
            name = "Guest-PC",
            host = "192.168.1.10",
            port = 9836,
            deviceId = deviceB
        )
        assertNull(findMatchingLanSource(differentPcOnOldIp, sources))
        assertNull(lanEndpointChange(savedPcA, differentPcOnOldIp))
        assertFalse(isLanSourceOnline(savedPcA, listOf(differentPcOnOldIp)))
        assertEquals(differentPcOnOldIp, lanEndpointConflict(savedPcA, listOf(differentPcOnOldIp)))
        assertNull(lanEndpointConflict(savedPcA, listOf(sameAddress, differentPcOnOldIp)))
        assertNull(lanEndpointConflict(legacySavedPc, listOf(differentPcOnOldIp)))

        val blocked = savedPcA.copy(endpointSuperseded = true)
        val anonymous = sameAddress.copy(deviceId = null)
        assertFalse(isLanSourceOnline(blocked, listOf(anonymous, differentPcOnOldIp)))
        assertNull(findMatchingLanSource(anonymous, listOf(blocked)))
        assertTrue(isLanSourceOnline(blocked, listOf(movedPeerA)))
        assertEquals(blocked, findMatchingLanSource(movedPeerA, listOf(blocked)))

        // Legacy peer without deviceId falls back to normalized baseUrl
        val legacyPeer = LanDiscoveredPeer(
            name = "Legacy-PC",
            host = "192.168.1.50",
            port = 9836,
            deviceId = null
        )
        assertEquals("lan-legacy", findMatchingLanSource(legacyPeer, sources)?.id)
        assertTrue(isLanSourceOnline(legacySavedPc, listOf(legacyPeer)))

        // Saved legacy source without deviceId still matches a v5 peer on the same baseUrl
        val upgradedLegacyPeer = LanDiscoveredPeer(
            name = "Legacy-PC",
            host = "192.168.1.50",
            port = 9836,
            deviceId = deviceB
        )
        assertEquals("lan-legacy", findMatchingLanSource(upgradedLegacyPeer, sources)?.id)
        assertTrue(isLanSourceOnline(legacySavedPc, listOf(upgradedLegacyPeer)))
    }

    @Test
    fun lanPairFormPreservesAndClearsDeviceIdAcrossTransitions() {
        val deviceIdA = "11112222333344445555666677778888"
        val codeWithId = "anmusic-lan://192.168.1.10:9836?name=Studio&key=secretA&root=%2F&id=$deviceIdA"

        val parsed = onLanPairingCodeChanged(LanPairFormState(), codeWithId, ::testV5LanParser)
        assertEquals(deviceIdA, parsed.deviceId)
        assertEquals("", parsed.pairingCode) // Plaintext link with key must be cleared immediately
        assertEquals("", parsed.parsedFromCode?.key)
        assertTrue(parsed.canSubmit)

        // Malformed pairing code containing key= must also scrub raw text
        val badWithKey = onLanPairingCodeChanged(LanPairFormState(), "bad://x?key=secretZ", ::testV5LanParser)
        assertEquals("", badWithKey.pairingCode)
        assertNotNull(badWithKey.parseError)

        val renamed = parsed.copy(pcName = "My Studio PC")
        val submission = resolveLanPairSubmission(renamed, ::testV5LanParser).getOrThrow()
        assertEquals("My Studio PC", submission.name)
        assertEquals("http://192.168.1.10:9836", submission.baseUrl)
        assertEquals("secretA", submission.accessKey)
        assertEquals(deviceIdA, submission.deviceId)

        // Switching to a legacy code without id clears previous deviceId
        val legacyCode = "anmusic-lan://192.168.1.20:9836?name=OldPC&key=secretB"
        val afterLegacy = onLanPairingCodeChanged(parsed, legacyCode, ::testV5LanParser)
        assertNull(afterLegacy.deviceId)
        assertNull(resolveLanPairSubmission(afterLegacy, ::testV5LanParser).getOrThrow().deviceId)

        // Switching to a manual address clears stale deviceId
        val afterManual = onLanManualAddressChanged(parsed, "192.168.1.99:9836", ::testV5LanParser)
            .copy(accessKey = "manualKey")
        assertNull(afterManual.deviceId)
        assertNull(resolveLanPairSubmission(afterManual, ::testV5LanParser).getOrThrow().deviceId)

        // Invalid or blank code clears derived deviceId
        assertNull(onLanPairingCodeChanged(parsed, "invalid:// bad", ::testV5LanParser).deviceId)
        assertNull(onLanPairingCodeChanged(parsed, "", ::testV5LanParser).deviceId)
    }

    @Test
    fun webDavBaseUrlOriginChangeClearsPasswordAndInsecureHttpOptIn() {
        val draftA = WebDavFormDraft(
            baseUrl = "http://server-a.local:8080/dav",
            username = "alice",
            password = "secretA",
            allowInsecureHttp = true,
            boundOrigin = "http://server-a.local:8080"
        )
        // Same origin, different path keeps password and opt-in
        val sameOrigin = onWebDavBaseUrlChanged(draftA, "http://server-a.local:8080/music")
        assertEquals("secretA", sameOrigin.password)
        assertTrue(sameOrigin.allowInsecureHttp)

        // Different server origin clears password and resets allowInsecureHttp
        val otherOrigin = onWebDavBaseUrlChanged(draftA, "http://server-b.local:8080/dav")
        assertEquals("", otherOrigin.password)
        assertFalse(otherOrigin.allowInsecureHttp)
        assertEquals("http://server-b.local:8080", otherOrigin.boundOrigin)
    }

    @Test
    fun normalizeSystemBrightnessHandles255AndHighRangeDevicesSafely() {
        // Standard 0..255 Android devices
        assertEquals(0.05f, normalizeSystemBrightness(0, 255), 0.001f)
        assertEquals(128f / 255f, normalizeSystemBrightness(128, 255), 0.001f)
        assertEquals(1.0f, normalizeSystemBrightness(255, 255), 0.001f)

        // High-range OEM devices (Xiaomi / Samsung / modern Android)
        assertEquals(1024f / 2047f, normalizeSystemBrightness(1024, 2047), 0.001f)
        assertEquals(2048f / 4095f, normalizeSystemBrightness(2048, 4095), 0.001f)
        assertEquals(0.5f, normalizeSystemBrightness(5000, 10000), 0.001f)
        assertEquals(1.0f, normalizeSystemBrightness(10000, 10000), 0.001f)
        assertEquals(1.0f, normalizeSystemBrightness(12000, 10000), 0.001f)
        assertEquals(0.05f, normalizeSystemBrightness(-5, 4095), 0.001f)

        // Unknown max (configuredMax <= 0): <=255 normalizes against 255, >255 defaults to 0.5f
        assertEquals(128f / 255f, normalizeSystemBrightness(128, 0), 0.001f)
        assertEquals(0.5f, normalizeSystemBrightness(2048, 0), 0.001f)
        assertEquals(0.5f, normalizeSystemBrightness(4095, -1), 0.001f)

        // Lying OEM reporting max=255 while returning high-range raw values defaults cleanly to 0.5f
        assertEquals(0.5f, normalizeSystemBrightness(2048, 255), 0.001f)
        assertEquals(0.5f, normalizeSystemBrightness(4095, 255), 0.001f)
    }

    @Test
    fun isRateLimitAndIsAuthErrorMessagesDistinguish429From401AndNetworkErrors() {
        // HTTP 401 / auth & key errors -> auth=true, rateLimit=false
        val authErrors = listOf(
            "WebDAV HTTP 401",
            "HTTP 401 Unauthorized",
            "密钥或账号密码错误 (HTTP 401)",
            "密钥已变更，请更新",
            "访问密钥无效",
            "请重新输入 WebDAV 密码",
            "认证失败"
        )
        authErrors.forEach { msg ->
            assertTrue("Expected auth error for: $msg", isAuthErrorMessage(msg))
            assertFalse("Expected non-rate-limit for: $msg", isRateLimitErrorMessage(msg))
        }

        // HTTP 429 / cooldown rate-limit errors -> rateLimit=true, auth=false
        val rateLimitErrors = listOf(
            "WebDAV HTTP 429",
            "HTTP 429 Too Many Requests",
            "尝试次数过多，请稍后重试 (HTTP 429)",
            "尝试过于频繁，已暂时锁定 30 秒",
            "尝试次数过多",
            "请稍后重试"
        )
        rateLimitErrors.forEach { msg ->
            assertTrue("Expected rate-limit error for: $msg", isRateLimitErrorMessage(msg))
            assertFalse("Expected non-auth error for rate-limit: $msg", isAuthErrorMessage(msg))
        }

        // Generic network & other HTTP errors -> both false
        val genericErrors = listOf(
            "WebDAV HTTP 404",
            "WebDAV HTTP 500",
            "网络连接超时",
            null,
            "   "
        )
        genericErrors.forEach { msg ->
            assertFalse("Expected non-auth error for: $msg", isAuthErrorMessage(msg))
            assertFalse("Expected non-rate-limit error for: $msg", isRateLimitErrorMessage(msg))
        }
    }

    @Test
    fun formatExcludedFolderLabelResolvesKnownNamesMediaStoreSafAndRelativePaths() {
        val safTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FRain"
        val mediaStorePath = "mediastore://external_primary/Music/ASMR"
        val folderMap = mapOf(
            mediaStorePath to "助眠 ASMR",
            safTreeUri to "雨声合集",
            "mediastore://external_primary/Music/BlankName" to "   "
        )

        // 1. Known folder map hit takes priority
        assertEquals("助眠 ASMR", formatExcludedFolderLabel(mediaStorePath, folderMap))
        assertEquals("雨声合集", formatExcludedFolderLabel(safTreeUri, folderMap))

        // Blank map values fall back to path formatting
        assertEquals(
            "Music/BlankName",
            formatExcludedFolderLabel("mediastore://external_primary/Music/BlankName", folderMap)
        )

        // 2. MediaStore internal URI strips scheme + volume prefix cleanly
        assertEquals("Music/ASMR", formatExcludedFolderLabel(mediaStorePath))
        assertEquals("Music/ASMR", formatExcludedFolderLabel("$mediaStorePath/"))
        assertEquals("ASMR", formatExcludedFolderLabel("mediastore://external_primary/ASMR"))
        assertEquals("external_primary", formatExcludedFolderLabel("mediastore://external_primary/"))

        // 3. SAF content:// URI decodes percent-encoded segments and extracts readable folder name
        assertEquals("Rain", formatExcludedFolderLabel(safTreeUri))
        assertEquals(
            "雨声",
            formatExcludedFolderLabel(
                "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2F%E9%9B%A8%E5%A3%B0"
            )
        )
        assertEquals(
            "Rock+Jazz",
            formatExcludedFolderLabel(
                "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FRock%2BJazz"
            )
        )
        assertEquals(
            "Rain%2",
            formatExcludedFolderLabel(
                "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FRain%2"
            )
        )
        assertEquals(
            "primary",
            formatExcludedFolderLabel("content://com.android.externalstorage.documents/tree/primary%3A")
        )

        // 4. Plain relative paths remain readable
        assertEquals("Music/Sleep", formatExcludedFolderLabel("Music/Sleep"))
        assertEquals("Ambient", formatExcludedFolderLabel("Ambient"))
        assertEquals("Music/Sleep", formatExcludedFolderLabel("/Music/Sleep/"))
    }

    @Test
    fun batchOverlayPlanningAllowsDuplicateUrisUpToRemainingSlots() {
        val rain = sampleAudio("rain", "content://audio/rain")
        val fire = sampleAudio("fire", "content://audio/fire")
        val wind = sampleAudio("wind", "content://audio/wind")

        // Even if rain and fire are already in overlay tracks (e.g., 6 active overlays already),
        // batch selection keeps 1 entry per selected item and respects remaining slots (8 - 6 = 2).
        val decision = planOverlayBatch(
            items = listOf(rain, fire, wind),
            existingOverlayCount = 6,
            maxOverlays = MAX_OVERLAY_TRACKS
        )
        assertEquals(2, decision.remainingSlots)
        assertEquals(listOf(rain, fire), decision.accepted)
        assertEquals(1, decision.truncatedCount)
        assertTrue(decision.requiresWarning)
        assertFalse(decision.isFull)

        // When enough slots remain, all selected items (including duplicates of active overlays) pass without warning
        val fits = planOverlayBatch(
            items = listOf(rain, rain, fire),
            existingOverlayCount = 5,
            maxOverlays = MAX_OVERLAY_TRACKS
        )
        assertEquals(3, fits.remainingSlots)
        assertEquals(listOf(rain, rain, fire), fits.accepted)
        assertEquals(0, fits.truncatedCount)
        assertFalse(fits.requiresWarning)
    }

    @Test
    fun mixerTrackRoleBadgesDistinguishPrimaryOverlaysAndDuplicates() {
        val rain = sampleAudio("rain", "content://audio/rain")
        val song = sampleAudio("song", "content://audio/song")

        val uniqueTracks = listOf(
            TrackState(trackId = "primary", isPrimary = true, label = "主轨", media = song),
            TrackState(trackId = "ov-1", isPrimary = false, label = "叠音 1", media = rain)
        )
        val uniqueBadges = buildTrackRoleBadges(uniqueTracks)
        assertEquals("主轨", uniqueBadges["primary"])
        assertEquals("叠音 1", uniqueBadges["ov-1"])

        val duplicatedTracks = listOf(
            TrackState(trackId = "primary", isPrimary = true, label = "主轨", media = rain),
            TrackState(trackId = "ov-1", isPrimary = false, label = "叠音 1", media = rain),
            TrackState(trackId = "ov-2", isPrimary = false, label = "叠音 2", media = song),
            TrackState(trackId = "ov-3", isPrimary = false, label = "叠音 3", media = rain)
        )
        val dupBadges = buildTrackRoleBadges(duplicatedTracks)
        assertEquals("主轨 · #1", dupBadges["primary"])
        assertEquals("叠音 1 · #2", dupBadges["ov-1"])
        assertEquals("叠音 2", dupBadges["ov-2"])
        assertEquals("叠音 3 · #3", dupBadges["ov-3"])
    }

    @Test
    fun snackbarHelpersUseBoundedDurationPreemptOnNewerEventsAndConsumeNonUndoOnCancel() {
        val normal = UserFeedbackEvent(message = "已叠加 1 条音轨")
        val newer = UserFeedbackEvent(message = "已叠加 2 条音轨")
        val undo = UserFeedbackEvent(message = "已删除歌单", undoLabel = "撤销", onUndo = {})

        assertEquals(SnackbarDuration.Short, snackbarDurationFor(normal))
        assertEquals(SnackbarDuration.Long, snackbarDurationFor(undo))
        assertNotEquals(SnackbarDuration.Indefinite, snackbarDurationFor(undo))
        assertEquals(SHORT_SNACKBAR_TIMEOUT_MS, snackbarTimeoutMs(normal))
        assertEquals(UNDO_SNACKBAR_TIMEOUT_MS, snackbarTimeoutMs(undo))
        assertEquals(
            8_000L,
            snackbarTimeoutMs(undo) { base, icons, text, controls ->
                assertEquals(UNDO_SNACKBAR_TIMEOUT_MS, base)
                assertTrue(icons && text && controls)
                8_000L
            }
        )
        assertEquals(
            4_500L,
            snackbarTimeoutMs(normal) { base, icons, text, controls ->
                assertEquals(SHORT_SNACKBAR_TIMEOUT_MS, base)
                assertFalse(icons)
                assertTrue(text)
                assertFalse(controls)
                4_500L
            }
        )
        assertTrue(SHORT_SNACKBAR_TIMEOUT_MS in 1_000L..2_000L)
        assertTrue(UNDO_SNACKBAR_TIMEOUT_MS in 3_000L..10_000L)
        assertTrue(SHORT_SNACKBAR_TIMEOUT_MS < UNDO_SNACKBAR_TIMEOUT_MS)

        // Single event does not preempt itself
        assertFalse(shouldPreemptFeedback(normal, listOf(normal)))
        assertFalse(shouldPreemptFeedback(undo, listOf(undo)))

        // Newer event arriving immediately triggers preemption
        assertTrue(shouldPreemptFeedback(normal, listOf(normal, newer)))
        assertTrue(shouldPreemptFeedback(undo, listOf(undo, normal)))
        assertTrue(shouldPreemptFeedback(normal, emptyList()))
        assertTrue(shouldPreemptFeedback(normal, listOf(newer)))

        // Cancellation consumes already-shown non-undo events so they don't replay, while preserving undo
        assertTrue(shouldConsumeFeedbackOnCancel(normal))
        assertFalse(shouldConsumeFeedbackOnCancel(undo))
    }

    @Test
    fun lanPairManualTypingKeepsKeylessInputAndStraySpaceDoesNotWipeScrubbedFields() {
        // Typing character-by-character without a key must not wipe the input box
        val step1 = onLanPairingCodeChanged(LanPairFormState(), "a", ::testV5LanParser)
        assertEquals("a", step1.pairingCode)
        assertEquals("http://a:9836", step1.address)

        val step2 = onLanPairingCodeChanged(step1, "192.168.1.10:9836", ::testV5LanParser)
        assertEquals("192.168.1.10:9836", step2.pairingCode)
        assertEquals("http://192.168.1.10:9836", step2.address)

        // Once a keyed link is pasted/completed, pairingCode is scrubbed
        val keyed = onLanPairingCodeChanged(
            step2,
            "anmusic-lan://192.168.1.10:9836?name=Studio&key=secret123&id=dev-1",
            ::testV5LanParser
        )
        assertEquals("", keyed.pairingCode)
        assertEquals("secret123", keyed.accessKey)
        assertEquals("dev-1", keyed.deviceId)

        // Accidental space typed into the already-scrubbed field must not clear parsed fields
        val afterSpace = onLanPairingCodeChanged(keyed, " ", ::testV5LanParser)
        assertEquals(keyed, afterSpace)
    }
}
