package com.anmusic.player.security

import com.anmusic.player.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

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
                publish(data)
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

    private fun authenticate(data: JSONObject, type: String, input: String, success: (JSONObject) -> AuthResult): AuthResult {
        if (!data.getBoolean("configured")) return AuthResult.Invalid
        val now = clock()
        val until = data.getLong("until")
        if (until > now) return AuthResult.LockedUntil(until)
        val hash = data.getString(type + "Hash")
        if (!SecurityUtils.verifySecret(input, data.getString(type + "Salt"), hash)) {
            recovery = null
            val failures = (data.getInt("failures") + 1).coerceAtMost(20)
            val next = if (failures < 3) 0 else now + (1000L shl (failures - 3).coerceAtMost(10))
            commit(data.put("failures", failures).put("until", next))
            return if (next > 0) AuthResult.LockedUntil(next) else AuthResult.Invalid
        }
        if (!hash.startsWith("pbkdf2-sha256-v1:")) setSecret(data, type, input)
        return success(data.put("failures", 0).put("until", 0))
    }

    suspend fun verifyPin(pin: String) = run { authenticate(it, "pin", pin, ::commit) }
    suspend fun changePin(oldPin: String, newPin: String) = run { data ->
        if (!SecurityUtils.isValidFourDigitPin(newPin)) return@run AuthResult.Invalid
        authenticate(data, "pin", oldPin) { setSecret(it, "pin", newPin); recovery = null; commit(it) }
    }

    private fun issueRecovery(): AuthResult.Recovery {
        val token = UUID.randomUUID().toString()
        recovery = token to (monotonic() + 60_000)
        return AuthResult.Recovery(token)
    }

    suspend fun verifyRecoveryAnswer(answer: String) = run { data ->
        authenticate(data, "answer", answer) { commit(it); issueRecovery() }
    }

    /** Invoke only from the Activity's successful system authentication callback. */
    internal suspend fun onSystemRecoveryAuthenticated() = run {
        if (it.getBoolean("configured")) issueRecovery() else AuthResult.Invalid
    }

    suspend fun resetPin(token: String, newPin: String) = run { data ->
        val grant = recovery ?: return@run AuthResult.Invalid
        if (token != grant.first || monotonic() >= grant.second || !SecurityUtils.isValidFourDigitPin(newPin)) return@run AuthResult.Invalid
        recovery = null
        setSecret(data, "pin", newPin)
        commit(data.put("failures", 0).put("until", 0))
    }
}
