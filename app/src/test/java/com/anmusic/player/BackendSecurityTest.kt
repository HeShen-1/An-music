package com.anmusic.player

import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.security.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import javax.crypto.KeyGenerator

internal class TestCredentials : CredentialStore {
    val values = mutableMapOf<String, String>()
    override fun get(ref: String) = values[ref]
    override fun put(ref: String, password: String) { values[ref] = password }
    override fun delete(ref: String) { values.remove(ref) }
}

class BackendSecurityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun migrateBothGenerationsDeleteAndReopenWithoutSecrets() = runBlocking {
        val dir = temp.newFolder()
        val store = TestCredentials()
        val legacy = """{"settings":{"pinConfigured":false},"webDavSources":[{"id":"one","baseUrl":"https://example.test/dav","password":"legacy-secret"}]}"""
        for (suffix in listOf("", ".bak", ".corrupt-1")) File(dir, "anmusic_state_v1.json" + suffix).writeText(legacy)
        val repo = AppPersistenceRepository(dir, credentials = store)
        val src = repo.load().webDavSources.single()
        assertEquals("", src.password)
        assertEquals("legacy-secret", repo.sourceForAccess(src).password)
        assertTrue(dir.listFiles()!!.filter(File::isFile).none { "legacy-secret" in it.readText() || "\"password\"" in it.readText() })
        val reopened = AppPersistenceRepository(dir, credentials = store)
        assertEquals(src, reopened.load().webDavSources.single())
        reopened.update { it.copy(webDavSources = emptyList()) }
        assertTrue(store.values.keys.all { it.startsWith("recovery-") })
    }

    @Test fun encryptedFilesRoundTripAndDetectTampering() {
        val dir = temp.newFolder()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = EncryptedCredentialStore(dir) { key }
        store.put("one","synthetic-password")
        assertEquals("synthetic-password", EncryptedCredentialStore(dir) { key }.get("one"))
        val f = File(dir, "one")
        assertFalse(f.readText().contains("synthetic-password"))
        val bytes = f.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        f.writeBytes(bytes)
        assertThrows(java.security.GeneralSecurityException::class.java) { store.get("one") }
        store.delete("one")
        assertNull(store.get("one"))
    }

    @Test fun persistedBackoffLegacyUpgradeAndSingleUseRecovery() = runBlocking {
        var now = 10_000L
        val dir = temp.newFolder()
        val file = File(dir, "auth")
        fun legacy(input: String) = MessageDigest.getInstance("SHA-256").digest(("abcd:" + input).toByteArray())
            .joinToString("") { "%02x".format(it) }
        fun open() = SecurityStore(file, { now }, { now }).also {
            it.initialize(com.anmusic.player.model.AppSettings(pinConfigured = true, pinSalt = "abcd", pinHash = legacy("0429"),
                securityAnswerSalt = "abcd", securityAnswerHash = legacy("river"), securityQuestion = "Q?"), false)
        }
        val auth = open()
        assertEquals(AuthResult.Invalid, auth.verifyPin("0000"))
        assertEquals(AuthResult.Invalid, auth.verifyRecoveryAnswer("wrong"))
        assertEquals(AuthResult.LockedUntil(11_000), auth.verifyPin("0000"))
        val second = open()
        assertEquals(AuthResult.LockedUntil(11_000), second.verifyPin("0429"))
        now = 11_000
        assertEquals(AuthResult.Committed, second.verifyPin("0429"))
        assertTrue(JSONObject(file.readText()).getString("pinHash").startsWith("pbkdf2-sha256-v2:"))
        val unchangedBefore = file.readText()
        assertEquals(AuthResult.Committed, second.verifyPin("0429"))
        assertEquals(unchangedBefore, file.readText())
        val expired = second.verifyRecoveryAnswer(" RIVER ") as AuthResult.Recovery
        now += 60_001
        assertEquals(AuthResult.Invalid, second.resetPin(expired.token, "5678"))
        val token = (second.verifyRecoveryAnswer("river") as AuthResult.Recovery).token
        assertEquals(AuthResult.Committed, second.resetPin(token, "5678"))
        assertEquals(AuthResult.Invalid, second.resetPin(token, "0000"))
        assertEquals(AuthResult.Committed, second.changePin("5678", "9999"))
        assertEquals(AuthResult.Committed, open().verifyPin("9999"))
    }

    @Test fun incompleteOrUnreadableMediaCannotMaskBackupAndMissingSecurityStaysClosed() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.saveResumePosition("first",10)
        repo.saveResumePosition("second",20)
        val primary = File(dir,"anmusic_state_v1.json")
        val json = JSONObject(primary.readText()).apply { remove("mixPresets") }
        primary.writeText(json.toString())
        val recovered = AppPersistenceRepository(dir, credentials=TestCredentials())
        assertEquals(mapOf("first" to 10L),recovered.load().resumePositionsMs)
        assertTrue(primary.mkdir())
        File(dir,"private/lock-v1.json").delete()
        val unreadable = AppPersistenceRepository(dir)
        assertTrue(unreadable.load().settings.pinConfigured)
        assertTrue(unreadable.security.status.value.unavailable)
        assertEquals(AuthResult.Unavailable,unreadable.security.enrollPin("0429","q","a"))
    }

    @Test fun failedSourceUpdateDoesNotPublishOrLeaveAnEncryptedOrphan() = runBlocking {
        val dir = temp.newFolder()
        val credentials = TestCredentials()
        val repo = AppPersistenceRepository(dir, credentials=credentials)
        repo.load()
        File(dir,"anmusic_state_v1.tmp").mkdir()
        val source = WebDavSource(name="test",baseUrl="https://example.test",password="secret")
        val result = runCatching { repo.update { it.copy(webDavSources=listOf(source)) } }
        assertTrue(result.isFailure)
        assertTrue(repo.load().webDavSources.isEmpty())
        assertTrue(credentials.values.isEmpty())
    }

    @Test fun failedEnrollmentAndResetNeverPublishSuccess() = runBlocking {
        val dir = temp.newFolder()
        val file = File(dir, "auth")
        val auth = SecurityStore(file)
        auth.initialize(null,false)
        file.delete()
        file.mkdir()
        assertEquals(AuthResult.Unavailable, auth.enrollPin("1234", "Q", "A"))
        assertFalse(auth.status.value.configured)
        file.delete()
        assertEquals(AuthResult.Committed, auth.enrollPin("1234", "Q", "A"))
        val token = (auth.verifyRecoveryAnswer("a") as AuthResult.Recovery).token
        val before = file.readBytes()
        file.delete()
        file.mkdir()
        assertEquals(AuthResult.Unavailable, auth.resetPin(token,"0000"))
        file.delete()
        file.writeBytes(before)
        assertEquals(AuthResult.Committed, auth.verifyPin("1234"))
    }

    @Test fun corruptSecurityFailsClosedAndMediaRollbackCannotChangePin() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.load()
        repo.security.enrollPin("0123","Q?","A")
        repo.saveResumePosition("first",1000)
        repo.saveResumePosition("second",2000)
        File(dir,"anmusic_state_v1.json").writeText("{}")
        val reopened = AppPersistenceRepository(dir)
        assertEquals(1000L,reopened.load().resumePositionsMs["first"])
        assertEquals(AuthResult.Committed, reopened.security.verifyPin("0123"))
        File(dir,"private/lock-v1.json").writeText("{}")
        val damaged = AppPersistenceRepository(dir)
        assertTrue(damaged.load().settings.pinConfigured)
        assertEquals(AuthResult.Unavailable, damaged.security.enrollPin("1234","Q","A"))
        assertEquals(AuthResult.Unavailable, damaged.security.verifyPin("0123"))
    }

    @Test fun pbkdf2V1HashVerifiesAndAutoUpgradesToV2() = runBlocking {
        val dir = temp.newFolder()
        val file = File(dir, "auth")
        val salt = "00112233445566778899aabbccddeeff"
        val spec = javax.crypto.spec.PBEKeySpec(
            "2468".toCharArray(),
            salt.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            600_000,
            256
        )
        val v1Hash = "pbkdf2-sha256-v1:" + javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded.joinToString("") { "%02x".format(it) }
        val answerHash = com.anmusic.player.security.SecurityUtils.hashSecret("ans", salt)
        file.writeText(
            JSONObject()
                .put("version", 1)
                .put("configured", true)
                .put("failures", 0)
                .put("until", 0)
                .put("pinSalt", salt)
                .put("pinHash", v1Hash)
                .put("answerSalt", salt)
                .put("answerHash", answerHash)
                .put("question", "Q?")
                .toString()
        )
        val auth = SecurityStore(file)
        auth.initialize(null, false)
        assertEquals(AuthResult.Invalid, auth.verifyPin("0000"))
        assertTrue(JSONObject(file.readText()).getString("pinHash").startsWith("pbkdf2-sha256-v1:"))
        assertEquals(AuthResult.Committed, auth.verifyPin("2468"))
        // Higher-cost V1 (600,000 iterations) must be preserved rather than downgraded to V2 (20,000).
        assertTrue(JSONObject(file.readText()).getString("pinHash").startsWith("pbkdf2-sha256-v1:"))
        assertEquals(AuthResult.Committed, auth.verifyPin("2468"))
    }

    @Test fun forwardWallClockJumpCannotBypassInProcessMonotonicBackoff() = runBlocking {
        val file = File(temp.newFolder(), "auth")
        var wall = 1_000_000L
        var mono = 500_000L
        val store = SecurityStore(file, clock = { wall }, monotonic = { mono })
        store.initialize(null, false)
        assertEquals(AuthResult.Committed, store.enrollPin("0429", "q", "answer"))
        repeat(2) { assertEquals(AuthResult.Invalid, store.verifyPin("0000")) }
        assertTrue(store.verifyPin("0000") is AuthResult.LockedUntil)
        // Jump wall clock ahead by 1 hour while monotonic clock only advanced 100ms.
        wall += 3_600_000L
        mono += 100L
        assertTrue(store.verifyPin("0429") is AuthResult.LockedUntil)
        // Once monotonic deadline passes, valid PIN succeeds.
        mono += 1_000L
        assertEquals(AuthResult.Committed, store.verifyPin("0429"))
    }

    @Test fun backwardClockJumpClampsInMemoryAndDurablyWithoutSlidingDeadline() = runBlocking {
        val file = File(temp.newFolder(), "auth")
        var now = 3 * 86_400_000L
        fun open() = SecurityStore(file, clock = { now }).also { it.initialize(null, false) }
        val store = open()
        assertEquals(AuthResult.Committed, store.enrollPin("0429", "q", "answer"))
        repeat(2) { assertEquals(AuthResult.Invalid, store.verifyPin("0000")) }
        assertEquals(AuthResult.LockedUntil(now + 1000L), store.verifyPin("0000"))
        now -= 86_400_000L
        val firstCap = now + 1_024_000L
        assertEquals(AuthResult.LockedUntil(firstCap), store.verifyPin("0429"))
        assertEquals(firstCap, store.status.value.lockedUntilMs)
        assertEquals(firstCap, JSONObject(file.readText()).getLong("until"))
        now -= 86_400_000L
        val secondCap = now + 1_024_000L
        assertEquals(secondCap, open().status.value.lockedUntilMs)
        now += 60_000L
        val reopened = open()
        assertEquals(AuthResult.LockedUntil(secondCap), reopened.verifyRecoveryAnswer("answer"))
        now = secondCap
        assertEquals(AuthResult.Committed, reopened.verifyPin("0429"))
        assertEquals(0L, open().status.value.lockedUntilMs)
    }
}
