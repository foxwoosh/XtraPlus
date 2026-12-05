package com.github.andreyasadchy.xtra.ui.tv.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingSource
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.graphql.type.BroadcastType
import com.github.andreyasadchy.xtra.graphql.type.ClipsPeriod
import com.github.andreyasadchy.xtra.graphql.type.Language
import com.github.andreyasadchy.xtra.graphql.type.StreamSort
import com.github.andreyasadchy.xtra.graphql.type.VideoSort
import com.github.andreyasadchy.xtra.model.ui.Clip
import com.github.andreyasadchy.xtra.model.ui.Game
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.model.ui.User
import com.github.andreyasadchy.xtra.model.ui.Video
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.LocalGameFollowsRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.repository.datasource.ChannelClipsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.ChannelSuggestionsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedChannelsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedGamesDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedStreamsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.FollowedVideosDataSource
import com.github.andreyasadchy.xtra.repository.datasource.GameStreamsDataSource
import com.github.andreyasadchy.xtra.repository.datasource.GamesDataSource
import com.github.andreyasadchy.xtra.repository.datasource.StreamsDataSource
import com.github.andreyasadchy.xtra.ui.tv.TvFavorites
import com.github.andreyasadchy.xtra.ui.tv.TvMultiStreamGroups
import com.github.andreyasadchy.xtra.ui.tv.TvStats
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class TvHomeMultiStream(
    val group: TvMultiStreamGroups.Group,
    val liveStreams: List<Stream>,
    val totalViewers: Int,
    val sharedGame: String?,
)

/** Rows of the TV home: customizable order, visibility, discovery rows, pinned categories, and per-language rows. */
class TvHomeViewModel(
    private val applicationContext: Context,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val localGameFollowsRepository: LocalGameFollowsRepository,
    private val offlineVideosRepository: OfflineVideosRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
) : ViewModel() {

    val followed = MutableStateFlow<List<Stream>?>(null)
    val favorites = MutableStateFlow<List<Stream>?>(null)
    val multiStreams = MutableStateFlow<List<TvHomeMultiStream>>(emptyList())
    /** Latest videos of the followed channels (logged in only: Twitch gives them to the account). */
    val followedVideos = MutableStateFlow<List<Video>?>(null)
    val followedClips = MutableStateFlow<List<Clip>?>(null)
    val popular = MutableStateFlow<List<Stream>?>(null)
    val recommended = MutableStateFlow<List<Stream>?>(null)
    val followedGames = MutableStateFlow<List<Game>?>(null)
    val offlineChannels = MutableStateFlow<List<User>?>(null)
    val recentChannels = MutableStateFlow<List<com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.ResolvedItem>?>(null)
    val games = MutableStateFlow<List<Game>?>(null)
    /** Rows of the popular streams of one language (`lang:<code>` -> streams). */
    val languageRows = MutableStateFlow<Map<String, List<Stream>>>(emptyMap())
    /** Pinned category stream rows (`cat:...` -> streams). */
    val categoryRows = MutableStateFlow<Map<String, List<Stream>>>(emptyMap())
    /** True while the rows load again, the refresh button turns. */
    val refreshing = MutableStateFlow(false)
    /** Time of the last load: added to the thumbnails, Twitch keeps the same address for a new picture. */
    val stamp = MutableStateFlow(0L)

    private var loadedAt = 0L
    private var loadedActiveIds: List<String>? = null
    private class StreamRowPager(
        val source: PagingSource<Int, Stream>,
        @Volatile var nextKey: Int?,
        @Volatile var loading: Boolean = false,
        @Volatile var emptyAppendPages: Int = 0,
    )

    private class RecommendedRowPager(
        val followedStreams: List<Stream>,
        val gqlHeaders: Map<String, String>,
        val enableIntegrity: Boolean,
        val networkLibrary: String?,
        val usedSeeds: MutableSet<String> = LinkedHashSet(),
        @Volatile var hasMore: Boolean = true,
        @Volatile var loading: Boolean = false,
        @Volatile var emptyBatches: Int = 0,
        @Volatile var pagesLoaded: Int = 1,
    )

    private var followedSource: PagingSource<Int, Stream>? = null
    private var followedNextKey: Int? = null
    private var loadingMoreFollowed = false
    private var offlineSource: FollowedChannelsDataSource? = null
    private var offlineNextKey: Int? = null
    private var loadingMoreOffline = false
    @Volatile private var popularPager: StreamRowPager? = null
    @Volatile private var recommendedPager: RecommendedRowPager? = null
    private val languagePagers = java.util.concurrent.ConcurrentHashMap<String, StreamRowPager>()
    private val categoryPagers = java.util.concurrent.ConcurrentHashMap<String, StreamRowPager>()

    /** Picture of the account logged in, for the greeting at the top of the home. */
    val accountImage = MutableStateFlow<String?>(null)
    private var accountImageOf: String? = null

    private fun loadAccountImage() {
        val userId = applicationContext.tokenPrefs().getString(C.USER_ID, null)?.takeIf { it.isNotBlank() }
        if (userId == null) {
            accountImage.value = null
            accountImageOf = null
            return
        }
        if (userId == accountImageOf && accountImage.value != null) {
            return
        }
        accountImageOf = userId
        viewModelScope.launch {
            try {
                val prefs = applicationContext.prefs()
                accountImage.value = graphQLRepository.loadQueryUser(
                    prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP),
                    TwitchApiHelper.getGQLHeaders(applicationContext),
                    id = userId
                ).data?.user?.profileImageURL
            } catch (_: Exception) {
            }
        }
    }

    private fun computeFavorites(list: List<Stream>?): List<Stream>? {
        val source = list ?: return null
        val favOrder = TvFavorites.items.value.mapIndexed { idx, fav -> fav.login.lowercase() to idx }.toMap()
        if (favOrder.isEmpty()) return emptyList()
        return source
            .filter { s -> s.channelLogin?.lowercase() in favOrder }
            .sortedBy { s -> favOrder[s.channelLogin?.lowercase()] ?: Int.MAX_VALUE }
    }

    private fun sortOfflineChannels(list: List<User>): List<User> {
        val favOrder = TvFavorites.items.value.mapIndexed { idx, fav -> fav.login.lowercase() to idx }.toMap()
        return list.sortedWith(
            compareBy<User> { u -> favOrder[u.login?.lowercase()] ?: Int.MAX_VALUE }
                .thenByDescending { it.lastBroadcast ?: "" }
        )
    }

    private fun applyBlacklistToMemory() {
        followed.value?.let { list ->
            val filtered = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(list)
            followed.value = filtered
            favorites.value = computeFavorites(filtered)
        }
        popular.value?.let { popular.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(it) }
        recommended.value?.let { recommended.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(it) }
        followedGames.value?.let { followedGames.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(it) }
        games.value?.let { games.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(it) }
        followedVideos.value?.let { list ->
            followedVideos.value = list.filterNot { v ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(v.channelId, v.channelLogin) ||
                    com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(v.gameId, v.gameSlug, v.gameName)
            }
        }
        followedClips.value?.let { list ->
            followedClips.value = list.filterNot { c ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(c.channelId, c.channelLogin) ||
                    com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(c.gameId, c.gameSlug, c.gameName)
            }
        }
        offlineChannels.value?.let { list ->
            offlineChannels.value = list.filterNot { u ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(u.id, u.login)
            }
        }
        recentChannels.value?.let { list ->
            recentChannels.value = list.filterNot { item ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(item.channelId, item.login)
            }
        }
        if (languageRows.value.isNotEmpty()) {
            languageRows.value = languageRows.value.mapValues { (_, list) ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(list)
            }.filterValues { it.isNotEmpty() }
        }
        if (categoryRows.value.isNotEmpty()) {
            categoryRows.value = categoryRows.value.mapValues { (_, list) ->
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterStreams(list, ignoreCategory = true)
            }.filterValues { it.isNotEmpty() }
        }
    }

    init {
        TvFavorites.load(applicationContext)
        com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.load(applicationContext)
        // a channel added to the favorites or removed: the followed row and favorites row update at once
        viewModelScope.launch {
            TvFavorites.items.collect {
                followed.value?.let { list ->
                    val sorted = TvFavorites.sort(list.sortedByDescending { stream -> stream.viewerCount })
                    followed.value = sorted
                    favorites.value = computeFavorites(sorted)
                }
                offlineChannels.value?.let { list ->
                    offlineChannels.value = sortOfflineChannels(list)
                }
            }
        }
        viewModelScope.launch {
            var first = true
            var lastTotal = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.totalCount(applicationContext)
            com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.changes.collect {
                val nowTotal = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.totalCount(applicationContext)
                if (first) {
                    first = false
                    lastTotal = nowTotal
                } else {
                    val unhidden = nowTotal < lastTotal
                    lastTotal = nowTotal
                    applyBlacklistToMemory()
                    loadedAt = 0L
                    if (unhidden) {
                        load(force = true)
                    }
                }
            }
        }
        viewModelScope.launch {
            var first = true
            TvMultiStreamGroups.changes.collect {
                if (first) {
                    first = false
                } else {
                    refreshMultiStreams()
                }
            }
        }
        viewModelScope.launch {
            var first = true
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.changes.collect {
                if (first) {
                    first = false
                } else {
                    refreshRecentChannels()
                }
            }
        }
        viewModelScope.launch {
            var first = true
            TvHomeRows.changes.collect {
                if (first) {
                    first = false
                } else {
                    load(force = true)
                }
            }
        }
        viewModelScope.launch {
            var seenGen = com.github.andreyasadchy.xtra.ui.tv.TvFollow.gameChanges.value
            com.github.andreyasadchy.xtra.ui.tv.TvFollow.gameChanges.collect { gen ->
                if (gen != seenGen) {
                    seenGen = gen
                    val activeEntries = TvHomeRows.load(applicationContext).filter { it.enabled }
                    if (activeEntries.any { it.id == TvHomeRows.ROW_FOLLOWED_GAMES }) {
                        val prefs = applicationContext.prefs()
                        followedGames.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(
                            loadPage(
                                FollowedGamesDataSource(
                                    localGameFollowsRepository = localGameFollowsRepository,
                                    gqlHeaders = TwitchApiHelper.getGQLAccountHeaders(applicationContext),
                                    graphQLRepository = graphQLRepository,
                                    enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
                                    networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP),
                                )
                            )
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            var seenPlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
            com.github.andreyasadchy.xtra.platform.PlatformState.activePlatform.collect { next ->
                if (next != seenPlatform) {
                    seenPlatform = next
                    loadedAt = 0L
                    load(force = true)
                }
            }
        }
    }

    private var loadedPlatform: com.github.andreyasadchy.xtra.platform.PlatformFilter? = null

    /** Loads the rows, again when they are older than [maxAgeMs]. */
    fun load(force: Boolean = false, maxAgeMs: Long = 60_000L) {
        loadAccountImage()
        val prefs = applicationContext.prefs()
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        val activeEntries = TvHomeRows.load(applicationContext).filter { it.enabled }
        val activeIds = activeEntries.map { it.id }
        if (!force && loadedAt != 0L && System.currentTimeMillis() - loadedAt < maxAgeMs &&
            activeIds == loadedActiveIds && loadedPlatform == activePlatform
        ) {
            return
        }
        loadedPlatform = activePlatform
        loadedActiveIds = activeIds
        loadedAt = System.currentTimeMillis()
        followedSource = null
        followedNextKey = null
        loadingMoreFollowed = false
        offlineSource = null
        offlineNextKey = null
        loadingMoreOffline = false
        val activeSet = activeIds.toSet()
        val showHero = prefs.getBoolean(C.TV_HOME_HERO, true)
        val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false)
        val gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext)
        val gqlAccountHeaders = TwitchApiHelper.getGQLAccountHeaders(applicationContext)
        val helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext)
        refreshing.value = true
        val jobs = mutableListOf<Job>()

        val needFollowed = showHero ||
            TvHomeRows.ROW_FOLLOWED in activeSet ||
            TvHomeRows.ROW_FAVORITES in activeSet ||
            TvHomeRows.ROW_FOLLOWED_VIDEOS in activeSet ||
            TvHomeRows.ROW_RECOMMENDED in activeSet ||
            TvHomeRows.ROW_FOLLOWED_CLIPS in activeSet ||
            TvHomeRows.ROW_OFFLINE_CHANNELS in activeSet

        val followedJob: Job? = if (needFollowed) {
            viewModelScope.launch {
                val source = createFollowedSource()
                val page = try {
                    source.load(PagingSource.LoadParams.Refresh(null, 30, false)) as? PagingSource.LoadResult.Page
                } catch (_: Exception) {
                    null
                }
                val list = page?.data.orEmpty().distinctBy { it.uniqueKey }
                followedSource = source
                followedNextKey = page?.nextKey
                followed.value = list
                favorites.value = computeFavorites(list)
            }.also { jobs += it }
        } else {
            followed.value = emptyList()
            favorites.value = emptyList()
            null
        }

        if (TvHomeRows.ROW_MULTISTREAMS in activeSet && activePlatform.includesTwitch) {
            jobs += viewModelScope.launch {
                refreshMultiStreams()
            }
        } else {
            multiStreams.value = emptyList()
        }

        if (showHero || TvHomeRows.ROW_POPULAR in activeSet) {
            jobs += viewModelScope.launch {
                val source = createPopularSource()
                val (items, nextKey) = loadStreamPages(source)
                popularPager = StreamRowPager(source, nextKey)
                popular.value = items
            }
        } else {
            popularPager = null
            popular.value = emptyList()
        }

        if (TvHomeRows.ROW_FOLLOWED_VIDEOS in activeSet) {
            jobs += viewModelScope.launch {
                val twitchVods = if (activePlatform.includesTwitch && !gqlAccountHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                    loadPage(
                        FollowedVideosDataSource(
                            gqlQueryType = BroadcastType.ARCHIVE,
                            gqlQuerySort = VideoSort.TIME,
                            gqlHeaders = gqlAccountHeaders,
                            graphQLRepository = graphQLRepository,
                            enableIntegrity = enableIntegrity,
                            networkLibrary = networkLibrary,
                        )
                    )
                } else emptyList()

                val kickVods = if (activePlatform.includesKick) {
                    val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
                    val localLogins = runCatching {
                        localChannelFollowsRepository.getAllByPlatform("kick").mapNotNull { it.userLogin }
                    }.getOrDefault(emptyList())
                    runCatching { kickRepo.getFollowedVideos(localLogins) }.getOrDefault(emptyList())
                } else emptyList()

                val combined = when (activePlatform) {
                    com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH -> twitchVods
                    com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK -> kickVods
                    com.github.andreyasadchy.xtra.platform.PlatformFilter.ALL ->
                        com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeVideos(twitchVods, kickVods, byViews = false)
                }
                followedVideos.value = combined.filterNot { v ->
                    com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(v.channelId, v.channelLogin) ||
                        com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(v.gameId, v.gameSlug, v.gameName)
                }
            }
        } else {
            followedVideos.value = emptyList()
        }

        if (TvHomeRows.ROW_RECOMMENDED in activeSet && activePlatform.includesTwitch) {
            jobs += viewModelScope.launch {
                followedJob?.join()
                val followedList = followed.value.orEmpty()
                val batch = com.github.andreyasadchy.xtra.ui.tv.TvRecommendedStreams.loadBatch(
                    context = applicationContext,
                    graphQLRepository = graphQLRepository,
                    localChannelFollowsRepository = localChannelFollowsRepository,
                    followedStreams = followedList,
                    gqlHeaders = gqlHeaders,
                    enableIntegrity = enableIntegrity,
                    networkLibrary = networkLibrary,
                    maxSeeds = 6,
                    maxEnrich = 45,
                )
                val pager = RecommendedRowPager(
                    followedStreams = followedList,
                    gqlHeaders = gqlHeaders,
                    enableIntegrity = enableIntegrity,
                    networkLibrary = networkLibrary,
                ).apply {
                    usedSeeds.addAll(batch.consumedSeeds)
                    hasMore = batch.consumedSeeds.isNotEmpty()
                }
                recommendedPager = pager
                recommended.value = batch.streams
            }
        } else {
            recommendedPager = null
            recommended.value = emptyList()
        }

        if (TvHomeRows.ROW_FOLLOWED_CLIPS in activeSet && activePlatform.includesTwitch) {
            jobs += viewModelScope.launch {
                followedJob?.join()
                followedClips.value = loadFollowedTopClips(
                    followedStreams = followed.value.orEmpty(),
                    gqlHeaders = gqlHeaders,
                    helixHeaders = helixHeaders,
                    enableIntegrity = enableIntegrity,
                    networkLibrary = networkLibrary,
                )
            }
        } else {
            followedClips.value = emptyList()
        }

        if (TvHomeRows.ROW_FOLLOWED_GAMES in activeSet && activePlatform.includesTwitch) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                followedGames.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(
                    loadPage(
                        FollowedGamesDataSource(
                            localGameFollowsRepository = localGameFollowsRepository,
                            gqlHeaders = gqlAccountHeaders,
                            graphQLRepository = graphQLRepository,
                            enableIntegrity = enableIntegrity,
                            networkLibrary = networkLibrary,
                        )
                    )
                )
            }
        } else {
            followedGames.value = emptyList()
        }

        if (TvHomeRows.ROW_OFFLINE_CHANNELS in activeSet && activePlatform.includesTwitch) {
            jobs += viewModelScope.launch {
                if (followedJob != null) followedJob.join() else kotlinx.coroutines.delay(250L)
                val liveIds = followed.value.orEmpty().mapNotNull { it.channelId }.toSet()
                val liveLogins = followed.value.orEmpty().mapNotNull { it.channelLogin?.lowercase() }.toSet()
                val source = FollowedChannelsDataSource(
                    sort = "last_broadcast",
                    order = "desc",
                    userId = applicationContext.tokenPrefs().getString(C.USER_ID, null),
                    localChannelFollowsRepository = localChannelFollowsRepository,
                    offlineVideosRepository = offlineVideosRepository,
                    bookmarksRepository = bookmarksRepository,
                    gqlHeaders = gqlAccountHeaders,
                    graphQLRepository = graphQLRepository,
                    helixHeaders = helixHeaders,
                    helixRepository = helixRepository,
                    enableIntegrity = enableIntegrity,
                    networkLibrary = networkLibrary,
                    liveFirst = true,
                    favorites = TvFavorites.items.value.map { it.login },
                )
                val page = try {
                    source.load(PagingSource.LoadParams.Refresh(null, 100, false)) as? PagingSource.LoadResult.Page
                } catch (_: Exception) {
                    null
                }
                offlineSource = source
                offlineNextKey = page?.nextKey
                val offline = page?.data.orEmpty()
                    .filter { u ->
                        u.liveViewers == null &&
                            (u.id == null || u.id !in liveIds) &&
                            (u.login == null || u.login.lowercase() !in liveLogins) &&
                            !com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(u.id, u.login)
                    }
                    .distinctBy { it.id ?: it.login }
                offlineChannels.value = sortOfflineChannels(offline)
            }
        } else {
            offlineChannels.value = emptyList()
        }

        val languages = activeEntries.mapNotNull { TvHomeRows.parseLanguage(it.id) }.distinct()
        if (languages.isNotEmpty()) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                languagePagers.clear()
                languageRows.value = languages.map { language ->
                    async {
                        val source = createLanguageSource(language)
                        val (items, nextKey) = loadStreamPages(source)
                        if (items.isNotEmpty()) {
                            languagePagers[language] = StreamRowPager(source, nextKey)
                        }
                        language to items
                    }
                }.map { it.await() }.filter { it.second.isNotEmpty() }.toMap()
            }
        } else {
            languagePagers.clear()
            languageRows.value = emptyMap()
        }

        val categories = activeEntries.mapNotNull { TvHomeRows.parseCategory(it.id) }
        if (categories.isNotEmpty()) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                categoryPagers.clear()
                categoryRows.value = categories.map { spec ->
                    async {
                        val source = createCategorySource(spec)
                        val (items, nextKey) = loadStreamPages(source)
                        if (items.isNotEmpty()) {
                            categoryPagers[spec.id] = StreamRowPager(source, nextKey)
                        }
                        spec.id to items
                    }
                }.map { it.await() }.filter { it.second.isNotEmpty() }.toMap()
            }
        } else {
            categoryPagers.clear()
            categoryRows.value = emptyMap()
        }

        if (TvHomeRows.ROW_RECENT_CHANNELS in activeSet) {
            jobs += viewModelScope.launch {
                refreshRecentChannels(followedJob)
            }
        } else {
            recentChannels.value = emptyList()
        }

        if (com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.isEnabled(applicationContext)) {
            jobs += viewModelScope.launch {
                com.github.andreyasadchy.xtra.ui.tv.TvVodHistorySync.pullFromTwitch(
                    context = applicationContext,
                    xtraModule = (applicationContext as XtraApp).xtraModule,
                    force = force,
                )
            }
        }

        if (TvHomeRows.ROW_GAMES in activeSet) {
            jobs += viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                val twitchGamesSource = GamesDataSource(
                    tags = null,
                    gqlHeaders = gqlHeaders,
                    graphQLRepository = graphQLRepository,
                    helixHeaders = helixHeaders,
                    helixRepository = helixRepository,
                    enableIntegrity = enableIntegrity,
                    networkLibrary = networkLibrary,
                )
                val gamesSource = when (activePlatform) {
                    com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH -> twitchGamesSource
                    com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK -> {
                        val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
                        com.github.andreyasadchy.xtra.repository.datasource.KickGamesDataSource(kickRepo)
                    }
                    com.github.andreyasadchy.xtra.platform.PlatformFilter.ALL -> {
                        val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
                        com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
                            twitchSource = twitchGamesSource,
                            kickSource = com.github.andreyasadchy.xtra.repository.datasource.KickGamesDataSource(kickRepo),
                            merge = { t, k -> com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeGames(t, k) },
                        )
                    }
                }
                games.value = com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.filterGames(loadPage(gamesSource))
            }
        } else {
            games.value = emptyList()
        }

        viewModelScope.launch {
            jobs.forEach { it.join() }
            stamp.value = System.currentTimeMillis() / 1000
            refreshing.value = false
        }
    }

    private suspend fun collectSeedLogins(followedStreams: List<Stream>, maxSeeds: Int): List<String> {
        val seeds = LinkedHashSet<String>()
        TvFavorites.items.value.forEach { fav ->
            if (fav.login.isNotBlank()) seeds.add(fav.login.trim().lowercase())
        }
        runCatching {
            TvStats.detail(applicationContext, 30).streamers.forEach { r ->
                if (r.key.isNotBlank()) seeds.add(r.key.trim().lowercase())
            }
            if (seeds.size < maxSeeds) {
                TvStats.detail(applicationContext, null).streamers.forEach { r ->
                    if (r.key.isNotBlank()) seeds.add(r.key.trim().lowercase())
                }
            }
        }
        followedStreams.forEach { s ->
            s.channelLogin?.takeIf { it.isNotBlank() }?.let { seeds.add(it.trim().lowercase()) }
        }
        if (seeds.size < maxSeeds) {
            runCatching {
                localChannelFollowsRepository.getAll().forEach { local ->
                    local.userLogin?.takeIf { it.isNotBlank() }?.let { seeds.add(it.trim().lowercase()) }
                }
            }
        }
        return seeds.filterNot { com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(null, it) }.take(maxSeeds)
    }

    private suspend fun loadFollowedTopClips(
        followedStreams: List<Stream>,
        gqlHeaders: Map<String, String>,
        helixHeaders: Map<String, String>,
        enableIntegrity: Boolean,
        networkLibrary: String?,
    ): List<Clip> {
        val seeds = collectSeedLogins(followedStreams, maxSeeds = 6)
        if (seeds.isEmpty()) return emptyList()
        val fetched = kotlinx.coroutines.coroutineScope {
            seeds.map { login ->
                async {
                    loadPage(
                        ChannelClipsDataSource(
                            channelId = null,
                            channelLogin = login,
                            gqlQueryPeriod = ClipsPeriod.LAST_WEEK,
                            gqlPeriod = "LAST_WEEK",
                            startedAt = null,
                            endedAt = null,
                            gqlHeaders = gqlHeaders,
                            graphQLRepository = graphQLRepository,
                            helixHeaders = helixHeaders,
                            helixRepository = helixRepository,
                            enableIntegrity = enableIntegrity,
                            networkLibrary = networkLibrary,
                        ),
                        size = 8,
                    )
                }
            }.flatMap { it.await() }
        }
        val seen = HashSet<String>()
        return fetched
            .filter { clip ->
                val key = clip.id ?: clip.thumbnailURL ?: return@filter false
                !com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(clip.channelId, clip.channelLogin) &&
                    !com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(clip.gameId, clip.gameSlug, clip.gameName) &&
                    seen.add(key)
            }
            .sortedByDescending { it.viewCount ?: 0 }
            .take(24)
    }

    private suspend fun refreshMultiStreams() {
        val prefs = applicationContext.prefs()
        val active = TvHomeRows.load(applicationContext).any { it.id == TvHomeRows.ROW_MULTISTREAMS && it.enabled }
        if (!active) {
            multiStreams.value = emptyList()
            return
        }
        val groups = TvMultiStreamGroups.list(applicationContext)
        if (groups.isEmpty()) {
            multiStreams.value = emptyList()
            return
        }
        val allLogins = groups.flatMap { g -> g.streams.mapNotNull { it.channelLogin?.trim()?.lowercase() } }
            .filter { it.isNotEmpty() }
            .distinct()
        if (allLogins.isEmpty()) {
            multiStreams.value = emptyList()
            return
        }
        val liveByLogin = mutableMapOf<String, Stream>()
        try {
            val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
            val headers = TwitchApiHelper.getGQLHeaders(applicationContext)
            allLogins.chunked(100).forEach { chunk ->
                graphQLRepository.loadQueryUsersStream(networkLibrary, headers, logins = chunk)
                    .data?.users?.forEach { user ->
                        val login = user?.login ?: return@forEach
                        val st = user.stream ?: return@forEach
                        liveByLogin[login.lowercase()] = Stream(
                            id = st.id,
                            channelId = user.id,
                            channelLogin = login,
                            channelName = user.displayName ?: login,
                            channelImageURL = user.profileImageURL,
                            gameId = st.game?.id,
                            gameSlug = st.game?.slug,
                            gameName = st.game?.displayName,
                            title = st.broadcaster?.broadcastSettings?.title,
                            thumbnailURL = st.previewImageURL,
                            createdAt = st.createdAt?.toString(),
                            viewerCount = st.viewersCount,
                            tags = st.freeformTags?.mapNotNull { it.name },
                            language = st.broadcaster?.broadcastSettings?.language,
                        )
                    }
            }
        } catch (_: Exception) {
            return
        }
        multiStreams.value = groups.mapNotNull { group ->
            val live = group.streams.mapNotNull { s -> s.channelLogin?.trim()?.lowercase()?.let { liveByLogin[it] } }
            if (live.size < 2) return@mapNotNull null
            val totalViewers = live.sumOf { it.viewerCount ?: 0 }
            val sharedGame = live.mapNotNull { it.gameName?.takeIf { g -> g.isNotBlank() } }.distinct().singleOrNull()
            TvHomeMultiStream(
                group = group,
                liveStreams = live,
                totalViewers = totalViewers,
                sharedGame = sharedGame,
            )
        }
    }

    fun refreshRecentChannelsNow() {
        viewModelScope.launch {
            refreshRecentChannels()
        }
    }

    private suspend fun refreshRecentChannels(followedJobToWait: Job? = null) {
        val active = TvHomeRows.load(applicationContext).any { it.id == TvHomeRows.ROW_RECENT_CHANNELS && it.enabled }
        if (!active) {
            recentChannels.value = emptyList()
            return
        }
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        val entries = com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.list(applicationContext)
            .filter { activePlatform.includes(it.platform) }
        if (entries.isEmpty()) {
            recentChannels.value = emptyList()
            return
        }
        val prefs = applicationContext.prefs()
        val networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP)
        val headers = TwitchApiHelper.getGQLHeaders(applicationContext)
        val accountHeaders = TwitchApiHelper.getGQLAccountHeaders(applicationContext)
        val unfollowedOnly = com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.filterMode(applicationContext) ==
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.FILTER_UNFOLLOWED

        val liveByKey = mutableMapOf<String, Stream>()
        val metaUpdates = mutableMapOf<String, Triple<String?, String?, String?>>()

        val twitchEntries = entries.filter { it.platform == com.github.andreyasadchy.xtra.platform.Platform.TWITCH }
        if (twitchEntries.isNotEmpty()) {
            runCatching {
                val logins = twitchEntries.map { it.login }.distinct()
                graphQLRepository.loadQueryUsersStream(networkLibrary, headers, logins = logins)
                    .data?.users?.forEach { user ->
                        val login = user?.login ?: return@forEach
                        val lower = login.lowercase()
                        metaUpdates[lower] = Triple(user.id, user.displayName, user.profileImageURL)
                        val st = user.stream ?: return@forEach
                        liveByKey["twitch:$lower"] = Stream(
                            id = st.id,
                            channelId = user.id,
                            channelLogin = login,
                            channelName = user.displayName ?: login,
                            channelImageURL = user.profileImageURL,
                            gameId = st.game?.id,
                            gameSlug = st.game?.slug,
                            gameName = st.game?.displayName,
                            title = st.broadcaster?.broadcastSettings?.title,
                            thumbnailURL = st.previewImageURL,
                            createdAt = st.createdAt?.toString(),
                            viewerCount = st.viewersCount,
                            tags = st.freeformTags?.mapNotNull { it.name },
                            language = st.broadcaster?.broadcastSettings?.language,
                        )
                    }
            }
        }

        val kickEntries = entries.filter { it.platform == com.github.andreyasadchy.xtra.platform.Platform.KICK }
        val kickMetaUpdates = mutableMapOf<String, Triple<String?, String?, String?>>()
        if (kickEntries.isNotEmpty()) {
            val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
            val kickResults = kotlinx.coroutines.coroutineScope {
                kickEntries.take(12).map { ke ->
                    async {
                        ke.login.lowercase() to runCatching { kickRepo.getChannel(ke.login) }.getOrNull()
                    }
                }.map { it.await() }
            }
            for ((lower, info) in kickResults) {
                if (info == null) continue
                kickMetaUpdates[lower] = Triple(info.channelId, info.username, info.avatarUrl)
                info.liveStream?.let { ls ->
                    liveByKey["kick:$lower"] = ls
                }
            }
        }

        if (metaUpdates.isNotEmpty()) {
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.updateMetadataIfPresent(
                applicationContext,
                metaUpdates,
                com.github.andreyasadchy.xtra.platform.Platform.TWITCH,
            )
        }
        if (kickMetaUpdates.isNotEmpty()) {
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.updateMetadataIfPresent(
                applicationContext,
                kickMetaUpdates,
                com.github.andreyasadchy.xtra.platform.Platform.KICK,
            )
        }

        val followedSet = if (unfollowedOnly) {
            val set = HashSet<String>()
            followedJobToWait?.join()
            followed.value.orEmpty().forEach { s ->
                s.channelLogin?.lowercase()?.let { set.add("${s.platform.wire}:$it") }
            }
            runCatching {
                localChannelFollowsRepository.getAll().forEach { local ->
                    local.userLogin?.lowercase()?.let { set.add("${local.platform}:$it") }
                }
            }
            val setting = prefs.getString(C.UI_FOLLOW_BUTTON, "0")?.toIntOrNull() ?: 0
            if (setting == 0 && twitchEntries.isNotEmpty() && !accountHeaders[C.HEADER_TOKEN].isNullOrBlank()) {
                val remoteFollowed = graphQLRepository.fetchFollowedLoginsSubset(
                    networkLibrary = networkLibrary,
                    headers = accountHeaders,
                    logins = twitchEntries.map { it.login }.distinct(),
                )
                remoteFollowed?.forEach { set.add("twitch:$it") }
            }
            if (kickEntries.isNotEmpty()) {
                val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
                runCatching { kickRepo.getFollowedChannels() }.getOrDefault(emptyList()).forEach { u ->
                    u.login?.lowercase()?.let { set.add("kick:$it") }
                }
            }
            set
        } else {
            emptySet()
        }

        val refreshedEntries = com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.list(applicationContext)
            .filter { activePlatform.includes(it.platform) }
        recentChannels.value = refreshedEntries.mapNotNull { entry ->
            val key = "${entry.platform.wire}:${entry.login.lowercase()}"
            if (unfollowedOnly && key in followedSet) return@mapNotNull null
            val live = liveByKey[key]
            if (live != null && com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(live.gameId, live.gameSlug, live.gameName)) {
                return@mapNotNull null
            }
            com.github.andreyasadchy.xtra.ui.tv.TvRecentChannels.ResolvedItem(
                entry = entry,
                liveStream = live,
            )
        }
    }

    /** Source of the "Followed live" row, also used by the player to load the list again (the other streams, left / right). */
    fun createFollowedSource(): PagingSource<Int, Stream> {
        val prefs = applicationContext.prefs()
        val twitchSource = FollowedStreamsDataSource(
            userId = applicationContext.tokenPrefs().getString(C.USER_ID, null),
            localChannelFollowsRepository = localChannelFollowsRepository,
            gqlHeaders = TwitchApiHelper.getGQLAccountHeaders(applicationContext),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP),
        )
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH) {
            return twitchSource
        }
        val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
        val kickSource = com.github.andreyasadchy.xtra.repository.datasource.KickFollowedStreamsDataSource(
            kickRepository = kickRepo,
            localFollowsRepository = localChannelFollowsRepository,
        )
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK) {
            return kickSource
        }
        return com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
            twitchSource = twitchSource,
            kickSource = kickSource,
            merge = { t, k ->
                val favs = TvFavorites.items.value.map { it.login }
                com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeStreams(t, k, favoriteOrder = favs)
            },
        )
    }

    /** Source of the "Popular" row, also used by the player to load the list again (the other streams, left / right). */
    fun createPopularSource(): PagingSource<Int, Stream> {
        val prefs = applicationContext.prefs()
        // languages of the "Popular" row, chosen in the settings (all when none)
        val languages = prefs.getStringSet(C.TV_HOME_LANGUAGES, null)?.filter { it.isNotBlank() }?.ifEmpty { null }
        val twitchSource = StreamsDataSource(
            gqlQueryLanguages = languages?.mapNotNull { language -> Language.entries.find { it.rawValue == language } },
            gqlQuerySort = StreamSort.VIEWER_COUNT,
            gqlLanguages = languages,
            gqlSort = "VIEWER_COUNT",
            tags = null,
            gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP),
        )
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH) {
            return twitchSource
        }
        val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
        val kickSource = com.github.andreyasadchy.xtra.repository.datasource.KickStreamsDataSource(
            kickRepository = kickRepo,
            languageCode = languages?.singleOrNull(),
        )
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK) {
            return kickSource
        }
        return com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
            twitchSource = twitchSource,
            kickSource = kickSource,
            merge = { t, k -> com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeStreams(t, k) },
            comparator = com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource.STREAM_VIEWERS_DESC,
            uniqueKey = { it.uniqueKey },
        )
    }

    /** Source of a row of the popular streams of one language. */
    fun createLanguageSource(language: String): PagingSource<Int, Stream> {
        val prefs = applicationContext.prefs()
        val twitchSource = StreamsDataSource(
            gqlQueryLanguages = Language.entries.filter { it.rawValue == language },
            gqlQuerySort = StreamSort.VIEWER_COUNT,
            gqlLanguages = listOf(language),
            gqlSort = "VIEWER_COUNT",
            tags = null,
            gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP),
        )
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH) {
            return twitchSource
        }
        val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
        val kickSource = com.github.andreyasadchy.xtra.repository.datasource.KickStreamsDataSource(
            kickRepository = kickRepo,
            languageCode = language,
        )
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK) {
            return kickSource
        }
        return com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
            twitchSource = twitchSource,
            kickSource = kickSource,
            merge = { t, k -> com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeStreams(t, k) },
            comparator = com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource.STREAM_VIEWERS_DESC,
            uniqueKey = { it.uniqueKey },
        )
    }

    /** Source of a pinned category stream row (`cat:<gameId>:<langMode>:<slug>:<name>`). */
    fun createCategorySource(spec: TvHomeRows.CategorySpec): PagingSource<Int, Stream> {
        val prefs = applicationContext.prefs()
        val languages = if (spec.langMode == TvHomeRows.LANG_MODE_PREF) {
            prefs.getStringSet(C.TV_HOME_LANGUAGES, null)?.filter { it.isNotBlank() }?.ifEmpty { null }
        } else {
            null
        }
        val twitchSource = GameStreamsDataSource(
            gameId = spec.gameId,
            gameSlug = spec.slug.ifBlank { null },
            gameName = spec.name,
            gqlQueryLanguages = languages?.mapNotNull { language -> Language.entries.find { it.rawValue == language } },
            gqlQuerySort = StreamSort.VIEWER_COUNT,
            gqlLanguages = languages,
            gqlSort = "VIEWER_COUNT",
            tags = null,
            gqlHeaders = TwitchApiHelper.getGQLHeaders(applicationContext),
            graphQLRepository = graphQLRepository,
            helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext),
            helixRepository = helixRepository,
            enableIntegrity = prefs.getBoolean(C.ENABLE_INTEGRITY, false),
            networkLibrary = prefs.getString(C.NETWORK_LIBRARY, C.OKHTTP),
        )
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH) {
            return twitchSource
        }
        val kickSlug = com.github.andreyasadchy.xtra.platform.PlatformMerge.kickCategorySlugFor(spec.name, spec.slug)
        val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
        val kickSource = com.github.andreyasadchy.xtra.repository.datasource.KickStreamsDataSource(
            kickRepository = kickRepo,
            categorySlug = kickSlug,
            languageCode = languages?.firstOrNull(),
        )
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK) {
            return kickSource
        }
        return com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
            twitchSource = twitchSource,
            kickSource = kickSource,
            merge = { t, k -> com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeStreams(t, k) },
            comparator = com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource.STREAM_VIEWERS_DESC,
            uniqueKey = { it.uniqueKey },
        )
    }

    fun loadMoreFollowed() {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val key = followedNextKey ?: return
        val source = followedSource ?: return
        if (loadingMoreFollowed) return
        loadingMoreFollowed = true
        viewModelScope.launch {
            try {
                val page = source.load(PagingSource.LoadParams.Append(key, 30, false)) as? PagingSource.LoadResult.Page
                followedNextKey = page?.nextKey
                val more = page?.data.orEmpty()
                if (more.isNotEmpty()) {
                    val merged = (followed.value.orEmpty() + more)
                        .distinctBy { it.channelId ?: it.channelLogin }
                        .sortedByDescending { it.viewerCount }
                        .let { TvFavorites.sort(it) }
                    followed.value = merged
                    favorites.value = computeFavorites(merged)
                }
            } catch (_: Exception) {
            } finally {
                loadingMoreFollowed = false
            }
        }
    }

    fun loadMorePopular() {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = popularPager ?: return
        if (pager.nextKey == null || pager.loading) return
        pager.loading = true
        viewModelScope.launch {
            try {
                val merged = appendStreamPage(pager, popular.value.orEmpty())
                if (merged != null && popularPager === pager) {
                    popular.value = merged
                }
            } finally {
                pager.loading = false
            }
        }
    }

    fun loadMoreRecommended() {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = recommendedPager ?: return
        val existing = recommended.value.orEmpty()
        if (!pager.hasMore || pager.loading || existing.size >= MAX_RECOMMENDED_STREAMS || pager.pagesLoaded >= MAX_RECOMMENDED_PAGES) {
            return
        }
        pager.loading = true
        val usedSnapshot = HashSet(pager.usedSeeds)
        val existingLogins = existing.mapNotNull { it.channelLogin?.lowercase() }
        viewModelScope.launch {
            try {
                val batch = com.github.andreyasadchy.xtra.ui.tv.TvRecommendedStreams.loadBatch(
                    context = applicationContext,
                    graphQLRepository = graphQLRepository,
                    localChannelFollowsRepository = localChannelFollowsRepository,
                    followedStreams = pager.followedStreams,
                    gqlHeaders = pager.gqlHeaders,
                    enableIntegrity = pager.enableIntegrity,
                    networkLibrary = pager.networkLibrary,
                    maxSeeds = 6,
                    maxEnrich = 36,
                    usedSeeds = usedSnapshot,
                    excludeLogins = existingLogins.toSet(),
                    fallbackSeedLogins = existingLogins,
                )
                if (recommendedPager !== pager) return@launch
                if (batch.consumedSeeds.isEmpty()) {
                    pager.hasMore = false
                    return@launch
                }
                pager.usedSeeds.addAll(batch.consumedSeeds)
                pager.pagesLoaded++
                val current = recommended.value.orEmpty()
                val merged = mergeUniqueStreams(current, batch.streams, MAX_RECOMMENDED_STREAMS)
                if (merged.size <= current.size) {
                    pager.emptyBatches++
                    if (pager.emptyBatches >= 2) {
                        pager.hasMore = false
                    }
                } else {
                    pager.emptyBatches = 0
                    recommended.value = merged
                    if (merged.size >= MAX_RECOMMENDED_STREAMS || pager.pagesLoaded >= MAX_RECOMMENDED_PAGES) {
                        pager.hasMore = false
                    }
                }
            } catch (_: Exception) {
            } finally {
                pager.loading = false
            }
        }
    }

    fun loadMoreLanguage(language: String) {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = languagePagers[language] ?: return
        if (pager.nextKey == null || pager.loading) return
        pager.loading = true
        viewModelScope.launch {
            try {
                val current = languageRows.value[language].orEmpty()
                val merged = appendStreamPage(pager, current)
                if (merged != null && languagePagers[language] === pager) {
                    val updated = LinkedHashMap(languageRows.value)
                    updated[language] = merged
                    languageRows.value = updated
                }
            } finally {
                pager.loading = false
            }
        }
    }

    fun loadMoreCategory(categoryId: String) {
        if (!applicationContext.prefs().getBoolean(C.TV_HOME_FOLLOWED_SHOW_ALL, false)) return
        val pager = categoryPagers[categoryId] ?: return
        if (pager.nextKey == null || pager.loading) return
        pager.loading = true
        viewModelScope.launch {
            try {
                val current = categoryRows.value[categoryId].orEmpty()
                val merged = appendStreamPage(pager, current)
                if (merged != null && categoryPagers[categoryId] === pager) {
                    val updated = LinkedHashMap(categoryRows.value)
                    updated[categoryId] = merged
                    categoryRows.value = updated
                }
            } finally {
                pager.loading = false
            }
        }
    }

    private suspend fun appendStreamPage(
        pager: StreamRowPager,
        existing: List<Stream>,
        pageSize: Int = 30,
    ): List<Stream>? {
        if (existing.size >= MAX_ROW_STREAMS) {
            pager.nextKey = null
            return null
        }
        val key = pager.nextKey ?: return null
        val page = try {
            pager.source.load(PagingSource.LoadParams.Append(key, pageSize, false)) as? PagingSource.LoadResult.Page
        } catch (_: Exception) {
            null
        }
        if (page == null) {
            return null
        }
        pager.nextKey = page.nextKey
        val filtered = page.data.filterNot { s ->
            com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isChannelBlocked(s.channelId, s.channelLogin) ||
                com.github.andreyasadchy.xtra.ui.tv.TvBlacklist.isCategoryBlocked(s.gameId, s.gameSlug, s.gameName)
        }
        val merged = mergeUniqueStreams(existing, filtered, MAX_ROW_STREAMS)
        if (merged.size <= existing.size) {
            pager.emptyAppendPages++
            if (page.data.isEmpty() || pager.emptyAppendPages >= 2) {
                pager.nextKey = null
            }
            return null
        }
        pager.emptyAppendPages = 0
        if (merged.size >= MAX_ROW_STREAMS) {
            pager.nextKey = null
        }
        return merged
    }

    fun loadMoreOfflineChannels() {
        val key = offlineNextKey ?: return
        val source = offlineSource ?: return
        if (loadingMoreOffline) return
        loadingMoreOffline = true
        viewModelScope.launch {
            try {
                val page = source.load(PagingSource.LoadParams.Append(key, 100, false)) as? PagingSource.LoadResult.Page
                offlineNextKey = page?.nextKey
                val liveIds = followed.value.orEmpty().mapNotNull { it.channelId }.toSet()
                val liveLogins = followed.value.orEmpty().mapNotNull { it.channelLogin?.lowercase() }.toSet()
                val more = page?.data.orEmpty().filter { u ->
                    u.liveViewers == null &&
                        (u.id == null || u.id !in liveIds) &&
                        (u.login == null || u.login.lowercase() !in liveLogins)
                }
                if (more.isNotEmpty()) {
                    val merged = (offlineChannels.value.orEmpty() + more).distinctBy { it.id ?: it.login }
                    offlineChannels.value = sortOfflineChannels(merged)
                }
            } catch (_: Exception) {
            } finally {
                loadingMoreOffline = false
            }
        }
    }

    private suspend fun <T : Any> loadPage(source: PagingSource<Int, T>, size: Int = 30): List<T> {
        return try {
            (source.load(PagingSource.LoadParams.Refresh(null, size, false)) as? PagingSource.LoadResult.Page)?.data ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun loadStreamPages(
        source: PagingSource<Int, Stream>,
        targetCount: Int = 30,
    ): Pair<List<Stream>, Int?> {
        val collected = ArrayList<Stream>(targetCount)
        val seen = HashSet<String>()
        var nextKey: Int? = null
        var first = true
        var pages = 0
        while (collected.size < targetCount && pages < 4) {
            pages++
            val params: PagingSource.LoadParams<Int> = if (first) {
                first = false
                PagingSource.LoadParams.Refresh(null, targetCount, false)
            } else {
                val key = nextKey ?: break
                PagingSource.LoadParams.Append(key, targetCount, false)
            }
            val page = try {
                source.load(params) as? PagingSource.LoadResult.Page
            } catch (_: Exception) {
                null
            } ?: break
            nextKey = page.nextKey
            if (page.data.isEmpty()) {
                nextKey = null
                break
            }
            for (stream in page.data) {
                val idKey = streamUniqueKey(stream) ?: continue
                if (seen.add(idKey)) {
                    collected.add(stream)
                    if (collected.size >= targetCount) break
                }
            }
            if (nextKey == null) break
        }
        return collected to nextKey
    }

    companion object {
        internal const val MAX_ROW_STREAMS = 300
        internal const val MAX_RECOMMENDED_STREAMS = 150
        internal const val MAX_RECOMMENDED_PAGES = 8

        internal fun streamUniqueKey(stream: Stream): String? {
            val base = (stream.channelId ?: stream.channelLogin)?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            return "${stream.platform.wire}:$base"
        }

        /** Appends unique streams from [incoming] onto [existing], preserving order and capping at [maxItems]. */
        internal fun mergeUniqueStreams(
            existing: List<Stream>,
            incoming: List<Stream>,
            maxItems: Int = MAX_ROW_STREAMS,
        ): List<Stream> {
            if (incoming.isEmpty() || existing.size >= maxItems) return existing
            val seen = HashSet<String>(existing.size + incoming.size)
            for (s in existing) {
                streamUniqueKey(s)?.let { seen.add(it) }
            }
            val out = ArrayList<Stream>(minOf(existing.size + incoming.size, maxItems))
            out.addAll(existing)
            for (s in incoming) {
                if (out.size >= maxItems) break
                val key = streamUniqueKey(s) ?: continue
                if (seen.add(key)) {
                    out.add(s)
                }
            }
            return out
        }

        val TvHomeViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                TvHomeViewModel(
                    application.applicationContext,
                    xtraModule.localChannelFollowsRepository,
                    xtraModule.localGameFollowsRepository,
                    xtraModule.offlineVideosRepository,
                    xtraModule.bookmarksRepository,
                    xtraModule.graphQLRepository,
                    xtraModule.helixRepository,
                )
            }
        }
    }
}
