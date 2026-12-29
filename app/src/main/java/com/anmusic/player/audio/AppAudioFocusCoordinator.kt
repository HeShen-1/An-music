package com.anmusic.player.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.anmusic.player.model.ExternalAudioFocusPolicy

/**
 * Single App-level Audio Focus, Becoming-Noisy (headset/Bluetooth disconnect),
 * and phone-call mode coordinator.
 *
 * Internal ExoPlayer instances disable per-player audio focus so they NEVER pause each other.
 */
class AppAudioFocusCoordinator(
    private val context: Context,
    private val onPauseAllForInterruption: (transient: Boolean) -> Unit,
    private val onResumeFromTransientInterruption: () -> Unit,
    private val onDuckFactorChanged: (Float) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    enum class Decision { GRANTED, WAIT, DENIED }

    private var policy = ExternalAudioFocusPolicy.AUTO_PAUSE
    private var request: AudioFocusRequest? = null
    val hasRequest get() = request != null
    private var focusBlocked = false
    private var callActive = false
    private var generation = 0
    private var noisyRegistered = false
    private var modeListenerRegistered = false

    private fun focusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusBlocked = false
                onDuckFactorChanged(1f)
                if (!callActive) onResumeFromTransientInterruption()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                abandonFocus()
                onPauseAllForInterruption(false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!focusBlocked && shouldDuck(change, policy)) onDuckFactorChanged(0.25f)
                else {
                    focusBlocked = true
                    onPauseAllForInterruption(true)
                }
            }
        }
    }

    companion object {
        fun shouldDuck(change: Int, policy: ExternalAudioFocusPolicy) =
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK && policy == ExternalAudioFocusPolicy.DUCK
    }

    fun checkCallMode(mode: Int = audioManager.mode) {
        val active = mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION || (Build.VERSION.SDK_INT >= 30 && mode == AudioManager.MODE_CALL_SCREENING)
        if (active == callActive) return
        callActive = active
        if (active) onPauseAllForInterruption(true)
        else if (!focusBlocked) onResumeFromTransientInterruption()
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                abandonFocus()
                onPauseAllForInterruption(false)
            }
        }
    }

    private val modeChangedListener: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AudioManager.OnModeChangedListener { mode -> checkCallMode(mode) }
    } else {
        null
    }

    fun startMonitoring() {
        if (!noisyRegistered) {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(becomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(becomingNoisyReceiver, filter)
            }
            noisyRegistered = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !modeListenerRegistered && modeChangedListener != null) {
            audioManager.addOnModeChangedListener(
                context.mainExecutor,
                modeChangedListener as AudioManager.OnModeChangedListener
            )
            modeListenerRegistered = true
        }
    }

    fun updatePolicy(newPolicy: ExternalAudioFocusPolicy) {
        if (policy == newPolicy) return
        abandonFocus()
        policy = newPolicy
    }

    fun requestFocusIfNeeded(): Decision {
        checkCallMode()
        if (callActive || focusBlocked) return Decision.WAIT
        if (policy == ExternalAudioFocusPolicy.IGNORE || request != null) return Decision.GRANTED
        val token = ++generation
        val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(policy == ExternalAudioFocusPolicy.AUTO_PAUSE)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener { change -> if (token == generation) focusChanged(change) }
            .build()
        request = next
        return when (audioManager.requestAudioFocus(next)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> Decision.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                focusBlocked = true
                Decision.WAIT
            }
            else -> {
                abandonFocus()
                Decision.DENIED
            }
        }
    }

    fun abandonFocus() {
        generation++
        request?.let { audioManager.abandonAudioFocusRequest(it) }
        request = null
        focusBlocked = false
        onDuckFactorChanged(1f)
    }

    fun release() {
        abandonFocus()
        if (noisyRegistered) {
            runCatching { context.unregisterReceiver(becomingNoisyReceiver) }
            noisyRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && modeListenerRegistered && modeChangedListener != null) {
            runCatching {
                audioManager.removeOnModeChangedListener(
                    modeChangedListener as AudioManager.OnModeChangedListener
                )
            }
            modeListenerRegistered = false
        }
    }
}
