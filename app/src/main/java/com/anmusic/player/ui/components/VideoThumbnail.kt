package com.anmusic.player.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

private const val THUMB_TARGET_SIZE_PX = 480
private const val THUMB_MAX_EDGE_PX = 640
private const val LEGACY_MAX_UNSCALED_EDGE_PX = 2560

internal enum class ThumbnailDecodeStatus {
    SUCCESS,
    FALLBACK_ELIGIBLE,
    OUT_OF_MEMORY,
    CANCELLED
}

internal fun shouldFallbackToRetriever(primaryStatus: ThumbnailDecodeStatus): Boolean =
    primaryStatus == ThumbnailDecodeStatus.FALLBACK_ELIGIBLE

internal fun isLegacyUnscaledVideoSafeToDecode(width: Int, height: Int): Boolean {
    if (width <= 0 || height <= 0) return false
    return max(width, height) <= LEGACY_MAX_UNSCALED_EDGE_PX
}

private data class PrimaryDecodeOutcome(
    val status: ThumbnailDecodeStatus,
    val bitmap: Bitmap? = null
)

private class InFlightThumbnail(
    val deferred: Deferred<Bitmap?>,
    var waiters: Int
)

private object VideoThumbnailLoader {
    private val maxCacheKb: Int = run {
        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(8 * 1024)
        (maxMemKb / 8).coerceIn(4 * 1024, 24 * 1024)
    }

    private val cache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    private val decodeSemaphore = Semaphore(permits = 3)
    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightLock = Any()
    private val inFlight = HashMap<String, InFlightThumbnail>()

    fun getCached(uri: String): Bitmap? = cache.get(uri)?.takeUnless { it.isRecycled }

    suspend fun load(context: Context, uriString: String): Bitmap? {
        getCached(uriString)?.let { return it }
        val appContext = context.applicationContext
        val entry = acquireInFlight(appContext, uriString)
        return try {
            entry.deferred.await()
        } finally {
            releaseInFlight(uriString, entry)
        }
    }

    private fun acquireInFlight(appContext: Context, uriString: String): InFlightThumbnail =
        synchronized(inFlightLock) {
            val existing = inFlight[uriString]
            if (existing != null && existing.deferred.isActive) {
                existing.waiters++
                return existing
            }
            val created = InFlightThumbnail(
                deferred = loaderScope.async {
                    decodeSemaphore.withPermit {
                        decodeBitmap(appContext, uriString)
                    }
                },
                waiters = 1
            )
            inFlight[uriString] = created
            created.deferred.invokeOnCompletion {
                synchronized(inFlightLock) {
                    if (inFlight[uriString] === created) inFlight.remove(uriString)
                }
            }
            created
        }

    private fun releaseInFlight(uriString: String, entry: InFlightThumbnail) {
        val shouldCancel = synchronized(inFlightLock) {
            entry.waiters--
            if (entry.waiters <= 0) {
                if (inFlight[uriString] === entry) inFlight.remove(uriString)
                true
            } else {
                false
            }
        }
        if (shouldCancel) entry.deferred.cancel()
    }

    private suspend fun decodeBitmap(appContext: Context, uriString: String): Bitmap? {
        currentCoroutineContext().ensureActive()
        getCached(uriString)?.let { return it }
        val parsedUri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null

        val primary = loadViaContentResolver(appContext, parsedUri)
        if (primary.status == ThumbnailDecodeStatus.SUCCESS && primary.bitmap != null) {
            return finalizeAndCache(uriString, primary.bitmap)
        }
        if (!shouldFallbackToRetriever(primary.status)) {
            return null
        }

        currentCoroutineContext().ensureActive()
        val fallback = loadViaMediaMetadataRetriever(appContext, parsedUri) ?: return null
        return finalizeAndCache(uriString, fallback)
    }

    private suspend fun finalizeAndCache(uriString: String, raw: Bitmap): Bitmap? {
        val scaled = downscaleIfNeeded(raw) ?: return null
        try {
            currentCoroutineContext().ensureActive()
        } catch (ce: CancellationException) {
            if (!scaled.isRecycled) scaled.recycle()
            throw ce
        }
        cache.put(uriString, scaled)
        return scaled
    }

    private fun downscaleIfNeeded(bitmap: Bitmap): Bitmap? {
        val maxEdge = max(bitmap.width, bitmap.height)
        if (maxEdge <= THUMB_MAX_EDGE_PX || bitmap.width <= 0 || bitmap.height <= 0) return bitmap
        val scale = THUMB_MAX_EDGE_PX.toFloat() / maxEdge.toFloat()
        val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled !== bitmap) bitmap.recycle()
            scaled
        } catch (_: OutOfMemoryError) {
            if (!bitmap.isRecycled) bitmap.recycle()
            null
        }
    }

    private suspend fun loadViaContentResolver(context: Context, uri: Uri): PrimaryDecodeOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return PrimaryDecodeOutcome(ThumbnailDecodeStatus.FALLBACK_ELIGIBLE)
        }
        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            loaderScope.launch(Dispatchers.IO) {
                val outcome = try {
                    if (signal.isCanceled) {
                        PrimaryDecodeOutcome(ThumbnailDecodeStatus.CANCELLED)
                    } else {
                        val bmp = context.contentResolver.loadThumbnail(
                            uri,
                            Size(THUMB_TARGET_SIZE_PX, THUMB_TARGET_SIZE_PX),
                            signal
                        )
                        if (signal.isCanceled) {
                            if (!bmp.isRecycled) bmp.recycle()
                            PrimaryDecodeOutcome(ThumbnailDecodeStatus.CANCELLED)
                        } else {
                            PrimaryDecodeOutcome(ThumbnailDecodeStatus.SUCCESS, bmp)
                        }
                    }
                } catch (_: OperationCanceledException) {
                    PrimaryDecodeOutcome(ThumbnailDecodeStatus.CANCELLED)
                } catch (_: OutOfMemoryError) {
                    PrimaryDecodeOutcome(ThumbnailDecodeStatus.OUT_OF_MEMORY)
                } catch (_: Exception) {
                    PrimaryDecodeOutcome(ThumbnailDecodeStatus.FALLBACK_ELIGIBLE)
                }
                if (cont.isActive) {
                    cont.resume(outcome)
                } else {
                    outcome.bitmap?.let { if (!it.isRecycled) it.recycle() }
                }
            }
        }
    }

    private suspend fun loadViaMediaMetadataRetriever(context: Context, uri: Uri): Bitmap? {
        currentCoroutineContext().ensureActive()
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            currentCoroutineContext().ensureActive()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMB_TARGET_SIZE_PX,
                    THUMB_TARGET_SIZE_PX
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMB_TARGET_SIZE_PX,
                    THUMB_TARGET_SIZE_PX
                )
            } else {
                val srcW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val srcH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                if (!isLegacyUnscaledVideoSafeToDecode(srcW, srcH)) {
                    null
                } else {
                    retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}

@Composable
fun VideoThumbnail(
    uri: String,
    contentDescription: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf(VideoThumbnailLoader.getCached(uri)) }

    LaunchedEffect(uri) {
        if (bitmap == null) {
            bitmap = VideoThumbnailLoader.load(context, uri)
        }
    }

    Box(
        modifier = modifier.background(Color(0xFF18181A)),
        contentAlignment = Alignment.Center
    ) {
        val currentBitmap = bitmap
        if (currentBitmap != null && !currentBitmap.isRecycled) {
            Image(
                bitmap = currentBitmap.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.PlayCircleOutline,
                contentDescription = contentDescription,
                tint = Color(0x88FFFFFF),
                modifier = Modifier.size(30.dp)
            )
        }
    }
}
