package com.ykinger.vibetv.ui

import android.util.Log
import com.ykinger.vibetv.BuildConfig
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import okio.ForwardingSource
import okio.Buffer
import okio.buffer
import kotlin.coroutines.resumeWithException

/** Debug builds print unredacted Xtream traffic for local diagnostics. */
internal class XtreamClient(private val client: OkHttpClient) {
    /** Parse catalogue rows one at a time, retaining only explicitly requested scalar fields. */
    suspend fun requestRows(
        playlist: XtreamPlaylist,
        action: String,
        fields: Set<String>,
        parameters: Map<String, String> = emptyMap(),
        onRetry: () -> Unit = {},
        onStart: () -> Unit = {},
        onComplete: () -> Unit = {},
        onParseFailure: () -> Unit = {},
        allowNull: Boolean = true,
        maxBytes: Long = MAX_CATALOGUE_BYTES,
        maxRows: Int = MAX_CATALOGUE_ROWS,
        onRow: (Map<String, String>) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val base = playlist.host.toHttpUrl()
        require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
        val builder = base.newBuilder().addPathSegment("player_api.php")
            .addQueryParameter("username", playlist.username)
            .addQueryParameter("password", playlist.password)
            .addQueryParameter("action", action)
        parameters.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        val url = builder.build()
        execute(Request.Builder().url(url).build(), retryBodyFailures = true, onRetry = onRetry,
            largeIndex = maxBytes > MAX_CATALOGUE_BYTES) { response ->
          try {
            check(response.isSuccessful)
            val body = requireNotNull(response.body)
            require(body.contentLength() <= maxBytes) { "Catalogue exceeds response limit" }
            onStart()
            if (BuildConfig.DEBUG) debugResponseBody(response.peekBody(RESPONSE_PREVIEW_CHARS.toLong()).string())
            val limited = object : ForwardingSource(body.source()) {
                private var count = 0L
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val read = super.read(sink, minOf(byteCount, maxBytes + 1 - count))
                    if (read > 0) count += read
                    require(count <= maxBytes) { "Catalogue exceeds response limit" }
                    return read
                }
            }.buffer()
            JsonReader(limited.inputStream().reader(Charsets.UTF_8)).use { reader ->
                if (reader.peek() == JsonToken.NULL) {
                    require(allowNull) { "Unexpected null response" }
                    reader.nextNull()
                } else {
                    require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Invalid catalogue response" }
                    reader.beginArray()
                    var rows = 0
                    while (reader.hasNext()) {
                        require(++rows <= maxRows) { "Catalogue exceeds row limit" }
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                            reader.skipValue()
                            continue
                        }
                        val row = mutableMapOf<String, String>()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            val token = reader.peek()
                            if (name in fields && (token == JsonToken.STRING || token == JsonToken.NUMBER)) {
                                val value = reader.nextString()
                                if (value.length <= MAX_FIELD_CHARS) row[name] = value
                                else debugLog("CATALOGUE FIELD SKIPPED", "$name exceeds $MAX_FIELD_CHARS characters")
                            } else reader.skipValue()
                        }
                        reader.endObject()
                        onRow(row)
                    }
                    reader.endArray()
                }
                require(reader.peek() == JsonToken.END_DOCUMENT) { "Invalid catalogue response" }
            }
            onComplete()
          } catch (error: Throwable) {
            onParseFailure()
            throw error
          }
        }
    }

    suspend fun request(playlist: XtreamPlaylist, action: String, parameters: Map<String, String> = emptyMap()): Any =
        withContext(Dispatchers.IO) {
            val base = playlist.host.toHttpUrl()
            require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
            val builder = base.newBuilder().addPathSegment("player_api.php")
                .addQueryParameter("username", playlist.username)
                .addQueryParameter("password", playlist.password)
                .addQueryParameter("action", action)
            parameters.forEach { (key, value) -> builder.addQueryParameter(key, value) }
            val request = Request.Builder().url(builder.build()).build()
            execute(request, retryBodyFailures = true) { response ->
                    check(response.isSuccessful)
                    val body = requireNotNull(response.body)
                    require(body.contentLength() <= MAX_DETAIL_BYTES)
                    val source = body.source()
                    source.request(MAX_DETAIL_BYTES + 1)
                    require(source.buffer.size <= MAX_DETAIL_BYTES)
                    val text = source.readUtf8()
                    debugResponseBody(text)
                    when (text.trimStart().firstOrNull()) {
                        '[' -> JSONArray(text)
                        '{' -> JSONObject(text)
                        'n' -> if (text.trim() == "null") JSONObject.NULL else error("Invalid response")
                        else -> error("Invalid response")
                    }
                }
        }
    suspend fun verify(playlist: XtreamPlaylist): XtreamVerification = withContext(Dispatchers.IO) {
        try {
            val base = playlist.host.toHttpUrl()
            require(base.username.isEmpty() && base.password.isEmpty() && base.query == null &&
                base.fragment == null)
            val url = base.newBuilder()
                .addPathSegment("player_api.php")
                .addQueryParameter("username", playlist.username)
                .addQueryParameter("password", playlist.password)
                .build()
            val request = Request.Builder().url(url).build()
            // Do not follow redirects: forwarding query credentials to a different
            // server needs an explicit, protocol-specific security policy.
            execute(request) { response ->
                    if (!response.isSuccessful) return@execute XtreamVerification.Unavailable
                    val body = response.body ?: return@execute XtreamVerification.Unavailable
                    if (body.contentLength() > MAX_AUTH_BYTES) return@execute XtreamVerification.Unavailable
                    val bytes = body.source().use { source ->
                        source.request(MAX_AUTH_BYTES + 1)
                        if (source.buffer.size > MAX_AUTH_BYTES) return@execute XtreamVerification.Unavailable
                        source.readByteArray()
                    }
                    debugResponseBody(bytes.toString(Charsets.UTF_8))
                    val account = JSONObject(bytes.toString(Charsets.UTF_8)).optJSONObject("user_info")
                        ?: return@execute XtreamVerification.Unavailable
                    val auth = account.optString("auth")
                    if (auth != "0" && auth != "1") return@execute XtreamVerification.Unavailable
                    val authenticated = auth == "1"
                    val status = account.optString("status")
                    if (authenticated && (status.isBlank() || status.equals("active", ignoreCase = true)))
                        XtreamVerification.Connected
                    else XtreamVerification.Rejected
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            debugLog("VERIFY ERROR", error.stackTraceToString())
            XtreamVerification.Unavailable
        }
    }

    private class TransportFailure(val failure: IOException) : IOException(failure)

    private fun transient(error: IOException): Boolean =
        error is EOFException || error is SocketException || error is SocketTimeoutException ||
            error.message?.contains("unexpected end of stream", ignoreCase = true) == true

    private suspend fun <T> execute(request: Request, retryBodyFailures: Boolean = false, onRetry: () -> Unit = {},
        largeIndex: Boolean = false,
        parse: (Response) -> T): T {
        var retries = 0
        while (true) {
            try {
                return executeOnce(request, largeIndex, parse)
            } catch (error: IOException) {
                val cause = if (error is TransportFailure) error.failure else error
                if ((error !is TransportFailure && !retryBodyFailures) || !transient(cause) || retries >= 3)
                    throw cause
                retries++
                delay(250L * retries)
                onRetry()
            }
        }
    }

    private suspend fun <T> executeOnce(request: Request, largeIndex: Boolean = false, parse: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            debugLog("REQUEST", "${request.method} ${request.url}\n${rawHeaders(request.headers)}")
            val builder = client.newBuilder().followRedirects(false).followSslRedirects(false)
            if (largeIndex) builder.callTimeout(10, TimeUnit.MINUTES).readTimeout(90, TimeUnit.SECONDS)
            val call = builder
                .build().newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    debugLog("NETWORK ERROR", e.stackTraceToString())
                    if (continuation.isActive) continuation.resumeWithException(TransportFailure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            debugLog("RESPONSE", "${it.protocol} ${it.code} ${it.message}\n${rawHeaders(it.headers)}")
                            if (!it.isSuccessful && BuildConfig.DEBUG) {
                                debugResponseBody(it.peekBody(RESPONSE_PREVIEW_CHARS.toLong() + 1).string())
                            }
                            parse(it)
                        }
                        continuation.resumeWith(Result.success(result))
                    } catch (error: Exception) {
                        debugLog("RESPONSE ERROR", error.stackTraceToString())
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            })
        }

    private companion object {
        const val MAX_AUTH_BYTES = 256L * 1024L
        const val MAX_CATALOGUE_BYTES = 32L * 1024L * 1024L
        const val MAX_DETAIL_BYTES = 8L * 1024L * 1024L
        const val MAX_CATALOGUE_ROWS = 100_000
        const val MAX_FIELD_CHARS = 8192
        const val RESPONSE_PREVIEW_CHARS = 4096
        const val RESPONSE_PREVIEW_LINES = 5

        fun rawHeaders(headers: okhttp3.Headers): String =
            (0 until headers.size).joinToString("\n") { "${headers.name(it)}: ${headers.value(it)}" }

        fun debugResponseBody(body: String) {
            if (!BuildConfig.DEBUG) return
            val preview = body.take(RESPONSE_PREVIEW_CHARS)
                .lineSequence().take(RESPONSE_PREVIEW_LINES).joinToString("\n")
            debugLog("RESPONSE BODY (first $RESPONSE_PREVIEW_LINES lines, max $RESPONSE_PREVIEW_CHARS chars)", preview)
        }

        fun debugLog(label: String, value: String) {
            if (!BuildConfig.DEBUG) return
            // Logcat truncates long messages; split text into numbered chunks.
            runCatching {
                val chunks = value.chunked(3000).ifEmpty { listOf("") }
                chunks.forEachIndexed { index, chunk ->
                    Log.d("XtreamNetwork", "$label ${index + 1}/${chunks.size}: $chunk")
                }
            }
        }
    }
}

internal enum class XtreamVerification { Connected, Rejected, Unavailable }
