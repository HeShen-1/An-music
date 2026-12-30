package com.anmusic.player.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.util.LruCache
import com.anmusic.player.model.WebDavSource
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.coroutines.resume

internal class RemoteImageLoader(
    private val scope: CoroutineScope,
    private val sources: () -> List<WebDavSource>,
    private val sourceForAccess: (WebDavSource) -> WebDavSource,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    sealed interface BlockReason {
        data object AuthFailed : BlockReason
        data class RateLimited(val remainingSec: Long) : BlockReason
    }

    private var cache: LruCache<String, Bitmap>? = null
    private fun createCache() = object : LruCache<String, Bitmap>(
        minOf(24 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt())
    ) {
        override fun sizeOf(key: String, value: Bitmap) = maxOf(1, value.allocationByteCount / 1024)
    }
    private val permits = Semaphore(3)
    private class Flight(val task: Deferred<Bitmap?>, var callers: Int = 0)
    private val flights = mutableMapOf<String, Flight>()
    private val authBlockedSources = mutableSetOf<String>()
    private val rateLimitedUntilMs = mutableMapOf<String, Long>()

    private fun isBlockedLocked(sourceId: String): Boolean {
        if (sourceId in authBlockedSources) return true
        val until = rateLimitedUntilMs[sourceId] ?: return false
        if (clockMs() < until) return true
        rateLimitedUntilMs.remove(sourceId)
        return false
    }

    fun blockReason(sourceId: String): BlockReason? = synchronized(flights) {
        if (sourceId in authBlockedSources) return@synchronized BlockReason.AuthFailed
        val until = rateLimitedUntilMs[sourceId] ?: return@synchronized null
        val remainingMs = until - clockMs()
        if (remainingMs <= 0L) {
            rateLimitedUntilMs.remove(sourceId)
            null
        } else {
            BlockReason.RateLimited(((remainingMs + 999L) / 1000L).coerceAtLeast(1L))
        }
    }

    suspend fun load(sourceId: String, fullUrl: String, maxDimensionPx: Int): Bitmap? {
        if (maxDimensionPx <= 0) return null
        val bucketPx = imageBucket(maxDimensionPx)
        val key = "$sourceId|$fullUrl|$bucketPx"
        val flight = synchronized(flights) {
            val source = sources().singleOrNull { it.id == sourceId } ?: return null
            val url = scopedUrl(source, fullUrl) ?: return null
            cache?.get(key)?.let { return it }
            if (isBlockedLocked(sourceId)) return null
            flights.getOrPut(key) {
                Flight(scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
                    try {
                        permits.withPermit {
                            // Cancelling a flight can release a permit before the rest of the
                            // blocked source's queue has been cancelled under this lock.
                            synchronized(flights) {
                                ensureActive()
                                if (isBlockedLocked(sourceId)) return@withPermit null
                            }
                            if (source !in sources()) return@withPermit null
                            val bytes = fetch(sourceForAccess(source), url) ?: return@withPermit null
                            ensureActive()
                            decode(bytes, bucketPx)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: OutOfMemoryError) {
                        synchronized(flights) { cache?.evictAll() }
                        null
                    } catch (_: Exception) {
                        null
                    }
                })
            }.also { it.callers++ }
        }
        try {
            val bitmap = awaitImage(flight.task) ?: return null
            synchronized(flights) {
                if (flights[key] !== flight) return null
                val images = cache ?: createCache().also { cache = it }
                images.put(key, bitmap)
            }
            return bitmap
        } catch (_: OutOfMemoryError) {
            synchronized(flights) { cache?.evictAll() }
            return null
        } finally {
            // One composable scrolling away must not cancel another composable's download.
            synchronized(flights) {
                if (--flight.callers == 0 && flights[key] === flight) {
                    flights.remove(key)
                    flight.task.cancel()
                }
            }
        }
    }

    fun evictSource(sourceId: String) = synchronized(flights) {
        authBlockedSources.remove(sourceId)
        rateLimitedUntilMs.remove(sourceId)
        cache?.let { images ->
            images.snapshot().keys.filter { it.startsWith("$sourceId|") }.forEach(images::remove)
        }
        cancelFlights(sourceId)
    }

    private fun cancelFlights(sourceId: String) {
        flights.keys.filter { it.startsWith("$sourceId|") }.forEach { flights.remove(it)?.task?.cancel() }
    }

    private suspend fun fetch(source: WebDavSource, url: HttpUrl): ByteArray? = suspendCancellableCoroutine { cont ->
        val call = DavTransport.call(Request.Builder(), source, url, listing = false)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resume(null)
            override fun onResponse(call: Call, response: Response) {
                val bytes = try {
                    response.use {
                        if (it.code == 401) synchronized(flights) {
                            // A cancelled response from before a key change must not block the new key.
                            if (cont.isActive && authBlockedSources.add(source.id)) cancelFlights(source.id)
                        } else if (it.code == 429) synchronized(flights) {
                            if (cont.isActive) {
                                val retrySec = it.header("Retry-After")?.trim()?.toLongOrNull()
                                    ?.coerceIn(1L, 300L) ?: DEFAULT_RATE_LIMIT_SEC
                                val until = clockMs() + retrySec * 1000L
                                val prev = rateLimitedUntilMs[source.id] ?: Long.MIN_VALUE
                                if (until > prev) rateLimitedUntilMs[source.id] = until
                                cancelFlights(source.id)
                            }
                        }
                        val body = it.body
                        if (!it.isSuccessful || body == null || !cont.isActive) null
                        else readBounded(body.byteStream(), body.contentLength())
                    }
                } catch (_: OutOfMemoryError) {
                    synchronized(flights) { cache?.evictAll() }
                    null
                } catch (_: Exception) {
                    null
                }
                cont.resume(bytes)
            }
        })
    }

    private fun decode(bytes: ByteArray, limit: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height, limit))
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight, limit, powerOfTwo = true)
        options.inPreferredConfig = if (limit <= 512) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    companion object {
        internal const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
        internal const val DEFAULT_RATE_LIMIT_SEC = 30L

        internal suspend fun awaitImage(task: Deferred<Bitmap?>): Bitmap? = try {
            task.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null // The shared task was evicted, but this caller is still active.
        }

        internal fun imageBucket(maxDimensionPx: Int): Int {
            val clamped = maxDimensionPx.coerceAtMost(4096)
            return if (clamped < 256) clamped else clamped / 64 * 64
        }

        internal fun scopedUrl(source: WebDavSource, fullUrl: String): HttpUrl? =
            fullUrl.toHttpUrlOrNull()?.takeIf { DavTransport.inScope(source, it) }

        internal fun sampleSize(width: Int, height: Int, limit: Int, powerOfTwo: Boolean = false): Int {
            require(width > 0 && height > 0 && limit > 0)
            val sample = (maxOf(width, height) - 1) / limit + 1
            if (!powerOfTwo || sample == 1) return sample
            require(sample <= (1 shl 30))
            return Integer.highestOneBit(sample - 1) * 2
        }

        /** Bound the actual (possibly decompressed) stream, even for chunked or inaccurate lengths. */
        internal fun readBounded(input: InputStream, length: Long): ByteArray? {
            if (length > MAX_IMAGE_BYTES) return null
            val max = MAX_IMAGE_BYTES.toInt()
            var bytes = ByteArray(if (length > 0) length.toInt() else 8192)
            var size = 0
            while (true) {
                if (size == bytes.size) {
                    val next = input.read()
                    if (next == -1) return bytes
                    if (size == max) return null
                    bytes = bytes.copyOf(minOf(max, size * 2))
                    bytes[size++] = next.toByte()
                    continue
                }
                val count = input.read(bytes, size, bytes.size - size)
                if (count == -1) return bytes.copyOf(size)
                size += count
            }
        }
    }
}
