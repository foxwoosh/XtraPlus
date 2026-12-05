package com.github.andreyasadchy.xtra.repository.datasource

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.kick.KickRepository
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository

/**
 * Isolated Paging 3 DataSources for Kick screens (Top Streams, Categories, Category Streams,
 * Followed Streams/Channels, Channel Videos/Clips, Search Streams/Channels/Categories).
 */

class KickStreamsDataSource(
    private val kickRepository: KickRepository,
    private val categorySlug: String? = null,
    private val languageCode: String? = null,
    private val ascending: Boolean = false,
    private val sort: String? = null,
) : PagingSource<Int, Stream>() {

    override fun getRefreshKey(state: PagingState<Int, Stream>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
        val page = params.key ?: 1
        val effectiveSort = sort ?: if (ascending) "asc" else "desc"
        return try {
            val res = kickRepository.getTopStreams(
                page = page,
                limit = params.loadSize.coerceIn(12, 40),
                categorySlug = categorySlug,
                languageCode = languageCode,
                sort = effectiveSort,
            )
            LoadResult.Page(
                data = res.items,
                prevKey = if (page > 1) page - 1 else null,
                nextKey = res.nextPage,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickGamesDataSource(
    private val kickRepository: KickRepository,
    private val ascending: Boolean = false,
) : PagingSource<Int, Game>() {

    override fun getRefreshKey(state: PagingState<Int, Game>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Game> {
        val page = params.key ?: 1
        return try {
            val res = kickRepository.getCategories(page = page, limit = params.loadSize.coerceIn(20, 50))
            val sorted = if (ascending) res.items.sortedBy { it.viewerCount ?: 0 } else res.items
            LoadResult.Page(
                data = sorted,
                prevKey = if (page > 1) page - 1 else null,
                nextKey = res.nextPage,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickFollowedStreamsDataSource(
    private val kickRepository: KickRepository,
    private val localFollowsRepository: LocalChannelFollowsRepository,
) : PagingSource<Int, Stream>() {

    override fun getRefreshKey(state: PagingState<Int, Stream>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
        if ((params.key ?: 0) > 0) return LoadResult.Page(emptyList(), prevKey = null, nextKey = null)
        return try {
            val localLogins = localFollowsRepository.getAllByPlatform("kick").mapNotNull { it.userLogin }
            val streams = kickRepository.getFollowedLiveStreams(localLogins)
            LoadResult.Page(data = streams, prevKey = null, nextKey = null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickFollowedChannelsDataSource(
    private val kickRepository: KickRepository,
    private val localFollowsRepository: LocalChannelFollowsRepository,
) : PagingSource<Int, User>() {

    override fun getRefreshKey(state: PagingState<Int, User>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, User> {
        if ((params.key ?: 0) > 0) return LoadResult.Page(emptyList(), prevKey = null, nextKey = null)
        return try {
            val map = LinkedHashMap<String, User>()
            kickRepository.getFollowedChannels().forEach { u ->
                val key = u.login?.lowercase() ?: return@forEach
                map[key] = u
            }
            localFollowsRepository.getAllByPlatform("kick").forEach { local ->
                val login = local.userLogin?.takeIf { it.isNotBlank() } ?: return@forEach
                if (!map.containsKey(login.lowercase())) {
                    map[login.lowercase()] = User(
                        id = local.userId,
                        login = login,
                        name = local.userName ?: login,
                        profileImageURL = local.channelLogo,
                        localFollow = true,
                        platform = com.github.andreyasadchy.xtra.platform.Platform.KICK,
                    )
                }
            }
            val list = map.values.sortedWith(
                compareByDescending<User> { it.isLive == true }
                    .thenByDescending { it.liveViewers ?: 0 }
                    .thenBy { it.name ?: it.login ?: "" }
            )
            LoadResult.Page(data = list, prevKey = null, nextKey = null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickFollowedVideosDataSource(
    private val kickRepository: KickRepository,
    private val localFollowsRepository: LocalChannelFollowsRepository,
    private val sortByViews: Boolean = false,
) : PagingSource<Int, Video>() {

    override fun getRefreshKey(state: PagingState<Int, Video>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Video> {
        if ((params.key ?: 0) > 0) return LoadResult.Page(emptyList(), prevKey = null, nextKey = null)
        return try {
            val localLogins = localFollowsRepository.getAllByPlatform("kick").mapNotNull { it.userLogin }
            val videos = kickRepository.getFollowedVideos(localLogins)
            val sorted = if (sortByViews) videos.sortedByDescending { it.viewCount ?: 0 } else videos
            LoadResult.Page(data = sorted, prevKey = null, nextKey = null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickChannelVideosDataSource(
    private val kickRepository: KickRepository,
    private val channelSlug: String,
    private val sortByViews: Boolean = false,
) : PagingSource<Int, Video>() {

    override fun getRefreshKey(state: PagingState<Int, Video>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Video> {
        if ((params.key ?: 0) > 0) return LoadResult.Page(emptyList(), prevKey = null, nextKey = null)
        return try {
            val videos = kickRepository.getChannelVideos(channelSlug)
            val sorted = if (sortByViews) videos.sortedByDescending { it.viewCount ?: 0 } else videos
            LoadResult.Page(data = sorted, prevKey = null, nextKey = null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickChannelClipsDataSource(
    private val kickRepository: KickRepository,
    private val channelSlug: String? = null,
    private val categorySlug: String? = null,
    private val sort: String = "view",
    private val time: String = "all",
) : PagingSource<Int, Clip>() {

    private val cursors = mutableMapOf<Int, String?>()

    override fun getRefreshKey(state: PagingState<Int, Clip>): Int? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Clip> {
        val page = params.key ?: 0
        val cursor = cursors[page]
        return try {
            val res = when {
                !channelSlug.isNullOrBlank() -> kickRepository.getChannelClips(channelSlug, sort, time, cursor)
                !categorySlug.isNullOrBlank() -> kickRepository.getCategoryClips(categorySlug, sort, time, cursor)
                else -> KickRepository.PageResult(emptyList())
            }
            val next = if (!res.nextCursor.isNullOrBlank() && res.items.isNotEmpty()) {
                cursors[page + 1] = res.nextCursor
                page + 1
            } else null
            LoadResult.Page(data = res.items, prevKey = if (page > 0) page - 1 else null, nextKey = next)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickSearchStreamsDataSource(
    private val kickRepository: KickRepository,
    private val query: String,
) : PagingSource<Int, Stream>() {
    override fun getRefreshKey(state: PagingState<Int, Stream>): Int? = null
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
        if ((params.key ?: 0) > 0 || query.isBlank()) return LoadResult.Page(emptyList(), null, null)
        return try {
            LoadResult.Page(kickRepository.search(query).streams, null, null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickSearchChannelsDataSource(
    private val kickRepository: KickRepository,
    private val query: String,
) : PagingSource<Int, User>() {
    override fun getRefreshKey(state: PagingState<Int, User>): Int? = null
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, User> {
        if ((params.key ?: 0) > 0 || query.isBlank()) return LoadResult.Page(emptyList(), null, null)
        return try {
            LoadResult.Page(kickRepository.search(query).channels, null, null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}

class KickSearchGamesDataSource(
    private val kickRepository: KickRepository,
    private val query: String,
) : PagingSource<Int, Game>() {
    override fun getRefreshKey(state: PagingState<Int, Game>): Int? = null
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Game> {
        if ((params.key ?: 0) > 0 || query.isBlank()) return LoadResult.Page(emptyList(), null, null)
        return try {
            LoadResult.Page(kickRepository.search(query).categories, null, null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            LoadResult.Error(e)
        }
    }
}
