package com.anmusic.player.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private object VideoThumbnailCache {
    private val maxCacheKb: Int = run {
        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(8 * 1024)
        (maxMemKb / 8).coerceIn(4 * 1024, 24 * 1024)
    }

    private val cache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun get(uri: String): Bitmap? = cache.get(uri)

    fun put(uri: String, bitmap: Bitmap) {
        cache.put(uri, bitmap)
    }
}

private const val THUMB_TARGET_SIZE_PX = 480
private const val THUMB_MAX_EDGE_PX = 640

private fun downscaleIfNeeded(bitmap: Bitmap): Bitmap {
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
        bitmap
    }
}

private suspend fun loadVideoThumbnailBitmap(context: Context, uriString: String): Bitmap? =
    withContext(Dispatchers.IO) {
        VideoThumbnailCache.get(uriString)?.let { return@withContext it }
        val parsedUri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return@withContext null

        val loaded = loadViaContentResolver(context, parsedUri)
            ?: loadViaMediaMetadataRetriever(context, parsedUri)

        loaded?.let { raw ->
            val finalBitmap = downscaleIfNeeded(raw)
            VideoThumbnailCache.put(uriString, finalBitmap)
            finalBitmap
        }
    }

private fun loadViaContentResolver(context: Context, uri: Uri): Bitmap? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    return try {
        context.contentResolver.loadThumbnail(uri, Size(THUMB_TARGET_SIZE_PX, THUMB_TARGET_SIZE_PX), null)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private fun loadViaMediaMetadataRetriever(context: Context, uri: Uri): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: retriever.frameAtTime
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

@Composable
fun VideoThumbnail(
    uri: String,
    contentDescription: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf(VideoThumbnailCache.get(uri)) }

    LaunchedEffect(uri) {
        if (bitmap == null) {
            bitmap = loadVideoThumbnailBitmap(context, uri)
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
