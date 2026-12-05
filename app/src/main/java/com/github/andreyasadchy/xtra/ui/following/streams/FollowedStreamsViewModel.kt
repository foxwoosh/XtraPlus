package com.github.andreyasadchy.xtra.ui.following.streams

import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.HelixRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.datasource.FollowedStreamsDataSource
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import com.github.andreyasadchy.xtra.util.prefs
import com.github.andreyasadchy.xtra.util.tokenPrefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest

class FollowedStreamsViewModel(
    private val applicationContext: Context,
    private val localChannelFollowsRepository: LocalChannelFollowsRepository,
    private val graphQLRepository: GraphQLRepository,
    private val helixRepository: HelixRepository,
) : ViewModel() {

    val sortState = MutableStateFlow(applicationContext.prefs().getString(C.TV_FOLLOWED_LIVE_SORT, "viewers") ?: "viewers")
    val sortText = MutableStateFlow<CharSequence?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val flow = kotlinx.coroutines.flow.combine(
        sortState,
        com.github.andreyasadchy.xtra.platform.PlatformState.activePlatform,
    ) { s, p -> s to p }.flatMapLatest {
        Pager(
            if (applicationContext.prefs().getString(C.COMPACT_STREAMS, "disabled") != "disabled") {
                PagingConfig(pageSize = 30, prefetchDistance = 10, initialLoadSize = 30)
            } else {
                PagingConfig(pageSize = 30, prefetchDistance = 3, initialLoadSize = 30)
            }
        ) {
            createSource()
        }.flow
    }.cachedIn(viewModelScope)

    fun setSort(sort: String) {
        applicationContext.prefs().edit {
            putString(C.TV_FOLLOWED_LIVE_SORT, sort)
        }
        sortState.value = sort
    }

    private fun createTwitchSource() = FollowedStreamsDataSource(
        userId = applicationContext.tokenPrefs().getString(C.USER_ID, null),
        localChannelFollowsRepository = localChannelFollowsRepository,
        gqlHeaders = TwitchApiHelper.getGQLAccountHeaders(applicationContext),
        graphQLRepository = graphQLRepository,
        helixHeaders = TwitchApiHelper.getHelixHeaders(applicationContext),
        helixRepository = helixRepository,
        enableIntegrity = applicationContext.prefs().getBoolean(C.ENABLE_INTEGRITY, false),
        networkLibrary = applicationContext.prefs().getString(C.NETWORK_LIBRARY, C.OKHTTP),
        sort = sortState.value,
    )

    /** Source of the list, also used by the player to load the list again (the other streams, left / right). */
    fun createSource(): androidx.paging.PagingSource<Int, com.github.andreyasadchy.xtra.model.ui.Stream> {
        val activePlatform = com.github.andreyasadchy.xtra.platform.PlatformState.current
        if (activePlatform == com.github.andreyasadchy.xtra.platform.PlatformFilter.TWITCH) {
            return createTwitchSource()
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
            twitchSource = createTwitchSource(),
            kickSource = kickSource,
            merge = { t, k ->
                com.github.andreyasadchy.xtra.ui.tv.TvFavorites.load(applicationContext)
                val favs = com.github.andreyasadchy.xtra.ui.tv.TvFavorites.items.value.map { it.login }
                com.github.andreyasadchy.xtra.platform.PlatformMerge.mergeStreams(t, k, favoriteOrder = favs)
            },
        )
    }

    companion object {
        val FollowedStreamsViewModelFactory = viewModelFactory {
            initializer {
                val application = (this[APPLICATION_KEY] as XtraApp)
                val xtraModule = application.xtraModule
                FollowedStreamsViewModel(application.applicationContext, xtraModule.localChannelFollowsRepository, xtraModule.graphQLRepository, xtraModule.helixRepository)
            }
        }
    }
}