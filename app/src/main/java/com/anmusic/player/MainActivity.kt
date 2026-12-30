package com.anmusic.player

import android.Manifest
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import com.anmusic.player.model.ThemeMode
import com.anmusic.player.ui.AnMusicRoot
import com.anmusic.player.ui.theme.AnMusicTheme
import com.anmusic.player.viewmodel.AnMusicViewModel
import com.anmusic.player.viewmodel.MainDestination
import com.anmusic.player.viewmodel.SystemAuthPurpose
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.math.ceil
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class MainActivity : FragmentActivity() {

    private data class WindowPresentationKey(
        val flagSecure: Boolean,
        val darkBars: Boolean,
        val immersive: Boolean,
        val targetOrientation: Int
    )

    private data class VideoGeometrySnapshot(
        val uri: String? = null,
        val videoWidth: Int = 0,
        val videoHeight: Int = 0,
        val fallbackWidth: Int = 0,
        val fallbackHeight: Int = 0
    )

    private val viewModel: AnMusicViewModel by viewModels()
    private var isFullscreenVideo by mutableStateOf(false)
    private var manualFullscreenLandscape by mutableStateOf<Boolean?>(null)
    private var manualOrientationVideoUri: String? = null
    private var canUseSystemAuth by mutableStateOf(false)
    private var lastVideoUri: String? = null
    private var lastPresentationKey: WindowPresentationKey? = null
    private var permissionRequestInFlight = false
    private var pipDepartureRecorded = false
    private var contentReady = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRequestInFlight = false
        refreshMediaPermissions()
    }

    private val safFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        viewModel.finishSafPicker()
        if (uri != null) {
            viewModel.onSafFolderPicked(uri)
        }
    }

    private val subtitleFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importVideoSubtitleFromUri(uri)
        } else {
            viewModel.cancelPendingSubtitleImport()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySecureFlag(true)
        enableEdgeToEdge()
        isFullscreenVideo = savedInstanceState?.getBoolean("fullscreenVideo") == true
        manualFullscreenLandscape = when (savedInstanceState?.getInt("manualFullscreenLandscape", -1)) {
            1 -> true
            0 -> false
            else -> null
        }
        manualOrientationVideoUri = savedInstanceState?.getString("manualOrientationVideoUri")
        lastVideoUri = manualOrientationVideoUri
        permissionRequestInFlight = savedInstanceState?.getBoolean("permissionRequest") == true
        viewModel.setInPictureInPicture(isInPictureInPictureMode)
        canUseSystemAuth = canUseSystemBiometricOrCredential()
        viewModel.systemAuth.value?.let { createPrompt(it.id) }

        lifecycleScope.launch {
            viewModel.prepare()
            val state = viewModel.uiState.value
            applySecureFlag(state.settings.flagSecureEnabled)
            contentReady = true
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !isInPictureInPictureMode) {
                viewModel.onAppForegrounded()
            }
            refreshMediaPermissions()
            applyWindowPresentation()
            showContent()
            val access = viewModel.uiState.value
            if (savedInstanceState == null && !viewModel.lockStatus.value.configured &&
                !access.hasAudioPermission && !access.hasVideoPermission && !access.hasSelectedVideoAccess &&
                access.importedFolders.isEmpty()
            ) requestRequiredPermissions()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { applyWindowPresentation() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.mixerState
                    .map { mixer ->
                        val vt = mixer.videoTrack
                        VideoGeometrySnapshot(
                            uri = vt.media?.uri,
                            videoWidth = vt.videoWidth,
                            videoHeight = vt.videoHeight,
                            fallbackWidth = vt.media?.effectiveVideoWidth ?: 0,
                            fallbackHeight = vt.media?.effectiveVideoHeight ?: 0
                        )
                    }
                    .distinctUntilChanged()
                    .collect { video ->
                        val currentUri = video.uri
                        if (currentUri != null) {
                            if ((lastVideoUri != null && currentUri != lastVideoUri) ||
                                (manualOrientationVideoUri != null && currentUri != manualOrientationVideoUri)
                            ) {
                                manualFullscreenLandscape = null
                                manualOrientationVideoUri = null
                            }
                            lastVideoUri = currentUri
                        } else if (lastVideoUri != null) {
                            lastVideoUri = null
                            manualFullscreenLandscape = null
                            manualOrientationVideoUri = null
                        }
                        applyWindowPresentation()
                    }
            }
        }
    }

    private fun showContent() {
        val supportsPip = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        setContent {
            val themeMode by remember {
                viewModel.uiState.map { it.settings.themeMode }.distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = viewModel.uiState.value.settings.themeMode)
            val videoGeometry by remember {
                viewModel.mixerState
                    .map { mixer ->
                        val vt = mixer.videoTrack
                        VideoGeometrySnapshot(
                            uri = vt.media?.uri,
                            videoWidth = vt.videoWidth,
                            videoHeight = vt.videoHeight,
                            fallbackWidth = vt.media?.effectiveVideoWidth ?: 0,
                            fallbackHeight = vt.media?.effectiveVideoHeight ?: 0
                        )
                    }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(initialValue = VideoGeometrySnapshot())
            val effectiveFullscreenLandscape = resolveFullscreenLandscape(
                videoWidth = videoGeometry.videoWidth,
                videoHeight = videoGeometry.videoHeight,
                fallbackWidth = videoGeometry.fallbackWidth,
                fallbackHeight = videoGeometry.fallbackHeight,
                manualOverride = manualFullscreenLandscape
            )
            AnMusicTheme(themeMode = themeMode) {
                AnMusicRoot(
                    viewModel = viewModel,
                    isFullscreenVideo = isFullscreenVideo,
                    isFullscreenLandscape = effectiveFullscreenLandscape,
                    canUseSystemAuth = canUseSystemAuth,
                    onAuthenticateSystem = ::authenticateWithSystem,
                    onToggleFullscreenVideo = {
                        isFullscreenVideo = !isFullscreenVideo
                        if (!isFullscreenVideo) {
                            manualFullscreenLandscape = null
                            manualOrientationVideoUri = null
                        }
                        applyWindowPresentation()
                    },
                    onRotateFullscreenOrientation = {
                        val currentTrack = viewModel.mixerState.value.videoTrack
                        val nextLandscape = computeNextManualFullscreenLandscape(
                            isCurrentlyFullscreen = isFullscreenVideo,
                            isCurrentConfigLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
                            videoWidth = currentTrack.videoWidth,
                            videoHeight = currentTrack.videoHeight,
                            fallbackWidth = currentTrack.media?.effectiveVideoWidth ?: 0,
                            fallbackHeight = currentTrack.media?.effectiveVideoHeight ?: 0,
                            currentManualOverride = manualFullscreenLandscape
                        )
                        isFullscreenVideo = true
                        manualFullscreenLandscape = nextLandscape
                        manualOrientationVideoUri = currentTrack.media?.uri
                        applyWindowPresentation()
                    },
                    onToggleFlagSecure = { enabled -> viewModel.setFlagSecureEnabled(enabled, ::applySecureFlag) },
                    onEnterPip = if (supportsPip) ::enterVideoPipMode else null,
                    onRequestMediaPermissions = ::requestRequiredPermissions,
                    onLaunchSafFolderPicker = ::launchSafFolderPicker,
                    onLaunchSubtitlePicker = ::launchSubtitleFilePicker
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("fullscreenVideo", isFullscreenVideo)
        outState.putInt(
            "manualFullscreenLandscape",
            when (manualFullscreenLandscape) {
                true -> 1
                false -> 0
                null -> -1
            }
        )
        outState.putString("manualOrientationVideoUri", manualOrientationVideoUri)
        outState.putBoolean("permissionRequest", permissionRequestInFlight)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        if (contentReady && !isInPictureInPictureMode) viewModel.onAppForegrounded()
        applyWindowPresentation()
    }

    override fun onResume() {
        super.onResume()
        canUseSystemAuth = canUseSystemBiometricOrCredential()
        if (contentReady) {
            if (!isInPictureInPictureMode) viewModel.onAppForegrounded()
            refreshMediaPermissions(refreshSelected = true)
        }
        applyWindowPresentation(forceSystemBars = true)
    }

    override fun onPause() {
        restoreWindowBrightness()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!contentReady || isChangingConfigurations || viewModel.hasExternalTransition) return
        if (!isInPictureInPictureMode || !pipDepartureRecorded) {
            viewModel.onActivityStopped(isInPictureInPictureMode)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            restoreWindowBrightness()
            if (contentReady) viewModel.onActivityStopped(true)
            pipDepartureRecorded = true
        } else if (contentReady) {
            // Expanding PiP delivers this callback at STARTED (before onResume), so clear
            // backgroundedAtElapsedMs before exiting PiP UI to allow auto biometric unlock.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) viewModel.onAppForegrounded()
            else lifecycleScope.launch {
                yield()
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && !this@MainActivity.isInPictureInPictureMode) {
                    viewModel.onActivityStopped(false)
                }
            }
        }
        viewModel.setInPictureInPicture(isInPictureInPictureMode)
        if (!isInPictureInPictureMode) pipDepartureRecorded = false
        applyWindowPresentation()
    }

    private fun restoreWindowBrightness() {
        val attrs = window.attributes
        if (attrs.screenBrightness == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) return
        attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = attrs
    }

    private fun applySecureFlag(enabled: Boolean) {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun applyWindowPresentation(forceSystemBars: Boolean = false) {
        val state = viewModel.uiState.value
        if (!state.loaded) return
        val videoTrack = viewModel.mixerState.value.videoTrack
        if (state.isAppLocked || state.destination != MainDestination.VIDEO || videoTrack.media == null) {
            isFullscreenVideo = false
            manualFullscreenLandscape = null
            manualOrientationVideoUri = null
        }
        val immersive = isFullscreenVideo && !state.isInPictureInPicture
        val dark = when (state.settings.themeMode) {
            ThemeMode.SYSTEM -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
        val wantLandscape = resolveFullscreenLandscape(
            videoWidth = videoTrack.videoWidth,
            videoHeight = videoTrack.videoHeight,
            fallbackWidth = videoTrack.media?.effectiveVideoWidth ?: 0,
            fallbackHeight = videoTrack.media?.effectiveVideoHeight ?: 0,
            manualOverride = manualFullscreenLandscape
        )
        val targetOrientation = resolveActivityOrientation(
            isInPictureInPicture = state.isInPictureInPicture,
            isImmersiveFullscreen = immersive,
            wantLandscape = wantLandscape,
            smallestScreenWidthDp = resources.configuration.smallestScreenWidthDp
        )
        val newKey = WindowPresentationKey(
            flagSecure = state.settings.flagSecureEnabled,
            darkBars = dark || immersive,
            immersive = immersive,
            targetOrientation = targetOrientation
        )
        val prevKey = lastPresentationKey
        if (prevKey?.flagSecure != newKey.flagSecure) {
            applySecureFlag(newKey.flagSecure)
        }
        if (prevKey == null || prevKey.darkBars != newKey.darkBars || prevKey.immersive != newKey.immersive) {
            val barStyle = if (newKey.darkBars) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        }
        if (requestedOrientation != newKey.targetOrientation) {
            requestedOrientation = newKey.targetOrientation
        }
        if (forceSystemBars || prevKey?.immersive != newKey.immersive) {
            applyImmersiveSystemBars(newKey.immersive)
        }
        lastPresentationKey = newKey
    }

    private fun allowedAuthenticators(): Int =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private fun canUseSystemBiometricOrCredential(): Boolean =
        BiometricManager.from(this).canAuthenticate(allowedAuthenticators()) == BiometricManager.BIOMETRIC_SUCCESS

    private fun createPrompt(operationId: Long): BiometricPrompt =
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                viewModel.completeSystemAuth(operationId, success = true)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_CANCELED
                viewModel.completeSystemAuth(operationId, success = false, errString.toString().takeUnless { cancelled })
            }
        })

    private fun authenticateWithSystem(purpose: SystemAuthPurpose, auto: Boolean) {
        val available = canUseSystemBiometricOrCredential()
        canUseSystemAuth = available
        if (!available) return
        val operation = viewModel.beginSystemAuth(purpose, auto) ?: return
        val title = if (purpose == SystemAuthPurpose.UNLOCK) "解锁 AnMusic" else "验证身份以重置密码"
        try {
            createPrompt(operation.id).authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setSubtitle("使用生物识别或设备锁屏凭据")
                    .setConfirmationRequired(false)
                    .setAllowedAuthenticators(allowedAuthenticators())
                    .build()
            )
        } catch (_: IllegalStateException) {
            viewModel.completeSystemAuth(operation.id, success = false, "暂时无法启动系统验证")
        }
    }

    private fun launchSafFolderPicker() {
        if (!viewModel.beginSafPicker()) return
        try {
            safFolderLauncher.launch(null)
        } catch (_: android.content.ActivityNotFoundException) {
            viewModel.finishSafPicker()
            viewModel.reportSafPickerFailure()
        }
    }

    private fun launchSubtitleFilePicker() {
        if (!viewModel.beginSubtitleImport()) return
        try {
            subtitleFileLauncher.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            viewModel.cancelPendingSubtitleImport()
            viewModel.reportSubtitlePickerFailure()
        }
    }

    private fun applyImmersiveSystemBars(fullscreen: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun enterVideoPipMode() {
        val state = viewModel.uiState.value
        if (state.isAppLocked || viewModel.getVideoExoPlayer() == null) return
        if (viewModel.lockStatus.value.configured && state.settings.relockTimeoutSec == 0) {
            viewModel.reportPipBlockedByImmediateLock()
            return
        }
        val size = viewModel.getVideoExoPlayer()?.videoSize
        val aspect = if (size != null && size.width > 0 && size.height > 0) {
            size.width.toDouble() * size.pixelWidthHeightRatio / size.height
        } else {
            16.0 / 9.0
        }
        val denominator = 100_000
        val minNumerator = ceil(denominator / 2.39).toInt()
        val maxNumerator = (2.39 * denominator).roundToInt()
        val numerator = (aspect * denominator).roundToInt().coerceIn(minNumerator, maxNumerator)
        val ratio = Rational(numerator, denominator)
        val entered = try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build())
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!entered) viewModel.reportPipFailure()
    }

    private fun refreshMediaPermissions(refreshSelected: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            viewModel.setMediaPermissions(
                audio = hasPermission(Manifest.permission.READ_MEDIA_AUDIO),
                video = hasPermission(Manifest.permission.READ_MEDIA_VIDEO),
                refreshSelected = refreshSelected
            )
        } else {
            val granted = hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
            viewModel.setMediaPermissions(audio = granted, video = granted)
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestRequiredPermissions() {
        val media = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.POST_NOTIFICATIONS
            )
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = media.filterNot(::hasPermission).toMutableList()
        if (Build.VERSION.SDK_INT >= 34 && Manifest.permission.READ_MEDIA_VIDEO in missing) {
            missing += Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        }
        if (missing.isNotEmpty() && !permissionRequestInFlight) {
            permissionRequestInFlight = true
            try {
                permissionLauncher.launch(missing.toTypedArray())
            } catch (_: RuntimeException) {
                permissionRequestInFlight = false
            }
        }
    }
}

internal fun resolveFullscreenLandscape(
    videoWidth: Int,
    videoHeight: Int,
    fallbackWidth: Int,
    fallbackHeight: Int,
    manualOverride: Boolean?
): Boolean {
    if (manualOverride != null) return manualOverride
    val width = if (videoWidth > 0 && videoHeight > 0) videoWidth else fallbackWidth
    val height = if (videoWidth > 0 && videoHeight > 0) videoHeight else fallbackHeight
    return if (width > 0 && height > 0) width >= height else true
}

internal fun resolveActivityOrientation(
    isInPictureInPicture: Boolean,
    isImmersiveFullscreen: Boolean,
    wantLandscape: Boolean,
    smallestScreenWidthDp: Int
): Int = when {
    isInPictureInPicture -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    isImmersiveFullscreen -> {
        if (wantLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
    smallestScreenWidthDp >= 600 -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
}

internal fun computeNextManualFullscreenLandscape(
    isCurrentlyFullscreen: Boolean,
    isCurrentConfigLandscape: Boolean,
    videoWidth: Int,
    videoHeight: Int,
    fallbackWidth: Int,
    fallbackHeight: Int,
    currentManualOverride: Boolean?
): Boolean {
    if (!isCurrentlyFullscreen) return !isCurrentConfigLandscape
    val currentEffective = resolveFullscreenLandscape(
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        fallbackWidth = fallbackWidth,
        fallbackHeight = fallbackHeight,
        manualOverride = currentManualOverride
    )
    return !currentEffective
}
