package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Fault-tolerant dual-platform PagingSource for "All" (Tous) mode.
 *
 * Fetches pages from Twitch and Kick in parallel. If one platform fails transiently, the other
 * platform's results still display cleanly instead of failing the whole screen.
 */
class MergedPagingSource<T : Any>(
    private val twitchSource: PagingSource<Int, T>,
    private val kickSource: PagingSource<Int, T>,
    private val merge: (twitch: List<T>, kick: List<T>) -> List<T>,
) : PagingSource<Int, T>() {

    private var nextTwitchKey: Int? = null
    private var nextKickKey: Int? = null
    private var twitchDone = false
    private var kickDone = false

    override fun getRefreshKey(state: PagingState<Int, T>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> {
        val page = params.key ?: 0
        if (page == 0) {
            nextTwitchKey = null
            nextKickKey = null
            twitchDone = false
            kickDone = false
        }
        return try {
            coroutineScope {
                val twitchDeferred = if (!twitchDone) {
                    async {
                        runCatching {
                            val reqParams: LoadParams<Int> = if (page == 0) {
                                LoadParams.Refresh(key = null, loadSize = params.loadSize, placeholdersEnabled = false)
                            } else {
                                LoadParams.Append(key = nextTwitchKey ?: page, loadSize = params.loadSize, placeholdersEnabled = false)
                            }
                            twitchSource.load(reqParams)
                        }.getOrNull()
                    }
                } else null

                val kickDeferred = if (!kickDone) {
                    async {
                        runCatching {
                            val reqParams: LoadParams<Int> = if (page == 0) {
                                LoadParams.Refresh(key = null, loadSize = params.loadSize, placeholdersEnabled = false)
                            } else {
                                LoadParams.Append(key = nextKickKey ?: (page + 1), loadSize = params.loadSize, placeholdersEnabled = false)
                            }
                            kickSource.load(reqParams)
                        }.getOrNull()
                    }
                } else null

                val twitchRes = twitchDeferred?.await()
                val kickRes = kickDeferred?.await()

                val twitchItems = (twitchRes as? LoadResult.Page)?.data.orEmpty()
                val kickItems = (kickRes as? LoadResult.Page)?.data.orEmpty()

                val tNext = (twitchRes as? LoadResult.Page)?.nextKey
                val kNext = (kickRes as? LoadResult.Page)?.nextKey

                if (twitchRes == null || tNext == null) twitchDone = true else nextTwitchKey = tNext
                if (kickRes == null || kNext == null) kickDone = true else nextKickKey = kNext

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
}
