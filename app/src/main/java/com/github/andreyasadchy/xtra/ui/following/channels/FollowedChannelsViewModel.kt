package com.github.andreyasadchy.xtra.ui.following.channels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.model.ui.ChannelSort
import com.github.andreyasadchy.xtra.repository.BookmarksRepository
import com.github.andreyasadchy.xtra.repository.ChannelSortRepository
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.OfflineVideosRepository
import com.github.andreyasadchy.xtra.repository.datasource.FollowedChannelsDataSource
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest

class FollowedChannelsViewModel(
    private val applicationContext: Context,
    private val channelSortRepository: ChannelSortRepository,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val offlineVideosRepository: OfflineVideosRepository,
    private val bookmarksRepository: BookmarksRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
) : ViewModel() {

    val filter = MutableStateFlow<Filter?>(null)
    val sortText = MutableStateFlow<CharSequence?>(null)

    val sort: String
        get() = filter.value?.sort ?: FollowedChannelsSortDialog.SORT_LIVE_FIRST
    val order: String
        get() = filter.value?.order ?: FollowedChannelsSortDialog.ORDER_DESC

    @OptIn(ExperimentalCoroutinesApi::class)
    val flow = kotlinx.coroutines.flow.combine(
        filter,
        com.github.andreyasadchy.xtra.platform.PlatformState.activePlatform,
    ) { f, p -> f to p }.flatMapLatest { (_, activePlatform) ->
        Pager(
            PagingConfig(pageSize = 15, prefetchDistance = 5, initialLoadSize = 15)
        ) {
            val twitchSource = FollowedChannelsDataSource(
                userId = applicationContext.tokenPrefs().getString(C.USER_ID, null),
                sort = when (sort) {
                    FollowedChannelsSortDialog.SORT_FOLLOWED_AT -> "created_at"
                    FollowedChannelsSortDialog.SORT_ALPHABETICALLY -> "login"
                    FollowedChannelsSortDialog.SORT_LAST_BROADCAST -> "last_broadcast"
                    else -> "last_broadcast"
                },
                order = when (order) {
                    FollowedChannelsSortDialog.ORDER_DESC -> "desc"
                    FollowedChannelsSortDialog.ORDER_ASC -> "asc"
                    else -> "desc"
                },
                localChannelFollowsRepository = localChannelFollowsRepository,
                offlineVideosRepository = offlineVideosRepository,
                bookmarksRepository = bookmarksRepository,
                gqlHeaders = TwitchApiHelper.getGQLAccountHeaders(applicationContext),
                graphQLRepository = graphQLRepository,
                helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext),
                helixRepository = helixRepository,
                enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false),
                networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
                liveFirst = sort == FollowedChannelsSortDialog.SORT_LIVE_FIRST,
                favorites = com.github.andreyasadchy.xtra.ui.tv.TvFavorites.run {
                    load(applicationContext)
                    items.value.map { it.login }
                },
            )
            when (activePlatform) {
                com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH -> twitchSource
                com.github.andreyasadchy.xtra.platform.PlatformFilter.KICK -> {
                    val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
                    com.github.andreyasadchy.xtra.repository.datasource.KickFollowedChannelsDataSource(
                        kickRepository = kickRepo,
                        localFollowsRepository = localChannelFollowsRepository,
                    )
                }
                com.github.andreyasadchy.xtra.platform.PlatformFilter.ALL -> {
                    val kickRepo = (applicationContext.applicationContext as XtraApp).xtraModule.kickRepository
                    com.github.andreyasadchy.xtra.repository.datasource.MergedPagingSource(
                        twitchSource = twitchSource,
                        kickSource = com.github.andreyasadchy.xtra.repository.datasource.KickFollowedChannelsDataSource(
                            kickRepository = kickRepo,
                            localFollowsRepository = localChannelFollowsRepository,
                        ),
                        merge = { t, k -> com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeUsers(t, k) },
                    )
                }
            }
        }.flow
    }.cachedIn(viewModelScope)

    suspend fun getChannelSort(id: String): ChannelSort? {
        return channelSortRepository.getById(id)
    }

    suspend fun saveChannelSort(item: ChannelSort) {
        channelSortRepository.save(item)
    }

    fun setFilter(sort: String?, order: String?) {
        filter.value = Filter(sort, order)
    }

    class Filter(
        val sort: String?,
        val order: String?,
    )

    companion object {
        val FollowedChannelsViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                FollowedChannelsViewModel(application.applicationContext, xtraModule.channelSortRepository, xtraModule.localChannelFollowsRepository, xtraModule.offlineVideosRepository, xtraModule.bookmarksRepository, xtraModule.graphQLRepository, xtraModule.helixRepository)
            }
        }
    }
}
