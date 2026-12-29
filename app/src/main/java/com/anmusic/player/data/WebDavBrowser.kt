package com.anmusic.player.data

import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.model.WebDavSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DirectoryListing(val sourceId: String? = null, val path: String = "", val generation: Long = 0,
                            val loading: Boolean = false, val entries: List<WebDavEntry> = emptyList(),
                            val error: String? = null)

/** One navigation owner. Each published set of rows belongs to exactly one source and path. */
class WebDavBrowser internal constructor(private val listDirectory: suspend (WebDavSource, String) -> WebDavClient.ListResult) {
    private val current = MutableStateFlow(DirectoryListing())
    val listing = current.asStateFlow()
    private var job: Job? = null

    @Synchronized fun navigate(scope: CoroutineScope, source: WebDavSource, path: String) {
        val pending = DirectoryListing(source.id, path, current.value.generation + 1, loading = true)
        current.value = pending
        job?.cancel()
        job = scope.launch {
            val result = try { listDirectory(source, path) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { WebDavClient.ListResult(emptyList(), "无法读取或保存目录") }
            current.compareAndSet(pending, pending.copy(loading = false, entries = result.entries, error = result.errorMessage))
        }
    }

    @Synchronized fun clear(sourceId: String? = null) {
        if (sourceId != null && current.value.sourceId != sourceId) return
        current.value = DirectoryListing(generation = current.value.generation + 1)
        job?.cancel()
        job = null
    }
}
