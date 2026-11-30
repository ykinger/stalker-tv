package com.ykinger.vibetv.ui

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.ProviderResult
import com.ykinger.vibetv.core.Title
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XtreamVodIndexTest {
    @Test fun savedSnapshotSkipsAutomaticRefreshAndFailedForcedRefreshKeepsPrevious() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val server = MockWebServer()
        server.start()
        try {
            val playlist = XtreamPlaylist(java.util.UUID.randomUUID().toString(), "Test", null,
                server.url("/").toString(), "user", "pass")
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Films"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"2","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"3","category_name":"TV"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":3,"name":"Test News","category_id":"3"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":1,"name":"Test Movie","category_id":"1"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":2,"name":"Test Show","category_id":"2"}]"""))
            XtreamContentRepository(playlist, XtreamClient(OkHttpClient()),
                SqliteXtreamVodIndex(context, playlist)).useRepository { repository ->
                assertEquals(1, repository.prepareCatalogue { }.channels)
            }
            assertEquals(6, server.requestCount)
            XtreamContentRepository(playlist, XtreamClient(OkHttpClient()),
                SqliteXtreamVodIndex(context, playlist)).useRepository { repository ->
                assertEquals(XtreamPreparationProgress("Ready", 1, 1, 1, true),
                    repository.prepareCatalogue { })
                assertEquals(listOf("movie:1", "series:2"),
                    (repository.searchVod("Test", 1) as ProviderResult.Success).value.titles.map { it.id })
                assertEquals(6, server.requestCount)
            }
            val activeFile = context.getSharedPreferences("xtream-index-v1", Context.MODE_PRIVATE)
                .getString(playlist.id, null)!!
            SQLiteDatabase.openDatabase(
                java.io.File(context.filesDir, "xtream-vod-index/$activeFile").path,
                null, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("UPDATE metadata SET value = ? WHERE key = 'builtAt'",
                    arrayOf((System.currentTimeMillis() - INDEX_REFRESH_INTERVAL_MS).toString()))
            }
            SqliteXtreamVodIndex(context, playlist).use { expired ->
                assertFalse(expired.isPrepared)
                assertTrue(expired.restorePrevious())
            }
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Films"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"2","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"3","category_name":"TV"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":4,"name":"New News","category_id":"3"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":5,"name":"New Movie","category_id":"1"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":6,"name":"New Show","category_id":"2"}]"""))
            XtreamContentRepository(playlist, XtreamClient(OkHttpClient()),
                SqliteXtreamVodIndex(context, playlist, force = true)).useRepository { repository ->
                assertEquals(1, repository.prepareCatalogue { }.movies)
                assertEquals(listOf("movie:5", "series:6"),
                    (repository.searchVod("New", 1) as ProviderResult.Success).value.titles.map { it.id })
            }
            assertEquals(12, server.requestCount)
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Films"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"2","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"3","category_name":"TV"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":7,"name":"Partial News"}]"""))
            server.enqueue(MockResponse().setBody("{broken"))
            XtreamContentRepository(playlist, XtreamClient(OkHttpClient()),
                SqliteXtreamVodIndex(context, playlist, force = true)).useRepository { repository ->
                assertEquals(XtreamPreparationProgress("Ready", 1, 1, 1, true),
                    repository.prepareCatalogue { })
                assertEquals(listOf("movie:5", "series:6"),
                    (repository.searchVod("New", 1) as ProviderResult.Success).value.titles.map { it.id })
            }
            assertEquals(17, server.requestCount)
            val replacement = SqliteXtreamVodIndex(context, playlist, force = true)
            assertFalse(replacement.isPrepared)
            replacement.saveChannels(emptyList())
            assertTrue(replacement.restorePrevious())
            assertEquals(1, replacement.count(ContentKind.MOVIE))
            replacement.close()
            SqliteXtreamVodIndex(context, playlist).use { saved ->
                assertTrue(saved.isPrepared)
                assertEquals(1, saved.cachedChannels().size)
                assertEquals(1, saved.count(ContentKind.MOVIE))
                assertEquals(listOf("movie:5"), saved.search(ContentKind.MOVIE, "New", 0, 10).map { it.id })
            }
        } finally {
            server.shutdown()
        }
    }

    private inline fun XtreamContentRepository.useRepository(block: (XtreamContentRepository) -> Unit) {
        try { block(this) } finally { close() }
    }

    @Test fun networkCallbackBuildsAndQueriesRealSqliteIndex() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""[{"category_id":"1","category_name":"Films"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"2","category_name":"Shows"}]"""))
            server.enqueue(MockResponse().setBody("""[{"category_id":"3","category_name":"TV"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":3,"name":"Test News"}]"""))
            server.enqueue(MockResponse().setBody("""[{"stream_id":1,"name":"Test Movie","container_extension":"mp4"}]"""))
            server.enqueue(MockResponse().setBody("""[{"series_id":2,"name":"Test Show"}]"""))
            val repository = XtreamContentRepository(
                XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass"),
                XtreamClient(OkHttpClient()),
                SqliteXtreamVodIndex(InstrumentationRegistry.getInstrumentation().targetContext))
            try {
                val progress = repository.prepareCatalogue { }
                assertEquals(XtreamPreparationProgress("Ready", 1, 1, 1, true), progress)
                val result = repository.searchVod("Test", 1) as ProviderResult.Success
                assertEquals(listOf("movie:1", "series:2"), result.value.titles.map { it.id })
                for ((kind, expected) in listOf(
                    ContentKind.CHANNEL to "channel:3",
                    ContentKind.MOVIE to "movie:1",
                    ContentKind.SERIES to "series:2")) {
                    val all = repository.loadPage(kind, null, 1) as ProviderResult.Success
                    assertEquals(listOf(expected), all.value.titles.map { it.id })
                    assertEquals(1, all.value.totalItems)
                    assertTrue(!all.value.hasMore)
                }
                assertEquals(6, server.requestCount)
                server.enqueue(MockResponse().setBody(
                    """[{"stream_id":1,"name":"Test Movie","category_id":"1","container_extension":"mp4"}]"""))
                val category = repository.loadPage(ContentKind.MOVIE, "movie:1", 1) as ProviderResult.Success
                assertEquals(listOf("movie:1"), category.value.titles.map { it.id })
                assertEquals(7, server.requestCount)
                assertEquals(listOf("movie:1"),
                    (repository.loadPage(ContentKind.MOVIE, null, 1) as ProviderResult.Success)
                        .value.titles.map { it.id })
                assertEquals(7, server.requestCount)
            } finally {
                repository.close()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun indexesPagesEscapesQueriesAndRollsBackIncompleteDownloads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SqliteXtreamVodIndex(context).use { index ->
            index.begin(ContentKind.MOVIE)
            index.add(Title("movie:1", "My 100% Movie", ContentKind.MOVIE, "movie:2"), "mp4")
            index.commit()
            index.begin(ContentKind.SERIES)
            index.add(Title("series:3", "A_Show", ContentKind.SERIES, "series:4"), null)
            index.commit()
            assertEquals(listOf("movie:1"), index.search(ContentKind.MOVIE, "100%", 0, 20).map { it.id })
            assertEquals(listOf("series:3"), index.search(ContentKind.SERIES, "_Show", 0, 20).map { it.id })
            assertEquals("mp4", index.extension("movie:1"))
            assertEquals(listOf("movie:1"),
                index.page(ContentKind.MOVIE, "100%", "", 0, 40).titles.map { it.id })
            assertEquals(listOf("series:3"),
                index.page(ContentKind.SERIES, "_Show", "", 0, 40).titles.map { it.id })
            index.begin(ContentKind.MOVIE)
            index.add(Title("movie:5", "Incomplete", ContentKind.MOVIE, "movie:2"), "mkv")
            index.rollback()
            assertTrue(index.search(ContentKind.MOVIE, "Incomplete", 0, 20).isEmpty())
            assertEquals("movie:1", index.search(ContentKind.MOVIE, "Movie", 0, 20).single().id)
        }
    }

    @Test fun allCategoriesPageFortyItemsPerKindWithoutNetwork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SqliteXtreamVodIndex(context).use { index ->
            index.begin(ContentKind.CHANNEL)
            repeat(41) { number ->
                index.add(Title("channel:$number", "Channel $number", ContentKind.CHANNEL, "channel:1"), null)
            }
            index.commit()
            index.begin(ContentKind.MOVIE)
            repeat(41) { number ->
                index.add(Title("movie:$number", "Movie $number", ContentKind.MOVIE, "movie:1"), "mp4")
            }
            index.add(Title("movie:100", "A First Movie", ContentKind.MOVIE, "movie:2"), "mkv")
            index.commit()
            index.begin(ContentKind.SERIES)
            index.add(Title("series:1", "Only Show", ContentKind.SERIES, "series:1"), null)
            index.commit()
            for (kind in listOf(ContentKind.CHANNEL, ContentKind.MOVIE)) {
                val first = index.page(kind, "", "added", 0, 40)
                val last = index.page(kind, "", "added", 40, 40)
                assertEquals(40, first.titles.size)
                assertEquals(if (kind == ContentKind.MOVIE) 42 else 41, first.total)
                assertEquals(if (kind == ContentKind.MOVIE) 2 else 1, last.titles.size)
                assertTrue(first.titles.all { it.kind == kind })
            }
            assertEquals("movie:100", index.page(ContentKind.MOVIE, "", "name", 0, 40).titles.first().id)
            assertEquals(listOf("series:1"), index.page(ContentKind.SERIES, "", "", 0, 40).titles.map { it.id })
            assertEquals(1, index.page(ContentKind.MOVIE, "First", "", 0, 40).total)
        }
    }

    @Test fun ratingOrderAcrossAllPagesPersistsForMoviesAndShows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SqliteXtreamVodIndex(context).use { index ->
            for (kind in listOf(ContentKind.MOVIE, ContentKind.SERIES)) {
                val prefix = kind.name.lowercase()
                index.begin(kind)
                repeat(42) { number ->
                    val score = when (number) {
                        0 -> "9.5"
                        1 -> "10"
                        2 -> "8"
                        3 -> null
                        else -> "1"
                    }
                    index.add(Title("$prefix:$number", "Title $number", kind, "$prefix:1",
                        rating = score), null)
                }
                index.commit()
                val first = index.page(kind, "", "rating", 0, 40)
                val second = index.page(kind, "", "rating", 40, 40)
                assertEquals(listOf("$prefix:1", "$prefix:0", "$prefix:2"),
                    first.titles.take(3).map { it.id })
                assertEquals(listOf("$prefix:41", "$prefix:3"), second.titles.map { it.id })
                assertEquals("10", first.titles.first().rating)
                assertEquals(42, first.total)
                assertEquals(42, (first.titles + second.titles).map { it.id }.distinct().size)
            }
        }
    }

    @Test fun legacySnapshotRefreshesForRatingsAndCanBeRestoredOnFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val playlist = XtreamPlaylist(java.util.UUID.randomUUID().toString(), "Legacy", null,
            "https://example.invalid/", "user", "pass")
        val name = "${java.util.UUID.randomUUID()}.db"
        val file = java.io.File(context.filesDir, "xtream-vod-index/$name")
        file.parentFile!!.mkdirs()
        val identity = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${playlist.host}\u0000${playlist.username}\u0000${playlist.password}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.execSQL("CREATE TABLE metadata(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            old.execSQL("CREATE TABLE categories(kind TEXT, id TEXT, name TEXT)")
            old.execSQL("CREATE TABLE titles(id TEXT PRIMARY KEY, kind TEXT, name TEXT, name_search TEXT, " +
                "category TEXT, artwork TEXT, extension TEXT)")
            old.execSQL("INSERT INTO metadata VALUES('identity', ?)", arrayOf(identity))
            old.execSQL("INSERT INTO metadata VALUES('builtAt', ?)", arrayOf(System.currentTimeMillis().toString()))
            old.execSQL("INSERT INTO titles VALUES('movie:1', 'MOVIE', 'Old Film', 'old film', 'movie:1', NULL, NULL)")
        }
        val prefs = context.getSharedPreferences("xtream-index-v1", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putString(playlist.id, name).commit())
        try {
            SqliteXtreamVodIndex(context, playlist).use { replacement ->
                assertFalse(replacement.isPrepared)
                assertTrue(replacement.restorePrevious())
                assertEquals(listOf("movie:1"),
                    replacement.page(ContentKind.MOVIE, "", "rating", 0, 40).titles.map { it.id })
            }
            SqliteXtreamVodIndex(context, playlist).use { retry ->
                assertFalse(retry.isPrepared)
            }
        } finally {
            SqliteXtreamVodIndex.remove(context, playlist)
        }
    }
}
