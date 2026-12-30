package com.anmusic.player.security

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure JVM-testable 4-digit PIN and security question hashing utilities.
 */
object SecurityUtils {

    private const val HEX = "0123456789abcdef"
    internal const val PBKDF2_V1_PREFIX = "pbkdf2-sha256-v1:"
    internal const val PBKDF2_V2_PREFIX = "pbkdf2-sha256-v2:"
    internal const val CURRENT_HASH_PREFIX = PBKDF2_V2_PREFIX
    private const val PBKDF2_V1_ITERATIONS = 600_000
    private const val PBKDF2_V2_ITERATIONS = 20_000

    /** Upgrade only legacy plain SHA-256 records; never downgrade higher-iteration PBKDF2 V1 hashes. */
    internal fun needsUpgrade(hash: String): Boolean =
        !hash.startsWith(PBKDF2_V2_PREFIX) && !hash.startsWith(PBKDF2_V1_PREFIX)

    fun isValidFourDigitPin(pin: String): Boolean {
        return pin.length == 4 && pin.all { it in '0'..'9' }
    }

    fun generateSaltHex(byteCount: Int = 16): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return bytesToHex(bytes)
    }

    fun hashSecret(secret: String, saltHex: String): String =
        pbkdf2Hash(secret, saltHex, PBKDF2_V2_ITERATIONS, PBKDF2_V2_PREFIX)

    private fun pbkdf2Hash(secret: String, saltHex: String, iterations: Int, prefix: String): String {
        val spec = javax.crypto.spec.PBEKeySpec(
            secret.trim().lowercase().toCharArray(),
            saltHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            iterations,
            256
        )
        return try {
            prefix + bytesToHex(
                javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).encoded
            )
        } finally {
            spec.clearPassword()
        }
    }

    private fun legacyHash(secret: String, saltHex: String): String {
        val normalized = secret.trim().lowercase()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(saltHex.toByteArray(Charsets.UTF_8))
        digest.update(":".toByteArray(Charsets.UTF_8))
        digest.update(normalized.toByteArray(Charsets.UTF_8))
        return bytesToHex(digest.digest())
    }

    fun verifySecret(input: String, saltHex: String, expectedHash: String): Boolean {
        if (saltHex.isBlank() || expectedHash.isBlank()) return false
        val actual = when {
            expectedHash.startsWith(PBKDF2_V2_PREFIX) ->
                pbkdf2Hash(input, saltHex, PBKDF2_V2_ITERATIONS, PBKDF2_V2_PREFIX)
            expectedHash.startsWith(PBKDF2_V1_PREFIX) ->
                pbkdf2Hash(input, saltHex, PBKDF2_V1_ITERATIONS, PBKDF2_V1_PREFIX)
            else -> legacyHash(input, saltHex)
        }
        return constantTimeEquals(actual, expectedHash)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(chars)
    }
}
