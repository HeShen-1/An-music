package com.anmusic.player.security

import com.anmusic.player.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

private const val MAX_BACKOFF_MS = 1_024_000L

sealed interface AuthResult {
    data object Committed : AuthResult
    data object Invalid : AuthResult
    data object Unavailable : AuthResult
    data class LockedUntil(val epochMs: Long) : AuthResult
    data class Recovery(val token: String) : AuthResult
}
data class LockStatus(val configured: Boolean, val question: String = "", val lockedUntilMs: Long = 0, val unavailable: Boolean = false)

class SecurityStore(private val file: File, private val clock: () -> Long = System::currentTimeMillis,
                    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val lock = Any()
    private val current = MutableStateFlow(LockStatus(true, unavailable = true))
    val status = current.asStateFlow()
    private var state: JSONObject? = null
    private var recovery: Pair<String, Long>? = null
    private var lockedUntilMonotonicMs: Long = 0L

    internal fun hasDurableState() = file.isFile

    internal fun initialize(legacy: AppSettings?, uncertain: Boolean) = synchronized(lock) {
        if (state != null) return@synchronized
        try {
            if (file.exists()) {
                val data = JSONObject(file.readText())
                require(data.getInt("version") == 1)
                require(data.getInt("failures") >= 0 && data.getLong("until") >= 0)
                if (!data.getBoolean("configured")) require(!data.has("pinHash") && !data.has("answerHash"))
                if (data.getBoolean("configured")) {
                    for (key in listOf("pinHash","pinSalt","answerHash","answerSalt","question")) require(data.getString(key).isNotBlank())
                }
                if (!clampLockout(data, clock())) publish(data)
            } else {
                if (uncertain) atomicWrite(file, """{"version":1,"unavailable":true}""".toByteArray())
                require(!uncertain)
                val data = JSONObject().put("version", 1).put("configured", legacy?.pinConfigured == true)
                    .put("failures", 0).put("until", 0)
                if (legacy?.pinConfigured == true) {
                    require(legacy.pinHash.isNotBlank() && legacy.securityAnswerHash.isNotBlank())
                    data.put("pinHash", legacy.pinHash).put("pinSalt", legacy.pinSalt)
                        .put("answerHash", legacy.securityAnswerHash).put("answerSalt", legacy.securityAnswerSalt)
                        .put("question", legacy.securityQuestion)
                }
                commit(data)
            }
        } catch (_: Exception) { current.value = LockStatus(true, unavailable = true) }
    }

    // Persist the corrected deadline once so repeated checks and restarts cannot
    // keep extending the lock by another full backoff after a clock rollback.
    private fun clampLockout(data: JSONObject, now: Long): Boolean {
        val until = data.getLong("until")
        val capped = minOf(until, now + MAX_BACKOFF_MS)
        if (lockedUntilMonotonicMs > 0L) {
            lockedUntilMonotonicMs = minOf(lockedUntilMonotonicMs, monotonic() + MAX_BACKOFF_MS)
        }
        if (capped == until) return false
        commit(data.put("until", capped))
        return true
    }

    private fun publish(data: JSONObject) {
        state = data
        current.value = LockStatus(data.getBoolean("configured"), data.optString("question"), data.getLong("until"))
    }

    private fun commit(data: JSONObject): AuthResult {
        atomicWrite(file, data.toString().toByteArray())
        publish(data)
        return AuthResult.Committed
    }

    private suspend fun run(action: (JSONObject) -> AuthResult): AuthResult = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val existing = state ?: return@synchronized AuthResult.Unavailable
            try { action(JSONObject(existing.toString())) } catch (_: Exception) { AuthResult.Unavailable }
        }
    }

    private fun setSecret(data: JSONObject, type: String, input: String) {
        val salt = SecurityUtils.generateSaltHex()
        data.put(type + "Salt", salt).put(type + "Hash", SecurityUtils.hashSecret(input, salt))
    }

    suspend fun enrollPin(pin: String, question: String, answer: String) = run { data ->
        if (data.getBoolean("configured") || !SecurityUtils.isValidFourDigitPin(pin) || question.isBlank() || answer.isBlank())
            return@run AuthResult.Invalid
        setSecret(data, "pin", pin)
        setSecret(data, "answer", answer)
        commit(data.put("configured", true).put("question", question.trim()))
    }

    private fun authenticate(
        data: JSONObject,
        type: String,
        input: String,
        success: (JSONObject, Boolean) -> AuthResult
    ): AuthResult {
        if (!data.getBoolean("configured")) return AuthResult.Invalid
        val now = clock()
        val nowMono = monotonic()
        clampLockout(data, now)
        val until = data.getLong("until")
        val monoRemaining = (lockedUntilMonotonicMs - nowMono).coerceAtLeast(0L)
        if (until > now || monoRemaining > 0L) {
            val effectiveUntil = maxOf(until, now + monoRemaining)
            return AuthResult.LockedUntil(effectiveUntil)
        }
        val hash = data.getString(type + "Hash")
        if (!SecurityUtils.verifySecret(input, data.getString(type + "Salt"), hash)) {
            recovery = null
            val failures = (data.getInt("failures") + 1).coerceAtMost(20)
            val backoffMs = if (failures < 3) 0L else minOf(1000L shl (failures - 3), MAX_BACKOFF_MS)
            val next = if (backoffMs == 0L) 0L else now + backoffMs
            lockedUntilMonotonicMs = if (backoffMs == 0L) 0L else nowMono + backoffMs
            commit(data.put("failures", failures).put("until", next))
            return if (next > 0) AuthResult.LockedUntil(next) else AuthResult.Invalid
        }
        lockedUntilMonotonicMs = 0L
        val needsUpgrade = SecurityUtils.needsUpgrade(hash)
        val dirty = needsUpgrade || data.getInt("failures") != 0 || until != 0L
        if (needsUpgrade) setSecret(data, type, input)
        return success(data.put("failures", 0).put("until", 0), dirty)
    }

    suspend fun verifyPin(pin: String) = run {
        authenticate(it, "pin", pin) { updated, dirty -> if (dirty) commit(updated) else AuthResult.Committed }
    }
    suspend fun changePin(oldPin: String, newPin: String) = run { data ->
        if (!SecurityUtils.isValidFourDigitPin(newPin)) return@run AuthResult.Invalid
        authenticate(data, "pin", oldPin) { updated, _ -> setSecret(updated, "pin", newPin); recovery = null; commit(updated) }
    }

    private fun issueRecovery(): AuthResult.Recovery {
        val token = UUID.randomUUID().toString()
        recovery = token to (monotonic() + 60_000)
        return AuthResult.Recovery(token)
    }

    suspend fun verifyRecoveryAnswer(answer: String) = run { data ->
        authenticate(data, "answer", answer) { updated, dirty ->
            if (dirty) commit(updated)
            issueRecovery()
        }
    }

    /** Invoke only from the Activity's successful system authentication callback. */
    internal suspend fun onSystemRecoveryAuthenticated() = run {
        if (it.getBoolean("configured")) issueRecovery() else AuthResult.Invalid
    }

    suspend fun resetPin(token: String, newPin: String) = run { data ->
        val grant = recovery ?: return@run AuthResult.Invalid
        if (token != grant.first || monotonic() >= grant.second || !SecurityUtils.isValidFourDigitPin(newPin)) return@run AuthResult.Invalid
        recovery = null
        lockedUntilMonotonicMs = 0L
        setSecret(data, "pin", newPin)
        commit(data.put("failures", 0).put("until", 0))
    }
}
