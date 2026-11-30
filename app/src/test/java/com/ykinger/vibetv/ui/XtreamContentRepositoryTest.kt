package com.ykinger.vibetv.ui

import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.ProviderResult
import com.ykinger.vibetv.core.Title
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class XtreamContentRepositoryTest {
    private class TestIndex : XtreamVodIndex {
        private val entries = linkedMapOf<String, Pair<Title, String?>>()
        private var staging: MutableMap<String, Pair<Title, String?>>? = null
        override fun begin(kind: ContentKind) {
            staging = entries.filterValues { it.first.kind != kind }.toMutableMap()
        }
        override fun add(title: Title, extension: String?) { staging!![title.id] = title to extension }
        override fun commit() { entries.clear(); entries.putAll(staging!!); staging = null }
        override fun rollback() { staging = null }
        override fun search(kind: ContentKind, query: String, offset: Int, limit: Int) =
            entries.values.map { it.first }.filter { it.kind == kind && it.name.contains(query, true) }
                .drop(offset).take(limit)
        override fun extension(id: String) = entries[id]?.second
        override fun count(kind: ContentKind) = entries.values.count { it.first.kind == kind }
        override fun close() = Unit
    }

    @Test fun preparesCompleteCatalogueAndCountsBeforeSearching() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Movies"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"2","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"3","category_name":"TV"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":10,"name":"News"},{"stream_id":10,"name":"News"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":20,"name":"Test Film","container_extension":"mp4"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":30,"name":"Test Series"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()), TestIndex())
            val updates = mutableListOf<XtreamPreparationProgress>()
            val ready = repository.prepareCatalogue { updates.add(it) }
            assertEquals(XtreamPreparationProgress("Ready", 1, 1, 1, complete = true), ready)
            assertEquals("Indexing channels", updates.first { it.stage == "Indexing channels" }.stage)
            assertEquals(listOf("channel:10"),
                (repository.searchChannels("News", 10) as ProviderResult.Success).value.titles.map { it.id })
            assertEquals(listOf("movie:20", "series:30"),
                (repository.searchVod("Test", 1) as ProviderResult.Success).value.titles.map { it.id })
            assertEquals(6, server.requestCount)
            repository.close()
        } finally { server.shutdown() }
    }

    @Test fun indexesUnfilteredCataloguesOnceAndSearchesBothKindsLocally() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"stream_id":1,"name":"My Test Movie","container_extension":"mp4"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":2,"name":"Test Show"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()), TestIndex())
            val result = (repository.searchVod("Test", 1) as ProviderResult.Success).value
            assertEquals(listOf("movie:1", "series:2"), result.titles.map { it.id })
            assertTrue((repository.resolve("movie:1") as ProviderResult.Success).value.uri.endsWith("/1.mp4"))
            assertEquals(listOf("movie:1", "series:2"),
                (repository.searchVod("Test", 1) as ProviderResult.Success).value.titles.map { it.id })
            assertTrue((repository.searchVod("Not found", 1) as ProviderResult.Success).value.titles.isEmpty())
            assertEquals(2, server.requestCount)
            val movie = server.takeRequest().requestUrl!!
            val show = server.takeRequest().requestUrl!!
            assertEquals("get_vod_streams", movie.queryParameter("action"))
            assertEquals("get_series", show.queryParameter("action"))
            assertNull(movie.queryParameter("category_id"))
            assertNull(show.queryParameter("category_id"))
            assertNull(movie.queryParameter("context"))
        } finally { server.shutdown() }
    }

    @Test fun searchIndexStreamsResponsesLargerThanBrowseLimit() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val unused = "x".repeat(4000)
            val rows = (1..9_000).joinToString(",") {
                """{"stream_id":$it,"name":"Needle $it","container_extension":"mp4","plot":"$unused"}"""
            }
            server.enqueue(MockResponse().setChunkedBody("[$rows]", 8192))
            server.enqueue(MockResponse().setBody("[]"))
            val repository = XtreamContentRepository(
                XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()), TestIndex())
            val batch = (repository.searchVod("Needle 9000", 1) as ProviderResult.Success).value
            assertEquals("movie:9000", batch.titles.single().id)
            assertEquals(2, server.requestCount)
            repository.close()
        } finally { server.shutdown() }
    }

    @Test fun failedIndexDownloadRollsBackAndNextSearchRetries() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"stream_id":1,"name":"Partial"},not-json]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":2,"name":"Recovered","container_extension":"mkv"}]"""))
            server.enqueue(MockResponse().setBody("[]"))
            val index = TestIndex()
            val repository = XtreamContentRepository(
                XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()), index)
            assertTrue(repository.searchVod("Partial", 1) is ProviderResult.Failure)
            assertEquals(listOf("movie:2"),
                (repository.searchVod("Recovered", 1) as ProviderResult.Success).value.titles.map { it.id })
            assertTrue(index.search(ContentKind.MOVIE, "Partial", 0, 20).isEmpty())
            assertEquals(3, server.requestCount)
            repository.close()
        } finally { server.shutdown() }
    }

    @Test fun prefetchedCategoriesAreReusedAndFailuresRetry() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Movies"}]"""))
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setBody("""[{"category_id":"2","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":3,"name":"Show","category_id":"2"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":4,"name":"Movie","category_id":"1"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            repository.prefetchVodCategories()
            assertTrue(repository.loadPage(ContentKind.SERIES, null, 1) is ProviderResult.Success)
            assertTrue(repository.loadPage(ContentKind.MOVIE, null, 1) is ProviderResult.Success)
            val actions = (1..5).map { server.takeRequest().requestUrl!!.queryParameter("action") }
            assertEquals(listOf("get_vod_categories", "get_series_categories", "get_series_categories",
                "get_series", "get_vod_streams"), actions)
        } finally { server.shutdown() }
    }

    @Test fun detailsAreFetchedOnDemandAndSeriesResponseIsShared() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"info":{"plot":"Plot","genre":"Drama, Mystery","cast":"Alice, Bob","director":"Director","releasedate":"2020-01-02"}}"""))
            server.enqueue(MockResponse().setBody("""{"info":{"genre":"Comedy"},"episodes":{"1":[{"id":"8","title":"Pilot","container_extension":"mp4"}]}}"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            val movie = com.ykinger.vibetv.core.Title("movie:1", "Movie", ContentKind.MOVIE, "movie:1")
            val show = com.ykinger.vibetv.core.Title("series:2", "Show", ContentKind.SERIES, "series:2")
            val enriched = repository.enrichedTitle(movie)
            assertEquals(listOf("Drama", "Mystery"), enriched.genres)
            assertEquals(listOf("Alice", "Bob"), enriched.actors)
            assertEquals("Director", enriched.director)
            assertEquals(2020, enriched.year)
            assertEquals(enriched, repository.enrichedTitle(movie))
            assertEquals(listOf("Comedy"), repository.enrichedTitle(show).genres)
            assertTrue(repository.seasons(show.id) is ProviderResult.Success)
            assertEquals(2, server.requestCount)
            assertEquals("get_vod_info", server.takeRequest().requestUrl!!.queryParameter("action"))
            assertEquals("get_series_info", server.takeRequest().requestUrl!!.queryParameter("action"))
        } finally { server.shutdown() }
    }

    @Test fun categoryRequestsAreIsolatedAndLocallyPagedForEveryKind() = runBlocking {
        for ((kind, action, idField) in listOf(
            Triple(ContentKind.CHANNEL, "get_live_streams", "stream_id"),
            Triple(ContentKind.MOVIE, "get_vod_streams", "stream_id"),
            Triple(ContentKind.SERIES, "get_series", "series_id"),
        )) {
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"First"},{"category_id":"2","category_name":"Second"}]"""))
                val rows = (1..41).joinToString(",") {
                    """{"$idField":$it,"name":"Title $it","category_id":"1"}"""
                }
                server.enqueue(MockResponse().setBody("[$rows]"))
                server.enqueue(MockResponse().setBody("""[{"$idField":99,"name":"Other","category_id":"2"}]"""))
                val repository = XtreamContentRepository(
                    XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                    XtreamClient(OkHttpClient()))
                val first = (repository.loadPage(kind, null, 1) as ProviderResult.Success).value
                val second = (repository.loadPage(kind, "${kind.name.lowercase()}:1", 2) as ProviderResult.Success).value
                val other = (repository.loadPage(kind, "${kind.name.lowercase()}:2", 1) as ProviderResult.Success).value
                assertEquals(40, first.titles.size)
                assertTrue(first.hasMore)
                assertEquals(1, second.titles.size)
                assertFalse(second.hasMore)
                assertEquals("Other", other.titles.single().name)
                server.takeRequest()
                val firstRequest = server.takeRequest().requestUrl!!
                val otherRequest = server.takeRequest().requestUrl!!
                assertEquals(action, firstRequest.queryParameter("action"))
                assertEquals("1", firstRequest.queryParameter("category_id"))
                assertEquals("2", otherRequest.queryParameter("category_id"))
                assertNull(firstRequest.queryParameter("page"))
                assertEquals(3, server.requestCount)
            } finally {
                server.shutdown()
            }
        }
    }

    @Test fun namedMovieAndShowCategoriesSortProviderRatingsBeforePaging() = runBlocking {
        for ((kind, action, idField) in listOf(
            Triple(ContentKind.MOVIE, "get_vod_streams", "stream_id"),
            Triple(ContentKind.SERIES, "get_series", "series_id"))) {
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Featured"}]"""))
                val rows = (1..42).joinToString(",") { id ->
                    val rating = when (id) {
                        1 -> """"rating":"9.5""""
                        2 -> """"rating_imdb":8"""
                        3 -> """"rating_5":"3.5""""
                        4 -> """"rating":"unknown""""
                        else -> """"rating":"1.0""""
                    }
                    """{"$idField":$id,"name":"Title $id","category_id":"1",$rating}"""
                }
                server.enqueue(MockResponse().setBody("[$rows]"))
                val repository = XtreamContentRepository(
                    XtreamPlaylist("rating", "Test", null, server.url("/").toString(), "user", "pass"),
                    XtreamClient(OkHttpClient()))
                try {
                    val category = "${kind.name.lowercase()}:1"
                    val first = (repository.loadPage(kind, category, 1, "", "rating") as ProviderResult.Success).value
                    val second = (repository.loadPage(kind, category, 2, "", "rating") as ProviderResult.Success).value
                    assertEquals(listOf("${kind.name.lowercase()}:1", "${kind.name.lowercase()}:2",
                        "${kind.name.lowercase()}:3"), first.titles.take(3).map { it.id })
                    assertEquals("9.5", first.titles.first().rating)
                    assertEquals("${kind.name.lowercase()}:4", second.titles.last().id)
                    assertEquals(42, first.totalItems)
                    assertEquals(40, first.titles.size)
                    assertEquals(2, second.titles.size)
                    assertEquals(2, server.requestCount)
                    server.takeRequest()
                    assertEquals(action, server.takeRequest().requestUrl?.queryParameter("action"))
                } finally { repository.close() }
            } finally { server.shutdown() }
        }
    }

    @Test fun streamsLargeCatalogueAndIgnoresUnusedMetadata() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Movies"}]"""))
            val unused = "x".repeat(1200)
            val rows = (1..10_000).joinToString(",") {
                """{"stream_id":$it,"name":"Movie $it","category_id":"1","container_extension":"mp4","unused_plot":"$unused"}"""
            }
            server.enqueue(MockResponse().setChunkedBody("[$rows]", 8192))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            val first = (repository.loadPage(ContentKind.MOVIE, null, 1) as ProviderResult.Success).value
            val last = (repository.loadPage(ContentKind.MOVIE, null, 250) as ProviderResult.Success).value
            assertEquals(40, first.titles.size)
            assertEquals("movie:10000", last.titles.last().id)
            assertFalse(last.hasMore)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test fun oversizedSelectedFieldIsSkippedWithoutLosingOtherTitles() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("[]"))
            server.enqueue(MockResponse().setBody("""[{"stream_id":1,"name":"${"x".repeat(8193)}"},{"stream_id":2,"name":"Good"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            val page = (repository.loadPage(ContentKind.MOVIE, null, 1) as ProviderResult.Success).value
            assertEquals(listOf("movie:1", "movie:2"), page.titles.map { it.id })
            assertEquals("Title 1", page.titles.first().name)
        } finally {
            server.shutdown()
        }
    }

    @Test fun handlesMissingMalformedAndOrderedSeriesData() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            listOf("{}", """{"episodes":null}""", """{"episodes":[]}""",
                """{"episodes":{"2":[{"id":"22","episode_num":2},{"id":"21","episode_num":1},null,{}],"1":[{"id":"10","episode_num":1}],"bad":{}}}"""
            ).forEach { server.enqueue(MockResponse().setBody(it)) }
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            assertEquals(ProviderResult.Empty, repository.seasons("series:1"))
            assertEquals(ProviderResult.Empty, repository.seasons("series:1"))
            assertTrue(repository.seasons("series:1") is ProviderResult.Failure)
            val seasons = (repository.seasons("series:1") as ProviderResult.Success).value
            assertEquals(listOf(1, 2), seasons.map { it.number })
            val episodes = (repository.episodes("series:1", "2", 1) as ProviderResult.Success).value
            assertEquals(listOf("episode:21", "episode:22"), episodes.episodes.map { it.id })
            assertFalse(episodes.hasMore)
        } finally {
            server.shutdown()
        }
    }

    @Test fun guideHandlesEmptyMalformedAndOutOfOrderListings() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            listOf("{}", """{"epg_listings":null}""", "[]",
                """{"epg_listings":[{"title":"Second!","start_timestamp":"20","stop_timestamp":"30"},{"title":"First!","start_timestamp":"10","stop_timestamp":"20"},{"title":"Invalid","start_timestamp":"20","stop_timestamp":"10"},null]}"""
            ).forEach { server.enqueue(MockResponse().setBody(it)) }
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            assertEquals(ProviderResult.Empty, repository.programmes("channel:1"))
            assertEquals(ProviderResult.Empty, repository.programmes("channel:1"))
            assertTrue(repository.programmes("channel:1") is ProviderResult.Failure)
            val programmes = (repository.programmes("channel:1") as ProviderResult.Success).value
            assertEquals(listOf("First!", "Second!"), programmes.map { it.title })
        } finally {
            server.shutdown()
        }
    }

    @Test fun playbackValidatesIdsAndExtensionsAndEncodesCredentials() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("[]"))
            server.enqueue(MockResponse().setBody("""[{"stream_id":1,"name":"Valid","container_extension":"mp4"},{"stream_id":2,"name":"Missing"},{"stream_id":3,"name":"Invalid","container_extension":"../bad"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user /", "pass?#"),
                XtreamClient(OkHttpClient()))
            repository.loadPage(ContentKind.MOVIE, null, 1)
            val source = (repository.resolve("movie:1") as ProviderResult.Success).value
            val url = source.uri.toHttpUrl()
            assertEquals(listOf("movie", "user /", "pass?#", "1.mp4"), url.pathSegments)
            assertEquals(ProviderResult.Unsupported, repository.resolve("movie:2"))
            assertTrue(repository.resolve("movie:3") is ProviderResult.Failure)
            assertTrue(repository.resolve("movie:../1") is ProviderResult.Failure)
            assertEquals(ProviderResult.Unsupported, repository.resolve("series:1"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun pagesAndConcurrentSearchReuseTheLibrary() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Movies"}]"""))
            val rows = (1..81).joinToString(",") {
                """{"stream_id":$it,"name":"Movie ${it.toString().padStart(3, '0')}","category_id":"1","container_extension":"mp4"}"""
            }
            server.enqueue(MockResponse().setBody("[$rows]"))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            val first = async { repository.loadPage(ContentKind.MOVIE, null, 1) }
            val second = async { repository.loadPage(ContentKind.MOVIE, null, 2) }
            val page1 = (first.await() as ProviderResult.Success).value
            val page2 = (second.await() as ProviderResult.Success).value
            val page3 = (repository.loadPage(ContentKind.MOVIE, null, 3) as ProviderResult.Success).value
            val page4 = (repository.loadPage(ContentKind.MOVIE, null, 4) as ProviderResult.Success).value
            assertEquals(listOf(40, 40, 1, 0), listOf(page1.titles.size, page2.titles.size, page3.titles.size, page4.titles.size))
            assertTrue(page1.hasMore)
            assertFalse(page3.hasMore)
            assertEquals(81, (page1.titles + page2.titles + page3.titles).map { it.id }.distinct().size)
            val filtered = (repository.loadPage(ContentKind.MOVIE, "movie:1", 1, "Movie 08", "name") as ProviderResult.Success).value
            assertEquals(listOf("Movie 080", "Movie 081"), filtered.titles.map { it.name })
            assertFalse(filtered.hasMore)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test fun malformedLibrariesFailAndRetryWithoutCachingFailure() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("[]"))
            server.enqueue(MockResponse().setBody("""{"error":"failed"}"""))
            server.enqueue(MockResponse().setBody("""[null,{},{"stream_id":2,"name":"Valid","container_extension":"mp4"},{"stream_id":2,"name":"Duplicate"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            assertTrue(repository.loadPage(ContentKind.MOVIE, null, 1) is ProviderResult.Failure)
            val page = (repository.loadPage(ContentKind.MOVIE, null, 1) as ProviderResult.Success).value
            assertEquals(listOf("movie:2"), page.titles.map { it.id })
            assertEquals(3, server.requestCount)
            assertTrue(repository.loadPage(ContentKind.MOVIE, null, 0) is ProviderResult.Failure)
        } finally {
            server.shutdown()
        }
    }

    @Test fun loadsGuideForSelectedChannelAndSkipsInvalidRows() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"epg_listings":[{"id":"7","title":"RmljdGlvbmFsIFByb2dyYW1tZQ==","start_timestamp":"1795971600","stop_timestamp":"1795975200"},{"title":"Plain title!","start_timestamp":"1795975200","stop_timestamp":"1795978800"},{"id":"9","title":"bad","start_timestamp":"0","stop_timestamp":"0"}]}"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            val programmes = (repository.programmes("channel:10") as ProviderResult.Success).value
            assertEquals(listOf("Fictional Programme", "Plain title!"), programmes.map { it.title })
            assertEquals("channel:10", programmes.first().channelId)
            assertEquals(1795971600L, programmes.first().start.epochSecond)
            val request = server.takeRequest().requestUrl!!
            assertEquals("get_short_epg", request.queryParameter("action"))
            assertEquals("10", request.queryParameter("stream_id"))
            assertEquals(ProviderResult.Empty, repository.programmes("movie:10"))
            server.enqueue(MockResponse().setBody("""{"epg_listings":[]}"""))
            assertEquals(ProviderResult.Empty, repository.programmes("channel:10"))
            server.enqueue(MockResponse().setBody("""{"epg_listings":{}}"""))
            assertTrue(repository.programmes("channel:10") is ProviderResult.Failure)
        } finally {
            server.shutdown()
        }
    }

    @Test fun nullListsAreEmptyAndDoNotBlockVod() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("null"))
            server.enqueue(MockResponse().setBody("null"))
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Movies"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":20,"name":"Movie","category_id":"1","container_extension":"mp4"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()))
            val channels = (repository.loadPage(ContentKind.CHANNEL, null, 1) as ProviderResult.Success).value
            assertTrue(channels.categories.isEmpty())
            assertTrue(channels.titles.isEmpty())
            val movies = (repository.loadPage(ContentKind.MOVIE, null, 1) as ProviderResult.Success).value
            assertEquals("movie:20", movies.titles.single().id)
        } finally {
            server.shutdown()
        }
    }

    @Test fun browsesAndSearchesSeparateLibrariesAndResolvesStreams() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"News"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":10,"name":"Test News","category_id":"1"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Films"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":20,"name":"Test Movie","category_id":"1","container_extension":"mp4"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":30,"name":"Test Show","category_id":"1"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":20,"name":"Test Movie","category_id":"1","container_extension":"mp4"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":30,"name":"Test Show","category_id":"1"}]"""))
            server.enqueue(MockResponse().setBody("""{"episodes":{"1":[{"id":"40","title":"Pilot","episode_num":1,"container_extension":"mkv"}]}}"""))
            val profile = XtreamPlaylist("one", "Test", null, server.url("/").toString(), "user", "pass")
            val repository = XtreamContentRepository(profile, XtreamClient(OkHttpClient()), TestIndex())
            val channels = (repository.loadPage(ContentKind.CHANNEL, null, 1) as ProviderResult.Success).value
            val movies = (repository.loadPage(ContentKind.MOVIE, null, 1) as ProviderResult.Success).value
            val shows = (repository.loadPage(ContentKind.SERIES, null, 1) as ProviderResult.Success).value
            assertEquals("channel:10", channels.titles.single().id)
            assertEquals("movie:1", movies.categories.single().id)
            assertEquals("series:1", shows.categories.single().id)
            assertEquals(listOf("movie:20", "series:30"),
                (repository.searchVod("test", 1) as ProviderResult.Success).value.titles.map { it.id })
            assertTrue((repository.resolve("movie:20") as ProviderResult.Success).value.uri.endsWith("/movie/user/pass/20.mp4"))
            assertEquals(1, (repository.seasons("series:30") as ProviderResult.Success).value.single().number)
            assertEquals("episode:40",
                (repository.episodes("series:30", "1", 1) as ProviderResult.Success).value.episodes.single().id)
            assertTrue((repository.resolve("episode:40") as ProviderResult.Success).value.uri.endsWith("/series/user/pass/40.mkv"))
            assertEquals(9, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
