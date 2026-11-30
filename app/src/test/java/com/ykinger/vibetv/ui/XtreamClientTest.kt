package com.ykinger.vibetv.ui

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class XtreamClientTest {
    @Test fun retriesTransientFailuresForSeriesAndDetails() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString().replace("localhost", "127.0.0.1"), "user", "pass")
            val client = XtreamClient(OkHttpClient.Builder().retryOnConnectionFailure(false).build())
            repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
            server.enqueue(MockResponse().setBody("""[{"series_id":"1"}]"""))
            val rows = mutableListOf<Map<String, String>>()
            client.requestRows(playlist, "get_series", setOf("series_id"), onRetry = { rows.clear() }) { rows.add(it) }
            assertEquals("1", rows.single()["series_id"])
            repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
            server.enqueue(MockResponse().setBody("""{"episodes":{}}"""))
            client.request(playlist, "get_series_info", mapOf("series_id" to "1"))
            assertEquals(8, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun stopsAfterThreeRetriesAndDoesNotRetryMalformedResponses() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString().replace("localhost", "127.0.0.1"), "user", "pass")
            val client = XtreamClient(OkHttpClient.Builder().retryOnConnectionFailure(false).build())
            repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
            assertTrue(runCatching { client.request(playlist, "get_series_info") }.isFailure)
            assertEquals(4, server.requestCount)
            server.enqueue(MockResponse().setBody("invalid"))
            assertTrue(runCatching { client.request(playlist, "get_series_info") }.isFailure)
            assertEquals(5, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun cancellationStopsAnInFlightRequest() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass")
            val pending = async { XtreamClient(OkHttpClient()).verify(playlist) }
            assertTrue(withContext(Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) } != null)
            withTimeout(2_000) { pending.cancelAndJoin() }
            assertTrue(pending.isCancelled)
        } finally {
            server.shutdown()
        }
    }

    @Test fun rejectsOversizedDeclaredCatalogueAndChunkedAuthentication() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass")
            val client = XtreamClient(OkHttpClient())
            server.enqueue(MockResponse().setHeader("Content-Length", 64L * 1024 * 1024 + 1))
            val failure = runCatching { client.request(playlist, "get_series") }.exceptionOrNull()
            assertTrue(failure != null)
            server.enqueue(MockResponse().setChunkedBody("x".repeat(256 * 1024 + 1), 4096))
            assertEquals(XtreamVerification.Unavailable, client.verify(playlist))
        } finally {
            server.shutdown()
        }
    }

    @Test fun verifiesCredentialsWithEncodedQueryParameters() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active"}}"""))
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/panel/").toString(),
                "user & name", "pass/?")
            assertEquals(XtreamVerification.Connected, XtreamClient(OkHttpClient()).verify(playlist))
            val request = server.takeRequest()
            assertEquals("/panel/player_api.php", request.requestUrl?.encodedPath)
            assertEquals("user & name", request.requestUrl?.queryParameter("username"))
            assertEquals("pass/?", request.requestUrl?.queryParameter("password"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun rejectsInvalidOrDisabledAccountsAndDoesNotFollowRedirects() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass")
            val client = XtreamClient(OkHttpClient())
            server.enqueue(MockResponse().setBody("""{"user_info":{"auth":0}}"""))
            server.enqueue(MockResponse().setBody("""{"user_info":{"auth":1,"status":"Disabled"}}"""))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/redirected"))
            assertEquals(XtreamVerification.Rejected, client.verify(playlist))
            assertEquals(XtreamVerification.Rejected, client.verify(playlist))
            assertEquals(XtreamVerification.Unavailable, client.verify(playlist))
            assertEquals(3, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test fun handlesUnavailableAndAmbiguousAuthenticationResponses() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass")
            val client = XtreamClient(OkHttpClient.Builder().readTimeout(100, TimeUnit.MILLISECONDS).build())
            val responses = listOf(
                MockResponse().setBody("""{"user_info":{"auth":"1","status":"aCtIvE"}}"""),
                MockResponse().setBody("""{"user_info":{"auth":1}}"""),
                MockResponse().setBody("""{"user_info":{}}"""),
                MockResponse().setBody("""{"user_info":{"auth":1,"status":"Expired"}}"""),
                MockResponse().setBody("not json"),
                MockResponse().setBody("{}"),
                MockResponse().setResponseCode(500),
                MockResponse().setBody("x".repeat(256 * 1024 + 1)),
                MockResponse().setBody("{}").setBodyDelay(1, TimeUnit.SECONDS),
            )
            responses.forEach(server::enqueue)
            val expected = listOf(
                XtreamVerification.Connected, XtreamVerification.Connected,
                XtreamVerification.Unavailable, XtreamVerification.Rejected,
                XtreamVerification.Unavailable, XtreamVerification.Unavailable,
                XtreamVerification.Unavailable, XtreamVerification.Unavailable,
                XtreamVerification.Unavailable,
            )
            expected.forEach { assertEquals(it, client.verify(playlist)) }
        } finally {
            server.shutdown()
        }
    }

    @Test fun rejectsRedirectsAndUnsafeBaseUrlsWithoutForwardingCredentials() = runBlocking {
        val server = MockWebServer()
        val destination = MockWebServer()
        server.start()
        destination.start()
        try {
            val client = XtreamClient(OkHttpClient())
            val playlist = XtreamPlaylist("id", "Test", null, server.url("/").toString(), "user", "pass")
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", destination.url("/")))
            assertEquals(XtreamVerification.Unavailable, client.verify(playlist))
            assertEquals(0, destination.requestCount)
            val unsafe = XtreamPlaylist("id", "Test", null, server.url("/?token=x").toString(), "user", "pass")
            assertEquals(XtreamVerification.Unavailable, client.verify(unsafe))
            assertTrue(!playlist.toString().contains("pass"))
        } finally {
            server.shutdown()
            destination.shutdown()
        }
    }
}
