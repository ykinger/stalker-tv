package com.ykinger.vibetv.ui

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.ykinger.vibetv.AppContainer
import com.ykinger.vibetv.BuildConfig
import com.ykinger.vibetv.R
import com.ykinger.vibetv.core.Catalogue
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.PlaybackSource
import com.ykinger.vibetv.core.PagedContentRepository
import com.ykinger.vibetv.core.ProviderResult
import com.ykinger.vibetv.core.SearchContentRepository
import com.ykinger.vibetv.core.Title
import com.ykinger.vibetv.core.Season
import com.ykinger.vibetv.core.Programme
import com.ykinger.vibetv.core.VodCategoryKindSource
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first

private val background = Color(0xFF101314)
private val panel = Color(0xFF24282A)
private val cell = Color(0xFF303436)
private val muted = Color(0xFFABB0B3)
private val accent = Color(0xFF168DD0)
private val focusColor = Color(0xFFE0E3E4)
private const val navigationAnimationMillis = 280

private data class SeasonEpisodeState(
    val episodes: List<Title> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

private data class SearchGroupState(
    val titles: List<Title> = emptyList(),
    val loading: Boolean = false,
    val message: String? = null,
    val hasMore: Boolean = false,
) {
    val isEmpty get() = titles.isEmpty()
}

private data class GlobalSearchState(
    val channels: SearchGroupState = SearchGroupState(),
    val movies: SearchGroupState = SearchGroupState(),
    val shows: SearchGroupState = SearchGroupState(),
) {
    val isEmpty get() = channels.isEmpty && movies.isEmpty && shows.isEmpty
    val anyLoading get() = channels.loading || movies.loading || shows.loading
}

private fun appendSearchTitles(group: SearchGroupState, incoming: List<Title>): SearchGroupState {
    if (incoming.isEmpty()) return group
    val merged = (group.titles + incoming).distinctBy { it.id }
    return group.copy(titles = merged)
}

internal fun nearVodEnd(lastVisible: Int, visibleItems: Int, columns: Int, posters: Int): Boolean =
    posters > 0 && lastVisible >= 0 &&
        lastVisible >= posters - 1 - maxOf(columns * 2, visibleItems)

internal fun channelsInGroup(catalogue: Catalogue, group: String?, paged: Boolean): List<Title> =
    catalogue.titles.filter { it.kind == ContentKind.CHANNEL &&
        (paged || group == null || it.categoryId == group) }

/** The connected experience is guide-first. */
@Composable
internal fun ConnectedTvScreen(container: AppContainer, onProfileSettings: () -> Unit = {},
    profileName: String = "Profile", sessionStatus: StateFlow<PortalSessionStatus> = idlePortalSessionStatus,
    onSwitchProfile: () -> Unit = {}) {
    val model: CatalogueViewModel = viewModel(
        key = "connected-${System.identityHashCode(container)}",
        factory = viewModelFactory { initializer { CatalogueViewModel(container) } },
    )
    val state by model.state.collectAsStateWithLifecycle()
    val portalSessionStatus by sessionStatus.collectAsStateWithLifecycle()
    var recoveryBannerVisible by remember { mutableStateOf(false) }
    LaunchedEffect(portalSessionStatus) {
        if (portalSessionStatus != PortalSessionStatus.Recovering) {
            recoveryBannerVisible = false
        } else {
            delay(700)
            recoveryBannerVisible = portalSessionStatus == PortalSessionStatus.Recovering
        }
    }
    val availableVodKinds by model.vodKinds.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val composeView = LocalView.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var selectedId by remember { mutableStateOf<String?>(null) }
    var selectedChannelTitle by remember { mutableStateOf<Title?>(null) }
    var playingId by remember { mutableStateOf<String?>(null) }
    var source by remember { mutableStateOf<PlaybackSource?>(null) }
    var episodeQueue by remember { mutableStateOf<EpisodeQueue?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fullScreen by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf<String?>(null) }
    var area by remember { mutableStateOf("groups") }
    var section by remember { mutableStateOf("TV") }
    var search by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf(GlobalSearchState()) }
    var searchVodPage by remember(search, section) { mutableIntStateOf(1) }
    var programmes by remember { mutableStateOf<Map<String, List<Programme>>>(emptyMap()) }
    var vodTitle by remember { mutableStateOf<Title?>(null) }
    var vodDetailTitle by remember { mutableStateOf<Title?>(null) }
    var vodCategory by remember { mutableStateOf<String?>(null) }
    var vodCategoryLabel by remember { mutableStateOf<String?>(null) }
    var movieSearch by remember { mutableStateOf("") }
    var movieSearchDraft by remember { mutableStateOf("") }
    var movieSearchOpen by remember { mutableStateOf(false) }
    var movieSort by remember { mutableStateOf("added") }
    var movieSortOpen by remember { mutableStateOf(false) }
    var highlightedMovieId by remember { mutableStateOf<String?>(null) }
    var seasons by remember { mutableStateOf<List<Season>>(emptyList()) }
    val seasonEpisodes = remember(vodTitle?.id) { mutableStateMapOf<String, SeasonEpisodeState>() }
    var vodError by remember { mutableStateOf<String?>(null) }
    var vodLoading by remember { mutableStateOf(false) }
    var returnToGroups by remember { mutableStateOf(false) }
    var returnToVodBrowse by remember { mutableStateOf(false) }
    var focusedPosterIndex by remember { mutableIntStateOf(-1) }
    var focusedEpisodeIndex by remember { mutableIntStateOf(-1) }
    var mainMenuHasFocus by remember { mutableStateOf(false) }
    var contentHasFocus by remember { mutableStateOf(false) }
    var focusSelectedVodCategory by remember { mutableStateOf(false) }
    var focusedVodCategory by remember { mutableStateOf<String?>(null) }
    var vodCategoryHasFocus by remember { mutableStateOf(false) }
    var focusedChannelCategory by remember { mutableStateOf<String?>(null) }
    var channelCategoryHasFocus by remember { mutableStateOf(false) }
    var focusSelectedChannelCategory by remember { mutableStateOf(false) }
    var focusedChannelId by remember { mutableStateOf<String?>(null) }
    var previewRequested by remember { mutableStateOf(false) }
    var expandChannelId by remember { mutableStateOf<String?>(null) }
    var focusedRowFocus by remember { mutableStateOf<FocusRequester?>(null) }
    var pendingChannelFocus by remember { mutableStateOf<String?>(null) }
    val channelFocus = remember(group) { mutableMapOf<String, FocusRequester>() }
    val vodKind = when (section) {
        "Movies" -> ContentKind.MOVIE
        "Shows" -> ContentKind.SERIES
        else -> null
    }
    // Portal VOD pages are filtered by kind and category on the server.
    // Non-paged repositories still need both filters locally.
    val portalFilteredVod = model.repository is PagedContentRepository
    val categoryKinds = model.repository as? VodCategoryKindSource
    val navigationVisible = remember { MutableTransitionState(true) }
    val menuScroll = rememberScrollState()
    val guideFocus = remember { FocusRequester() }
    val previewFocus = remember { FocusRequester() }
    val guideListState = key(group) { rememberLazyListState() }
    val groupsFocus = remember { FocusRequester() }
    val menuFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val movieSearchFocus = remember { FocusRequester() }
    val movieSortFocus = remember { FocusRequester() }
    val sortButtonFocus = remember { FocusRequester() }

    fun focusMenuFromCategories() {
        focusSelectedVodCategory = false
        focusSelectedChannelCategory = false
        // Spatial search can hit Switch profile above the first category.
        // Move focus while the selected menu item is still attached, then expand it.
        try { menuFocus.requestFocus() } catch (_: IllegalStateException) { }
        area = "menu"
    }

    fun openSection(item: String) {
        returnToGroups = false
        returnToVodBrowse = false
        focusSelectedChannelCategory = false
        focusedChannelId = null
        focusedRowFocus = null
        pendingChannelFocus = null
        previewRequested = false
        expandChannelId = null
        section = item
        group = null
        vodTitle = null
        vodCategory = null
        vodCategoryLabel = null
        movieSearch = ""; movieSearchDraft = ""; movieSearchOpen = false; movieSortOpen = false
        movieSort = "added"; highlightedMovieId = null
        focusedPosterIndex = -1
        focusedEpisodeIndex = -1
        focusSelectedVodCategory = false
        source = null
        selectedId = null
        selectedChannelTitle = null
        playingId = null
        area = if (item == "TV" || item == "Movies" || item == "Shows") "groups" else "content"
        when (item) {
            "TV", "Search" -> model.loadSection(ContentKind.CHANNEL)
            "Movies" -> model.loadSection(ContentKind.MOVIE, ordering = movieSort)
            "Shows" -> model.loadSection(ContentKind.SERIES, ordering = movieSort)
        }
    }

    // Global search is independent of the single-page catalogue state so it can
    // span channels, movies and shows without disturbing the current section.
    // Each group renders as soon as it has a response; no global spinner gates it.
    LaunchedEffect(search, section) {
        if (section != "Search") return@LaunchedEffect
        val query = search.trim()
        if (query.isEmpty()) {
            searchResults = GlobalSearchState()
            return@LaunchedEffect
        }
        fun publish(update: (GlobalSearchState) -> GlobalSearchState) {
            // A newer query cancels this effect; never write stale results back.
            if (isActive) searchResults = update(searchResults)
        }
        searchResults = GlobalSearchState(
            channels = SearchGroupState(loading = true),
            movies = SearchGroupState(loading = true),
            shows = SearchGroupState(loading = true),
        )
        val repository = model.repository
        val quick = repository as? SearchContentRepository
        if (quick != null) {
            kotlinx.coroutines.coroutineScope {
                launch {
                    // The index is local: return every matching channel and let LazyRow
                    // render only what the user is currently scrolling past.
                    when (val result = quick.searchChannels(query, Int.MAX_VALUE)) {
                        is ProviderResult.Success -> publish { state ->
                            val batch = result.value
                            state.copy(channels = appendSearchTitles(
                                state.channels.copy(loading = false), batch.titles)
                                .copy(hasMore = batch.hasMore))
                        }
                        is ProviderResult.Failure -> publish { state ->
                            state.copy(channels = state.channels.copy(loading = false, message = result.message))
                        }
                        else -> publish { state ->
                            state.copy(channels = state.channels.copy(loading = false,
                                message = "Channel search is unavailable for this playlist."))
                        }
                    }
                }
            }
        } else {
            // Offline/demo repositories have no server search and no complete
            // channel index. Their small local catalogue is still searchable.
            when (val result = repository.catalogue()) {
                is ProviderResult.Success -> publish { state ->
                    fun local(kind: ContentKind): SearchGroupState {
                        val matches = result.value.titles.filter {
                            it.kind == kind && it.name.contains(query, ignoreCase = true)
                        }.distinctBy { it.id }
                        return SearchGroupState(titles = matches)
                    }
                    state.copy(channels = local(ContentKind.CHANNEL),
                        movies = local(ContentKind.MOVIE), shows = local(ContentKind.SERIES))
                }
                is ProviderResult.Failure -> publish { state ->
                    val failed = SearchGroupState(message = result.message)
                    state.copy(channels = failed, movies = failed, shows = failed)
                }
                else -> publish { state ->
                    val unavailable = SearchGroupState(message = "Search is unavailable for this playlist.")
                    state.copy(channels = unavailable, movies = unavailable, shows = unavailable)
                }
            }
        }
    }
    // VOD pages are mixed movies/shows, so a single near-end event in either
    // lane requests the next server page for both lanes.
    LaunchedEffect(search, section, searchVodPage) {
        if (section != "Search" || search.isBlank()) return@LaunchedEffect
        val quick = model.repository as? SearchContentRepository ?: return@LaunchedEffect
        val query = search.trim()
        val page = searchVodPage
        if (page < 1) return@LaunchedEffect
        if (page == 1 && quick is XtreamContentRepository) delay(350)
        searchResults = searchResults.copy(
            movies = searchResults.movies.copy(loading = true, message = null),
            shows = searchResults.shows.copy(loading = true, message = null))
        val result = quick.searchVod(query, page)
        if (!isActive) return@LaunchedEffect
        when (result) {
            is ProviderResult.Success -> {
                val batch = result.value
                val more = batch.hasMore && batch.titles.isNotEmpty()
                searchResults = searchResults.copy(
                    movies = appendSearchTitles(searchResults.movies,
                        batch.titles.filter { it.kind != ContentKind.SERIES })
                        .copy(loading = false, hasMore = more),
                    shows = appendSearchTitles(searchResults.shows,
                        batch.titles.filter { it.kind == ContentKind.SERIES })
                        .copy(loading = false, hasMore = more))
            }
            else -> {
                val message = (result as? ProviderResult.Failure)?.message
                    ?: "VOD search is unavailable for this playlist."
                searchResults = searchResults.copy(
                    movies = searchResults.movies.copy(loading = false, message = message, hasMore = false),
                    shows = searchResults.shows.copy(loading = false, message = message, hasMore = false))
            }
        }
    }

    fun openChannel(title: Title, expandWhenReady: Boolean = false) {
        if (fullScreen && resolving) return
        selectedChannelTitle = title
        expandChannelId = title.id.takeIf { expandWhenReady }
        if (selectedId == title.id) {
            if (source != null) {
                previewRequested = false
                expandChannelId = null
                fullScreen = true
                return
            }
            if (resolving) return
        }
        pendingChannelFocus = title.id
        selectedId = title.id
        if (!fullScreen) source = null
        error = null
        resolving = true
        scope.launch {
            when (val result = model.repository.resolve(title.id)) {
                is ProviderResult.Success -> if (selectedId == title.id) {
                    source = result.value
                    playingId = title.id
                    if (expandChannelId == title.id) {
                        expandChannelId = null
                        previewRequested = false
                        fullScreen = true
                    }
                }
                is ProviderResult.Failure -> if (selectedId == title.id) {
                    error = result.message
                    if (fullScreen) selectedId = playingId
                }
                else -> if (selectedId == title.id) {
                    error = "This channel is unavailable."
                    if (fullScreen) selectedId = playingId
                }
            }
            if (selectedId == title.id || (fullScreen && selectedId == playingId)) resolving = false
            if (expandChannelId == title.id && source == null) expandChannelId = null
        }
    }

    fun openSearchResult(title: Title) {
        keyboardController?.hide()
        if (title.kind == ContentKind.CHANNEL) {
            group = null
            section = "TV"
            area = "guide"
            openChannel(title, expandWhenReady = true)
        } else {
            val target = if (title.kind == ContentKind.SERIES) ContentKind.SERIES else ContentKind.MOVIE
            section = if (target == ContentKind.SERIES) "Shows" else "Movies"
            vodCategory = null; vodCategoryLabel = null
            movieSearch = ""; movieSearchDraft = ""; movieSearchOpen = false; movieSortOpen = false
            movieSort = "added"
            highlightedMovieId = null
            focusedPosterIndex = -1; focusedEpisodeIndex = -1
            // The detail branch needs a matching displayed page before it renders.
            model.loadSection(target, ordering = movieSort)
            area = "content"
            vodTitle = title
        }
    }

    LaunchedEffect(section, area, group, state) {
        if (section != "TV" || area != "guide") return@LaunchedEffect
        val channels = (state as? LoadState.Ready<Catalogue>)?.value
            ?.let { channelsInGroup(it, group, model.repository is PagedContentRepository) }
            .orEmpty()
        if (selectedId == null && channels.isNotEmpty()) openChannel(channels.first())
    }

    fun playVod(title: Title) {
        if (fullScreen && resolving) return
        selectedId = title.id
        if (!fullScreen) source = null
        error = null
        resolving = true
        scope.launch {
            when (val result = model.repository.resolve(title.id)) {
                is ProviderResult.Success -> if (selectedId == title.id) {
                    source = result.value
                    playingId = title.id
                    fullScreen = true
                }
                is ProviderResult.Failure -> if (selectedId == title.id) {
                    error = result.message
                    if (fullScreen) selectedId = playingId
                }
                else -> if (selectedId == title.id) {
                    error = "This video is unavailable."
                    if (fullScreen) selectedId = playingId
                }
            }
            if (selectedId == title.id || (fullScreen && selectedId == playingId)) resolving = false
        }
    }

    fun orderedEpisodes(episodes: List<Title>): List<Title> {
        val order = model.repository as? EpisodeOrderSource ?: return episodes
        return episodes.sortedWith(compareBy { order.episodeNumber(it.id) ?: Int.MAX_VALUE })
    }

    suspend fun fetchEpisodePage(show: Title, season: Season, next: Int): Boolean {
        val current = seasonEpisodes[season.id] ?: SeasonEpisodeState()
        if (current.loading) {
            snapshotFlow { seasonEpisodes[season.id]?.loading != true }.first { it }
            return (seasonEpisodes[season.id]?.page ?: 0) >= next
        }
        seasonEpisodes[season.id] = current.copy(loading = true, error = null)
        val result = model.repository.episodes(show.id, season.id, next)
        if (vodTitle?.id != show.id) return false
        seasonEpisodes[season.id] = if (result is ProviderResult.Success)
            current.copy(episodes = orderedEpisodes((current.episodes + result.value.episodes).distinctBy { it.id }),
                page = next, hasMore = result.value.hasMore, loading = false)
        else current.copy(loading = false, error = "Could not load episodes for this season. Try again.")
        return result is ProviderResult.Success
    }

    fun playFirstEpisode() {
        val show = vodTitle ?: return
        val season = seasons.firstOrNull() ?: return
        if (resolving) return
        resolving = true
        scope.launch {
            var page = seasonEpisodes[season.id] ?: SeasonEpisodeState()
            var failed = false
            val order = model.repository as? EpisodeOrderSource
            while (page.hasMore && order?.episodeNumber(page.episodes.firstOrNull()?.id.orEmpty()) != 1) {
                if (!fetchEpisodePage(show, season, page.page + 1)) {
                    failed = true
                    break
                }
                page = seasonEpisodes[season.id] ?: break
            }
            if (vodTitle?.id == show.id) {
                resolving = false
                // If a later page failed, do not claim page one's first row is E1.
                if (failed) {
                    error = "Could not verify the first episode. Retry loading the season."
                } else page.episodes.firstOrNull()?.let { playVod(it) }
            }
        }
    }

    suspend fun adjacentEpisode(show: Title, currentId: String, direction: Int): Title? {
        for ((seasonIndex, season) in seasons.withIndex()) {
            var page = seasonEpisodes[season.id] ?: continue
            var index = page.episodes.indexOfFirst { it.id == currentId }
            if (index < 0) continue
            if (direction > 0) {
                page.episodes.getOrNull(index + 1)?.let { return it }
                while (page.hasMore) {
                    if (!fetchEpisodePage(show, season, page.page + 1)) return null
                    page = seasonEpisodes[season.id] ?: return null
                    if (vodTitle?.id != show.id || playingId != currentId) return null
                    index = page.episodes.indexOfFirst { it.id == currentId }
                    page.episodes.getOrNull(index + 1)?.let { return it }
                }
                for (nextSeason in seasons.drop(seasonIndex + 1)) {
                    if ((seasonEpisodes[nextSeason.id]?.page ?: 0) == 0 &&
                        !fetchEpisodePage(show, nextSeason, 1)) return null
                    if (vodTitle?.id != show.id || playingId != currentId) return null
                    seasonEpisodes[nextSeason.id]?.episodes?.firstOrNull()?.let { return it }
                }
            } else {
                var previous = page.episodes.getOrNull(index - 1)
                while (previous == null && page.hasMore &&
                    (model.repository as? EpisodeOrderSource)?.episodeNumber(currentId) != 1) {
                    if (!fetchEpisodePage(show, season, page.page + 1)) return null
                    page = seasonEpisodes[season.id] ?: return null
                    if (vodTitle?.id != show.id || playingId != currentId) return null
                    index = page.episodes.indexOfFirst { it.id == currentId }
                    previous = page.episodes.getOrNull(index - 1)
                }
                if (previous != null) return previous
                for (earlier in seasons.take(seasonIndex).asReversed()) {
                    if ((seasonEpisodes[earlier.id]?.page ?: 0) == 0 &&
                        !fetchEpisodePage(show, earlier, 1)) return null
                    var earlierPage = seasonEpisodes[earlier.id] ?: return null
                    while (earlierPage.hasMore) {
                        if (!fetchEpisodePage(show, earlier, earlierPage.page + 1)) return null
                        earlierPage = seasonEpisodes[earlier.id] ?: return null
                    }
                    if (vodTitle?.id != show.id || playingId != currentId) return null
                    earlierPage.episodes.lastOrNull()?.let { return it }
                }
            }
            return null
        }
        return null
    }

    LaunchedEffect(fullScreen, playingId, vodTitle?.id, source) {
        episodeQueue = null
        val show = vodTitle?.takeIf { it.kind == ContentKind.SERIES } ?: return@LaunchedEffect
        val currentId = playingId?.takeIf { it.startsWith("episode:") } ?: return@LaunchedEffect
        if (!fullScreen || source == null) return@LaunchedEffect
        // Discover episode IDs ahead of time, but resolve short-lived URLs only on selection.
        val next = adjacentEpisode(show, currentId, 1)?.id
        val previous = adjacentEpisode(show, currentId, -1)?.id
        if (vodTitle?.id == show.id && playingId == currentId && fullScreen)
            episodeQueue = EpisodeQueue(currentId, previous, next)
    }

    fun openVodCategory(kind: ContentKind, category: String?) {
        focusSelectedVodCategory = true
        vodCategoryLabel = (state as? LoadState.Ready<Catalogue>)?.value?.categories
            ?.firstOrNull { it.id == category }?.name
        vodCategory = category; vodTitle = null; area = "content"
        movieSearch = ""; movieSearchDraft = ""; movieSearchOpen = false; movieSortOpen = false
        highlightedMovieId = null; movieSort = "added"
        focusedPosterIndex = -1
        focusedEpisodeIndex = -1
        model.loadSection(kind, category, ordering = movieSort)
    }

    fun submitMovieSearch() {
        val submitted = movieSearchDraft.trim()
        highlightedMovieId = null
        movieSearch = submitted
        vodKind?.let { kind ->
            model.loadSection(kind, vodCategory, query = submitted, ordering = movieSort)
        }
    }

    fun openChannelCategory(category: String?) {
        focusSelectedChannelCategory = true
        selectedChannelTitle = null
        group = category
        area = "guide"
        focusedChannelId = null
        focusedRowFocus = null
        pendingChannelFocus = null
        previewRequested = false
        expandChannelId = null
        selectedId = null; source = null; error = null
        playingId = null
        model.loadSection(ContentKind.CHANNEL, category)
    }

    // Without a completed index, Xtream can only browse a selected category.
    // Prepared playlists start on local All pages, just like Stalker's All entry.
    LaunchedEffect(section, state, group, vodCategory, vodTitle) {
        val xtream = model.repository as? XtreamContentRepository ?: return@LaunchedEffect
        if (xtream.hasCompleteIndex) return@LaunchedEffect
        val catalogue = (state as? LoadState.Ready<Catalogue>)?.value ?: return@LaunchedEffect
        val kind = if (section == "TV") ContentKind.CHANNEL else vodKind ?: return@LaunchedEffect
        if (kind == ContentKind.CHANNEL && group == null &&
            model.displaysPage(kind, null, "", "", catalogue)) {
            catalogue.categories.firstOrNull()?.let {
                group = it.id
                model.loadSection(kind, it.id)
            }
        } else if (kind != ContentKind.CHANNEL && vodCategory == null && vodTitle == null &&
            model.displaysPage(kind, null, movieSearch.trim(), movieSort, catalogue)) {
            catalogue.categories.firstOrNull { it.id.startsWith("${kind.name.lowercase()}:") }?.let {
                vodCategory = it.id
                vodCategoryLabel = it.name
                model.loadSection(kind, it.id, query = movieSearch.trim(), ordering = movieSort)
            }
        }
    }

    LaunchedEffect(section, vodCategory, movieSort, area, vodTitle) {
        if (vodKind == null || area != "content" || vodTitle != null) return@LaunchedEffect
        delay(350)
        model.loadSection(vodKind, vodCategory, query = movieSearch.trim(), ordering = movieSort)
    }

    LaunchedEffect(selectedId, section) {
        val id = selectedId ?: return@LaunchedEffect
        if (section == "TV" && id !in programmes) {
            when (val guide = model.repository.programmes(id)) {
                is ProviderResult.Success -> programmes = programmes + (id to guide.value)
                ProviderResult.Empty, ProviderResult.Unsupported -> programmes = programmes + (id to emptyList())
                is ProviderResult.Failure -> Unit
            }
        }
    }
    LaunchedEffect(vodTitle) {
        seasons = emptyList()
        vodError = null
        val title = vodTitle ?: return@LaunchedEffect
        if (title.kind == ContentKind.SERIES) {
            vodLoading = true
            when (val result = model.repository.seasons(title.id)) {
                is ProviderResult.Success -> seasons = result.value
                is ProviderResult.Failure -> vodError = "Could not load seasons for this show. Try again later."
                else -> vodError = "This portal did not provide seasons for this show."
            }
            vodLoading = false
        }
    }
    LaunchedEffect(vodTitle?.id) {
        vodDetailTitle = vodTitle
        val title = vodTitle ?: return@LaunchedEffect
        if (title.kind != ContentKind.MOVIE && title.kind != ContentKind.SERIES) return@LaunchedEffect
        val metadata = (model.repository as? VodMetadataSource)?.enrichedTitle(title) ?: return@LaunchedEffect
        if (vodTitle?.id == title.id) vodDetailTitle = metadata
    }
    fun loadEpisodes(title: Title, season: Season, next: Int) {
        val current = seasonEpisodes[season.id]
        if (current?.loading == true || (next == 1 && current?.page != null && current.page > 0) ||
            (next > 1 && current?.hasMore != true)) return
        if (next == 1 && season.episodes.isNotEmpty()) {
            seasonEpisodes[season.id] = SeasonEpisodeState(episodes = season.episodes, page = 1)
            return
        }
        seasonEpisodes[season.id] = (current ?: SeasonEpisodeState()).copy(loading = true, error = null)
        scope.launch {
            val result = model.repository.episodes(title.id, season.id, next)
            if (vodTitle?.id != title.id) return@launch
            val latest = seasonEpisodes[season.id] ?: return@launch
            seasonEpisodes[season.id] = when (result) {
                is ProviderResult.Success -> {
                    val order = model.repository as? EpisodeOrderSource
                    val episodes = (latest.episodes + result.value.episodes).distinctBy { it.id }
                        .sortedWith(compareBy { order?.episodeNumber(it.id) ?: Int.MAX_VALUE })
                    latest.copy(episodes = episodes,
                        page = next, hasMore = result.value.hasMore, loading = false)
                }
                else -> latest.copy(loading = false,
                    error = "Could not load episodes for this season. Try again.")
            }
        }
    }

    // A newly appended page changes state but must not steal focus from the item
    // the user is scrolling past. Only initial loading/section changes refocus.
    LaunchedEffect(area, section, fullScreen, state is LoadState.Ready, group, vodCategory, vodTitle, seasons, vodLoading,
        navigationVisible.currentState,
        seasonEpisodes[seasons.firstOrNull()?.id]?.episodes?.isNotEmpty(),
        (state as? LoadState.Ready<Catalogue>)?.value?.titles?.any {
            (portalFilteredVod || it.kind == vodKind) &&
                (portalFilteredVod || vodCategory == null || it.categoryId == vodCategory)
        }) {
        if (fullScreen) return@LaunchedEffect
        withFrameNanos { }
        val loaded = (state as? LoadState.Ready<Catalogue>)?.value?.takeIf {
            when (area) {
                "guide" -> model.displaysPage(ContentKind.CHANNEL, group, "", "", it)
                "content" -> vodKind?.let { kind ->
                    model.displaysPage(kind, vodCategory, movieSearch.trim(), movieSort, it)
                } ?: true
                else -> true
            }
        }
        val target = when (area) {
            "menu" -> if (!mainMenuHasFocus) menuFocus else null
            "groups" -> if (section in listOf("TV", "Movies", "Shows") && loaded != null &&
                navigationVisible.currentState) groupsFocus else null
            "guide" -> if (section == "TV" && focusedChannelId == null &&
                (loaded?.let { channelsInGroup(it, group, model.repository is PagedContentRepository).isNotEmpty() } == true ||
                    loaded?.hasMore == true)) guideFocus else null
            "content" -> if (contentHasFocus) null else when (section) {
                "Search" -> searchFocus
                "Movies", "Shows" -> if (loaded != null && (vodTitle != null || loaded.titles.any {
                    (portalFilteredVod || it.kind == vodKind) &&
                        (portalFilteredVod || vodCategory == null || it.categoryId == vodCategory)
                } || loaded.hasMore)) guideFocus else null
                else -> null
            }
            else -> null
        }
        // The selected category can change while an earlier frame is still being committed.
        // Focus only a target that is attached in the current composition.
        try {
            target?.requestFocus()
            if (section == "TV" && area == "guide" && target === guideFocus)
                focusSelectedChannelCategory = false
        } catch (_: IllegalStateException) { }
    }

    // Leaving a detail removes its focused button. Hand focus to the selected
    // category after that button has left the composition, not to a menu icon.
    LaunchedEffect(returnToGroups, vodTitle, area) {
        if (returnToGroups && vodTitle == null && area == "groups") {
            withFrameNanos { }
            try { groupsFocus.requestFocus() } catch (_: IllegalStateException) { }
            returnToGroups = false
        }
    }

    // Returning from the native full-screen player detaches its focused View.
    // Wait for the channel guide to reattach before restoring Compose focus.
    LaunchedEffect(fullScreen) {
        if (!fullScreen && section == "TV" && area == "guide") {
            withFrameNanos { }
            withFrameNanos { }
            composeView.requestFocus()
            try { (focusedRowFocus ?: guideFocus).requestFocus() } catch (_: IllegalStateException) { }
        } else if (!fullScreen && vodTitle != null && area == "content") {
            withFrameNanos { }
            withFrameNanos { }
            composeView.requestFocus()
            try { guideFocus.requestFocus() } catch (_: IllegalStateException) { }
        }
    }

    // Keep focus in the movie pane while the selected category's page loads.
    // The disappearing category cannot hand focus directly to a poster until
    // that poster exists, so use the always-visible sort button in between.
    LaunchedEffect(focusSelectedVodCategory, state, vodCategory) {
        if (!focusSelectedVodCategory) return@LaunchedEffect
        withFrameNanos { }
        val ready = (state as? LoadState.Ready<Catalogue>)?.value?.takeIf {
            vodKind?.let { kind -> model.displaysPage(kind, vodCategory, movieSearch.trim(), movieSort, it) } == true
        }
        val canFocusGrid = ready != null && (ready.hasMore || ready.titles.any {
            (portalFilteredVod || it.kind == vodKind) &&
                (portalFilteredVod || vodCategory == null || it.categoryId == vodCategory)
        })
        val target = if (canFocusGrid || state is LoadState.Message) guideFocus else sortButtonFocus
        try {
            target.requestFocus()
            if (ready != null || state is LoadState.Message) focusSelectedVodCategory = false
        } catch (_: IllegalStateException) { }
    }

    if (fullScreen && source != null) {
        val loadedChannels = (state as? LoadState.Ready<Catalogue>)?.value
            ?.let { channelsInGroup(it, group, model.repository is PagedContentRepository) }.orEmpty()
        val indexedChannels = remember(model.repository, group) {
            (model.repository as? ChannelNavigationSource)?.navigationChannels(group).orEmpty()
        }
        val channels = indexedChannels.ifEmpty { loadedChannels }
        val channelIndex = channels.indexOfFirst { it.id == playingId }
        val playbackTitle = if (section == "TV") {
            channels.firstOrNull { it.id == playingId }?.name
                ?: selectedChannelTitle?.takeIf { it.id == playingId }?.name
        } else {
            val show = vodTitle?.name
            val episodeName = seasonEpisodes.values.asSequence().flatMap { it.episodes.asSequence() }
                .firstOrNull { it.id == playingId }?.name?.takeIf { it.isNotBlank() }
            listOfNotNull(show?.takeIf { it.isNotBlank() },
                episodeName?.takeIf { section == "Shows" && it != show }).joinToString(" — ")
        }
        SamplePlayer(source!!, live = section == "TV",
            title = playbackTitle,
            onChannelUp = { if (channelIndex >= 0)
                channels.getOrNull(channelIndex + 1)?.let { openChannel(it, expandWhenReady = true) } },
            onChannelDown = { if (channelIndex >= 0)
                channels.getOrNull(channelIndex - 1)?.let { openChannel(it, expandWhenReady = true) } },
            episodeId = playingId?.takeIf { section == "Shows" },
            episodeQueue = episodeQueue,
            onEpisodeSelected = { id ->
                if (id != playingId && vodTitle?.kind == ContentKind.SERIES)
                    playVod(Title(id, "", ContentKind.SERIES, ""))
            },
            episode = section == "Shows" && playingId?.startsWith("episode:") == true,
            status = if (resolving) "Loading…" else error,
            onBack = {
                if (resolving) {
                    selectedId = playingId
                    resolving = false
                    expandChannelId = null
                }
                fullScreen = false
            })
        return
    }
    val vodBrowsing = vodKind != null && area == "content"
    val tvBrowsing = section == "TV" && area == "guide"
    navigationVisible.targetState = !vodBrowsing && !tvBrowsing
    val compactMenu = area != "menu"
    val menuWidth by animateDpAsState(if (compactMenu) 68.dp else 190.dp,
        animationSpec = tween(navigationAnimationMillis, easing = FastOutSlowInEasing),
        label = "Main navigation width")
    val navigationEnter = slideInHorizontally(
        animationSpec = tween(navigationAnimationMillis, easing = FastOutSlowInEasing),
        initialOffsetX = { -it }) +
        expandHorizontally(animationSpec = tween(navigationAnimationMillis,
            easing = FastOutSlowInEasing), expandFrom = Alignment.Start) +
        fadeIn(animationSpec = tween(navigationAnimationMillis / 2))
    val navigationExit = slideOutHorizontally(
        animationSpec = tween(navigationAnimationMillis, easing = FastOutSlowInEasing),
        targetOffsetX = { -it }) +
        shrinkHorizontally(animationSpec = tween(navigationAnimationMillis,
            easing = FastOutSlowInEasing), shrinkTowards = Alignment.Start) +
        fadeOut(animationSpec = tween(navigationAnimationMillis / 2,
            delayMillis = navigationAnimationMillis / 2))
    val closeVodDetails = {
        vodTitle = null; focusedEpisodeIndex = -1
        if (highlightedMovieId != null) {
            area = "content"; returnToVodBrowse = true
        } else {
            area = "groups"; returnToGroups = true
        }
    }
    BackHandler(area != "menu") {
        if (movieSortOpen) {
            movieSortOpen = false
            try { sortButtonFocus.requestFocus() } catch (_: IllegalStateException) { }
        } else if (movieSearchOpen) {
            movieSearchOpen = false; movieSearch = ""; movieSearchDraft = ""
            vodKind?.let { kind -> model.loadSection(kind, vodCategory, ordering = movieSort) }
            try { sortButtonFocus.requestFocus() } catch (_: IllegalStateException) { }
        } else
        when (area) {
            "guide" -> area = "groups"
            "groups" -> area = "menu"
            "content" -> if (vodTitle != null) {
                    closeVodDetails()
                }
                else area = if (section == "Movies" || section == "Shows") "groups" else "menu"
        }
    }
    Box(Modifier.fillMaxSize().background(background)) {
    Row(Modifier.fillMaxSize()) {
        AnimatedVisibility(navigationVisible, enter = navigationEnter, exit = navigationExit) {
        Column(Modifier.width(menuWidth).fillMaxHeight().background(panel)
            .onFocusChanged {
                mainMenuHasFocus = it.hasFocus
                // A focused item can report focus once more while AnimatedVisibility
                // removes the navigation. Do not let that stale callback reopen it.
                if (it.hasFocus && navigationVisible.targetState &&
                    !focusSelectedVodCategory && !focusSelectedChannelCategory) area = "menu"
            }
            .focusGroup()
            // The seven actions plus the profile header exceed landscape phone height.
            // Keep the menu's normal Up/Down focus order while allowing touch swipes.
            .verticalScroll(menuScroll)
            .padding(if (compactMenu) 8.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactMenu) 6.dp else 8.dp)) {
                Image(
                    painter = painterResource(
                        if (compactMenu) R.drawable.logo_icon else R.drawable.logo_full_horizontal),
                    contentDescription = "VibeTV", contentScale = ContentScale.Fit,
                    alignment = if (compactMenu) Alignment.Center else Alignment.CenterStart,
                    modifier = Modifier.fillMaxWidth()
                        .padding(bottom = if (compactMenu) 24.dp else 8.dp)
                        .height(if (compactMenu) 40.dp else 34.dp))
                if (compactMenu) {
                    GuideAction("Switch profile", icon = Icons.Default.AccountCircle,
                        compact = true, height = 44.dp, onClick = onSwitchProfile)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.AccountCircle, contentDescription = null,
                                tint = Color.White, modifier = Modifier.size(24.dp))
                            Text(profileName.ifBlank { "Profile" }, color = Color.White,
                                fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                        SwitchProfileLink(onSwitchProfile)
                    }
                }
                Spacer(Modifier.height(if (compactMenu) 20.dp else 16.dp))
                val menu = buildList {
                    add("Search" to Icons.Default.Search)
                    add("TV" to ConnectedMenuIcons.tv)
                    // A partial non-paged VOD result cannot prove a section is empty.
                    // Portal sections have separate server-filtered queries.
                    if (portalFilteredVod || availableVodKinds == null || ContentKind.MOVIE in availableVodKinds.orEmpty() || section == "Movies")
                        add("Movies" to ConnectedMenuIcons.movies)
                    if (portalFilteredVod || availableVodKinds == null || ContentKind.SERIES in availableVodKinds.orEmpty() || section == "Shows")
                        add("Shows" to ConnectedMenuIcons.shows)
                    add("Recordings" to ConnectedMenuIcons.recordings)
                    add("My list" to Icons.Default.Favorite)
                    add("Settings" to Icons.Default.Settings)
                }
                menu.forEach { (item, icon) ->
                    GuideAction(item, selected = section == item,
                        modifier = if (item == section) Modifier.focusRequester(menuFocus) else Modifier,
                        icon = icon, compact = compactMenu, height = 44.dp,
                        onClick = {
                             if (item == "Settings") onProfileSettings() else openSection(item)
                        })
                }
            }
        }
        if (section == "Movies" || section == "Shows") {
            val kind = requireNotNull(vodKind)
            val loaded = state as? LoadState.Ready
            val titles = loaded?.value?.titles?.filter { it.kind == kind }.orEmpty()
            val allCategory = loaded?.value?.categories?.firstOrNull { it.id == "*" }
            AnimatedVisibility(navigationVisible, enter = navigationEnter, exit = navigationExit) {
            Column(Modifier.width(192.dp).fillMaxHeight().background(background)
                .onFocusChanged {
                    vodCategoryHasFocus = it.hasFocus
                    if (it.hasFocus && navigationVisible.targetState && !focusSelectedVodCategory)
                        area = "groups"
                }
                .onPreviewKeyEvent {
                    if (!vodCategoryHasFocus || it.type != KeyEventType.KeyDown) false
                    else when (it.key) {
                        Key.DirectionLeft -> { focusMenuFromCategories(); true }
                        Key.DirectionRight -> { openVodCategory(kind, focusedVodCategory); true }
                        else -> false
                    }
                }
                .focusGroup()
                .padding(start = 10.dp, top = 34.dp, end = 10.dp)) {
                Text(section, color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(12.dp))
                CenteredScrollArea(Modifier.weight(1f).fillMaxWidth()) {
                if ((model.repository as? XtreamContentRepository)?.hasCompleteIndex != false ||
                    (loaded != null && model.displaysPage(kind, vodCategory, movieSearch.trim(), movieSort, loaded.value) &&
                        loaded.value.categories.isEmpty())) {
                    GuideAction(allCategory?.name ?: "All $section", selected = vodCategory == null,
                        modifier = Modifier.onFocusChanged { if (it.isFocused) focusedVodCategory = null }
                            .then(if (vodCategory == null) Modifier.focusRequester(groupsFocus) else Modifier)
                        ) {
                            openVodCategory(kind, null)
                        }
                    }
                loaded?.value?.categories
                    ?.filter { category ->
                        category.id != "*" && if (portalFilteredVod)
                            categoryKinds?.categoryKind(category.id) == kind
                        else vodCategoryVisible(category, kind, loaded.value.titles)
                    }
                    ?.forEach { category ->
                        GuideAction(category.name, selected = vodCategory == category.id,
                            modifier = Modifier.onFocusChanged { if (it.isFocused) focusedVodCategory = category.id }
                                .then(if (vodCategory == category.id) Modifier.focusRequester(groupsFocus) else Modifier)
                            ) {
                            openVodCategory(kind, category.id)
                        }
                    }
                }
            }
            }
        }
        if (section == "TV") {
            val displayed = (state as? LoadState.Ready<Catalogue>)?.takeIf {
                model.displaysPage(ContentKind.CHANNEL, group, "", "", it.value)
            } ?: (state as? LoadState.Message) ?: LoadState.Loading
            when (val loaded = displayed) {
                is LoadState.Ready -> {
                    val catalogue = loaded.value
                    val loadingNext by model.loadingNext.collectAsStateWithLifecycle()
                    val pageFailed by model.pageFailed.collectAsStateWithLifecycle()
                    val channels = catalogue.titles.filter { it.kind == ContentKind.CHANNEL }
                    val visible = channelsInGroup(catalogue, group, model.repository is PagedContentRepository)
                    val allGenre = catalogue.categories.firstOrNull { it.id == "*" }
                    AnimatedVisibility(navigationVisible, enter = navigationEnter, exit = navigationExit) {
                    Column(Modifier.width(192.dp).fillMaxHeight().background(background)
                        .onFocusChanged {
                            channelCategoryHasFocus = it.hasFocus
                            if (it.hasFocus && navigationVisible.targetState && !focusSelectedChannelCategory)
                                area = "groups"
                        }
                        .onPreviewKeyEvent {
                            if (!channelCategoryHasFocus || it.type != KeyEventType.KeyDown) false
                            else when (it.key) {
                                Key.DirectionLeft -> { focusMenuFromCategories(); true }
                                Key.DirectionRight -> { openChannelCategory(focusedChannelCategory); true }
                                else -> false
                            }
                        }
                        .focusGroup()
                        .padding(start = 10.dp, top = 34.dp, end = 10.dp)) {
                        Text("TV", color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(12.dp))
                        CenteredScrollArea(Modifier.weight(1f).fillMaxWidth()) {
                        if ((model.repository as? XtreamContentRepository)?.hasCompleteIndex != false ||
                            catalogue.categories.isEmpty()) {
                            GuideAction(allGenre?.name ?: "All channels", group == null,
                                Modifier.onFocusChanged { if (it.isFocused) focusedChannelCategory = null }
                                    .then(if (group == null) Modifier.focusRequester(groupsFocus) else Modifier)) {
                                openChannelCategory(null)
                            }
                        }
                        catalogue.categories
                            .filterNot { it.id == "*" }
                            .forEach { category ->
                                GuideAction(category.name, group == category.id,
                                    Modifier.onFocusChanged { if (it.isFocused) focusedChannelCategory = category.id }
                                        .then(if (group == category.id) Modifier.focusRequester(groupsFocus) else Modifier)) {
                                    openChannelCategory(category.id)
                                }
                            }
                        }
                    }
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        GuideHeader(source, selectedId?.let { id ->
                            selectedChannelTitle?.takeIf { it.id == id } ?: channels.find { it.id == id }
                        }, resolving, error,
                            selectedId?.let { id -> programmes[id].orEmpty().firstOrNull { it.start <= java.time.Instant.now() && it.end > java.time.Instant.now() } },
                            previewFocus, previewFocusable = previewRequested && source != null,
                            onDown = {
                                composeView.requestFocus()
                                val firstVisible = focusedRowFocus
                                val accepted = try { (firstVisible ?: guideFocus).requestFocus() }
                                    catch (_: IllegalStateException) { false }
                                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                                    "stage=tv.preview.down targetPresent=${firstVisible != null} accepted=$accepted")
                            }) { previewRequested = false; fullScreen = true }
                        var now by remember { mutableStateOf(ZonedDateTime.now()) }
                        LaunchedEffect(Unit) {
                            while (isActive) {
                                now = ZonedDateTime.now()
                                delay(30_000)
                            }
                        }
                        val windowStart = now.withMinute((now.minute / 30) * 30).withSecond(0).withNano(0)
                        val windowEnd = windowStart.plusMinutes(90)
                        Row(Modifier.fillMaxWidth().height(50.dp).background(background), verticalAlignment = Alignment.CenterVertically) {
                            Text(now.format(DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a")),
                                color = accent, fontSize = 14.sp, maxLines = 1,
                                modifier = Modifier.width(266.dp).padding(start = 20.dp))
                            repeat(3) { slot ->
                                Text(windowStart.plusMinutes(slot * 30L).format(DateTimeFormatter.ofPattern("h:mm a")),
                                     color = muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            }
                        }
                        if (visible.isEmpty()) {
                            Text("No channels in this group", color = muted, modifier = Modifier.padding(24.dp))
                            if (catalogue.hasMore) GuideAction(
                                if (loadingNext) "Loading more…" else if (pageFailed) "Retry" else "Load more channels",
                                modifier = Modifier.focusRequester(guideFocus),
                                onClick = { if (!loadingNext) model.loadNextPage() })
                        } else {
                            LaunchedEffect(selectedId, source, resolving) {
                                val id = selectedId ?: return@LaunchedEffect
                                if (focusedChannelId != id || area != "guide") return@LaunchedEffect
                                withFrameNanos { }
                                if (focusedChannelId == id && area == "guide") {
                                    composeView.requestFocus()
                                    try { focusedRowFocus?.requestFocus() } catch (_: IllegalStateException) { }
                                }
                            }
                            LazyColumn(state = guideListState, modifier = Modifier.focusGroup()) {
                                items(visible, key = { it.id }) { title ->
                                    var focused by remember { mutableStateOf(false) }
                                    val rowFocus = remember(title.id) { channelFocus.getOrPut(title.id) { FocusRequester() } }
                                    Row(
                                        Modifier.fillMaxWidth().height(70.dp)
                                             .onPreviewKeyEvent {
                                                if (it.type == KeyEventType.KeyDown && it.key in listOf(
                                                        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight))
                                                    pendingChannelFocus = null
                                                 if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp &&
                                                     title.id == visible.first().id && source != null) {
                                                    previewRequested = true
                                                    scope.launch {
                                                        withFrameNanos { }
                                                        if (previewRequested && !fullScreen && area == "guide") {
                                                            try { previewFocus.requestFocus() } catch (_: IllegalStateException) { }
                                                        }
                                                     }
                                                     true
                                                 } else if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) {
                                                     openChannel(title, expandWhenReady = true)
                                                     true
                                                 } else if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft) {
                                                    area = "groups"
                                                    true
                                                } else false
                                            }
                                             .onFocusChanged {
                                                focused = it.isFocused
                                                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING && it.isFocused)
                                                    Log.d(PORTAL_TAG, "stage=tv.focus location=row index=${visible.indexOf(title)} selected=${title.id == selectedId} ready=${source != null}")
                                                if (focused && pendingChannelFocus != null && pendingChannelFocus != title.id) {
                                                    try { focusedRowFocus?.requestFocus() } catch (_: IllegalStateException) { }
                                                    return@onFocusChanged
                                                }
                                                if (focused) { focusedChannelId = title.id; focusedRowFocus = rowFocus }
                                                if (focused) previewRequested = false
                                                if (focused && title.id == visible.last().id && !pageFailed)
                                                    model.loadNextPage()
                                            }
                                            .focusRequester(rowFocus)
                                            .then(if (title.id == visible.first().id) Modifier.focusRequester(guideFocus) else Modifier)
                                            .clickable { openChannel(title) }
                                            .background(if (focused) focusColor else background),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("${visible.indexOf(title) + 1}",
                                            modifier = Modifier.width(38.dp).padding(start = 12.dp),
                                            color = if (focused) Color.Black else muted)
                                        Box(Modifier.size(38.dp).background(cell, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                                            Text("TV", color = muted, fontSize = 12.sp)
                                        }
                                        Text(title.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                                             color = if (focused) Color.Black else Color.White,
                                             modifier = Modifier.width(190.dp).padding(start = 12.dp))
                                        val entries = programmes[title.id].orEmpty().mapNotNull { programme ->
                                            guideSpan(programme.start, programme.end, windowStart.toInstant(),
                                                windowEnd.toInstant())?.let { programme to it }
                                        }
                                        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                                            val timelineWidth = maxWidth
                                            if (entries.isEmpty()) {
                                                Text("No information", fontSize = 14.sp, maxLines = 1,
                                                    color = if (focused) Color.Black else muted,
                                                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp))
                                            }
                                            entries.forEach { (programme, span) ->
                                                Box(Modifier.offset(x = timelineWidth * span.startFraction)
                                                    .width(timelineWidth * span.widthFraction).fillMaxHeight()
                                                    .padding(1.dp)
                                                    .background(if (focused) focusColor else cell)
                                                    .border(1.dp, if (focused) muted else background),
                                                    contentAlignment = Alignment.CenterStart) {
                                                    Text(programme.title, fontSize = 14.sp, maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        color = if (focused) Color.Black else muted,
                                                        modifier = Modifier.padding(horizontal = 8.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                                if (catalogue.hasMore) item(key = "load-more") {
                                    GuideAction(if (loadingNext) "Loading more…" else if (pageFailed) "Retry" else "Load more channels",
                                        onClick = { if (!loadingNext) model.loadNextPage() })
                                }
                            }
                        }
                    }
                }
                else -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    TvStatusPanel(if (loaded is LoadState.Message) "Could not load channels" else "Loading channels…",
                        (loaded as? LoadState.Message)?.text ?: "Preparing the TV guide",
                        loading = loaded !is LoadState.Message, shape = TvStatusShape.GUIDE,
                        onRetry = if (loaded is LoadState.Message) model::refresh else null,
                        retryModifier = Modifier.focusRequester(guideFocus))
                    if (loaded is LoadState.Message)
                        Button(onClick = onProfileSettings) { Text("Manage playlists") }
                }
            }
        } else {
            val vodBackdrop = if (vodBrowsing) {
                vodTitle ?: (state as? LoadState.Ready<Catalogue>)?.value
                    ?.takeIf { catalogue -> vodKind?.let { kind ->
                        model.displaysPage(kind, vodCategory, movieSearch.trim(), movieSort, catalogue)
                    } == true }
                    ?.titles
                    ?.filter { (portalFilteredVod || it.kind == vodKind) &&
                        (portalFilteredVod || vodCategory == null || it.categoryId == vodCategory) }
                    ?.let { titles -> titles.firstOrNull { it.id == highlightedMovieId } ?: titles.firstOrNull() }
            } else null
            Box(Modifier.weight(1f).fillMaxHeight().then(
                if (vodTitle != null && vodBrowsing) Modifier.pointerInput(vodTitle?.id, highlightedMovieId) {
                    val edge = 48.dp.toPx()
                    val distanceToBack = 96.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.position.x > edge) return@awaitEachGesture
                        var distance = 0f
                        val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            if (over > 0f) {
                                distance = over
                                change.consume()
                            }
                        } ?: return@awaitEachGesture
                        // Vertical details scrolling and leftward episode swipes are not Back.
                        if (distance <= 0f) return@awaitEachGesture
                        val completed = horizontalDrag(dragStart.id) { change ->
                            distance += change.positionChange().x
                            change.consume()
                        }
                        if (completed && distance >= distanceToBack) closeVodDetails()
                    }
                } else Modifier)) {
            if (vodBackdrop?.artworkKey != null) {
                Box(Modifier.fillMaxWidth().height(if (vodTitle != null) 500.dp else 355.dp)) {
                    Artwork(vodBackdrop, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                        0f to background, 0.55f to background.copy(alpha = 0.80f),
                        1f to Color.Transparent)))
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to background.copy(alpha = 0.75f),
                        0.22f to background.copy(alpha = 0.08f),
                        0.50f to background.copy(alpha = 0.30f),
                        0.78f to background.copy(alpha = 0.72f),
                        1f to background)))
                }
            }
            Column(Modifier.fillMaxSize()
                .onFocusChanged {
                    contentHasFocus = it.hasFocus
                    if (it.hasFocus && section in listOf("Movies", "Shows") && area == "groups") area = "content"
                }
                .onPreviewKeyEvent {
                    // An episode row handles Left itself so focus steps one poster
                    // back. In a detail only the first episode (or a non-poster
                    // element) hands Left to the side menu; the browse index is
                    // stale once a title is open.
                    val atStart = if (vodTitle != null) false
                    else focusedPosterIndex == 0 ||
                        (focusedPosterIndex == -2 && (state as? LoadState.Ready<Catalogue>)
                            ?.value?.titles?.none { title -> title.kind == vodKind } == true)
                    if (vodKind != null && area == "content" && !movieSortOpen &&
                        it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft && atStart) {
                        area = "groups"
                        true
                    } else false
                }
                .focusGroup().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(if (vodBrowsing) 10.dp else 18.dp)) {
                if (vodBrowsing && vodTitle == null) {
                    Row(Modifier.fillMaxWidth().focusGroup(), verticalAlignment = Alignment.CenterVertically) {
                        Text(vodCategoryLabel ?: "All $section",
                            fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White,
                            modifier = Modifier.weight(1f))
                        if (vodTitle == null) {
                            if (movieSearchOpen) {
                                 BasicTextField(movieSearchDraft, { movieSearchDraft = it }, singleLine = true,
                                      textStyle = TextStyle(color = Color.White, fontSize = 18.sp),
                                      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                      keyboardActions = KeyboardActions(onSearch = {
                                          submitMovieSearch()
                                          keyboardController?.hide()
                                      }, onDone = {
                                          submitMovieSearch()
                                          keyboardController?.hide()
                                      }),
                                      modifier = Modifier.width(250.dp).focusRequester(movieSearchFocus)
                                          .onPreviewKeyEvent {
                                              if (it.type == KeyEventType.KeyDown && it.key == Key.Enter) {
                                                   submitMovieSearch()
                                                   keyboardController?.hide()
                                                   true
                                              } else if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown) {
                                                   submitMovieSearch()
                                                   movieSearchOpen = false
                                                  scope.launch {
                                                      withFrameNanos { }
                                                      if (area == "content" && vodTitle == null) {
                                                          val hasResults = (state as? LoadState.Ready<Catalogue>)?.value
                                                              ?.titles?.any { title -> title.kind == vodKind } == true
                                                          try { (if (hasResults) guideFocus else sortButtonFocus).requestFocus() }
                                                          catch (_: IllegalStateException) { }
                                                      }
                                                  }
                                                  true
                                             } else false
                                         }
                                         .onFocusChanged { if (it.isFocused) focusedPosterIndex = -1 }
                                        .background(cell, RoundedCornerShape(6.dp)).padding(10.dp))
                                LaunchedEffect(movieSearchOpen, movieSearchDraft, movieSearch, state) {
                                    if (movieSearchOpen && area == "content" && vodTitle == null) {
                                        withFrameNanos { }
                                        try { movieSearchFocus.requestFocus() } catch (_: IllegalStateException) { }
                                    }
                                }
                            }
                            GuideAction("Search $section", modifier = Modifier.width(56.dp)
                                .onFocusChanged { if (it.isFocused) focusedPosterIndex = -1 },
                                icon = Icons.Default.Search, compact = true) {
                                movieSortOpen = false
                                if (movieSearchOpen) {
                                    submitMovieSearch()
                                    movieSearchOpen = false
                                } else {
                                    movieSearchDraft = movieSearch
                                    movieSearchOpen = true
                                }
                            }
                            GuideAction("Sort $section", modifier = Modifier.width(56.dp).focusRequester(sortButtonFocus)
                                .onFocusChanged { if (it.isFocused) focusedPosterIndex = -1 },
                                icon = Icons.Default.Menu, compact = true) {
                                movieSearchOpen = false
                                movieSearchDraft = movieSearch
                                movieSortOpen = !movieSortOpen
                            }
                        }
                    }
                } else Text(section, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                when (section) {
                    "Search" -> {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Search channels, movies, and shows", color = muted, fontSize = 16.sp)
                            BasicTextField(search, { search = it }, singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 20.sp),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                                modifier = Modifier.fillMaxWidth().focusRequester(searchFocus)
                                    .onFocusChanged { if (it.isFocused) keyboardController?.show() }
                                    .onPreviewKeyEvent {
                                        if (it.type == KeyEventType.KeyDown &&
                                            (it.key == Key.Enter || it.key == Key.DirectionDown))
                                            keyboardController?.hide()
                                        false
                                    }
                                    .background(cell, RoundedCornerShape(6.dp)).padding(16.dp))
                            val results = searchResults
                            when {
                                search.isBlank() -> Text("Type a title to find channels, movies and shows.", color = muted)
                                else -> {
                                    SearchGroupResult("Channels", results.channels, ::openSearchResult)
                                    val loadMoreVod = {
                                        if (!searchResults.movies.loading && searchResults.movies.hasMore) {
                                            searchResults = searchResults.copy(
                                                movies = searchResults.movies.copy(loading = true),
                                                shows = searchResults.shows.copy(loading = true))
                                            searchVodPage++
                                        }
                                    }
                                    SearchGroupResult("Movies", results.movies, ::openSearchResult, loadMoreVod)
                                    SearchGroupResult("Shows", results.shows, ::openSearchResult, loadMoreVod)
                                }
                            }
                        }
                    }
                    "Movies", "Shows" -> {
                        val kind = requireNotNull(vodKind)
                        val loaded = (state as? LoadState.Ready<Catalogue>)?.takeIf {
                            model.displaysPage(kind, vodCategory, movieSearch.trim(), movieSort, it.value)
                        }
                        val loadingNext by model.loadingNext.collectAsStateWithLifecycle()
                        val pageFailed by model.pageFailed.collectAsStateWithLifecycle()
                        val gridState = key(section, vodCategory, movieSearch, movieSort) { rememberLazyGridState() }
                        val rowState = key(section, vodCategory, movieSearch, movieSort) { rememberLazyListState() }
                        var lastAutoCount by remember(section, vodCategory, movieSearch, movieSort) { mutableIntStateOf(-1) }
                        var autoFetchesAtCount by remember(section, vodCategory, movieSearch, movieSort) { mutableIntStateOf(0) }
                        var footerFocused by remember(section, vodCategory, movieSearch, movieSort) { mutableStateOf(false) }
                        var previousPosterCount by remember(section, vodCategory, movieSearch, movieSort) { mutableIntStateOf(0) }
                        var appendedFocusId by remember(section, vodCategory, movieSearch, movieSort) { mutableStateOf<String?>(null) }
                        val appendedFocus = remember(section, vodCategory, movieSearch, movieSort) { FocusRequester() }
                        if (loaded == null) {
                            val failure = state as? LoadState.Message
                            val loading = state is LoadState.Loading
                            TvStatusPanel(if (loading) "Loading $section…" else "Could not load $section",
                                failure?.text ?: if (loading)
                                    "${vodCategoryLabel ?: "All $section"} • preparing titles"
                                else "The selected page is no longer available. Retry loading it.",
                                loading = loading,
                                onRetry = if (loading) null else {{
                                    model.loadSection(kind, vodCategory, force = true,
                                        query = movieSearch.trim(), ordering = movieSort)
                                }},
                                retryModifier = Modifier.focusRequester(guideFocus))
                        } else if (vodTitle != null) {
                            val title = vodDetailTitle?.takeIf { it.id == vodTitle?.id } ?: vodTitle!!
                            val firstEpisode = seasons.firstOrNull()?.let { seasonEpisodes[it.id]?.episodes?.firstOrNull() }
                            val detailListState = key(title.id) { rememberLazyListState() }
                            val heroFocus = remember(title.id) { FocusRequester() }
                            var heroFocused by remember(title.id) { mutableStateOf(false) }
                            LaunchedEffect(title.id, firstEpisode?.id) {
                                withFrameNanos { }
                                detailListState.scrollToItem(0)
                            }
                            LazyColumn(Modifier.fillMaxSize(), state = detailListState,
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                                contentPadding = PaddingValues(bottom = 24.dp)) {
                                item(key = "hero") {
                                    Column(Modifier.fillMaxWidth().heightIn(min = 290.dp).padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Column(Modifier.fillMaxWidth()
                                            .focusRequester(if (title.kind == ContentKind.SERIES && firstEpisode == null)
                                                guideFocus else heroFocus)
                                            .onFocusChanged {
                                                heroFocused = it.isFocused
                                                if (it.isFocused) {
                                                    focusedEpisodeIndex = -1
                                                    scope.launch { detailListState.scrollToItem(0) }
                                                }
                                            }
                                            .semantics { contentDescription = if (title.kind == ContentKind.SERIES)
                                                "Show details" else "Movie details" }
                                            .focusable(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Text(title.name, color = if (heroFocused) accent else Color.White,
                                                fontSize = 28.sp, fontWeight = FontWeight.Bold)
                                            val summary = listOfNotNull(title.year?.toString(),
                                                seasons.takeIf { title.kind == ContentKind.SERIES && it.isNotEmpty() }
                                                    ?.let { "${it.size} ${if (it.size == 1) "season" else "seasons"}" })
                                            if (summary.isNotEmpty()) Text(summary.joinToString("  •  "), color = muted)
                                            title.description?.let { Text(it, color = muted) }
                                            if (title.genres.isNotEmpty())
                                                Text("Genres: ${title.genres.joinToString(", ")}", color = muted)
                                            title.rating?.let { Text("Rating: $it", color = muted) }
                                            title.director?.let { Text("Director: $it", color = muted) }
                                            if (title.actors.isNotEmpty())
                                                Text("Cast: ${title.actors.joinToString(", ")}", color = muted)
                                            title.country?.let { Text("Country: $it", color = muted) }
                                            title.duration?.let { Text("Runtime: $it", color = muted) }
                                            error?.let { Text(it, color = muted) }
                                            if (resolving) Text("Loading video…", color = muted)
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        if (title.kind == ContentKind.MOVIE) {
                                            GuideAction("Play movie", modifier = Modifier.width(220.dp)
                                                .focusRequester(guideFocus).focusProperties { up = heroFocus }
                                                .onFocusChanged { if (it.isFocused) focusedEpisodeIndex = -1 }) {
                                                playVod(title)
                                            }
                                        } else if (firstEpisode != null) {
                                            GuideAction("Play S${seasons.first().number} E1",
                                                modifier = Modifier.width(220.dp).focusRequester(guideFocus)
                                                    .focusProperties { up = heroFocus }
                                                    .onFocusChanged { if (it.isFocused) focusedEpisodeIndex = -1 }) {
                                                playFirstEpisode()
                                            }
                                        }
                                    }
                                }
                                if (title.kind == ContentKind.SERIES) {
                                    if (vodLoading) item { TvInlineStatus("Loading seasons…", loading = true) }
                                    vodError?.let { message -> item { TvInlineStatus(message, loading = false) } }
                                    items(seasons, key = { it.id }) { season ->
                                        LaunchedEffect(title.id, season.id) {
                                            if (seasonEpisodes[season.id] == null) loadEpisodes(title, season, 1)
                                        }
                                        val page = seasonEpisodes[season.id]
                                        val episodeFocus = remember(season.id) { mutableMapOf<Int, FocusRequester>() }
                                        val episodeRow = rememberLazyListState()
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("Season ${season.number}", color = Color.White, fontSize = 20.sp)
                                            if (page?.loading == true && page.episodes.isEmpty())
                                                TvInlineStatus("Loading episodes…", loading = true)
                                            if (page?.error != null && page.episodes.isEmpty())
                                                TvInlineStatus(page.error, loading = false,
                                                    retryLabel = "Retry Season ${season.number}",
                                                    onRetry = { loadEpisodes(title, season, 1) })
                                            if (page?.episodes?.isNotEmpty() == true) {
                                                LazyRow(state = episodeRow,
                                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)) {
                                                    items(page.episodes.size, key = { page.episodes[it].id }) { index ->
                                                        val episode = page.episodes[index]
                                                         EpisodePoster(episode.copy(artworkKey = episode.artworkKey ?: title.artworkKey),
                                                             index + 1, Modifier.width(215.dp)
                                                                 .onPreviewKeyEvent { event ->
                                                                     if (event.type != KeyEventType.KeyDown ||
                                                                         event.key !in listOf(Key.DirectionLeft, Key.DirectionRight))
                                                                         return@onPreviewKeyEvent false
                                                                     val wrapTo = when {
                                                                         event.key == Key.DirectionLeft && index == 0 ->
                                                                             page.episodes.lastIndex
                                                                         event.key == Key.DirectionRight &&
                                                                             index == page.episodes.lastIndex &&
                                                                             !page.hasMore -> 0
                                                                         else -> return@onPreviewKeyEvent false
                                                                     }
                                                                     scope.launch {
                                                                         episodeRow.scrollToItem(wrapTo)
                                                                         withFrameNanos { }
                                                                         try { episodeFocus[wrapTo]?.requestFocus() }
                                                                         catch (_: IllegalStateException) { }
                                                                     }
                                                                     true
                                                                 }
                                                                 .focusRequester(episodeFocus.getOrPut(index) { FocusRequester() })
                                                                 .onFocusChanged { if (it.isFocused) focusedEpisodeIndex = index }) {
                                                            playVod(episode)
                                                        }
                                                    }
                                                    if (page.hasMore || page.error != null || page.loading) {
                                                        item(key = "more") {
                                                            if (page.loading) TvInlineStatus("Loading more episodes…", loading = true)
                                                            else GuideAction(if (page.error != null) "Retry" else "Load more",
                                                                modifier = Modifier.width(160.dp)
                                                                    .onFocusChanged { if (it.isFocused) focusedEpisodeIndex = -1 },
                                                                onClick = { loadEpisodes(title, season, page.page + 1) })
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                 item(key = "back") {
                                     GuideAction("Back to $section", modifier = Modifier.width(220.dp)) {
                                        closeVodDetails()
                                     }
                                 }
                            }
                        } else {
                            val allTitles = loaded.value.titles.filter { portalFilteredVod || it.kind == kind }
                            val titles = allTitles.filter {
                                portalFilteredVod || vodCategory == null || it.categoryId == vodCategory
                            }
                            val otherKindOnly = !portalFilteredVod && vodCategory != null && titles.isEmpty() &&
                                loaded.value.titles.any {
                                    it.kind != kind && it.categoryId == vodCategory
                                }
                            val otherSection = if (kind == ContentKind.MOVIE) "Shows" else "Movies"
                            val highlighted = titles.firstOrNull { it.id == highlightedMovieId } ?: titles.firstOrNull()
                            val returnFocus = remember(section, vodCategory) { FocusRequester() }
                            LaunchedEffect(returnToVodBrowse, titles.size) {
                                if (returnToVodBrowse && titles.isNotEmpty()) {
                                    val index = titles.indexOfFirst { it.id == highlightedMovieId }.coerceAtLeast(0)
                                    if (vodBrowsing) rowState.scrollToItem(index) else gridState.scrollToItem(index)
                                    withFrameNanos { }
                                    try { returnFocus.requestFocus() } catch (_: IllegalStateException) { }
                                    returnToVodBrowse = false
                                }
                            }
                            if (vodBrowsing && highlighted != null) {
                                Box(Modifier.fillMaxWidth().height(120.dp)) {
                                    Column(Modifier.align(Alignment.TopStart).fillMaxWidth(0.62f).padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(highlighted.name, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                                            color = Color.White, maxLines = 1)
                                        highlighted.year?.let { Text("$it", fontSize = 14.sp, color = muted) }
                                        highlighted.description?.let {
                                            Text(it, color = muted, fontSize = 13.sp, maxLines = 2)
                                        }
                                    }
                                }
                            }
                            if (vodBrowsing && titles.isNotEmpty()) {
                                val position = highlighted?.let { titles.indexOf(it) + 1 } ?: 1
                                val totalTitles = loaded.value.totalItems
                                    ?.let { maxOf(it, titles.size) } ?: titles.size
                                val countLabel = if (portalFilteredVod && vodCategory == null)
                                    "${titles.size} ${section.lowercase()} loaded"
                                else "$position / $totalTitles ${section.lowercase()}"
                                Text(countLabel,
                                    color = muted, fontSize = 14.sp,
                                    modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)
                                        .background(background.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                            LaunchedEffect(section, vodCategory, titles.size) {
                                if (footerFocused && titles.size > previousPosterCount) {
                                    val next = previousPosterCount
                                    appendedFocusId = titles[next].id
                                    if (vodBrowsing) rowState.scrollToItem(next) else gridState.scrollToItem(next)
                                    withFrameNanos { }
                                    try { appendedFocus.requestFocus() } catch (_: IllegalStateException) { }
                                }
                                previousPosterCount = titles.size
                            }
                            // All VOD pages can contain only the other kind (or
                            // duplicates). Keep scanning while the viewport needs
                            // posters; each batch is bounded by the view model.
                            val scanMixedAll = portalFilteredVod && vodCategory == null
                            val canPrefetch = !otherKindOnly && loaded.value.hasMore && !loadingNext && !pageFailed &&
                                (scanMixedAll || lastAutoCount != titles.size || autoFetchesAtCount < 2)
                            LaunchedEffect(section, vodCategory, titles.size, canPrefetch, gridState, rowState) {
                                if (lastAutoCount != titles.size) {
                                    lastAutoCount = titles.size
                                    autoFetchesAtCount = 0
                                }
                                if (titles.isEmpty()) {
                                    if (canPrefetch) {
                                        autoFetchesAtCount++
                                        model.loadNextPage()
                                    }
                                } else {
                                    snapshotFlow {
                                        if (vodBrowsing) {
                                            val layout = rowState.layoutInfo
                                            nearVodEnd(layout.visibleItemsInfo.lastOrNull()?.index ?: -1,
                                                layout.visibleItemsInfo.size, 1, titles.size)
                                        } else {
                                            val layout = gridState.layoutInfo
                                            nearVodEnd(layout.visibleItemsInfo.lastOrNull()?.index ?: -1,
                                                layout.visibleItemsInfo.size, layout.maxSpan, titles.size)
                                        }
                                    }.collect { nearEnd ->
                                        if (nearEnd && canPrefetch) {
                                            autoFetchesAtCount++
                                            model.loadNextPage()
                                        }
                                    }
                                }
                            }
                            if (titles.isEmpty()) {
                                Text(when {
                                    loadingNext -> "Loading more $section…"
                                    otherKindOnly -> "This page contains ${otherSection.lowercase()}, not ${section.lowercase()}. Try $otherSection or load another page."
                                    movieSearch.isNotBlank() -> "No matching ${section.lowercase()}"
                                    else -> "No $section on this page"
                                }, color = muted)
                                if (loaded.value.hasMore)
                                    GuideAction(if (loadingNext) "Loading more…" else if (pageFailed) "Retry" else "Load more",
                                        modifier = Modifier.focusRequester(guideFocus)
                                            .onFocusChanged { if (it.isFocused) focusedPosterIndex = -2 },
                                        onClick = { if (!loadingNext) model.loadNextPage() })
                            }
                            else {
                                if (vodBrowsing) {
                                    BoxWithConstraints(Modifier.fillMaxSize()) {
                                        // VOD cards contain only artwork; leave room for focus scale and padding.
                                        val cardWidth = minOf(190.dp, (maxHeight - 32.dp).coerceAtLeast(80.dp) * 0.70f)
                                        LazyRow(state = rowState, modifier = Modifier.fillMaxSize().focusGroup(),
                                            contentPadding = PaddingValues(12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                            items(titles.size, key = { titles[it].id }) { index ->
                                                val title = titles[index]
                                                 PosterCard(title, Modifier.width(cardWidth)
                                                     .then(if (title.id == highlightedMovieId) Modifier.focusRequester(returnFocus) else Modifier)
                                                    .then(if (index == 0) Modifier.focusRequester(guideFocus) else Modifier)
                                                    .then(if (title.id == appendedFocusId) Modifier.focusRequester(appendedFocus) else Modifier)
                                                    .onFocusChanged { if (it.isFocused) {
                                                        footerFocused = false; highlightedMovieId = title.id
                                                        focusedPosterIndex = index; area = "content"
                                                } }, showDetails = false) {
                                                focusedEpisodeIndex = -1; vodTitle = title
                                            }
                                            }
                                            if (loaded.value.hasMore || loadingNext || footerFocused) {
                                                item(key = "load-more") {
                                                    GuideAction(when {
                                                        loadingNext -> "Loading more…"
                                                        !loaded.value.hasMore -> "End of $section"
                                                        pageFailed -> "Retry"
                                                        else -> "Load more"
                                                    }, modifier = Modifier.width(150.dp).onFocusChanged {
                                                        footerFocused = it.isFocused
                                                        if (it.isFocused) focusedPosterIndex = -2
                                                    }, onClick = { if (loaded.value.hasMore && !loadingNext) model.loadNextPage() })
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    LazyVerticalGrid(columns = GridCells.Adaptive(130.dp), state = gridState,
                                        modifier = Modifier.fillMaxSize().focusGroup(),
                                        contentPadding = PaddingValues(8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                                        verticalArrangement = Arrangement.spacedBy(18.dp)) {
                                        gridItemsIndexed(titles, key = { _, title -> title.id }) { index, title ->
                                             PosterCard(title, Modifier.fillMaxWidth()
                                                 .then(if (title.id == highlightedMovieId) Modifier.focusRequester(returnFocus) else Modifier)
                                                .then(if (index == 0) Modifier.focusRequester(guideFocus) else Modifier)
                                                .then(if (title.id == appendedFocusId) Modifier.focusRequester(appendedFocus) else Modifier)
                                                .onFocusChanged { if (it.isFocused) {
                                                    footerFocused = false; highlightedMovieId = title.id
                                                } }) {
                                                focusedEpisodeIndex = -1; vodTitle = title
                                            }
                                        }
                                        if (loaded.value.hasMore || loadingNext || footerFocused) {
                                            item(key = "load-more") {
                                                GuideAction(when {
                                                    loadingNext -> "Loading more…"
                                                    !loaded.value.hasMore -> "End of $section"
                                                    pageFailed -> "Retry"
                                                    else -> "Load more"
                                                }, modifier = Modifier.onFocusChanged { footerFocused = it.isFocused },
                                                    onClick = { if (loaded.value.hasMore && !loadingNext) model.loadNextPage() })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> Text("No ${section.lowercase()} yet", color = muted)
                }
            }
            }
        }
    }
    if (vodBrowsing && vodTitle == null && movieSortOpen) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            Column(Modifier.width(maxWidth * 0.20f).fillMaxHeight()
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft) {
                        movieSortOpen = false
                        try { sortButtonFocus.requestFocus() } catch (_: IllegalStateException) { }
                        true
                    } else false
                }
                .background(panel)
                .padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Sort $section", color = Color.White, fontSize = 22.sp,
                    modifier = Modifier.padding(bottom = 18.dp))
                listOf("added" to "Last added", "rating" to "Rating", "name" to "Name")
                    .forEachIndexed { index, (value, label) ->
                        GuideAction("${if (movieSort == value) "◉" else "○"}  $label",
                            selected = movieSort == value,
                            modifier = if (index == 0) Modifier.focusRequester(movieSortFocus) else Modifier) {
                            movieSort = value; highlightedMovieId = null; movieSortOpen = false
                            model.loadSection(requireNotNull(vodKind), vodCategory,
                                query = movieSearch.trim(), ordering = movieSort)
                            try { sortButtonFocus.requestFocus() } catch (_: IllegalStateException) { }
                        }
                    }
            }
        }
        LaunchedEffect(movieSortOpen) {
            try { movieSortFocus.requestFocus() } catch (_: IllegalStateException) { }
        }
    }
        // Shown only when re-authentication takes long enough to be noticeable.
        AnimatedVisibility(recoveryBannerVisible) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(
                    Modifier.padding(top = 24.dp)
                        .background(accent, RoundedCornerShape(8.dp))
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Text("Reconnecting to portal…", color = Color.White, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun SearchGroupResult(label: String, state: SearchGroupState, onSelect: (Title) -> Unit,
    onLoadMore: (() -> Unit)? = null) {
    Text(label, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 8.dp))
    if (state.loading && state.titles.isEmpty())
        TvInlineStatus("Preparing $label search results…", loading = true)
    state.message?.let { TvInlineStatus(it, loading = false) }
    val rowState = rememberLazyListState()
    LaunchedEffect(rowState, state.titles.size, state.hasMore, state.loading) {
        if (onLoadMore != null && state.hasMore && !state.loading) {
            if (state.titles.isEmpty()) {
                onLoadMore()
            } else {
                snapshotFlow {
                    rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == state.titles.lastIndex
                }.collect { if (it) onLoadMore() }
            }
        }
    }
    if (state.titles.isNotEmpty()) {
        LazyRow(Modifier.fillMaxWidth().semantics { contentDescription = "$label search results" }.focusGroup(),
            state = rowState,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            items(state.titles.size, key = { state.titles[it].id }) { index ->
                val title = state.titles[index]
                SearchResultCard(title, onFocus = {
                    if (index == state.titles.lastIndex && state.hasMore && !state.loading)
                        onLoadMore?.invoke()
                }) {
                    onSelect(title)
                }
            }
        }
    } else if (!state.loading && state.message == null) {
        Text(if (state.hasMore) "No ${label.lowercase()} on this page yet"
            else "No ${label.lowercase()} found", color = muted, fontSize = 14.sp)
    }
    if (state.hasMore && !state.loading && onLoadMore != null && state.titles.isEmpty())
        GuideAction("Load more results", modifier = Modifier.width(200.dp), onClick = onLoadMore)
}

@Composable
private fun SearchResultCard(title: Title, onFocus: () -> Unit, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val channel = title.kind == ContentKind.CHANNEL
    Box(Modifier.width(if (channel) 190.dp else 140.dp)
        .bringIntoViewRequester(bringIntoView).onFocusChanged {
        focused = it.isFocused
        if (it.isFocused) {
            scope.launch { bringIntoView.bringIntoView() }
            onFocus()
        }
    }
        .semantics { contentDescription = title.name }
        .background(if (focused) focusColor else cell, RoundedCornerShape(6.dp))
        .clickable(onClick = onClick).focusable()) {
        Column {
            Artwork(title, Modifier.fillMaxWidth().height(if (channel) 76.dp else 210.dp),
                contentScale = if (channel) ContentScale.Crop else ContentScale.Fit)
            Text(title.name, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                maxLines = if (channel) 1 else Int.MAX_VALUE,
                fontSize = 14.sp, color = if (focused) Color.Black else Color.White)
        }
    }
}

@Composable
private fun EpisodePoster(episode: Title, number: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TouchCard(onClick = onClick, modifier = modifier.semantics { contentDescription = "Episode $number: ${episode.name}" }) {
        Column {
            Artwork(episode, Modifier.fillMaxWidth().aspectRatio(1.7f))
            Text(episode.name, modifier = Modifier.fillMaxWidth().padding(8.dp),
                maxLines = 1, fontSize = 14.sp)
        }
    }
}

@Composable
private fun GuideAction(label: String, selected: Boolean = false, modifier: Modifier = Modifier,
    icon: ImageVector? = null, compact: Boolean = false, height: Dp = 48.dp, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().height(height)
        .then(if (compact) Modifier.semantics { contentDescription = label } else Modifier)
        .onFocusChanged { focused = it.isFocused }
        .background(if (focused) focusColor else if (selected) cell else Color.Transparent, RoundedCornerShape(5.dp))
        .clickable(onClick = onClick).focusable().padding(horizontal = 12.dp),
        contentAlignment = if (compact) Alignment.Center else Alignment.CenterStart) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null) Icon(icon, contentDescription = null,
                tint = if (focused) Color.Black else Color.White, modifier = Modifier.size(20.dp))
            if (!compact) Text(label, fontSize = 16.sp, color = if (focused) Color.Black else Color.White)
        }
    }
}

@Composable
private fun SwitchProfileLink(onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(32.dp)
        .semantics { contentDescription = "Switch profile" }
        .onFocusChanged { focused = it.isFocused }
        .background(if (focused) focusColor else Color.Transparent, RoundedCornerShape(5.dp))
        .clickable(onClick = onClick).focusable().padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart) {
        Text("Switch profile", color = if (focused) Color.Black else muted, fontSize = 12.sp)
    }
}

@Composable
private fun GuideHeader(source: PlaybackSource?, title: Title?, resolving: Boolean, error: String?,
    programme: Programme?, previewFocus: FocusRequester, previewFocusable: Boolean,
    onDown: () -> Unit, onExpand: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(205.dp).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        var focused by remember { mutableStateOf(false) }
        Box(Modifier.width(310.dp).fillMaxHeight().focusRequester(previewFocus)
            .focusProperties { canFocus = previewFocusable }
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown) {
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=tv.preview.down received=true")
                    onDown()
                    true
                } else false
            }
            .semantics { contentDescription = "Expand TV preview" }
            .clickable(enabled = source != null, onClick = onExpand)
            .background(if (focused) focusColor else Color.Black, RoundedCornerShape(8.dp))
            .padding(if (focused) 3.dp else 0.dp)) {
            if (source != null) ChannelPreview(source)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title?.name ?: "Select a channel", fontSize = 23.sp, fontWeight = FontWeight.Medium, color = Color.White)
            Text(error ?: if (resolving) "Connecting…" else programme?.title ?: "No programme information", color = muted, fontSize = 16.sp)
            programme?.let {
                val format = DateTimeFormatter.ofPattern("h:mm a").withZone(ZoneId.systemDefault())
                Text("${format.format(it.start)} – ${format.format(it.end)}", color = muted, fontSize = 14.sp)
            }
            Text("Press Right or OK again on the channel, or Up then OK on the preview, for full screen",
                color = muted, fontSize = 12.sp)
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun ChannelPreview(source: PlaybackSource) {
    val context = LocalContext.current
    val player = remember(source) {
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(source.headers)
        ExoPlayer.Builder(context).setMediaSourceFactory(
            DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))
        ).build().apply { setMediaItem(MediaItem.fromUri(source.uri)); prepare() }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleStartEffect(player) {
        player.playWhenReady = true
        onStopOrDispose { player.playWhenReady = false }
    }
    AndroidView(factory = { viewContext ->
        PlayerView(viewContext).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            useTransparentSubtitles()
            this.player = player
            useController = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }, update = { it.player = player }, onRelease = { it.player = null }, modifier = Modifier.fillMaxSize())
}
