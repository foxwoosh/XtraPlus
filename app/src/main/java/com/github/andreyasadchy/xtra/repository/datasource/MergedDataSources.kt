package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Fault-tolerant dual-platform PagingSource for "Both" (Les deux) mode.
 *
 * Fetches pages from Twitch and Kick in parallel. If one platform fails transiently, the other
 * platform's results still display cleanly instead of failing the whole screen.
 *
 * When [comparator] is supplied, uses a streaming buffered two-way merge across pages so global
 * ordering (e.g. viewers descending/ascending or VOD timestamp) stays strictly monotonic across
 * page boundaries instead of letting page-0 tail items from one platform appear above page-1 head
 * items from the other.
 */
class MergedPagingSource<T : Any>(
    private val twitchSource: PagingSource<Int, T>,
    private val kickSource: PagingSource<Int, T>,
    private val merge: (twitch: List<T>, kick: List<T>) -> List<T>,
    private val comparator: Comparator<T>? = null,
    private val uniqueKey: ((T) -> String)? = null,
) : PagingSource<Int, T>() {

    private var nextTwitchKey: Int? = null
    private var nextKickKey: Int? = null
    private var twitchDone = false
    private var kickDone = false
    private var twitchLoadedOnce = false
    private var kickLoadedOnce = false

    private val twitchBuffer = ArrayDeque<T>()
    private val kickBuffer = ArrayDeque<T>()
    private val emittedKeys = HashSet<String>()

    override fun getRefreshKey(state: PagingState<Int, T>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> {
        val page = params.key ?: 0
        if (page == 0) {
            nextTwitchKey = null
            nextKickKey = null
            twitchDone = false
            kickDone = false
            twitchLoadedOnce = false
            kickLoadedOnce = false
            twitchBuffer.clear()
            kickBuffer.clear()
            emittedKeys.clear()
        }
        val cmp = comparator ?: return loadLegacyPage(page, params.loadSize)
        return loadSortedPage(page, params.loadSize.coerceAtLeast(10), cmp)
    }

    private suspend fun fetchTwitchChunk(loadSize: Int): List<T> {
        if (twitchDone) return emptyList()
        val reqParams: LoadParams<Int> = if (!twitchLoadedOnce) {
            twitchLoadedOnce = true
            LoadParams.Refresh(key = null, loadSize = loadSize, placeholdersEnabled = false)
        } else {
            val k = nextTwitchKey
            if (k == null) {
                twitchDone = true
                return emptyList()
            }
            LoadParams.Append(key = k, loadSize = loadSize, placeholdersEnabled = false)
        }
        val res = runCatching { twitchSource.load(reqParams) }.getOrNull()
        val pageRes = res as? LoadResult.Page
        val items = pageRes?.data.orEmpty()
        val next = pageRes?.nextKey
        if (pageRes == null || next == null || items.isEmpty()) {
            twitchDone = true
            nextTwitchKey = null
        } else {
            nextTwitchKey = next
        }
        return items
    }

    private suspend fun fetchKickChunk(loadSize: Int): List<T> {
        if (kickDone) return emptyList()
        val reqParams: LoadParams<Int> = if (!kickLoadedOnce) {
            kickLoadedOnce = true
            LoadParams.Refresh(key = null, loadSize = loadSize, placeholdersEnabled = false)
        } else {
            val k = nextKickKey
            if (k == null) {
                kickDone = true
                return emptyList()
            }
            LoadParams.Append(key = k, loadSize = loadSize, placeholdersEnabled = false)
        }
        val res = runCatching { kickSource.load(reqParams) }.getOrNull()
        val pageRes = res as? LoadResult.Page
        val items = pageRes?.data.orEmpty()
        val next = pageRes?.nextKey
        if (pageRes == null || next == null || items.isEmpty()) {
            kickDone = true
            nextKickKey = null
        } else {
            nextKickKey = next
        }
        return items
    }

    private suspend fun loadSortedPage(
        page: Int,
        targetSize: Int,
        cmp: Comparator<T>,
    ): LoadResult<Int, T> {
        return try {
            val out = ArrayList<T>(targetSize)
            var fetchRounds = 0
            val maxFetchRounds = 4

            while (out.size < targetSize) {
                val needTwitch = !twitchDone && twitchBuffer.isEmpty()
                val needKick = !kickDone && kickBuffer.isEmpty()
                if ((needTwitch || needKick) && fetchRounds < maxFetchRounds) {
                    fetchRounds++
                    coroutineScope {
                        val tDef = if (needTwitch) async { fetchTwitchChunk(targetSize) } else null
                        val kDef = if (needKick) async { fetchKickChunk(targetSize) } else null
                        val tItems = tDef?.await().orEmpty()
                        val kItems = kDef?.await().orEmpty()
                        if (tItems.isNotEmpty()) {
                            tItems.sortedWith(cmp).forEach { twitchBuffer.addLast(it) }
                        }
                        if (kItems.isNotEmpty()) {
                            kItems.sortedWith(cmp).forEach { kickBuffer.addLast(it) }
                        }
                    }
                }

                val tEmpty = twitchBuffer.isEmpty()
                val kEmpty = kickBuffer.isEmpty()
                if (tEmpty && kEmpty) break

                val chosen: T = when {
                    !tEmpty && !kEmpty -> {
                        if (cmp.compare(twitchBuffer.first(), kickBuffer.first()) <= 0) {
                            twitchBuffer.removeFirst()
                        } else {
                            kickBuffer.removeFirst()
                        }
                    }
                    !tEmpty -> {
                        // Do not emit Twitch tail ahead of unfetched Kick items unless Kick is exhausted or fetch budget hit
                        if (kickDone || fetchRounds >= maxFetchRounds) twitchBuffer.removeFirst() else continue
                    }
                    else -> {
                        if (twitchDone || fetchRounds >= maxFetchRounds) kickBuffer.removeFirst() else continue
                    }
                }

                val key = uniqueKey?.invoke(chosen)
                if (key == null || emittedKeys.add(key)) {
                    out.add(chosen)
                }
            }

            val hasMore = twitchBuffer.isNotEmpty() || kickBuffer.isNotEmpty() || !twitchDone || !kickDone
            LoadResult.Page(
                data = out,
                prevKey = if (page > 0) page - 1 else null,
                nextKey = if (hasMore && out.isNotEmpty()) page + 1 else null,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }

    private suspend fun loadLegacyPage(page: Int, loadSize: Int): LoadResult<Int, T> {
        return try {
            coroutineScope {
                val twitchDeferred = if (!twitchDone) {
                    async { fetchTwitchChunk(loadSize) }
                } else null

                val kickDeferred = if (!kickDone) {
                    async { fetchKickChunk(loadSize) }
                } else null

                val twitchItems = twitchDeferred?.await().orEmpty()
                val kickItems = kickDeferred?.await().orEmpty()

                val merged = merge(twitchItems, kickItems)
                val hasMore = (!twitchDone || !kickDone) && (twitchItems.isNotEmpty() || kickItems.isNotEmpty())
                LoadResult.Page(
                    data = merged,
                    prevKey = if (page > 0) page - 1 else null,
                    nextKey = if (hasMore) page + 1 else null,
                )
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }

    companion object {
        val STREAM_VIEWERS_DESC: Comparator<com.github.andreyasadchy.xtra.model.ui.Stream> =
            compareByDescending<com.github.andreyasadchy.xtra.model.ui.Stream> { it.viewerCount ?: 0 }
                .thenBy { it.channelName?.lowercase() ?: it.channelLogin?.lowercase() ?: "" }

        val STREAM_VIEWERS_ASC: Comparator<com.github.andreyasadchy.xtra.model.ui.Stream> =
            compareBy<com.github.andreyasadchy.xtra.model.ui.Stream> { it.viewerCount ?: Int.MAX_VALUE }
                .thenBy { it.channelName?.lowercase() ?: it.channelLogin?.lowercase() ?: "" }

        val STREAM_RECENT_DESC: Comparator<com.github.andreyasadchy.xtra.model.ui.Stream> =
            compareByDescending<com.github.andreyasadchy.xtra.model.ui.Stream> { it.createdAt ?: "" }
                .thenByDescending { it.viewerCount ?: 0 }

        val VIDEO_TIME_DESC: Comparator<com.github.andreyasadchy.xtra.model.ui.Video> =
            compareByDescending<com.github.andreyasadchy.xtra.model.ui.Video> { it.createdAt ?: "" }
                .thenByDescending { it.viewCount ?: 0 }

        val VIDEO_VIEWS_DESC: Comparator<com.github.andreyasadchy.xtra.model.ui.Video> =
            compareByDescending<com.github.andreyasadchy.xtra.model.ui.Video> { it.viewCount ?: 0 }
                .thenByDescending { it.createdAt ?: "" }
    }
}

