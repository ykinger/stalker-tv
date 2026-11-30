package com.ykinger.vibetv.ui

import com.ykinger.vibetv.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.Base64

internal data class XtreamPreparationProgress(
    val stage: String = "Verifying playlist",
    val channels: Int = 0,
    val movies: Int = 0,
    val shows: Int = 0,
    val complete: Boolean = false,
)

/** Xtream panels generally return whole lists; expose bounded pages from a per-session cache. */
internal class XtreamContentRepository(
    private val playlist: XtreamPlaylist,
    private val client: XtreamClient,
    private val vodIndex: XtreamVodIndex? = null,
) : SearchContentRepository, ChannelNavigationSource, EpisodeOrderSource, VodMetadataSource, VodCategoryKindSource {
    private data class Library(val categories: List<Category>, val titles: List<Title>)
    private val mutex = Mutex()
    private val detailMutex = Mutex()
    private val indexScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var indexBuild: Deferred<Unit>? = null
    private val categoryCache = mutableMapOf<ContentKind, List<Category>>()
    private val detailCache = mutableMapOf<String, JSONObject>()
    private val libraries = mutableMapOf<Pair<ContentKind, String?>, Library>()
    private val extensions = mutableMapOf<String, String>()
    private val episodeNumbers = mutableMapOf<String, Int>()
    private val episodePages = mutableMapOf<String, Map<String, List<Title>>>()
    val hasCompleteIndex get() = vodIndex?.isPrepared == true

    private suspend fun <T> safe(block: suspend () -> ProviderResult<T>): ProviderResult<T> = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ProviderResult.Failure("Provider request failed. Check your connection and retry.")
    }

    private fun validText(value: String): String? =
        value.trim().takeUnless { it.isEmpty() || it == "null" || it == "0" }

    private suspend fun categories(kind: ContentKind, action: String): List<Category> {
        categoryCache[kind]?.let { return it }
        val categories = mutableListOf<Category>()
        val seen = mutableSetOf<String>()
        client.requestRows(playlist, action, setOf("category_id", "category_name"),
            onRetry = { categories.clear(); seen.clear() }) { row ->
            val id = validText(row["category_id"].orEmpty()) ?: return@requestRows
            if (seen.add(id)) categories.add(
                Category("${kind.name.lowercase()}:$id", row["category_name"].orEmpty().ifBlank { "Other" }))
        }
        return categories.also { categoryCache[kind] = it }
    }

    /** Failed requests are not cached, so browsing can retry them. */
    suspend fun prefetchVodCategories() {
        for ((kind, action) in listOf(ContentKind.MOVIE to "get_vod_categories",
            ContentKind.SERIES to "get_series_categories")) {
            try {
                mutex.withLock { categories(kind, action) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A valid playlist remains usable even if a category request fails.
            }
        }
    }

    private suspend fun library(kind: ContentKind, category: String? = null, firstCategory: Boolean = false,
        onRows: ((Int) -> Unit)? = null): Library = mutex.withLock {
        val (categoriesAction, titlesAction, idField) = when (kind) {
            ContentKind.CHANNEL -> Triple("get_live_categories", "get_live_streams", "stream_id")
            ContentKind.MOVIE -> Triple("get_vod_categories", "get_vod_streams", "stream_id")
            ContentKind.SERIES -> Triple("get_series_categories", "get_series", "series_id")
            else -> error("Unsupported content kind")
        }
        val categories = categories(kind, categoriesAction)
        val selected = category ?: if (firstCategory) categories.firstOrNull()?.id else null
        if (selected != null) require(selected.startsWith("${kind.name.lowercase()}:") &&
            categories.any { it.id == selected })
        val key = kind to selected
        libraries[key]?.let { return@withLock it }
        if (kind == ContentKind.CHANNEL && vodIndex?.isPrepared == true)
            libraries[kind to null]?.let { return@withLock it }
        val loadedExtensions = mutableMapOf<String, String>()
        val seen = mutableSetOf<String>()
        val titles = mutableListOf<Title>()
        client.requestRows(playlist, titlesAction, setOf(idField, "name", "category_id",
            "container_extension", "cover", "stream_icon", "rating", "rating_imdb", "imdb_rating",
            "rating_5"),
            selected?.let { mapOf("category_id" to it.substringAfter(':')) } ?: emptyMap(),
            onRetry = { loadedExtensions.clear(); seen.clear(); titles.clear() }) { row ->
            val raw = validText(row[idField].orEmpty()) ?: return@requestRows
            val id = "${kind.name.lowercase()}:$raw"
            if (!seen.add(id)) return@requestRows
            validText(row["container_extension"].orEmpty())?.let { loadedExtensions[id] = it }
            titles.add(Title(id, row["name"].orEmpty().ifBlank { "Title $raw" }, kind,
                "${kind.name.lowercase()}:${row["category_id"].orEmpty()}",
                artworkKey = validText(row[if (kind == ContentKind.SERIES) "cover" else "stream_icon"].orEmpty()),
                rating = xtreamRating(row)))
            if (titles.size % 500 == 0) onRows?.invoke(titles.size)
        }
        extensions.putAll(loadedExtensions)
        Library(categories, titles).also { libraries[key] = it }
    }

    override suspend fun catalogue(): ProviderResult<Catalogue> = loadPage(ContentKind.CHANNEL, null, 1)
    override suspend fun loadPage(kind: ContentKind, categoryId: String?, page: Int): ProviderResult<Catalogue> =
        loadPage(kind, categoryId, page, "", "")

    override suspend fun loadPage(kind: ContentKind, categoryId: String?, page: Int,
        search: String, sort: String): ProviderResult<Catalogue> = safe {
        require(page > 0)
        if (categoryId == null && hasCompleteIndex) {
            val index = requireNotNull(vodIndex)
            val start = ((page.toLong() - 1) * PAGE_SIZE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val result = withContext(Dispatchers.IO) {
                index.page(kind, search, sort, start, PAGE_SIZE)
            }
            val categories = mutex.withLock {
                categoryCache[kind] ?: index.cachedCategories(kind).also { categoryCache[kind] = it }
            }
            return@safe ProviderResult.Success(Catalogue(categories, result.titles,
                start.toLong() + result.titles.size < result.total, result.total))
        }
        val data = library(kind, categoryId, firstCategory = true)
        val selected = categoryId ?: data.categories.firstOrNull()?.id
        val filtered = data.titles.filter {
            (selected == null || it.categoryId == selected) &&
                it.name.contains(search.trim(), ignoreCase = true)
        }.let { titles -> when (sort) {
            "name" -> titles.sortedBy { it.name.lowercase() }
            "rating" -> titles.sortedWith(compareByDescending<Title> { ratingScore(it.rating) })
            else -> titles
        } }
        val start = ((page.toLong() - 1) * PAGE_SIZE).coerceAtMost(filtered.size.toLong()).toInt()
        val end = (start + PAGE_SIZE).coerceAtMost(filtered.size)
        ProviderResult.Success(Catalogue(data.categories, filtered.subList(start, end), end < filtered.size,
            filtered.size))
    }

    override suspend fun searchChannels(query: String, limit: Int): ProviderResult<SearchBatch> = safe {
        val matches = library(ContentKind.CHANNEL).titles.filter { it.name.contains(query.trim(), true) }
        ProviderResult.Success(SearchBatch(matches.take(limit), matches.size > limit))
    }

    private suspend fun buildVodIndex(index: XtreamVodIndex,
        onProgress: (ContentKind, Int) -> Unit = { _, _ -> }) {
        for ((kind, action, idField) in listOf(
            Triple(ContentKind.MOVIE, "get_vod_streams", "stream_id"),
            Triple(ContentKind.SERIES, "get_series", "series_id"))) {
            var rows = 0
            onProgress(kind, 0)
            client.requestRows(playlist, action,
                setOf(idField, "name", "category_id", "container_extension", "cover", "stream_icon",
                    "rating", "rating_imdb", "imdb_rating", "rating_5"),
                onRetry = { rows = 0; onProgress(kind, 0) },
                onStart = { index.begin(kind) },
                onComplete = { index.commit() },
                onParseFailure = { index.rollback() },
                maxBytes = 256L * 1024L * 1024L, maxRows = 500_000) { row ->
                rows++
                if (rows % 500 == 0) onProgress(kind, rows)
                val raw = validText(row[idField].orEmpty()) ?: return@requestRows
                val id = "${kind.name.lowercase()}:$raw"
                val title = Title(id, row["name"].orEmpty().ifBlank { "Title $raw" }, kind,
                    "${kind.name.lowercase()}:${row["category_id"].orEmpty()}",
                    artworkKey = validText(row[if (kind == ContentKind.SERIES) "cover" else "stream_icon"].orEmpty()),
                    rating = xtreamRating(row))
                index.add(title, validText(row["container_extension"].orEmpty()))
            }
            onProgress(kind, index.count(kind))
        }
    }

    /** A separate scope keeps one download alive as the user types a new query. */
    private fun prepareIndex(index: XtreamVodIndex,
        onProgress: (ContentKind, Int) -> Unit = { _, _ -> }): Deferred<Unit> = synchronized(this) {
        indexBuild?.takeUnless { it.isCancelled || it.isCompleted && index.isPrepared }
            ?: indexScope.async(start = CoroutineStart.LAZY) {
                if (!index.isPrepared) buildVodIndex(index, onProgress)
            }.also { indexBuild = it }
    }

    private suspend fun loadSavedCatalogue(index: XtreamVodIndex,
        onProgress: (XtreamPreparationProgress) -> Unit): XtreamPreparationProgress = withContext(Dispatchers.IO) {
        categoryCache.clear()
        libraries.clear()
        listOf(ContentKind.CHANNEL, ContentKind.MOVIE, ContentKind.SERIES).forEach {
            categoryCache[it] = index.cachedCategories(it)
        }
        val channels = index.cachedChannels()
        libraries[ContentKind.CHANNEL to null] = Library(
            categoryCache.getValue(ContentKind.CHANNEL), channels)
        XtreamPreparationProgress("Ready", channels.size, index.count(ContentKind.MOVIE),
            index.count(ContentKind.SERIES), complete = true).also(onProgress)
    }

    /** Complete preparation before navigating to the TV UI; counts reflect unique indexed IDs. */
    suspend fun prepareCatalogue(onProgress: (XtreamPreparationProgress) -> Unit): XtreamPreparationProgress {
        val index = requireNotNull(vodIndex)
        if (index.isPrepared) return loadSavedCatalogue(index, onProgress)
        try {
            var progress = XtreamPreparationProgress(stage = "Loading categories")
            onProgress(progress)
            mutex.withLock {
                categories(ContentKind.MOVIE, "get_vod_categories")
                categories(ContentKind.SERIES, "get_series_categories")
            }
            progress = progress.copy(stage = "Indexing channels")
            onProgress(progress)
            val channels = library(ContentKind.CHANNEL, onRows = { count ->
                onProgress(progress.copy(channels = count))
            }).titles.size
            for (kind in listOf(ContentKind.MOVIE, ContentKind.SERIES, ContentKind.CHANNEL))
                index.saveCategories(kind, categoryCache.getValue(kind))
            index.saveChannels(libraries.getValue(ContentKind.CHANNEL to null).titles)
            progress = progress.copy(channels = channels, stage = "Indexing movies")
            onProgress(progress)
            prepareIndex(index) { kind, count ->
                progress = when (kind) {
                    ContentKind.MOVIE -> progress.copy(stage = "Indexing movies", movies = count)
                    ContentKind.SERIES -> progress.copy(stage = "Indexing shows", shows = count)
                    else -> progress
                }
                onProgress(progress)
            }.await()
            index.completePreparation()
            return progress.copy(stage = "Ready", movies = index.count(ContentKind.MOVIE),
                shows = index.count(ContentKind.SERIES), complete = true).also(onProgress)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (index.restorePrevious()) {
                synchronized(this) { indexBuild = null }
                return loadSavedCatalogue(index, onProgress)
            }
            throw error
        }
    }

    fun close() {
        indexScope.cancel()
        val index = vodIndex ?: return
        val build = synchronized(this) { indexBuild }
        if (build == null || build.isCompleted) index.close()
        else build.invokeOnCompletion { index.close() }
    }

    override suspend fun searchVod(query: String, page: Int): ProviderResult<SearchBatch> = try {
        require(page > 0)
        val term = query.trim()
        require(term.isNotEmpty())
        val index = vodIndex ?: return ProviderResult.Failure("VOD search index is unavailable.")
        prepareIndex(index).await()
        // Give each lane its own slice so many movies do not hide show results.
        val offset = ((page.toLong() - 1) * (PAGE_SIZE / 2)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val perKind = PAGE_SIZE / 2
        val (movies, shows) = withContext(Dispatchers.IO) {
            index.search(ContentKind.MOVIE, term, offset, perKind + 1) to
                index.search(ContentKind.SERIES, term, offset, perKind + 1)
        }
        ProviderResult.Success(SearchBatch(movies.take(perKind) + shows.take(perKind),
            movies.size > perKind || shows.size > perKind))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ProviderResult.Failure("Could not build the VOD search index. Try searching again.")
    }

    override fun navigationChannels(categoryId: String?): List<Title> =
        libraries.entries.filter { it.key.first == ContentKind.CHANNEL && (categoryId == null || it.key.second == categoryId) }
            .flatMap { it.value.titles }.distinctBy { it.id }.filter { categoryId == null || it.categoryId == categoryId }
    override fun episodeNumber(id: String): Int? = episodeNumbers[id]
    override fun categoryKind(categoryId: String): ContentKind? = when (categoryId.substringBefore(':')) {
        "movie" -> ContentKind.MOVIE
        "series" -> ContentKind.SERIES
        else -> null
    }
    private suspend fun detail(id: String, action: String, parameter: String): JSONObject =
        detailMutex.withLock {
            detailCache[id]?.let { return@withLock it }
            require(id.substringAfter(':').matches(Regex("[0-9]{1,20}")))
            val response = client.request(playlist, action, mapOf(parameter to id.substringAfter(':'))) as JSONObject
            if (action == "get_series_info" && response.optJSONObject("episodes") != null ||
                action == "get_vod_info" && response.optJSONObject("info") != null) detailCache[id] = response
            response
        }

    override suspend fun enrichedTitle(title: Title): Title {
        try {
            val response = when (title.kind) {
                ContentKind.MOVIE -> detail(title.id, "get_vod_info", "vod_id")
                ContentKind.SERIES -> detail(title.id, "get_series_info", "series_id")
                else -> return title
            }
            val info = response.optJSONObject("info") ?: return title
            fun text(vararg keys: String): String? = keys.firstNotNullOfOrNull {
                validText(info.optString(it))
            }
            fun names(value: String?): List<String> = value?.split(",")?.map { it.trim() }
                ?.filter { it.isNotEmpty() }.orEmpty()
            return title.copy(
                description = text("plot", "description") ?: title.description,
                genres = names(text("genre")).ifEmpty { title.genres },
                actors = names(text("cast", "actors")).ifEmpty { title.actors },
                director = text("director") ?: title.director,
                rating = text("rating") ?: title.rating,
                country = text("country") ?: title.country,
                duration = text("duration") ?: title.duration,
                year = text("releasedate", "releaseDate", "release_date", "year")
                    ?.take(4)?.toIntOrNull() ?: title.year,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return title
        }
    }
    override suspend fun details(id: String): ProviderResult<Title> = safe {
        val kind = when (id.substringBefore(':')) {
            "channel" -> ContentKind.CHANNEL
            "movie" -> ContentKind.MOVIE
            "series" -> ContentKind.SERIES
            else -> return@safe ProviderResult.Empty
        }
        libraries.entries.asSequence().filter { it.key.first == kind }.flatMap { it.value.titles.asSequence() }
            .firstOrNull { it.id == id }?.let { ProviderResult.Success(it) } ?: ProviderResult.Empty
    }

    override suspend fun seasons(seriesId: String): ProviderResult<List<Season>> = safe {
        require(seriesId.startsWith("series:"))
        val info = detail(seriesId, "get_series_info", "series_id")
        val groupsValue = info.opt("episodes")
        if (groupsValue == null || groupsValue === JSONObject.NULL) return@safe ProviderResult.Empty
        val groups = groupsValue as? JSONObject ?: error("Invalid episodes response")
        val episodes = mutableMapOf<String, List<Title>>()
        val keys = groups.keys()
        while (keys.hasNext()) {
            val season = keys.next()
            val rows = groups.optJSONArray(season) ?: continue
            episodes[season] = (0 until rows.length()).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                val raw = validText(row.optString("id")) ?: return@mapNotNull null
                val id = "episode:$raw"
                validText(row.optString("container_extension"))?.let { extensions[id] = it }
                row.optInt("episode_num", 0).takeIf { it > 0 }?.let { episodeNumbers[id] = it }
                Title(id, row.optString("title").ifBlank { "Episode ${i + 1}" }, ContentKind.EPISODE, season)
            }.sortedBy { episodeNumbers[it.id] ?: Int.MAX_VALUE }
        }
        episodePages[seriesId] = episodes
        ProviderResult.Success(episodes.keys.map { Season(it, seriesId, it.toIntOrNull() ?: 0, emptyList()) }
            .sortedBy { it.number })
    }

    override suspend fun episodes(seriesId: String, seasonId: String, page: Int): ProviderResult<EpisodePage> = safe {
        require(page > 0)
        val all = episodePages[seriesId]?.get(seasonId).orEmpty()
        val start = ((page.toLong() - 1) * PAGE_SIZE).coerceAtMost(all.size.toLong()).toInt()
        val end = (start + PAGE_SIZE).coerceAtMost(all.size)
        ProviderResult.Success(EpisodePage(all.subList(start, end), end < all.size))
    }

    override suspend fun programmes(channelId: String): ProviderResult<List<Programme>> = safe {
        if (!channelId.matches(Regex("channel:[0-9]{1,20}"))) return@safe ProviderResult.Empty
        val response = client.request(playlist, "get_short_epg",
            mapOf("stream_id" to channelId.substringAfter(':'), "limit" to "20")) as JSONObject
        val value = response.opt("epg_listings")
        if (value == null || value === JSONObject.NULL) return@safe ProviderResult.Empty
        val rows = value as? JSONArray ?: error("Invalid guide response")
        val programmes = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val start = row.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val end = row.optString("stop_timestamp").toLongOrNull() ?: return@mapNotNull null
            if (end <= start) return@mapNotNull null
            val title = decodeGuideTitle(row.optString("title")).takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val id = validText(row.optString("id")) ?: "$channelId:$start"
            try {
                Programme(id, channelId, title, Instant.ofEpochSecond(start), Instant.ofEpochSecond(end))
            } catch (_: Exception) {
                null
            }
        }.sortedBy { it.start }
        if (programmes.isEmpty()) ProviderResult.Empty else ProviderResult.Success(programmes)
    }

    override suspend fun resolve(id: String): ProviderResult<PlaybackSource> = safe {
        val type = when (id.substringBefore(':')) {
            "channel" -> "live"
            "movie" -> "movie"
            "episode" -> "series"
            else -> return@safe ProviderResult.Unsupported
        }
        val raw = id.substringAfter(':')
        require(raw.matches(Regex("[0-9]{1,20}")))
        val extension = if (type == "live") "ts" else
            extensions[id] ?: withContext(Dispatchers.IO) { vodIndex?.extension(id) }
                ?: return@safe ProviderResult.Unsupported
        require(extension.matches(Regex("[a-zA-Z0-9]{1,8}")))
        val uri = playlist.host.toHttpUrl().newBuilder().addPathSegment(type)
            .addPathSegment(playlist.username).addPathSegment(playlist.password)
            .addPathSegment("$raw.$extension").build()
        ProviderResult.Success(PlaybackSource(uri.toString(), "Playback"))
    }

    private companion object {
        const val PAGE_SIZE = 40

        fun decodeGuideTitle(value: String): String {
            val text = value.trim()
            return try {
                val bytes = Base64.getDecoder().decode(text)
                val decoded = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                decoded.takeIf { it.isNotBlank() && it.none(Char::isISOControl) } ?: text
            } catch (_: Exception) {
                text
            }
        }
    }
}
