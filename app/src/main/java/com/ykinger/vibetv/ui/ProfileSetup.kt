package com.ykinger.vibetv.ui

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import java.net.URI
import java.net.NetworkInterface
import java.net.URLEncoder
import java.security.KeyStore
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONException
import com.ykinger.vibetv.BuildConfig
import com.ykinger.vibetv.R
import com.ykinger.vibetv.AppContainer
import com.ykinger.vibetv.TvApplication
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer

internal const val PORTAL_TAG = "StalkerPortal"
internal const val WIRE_TAG = "VibeTvWire"
// Keep the debug build usable without emitting portal, player, or input diagnostics.
internal const val DIAGNOSTIC_LOGGING = true
private const val LOGCAT_CHUNK_SIZE = 3_000
private val wireRequestSequence = AtomicLong()

/** Category totals are known; channel totals are not until the index finishes. */
internal fun playlistPreparationProgress(scanning: Boolean, indexing: Boolean,
    scanned: Int, total: Int): Float? {
    if (!scanning || total <= 0) return null
    val categoryProgress = (scanned.toFloat() / total).coerceIn(0f, 1f)
    return categoryProgress * if (indexing) 0.9f else 1f
}

internal fun playlistPreparationDetail(scanning: Boolean, indexing: Boolean,
    scanned: Int, total: Int, indexed: Int): String = buildList {
    if (scanning) add(if (total > 0) "$scanned of $total categories scanned"
        else "Reading portal categories")
    if (indexing) add("$indexed channels indexed")
}.joinToString(" • ")

private fun logWireChunks(requestId: Long, field: String, value: String) {
    if (!BuildConfig.DEBUG) return
    val chunks = value.chunked(LOGCAT_CHUNK_SIZE).ifEmpty { listOf("") }
    chunks.forEachIndexed { index, chunk ->
        Log.d(WIRE_TAG, "id=$requestId field=$field chunk=${index + 1}/${chunks.size} $chunk")
    }
}

internal data class ViewerProfile(val id: String, val name: String)

/** Portal connection owned by one viewer, or global when ownerProfileId is null. */
internal data class PortalProfile(
    val serial: String,
    val host: String,
    val mac: String,
    override val name: String = host,
    override val id: String = "",
    override val ownerProfileId: String? = null,
    val deviceId: String = "",
    val deviceId2: String = "",
) : SavedPlaylist

internal fun <T : SavedPlaylist> playlistsForViewer(playlists: List<T>, viewerId: String): List<T> =
    playlists.filter { it.ownerProfileId == null || it.ownerProfileId == viewerId }

private val settingsBackground = Color(0xFF101314)
private val settingsPanel = Color(0xFF24282A)
private val settingsHeader = Color(0xFF303436)
private val settingsMuted = Color(0xFFABB0B3)
private val settingsBlue = Color(0xFF168DD0)

/** Viewer names contain no credentials and stay in ordinary app-private storage. */
private class ViewerProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("viewer-profiles-v1", Context.MODE_PRIVATE)

    fun initialized(): Boolean = prefs.getBoolean("initialized", false)

    fun initialize() {
        check(prefs.edit().putBoolean("initialized", true).commit())
    }

    fun save(profiles: List<ViewerProfile>) {
        val data = JSONArray().apply {
            profiles.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
        }
        check(prefs.edit().putString("profiles", data.toString()).commit())
    }

    fun load(): List<ViewerProfile> {
        val data = prefs.getString("profiles", null) ?: return emptyList()
        val entries = JSONArray(data)
        return (0 until entries.length()).mapNotNull { index ->
            val row = entries.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = row.optString("name").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ViewerProfile(id, name)
        }
    }
}

/** Stores configuration encrypted; authentication tokens remain in memory only. */
private class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("portal-profile", Context.MODE_PRIVATE)
    // Never overwrite an unreadable or unsupported store with an empty UI state.
    @Volatile private var loadedSuccessfully = false
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey("portal-profile", null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder("portal-profile",
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
    }
    fun save(profiles: List<SavedPlaylist>, selectedIndex: Int) {
        check(loadedSuccessfully) { "Playlist store has not been loaded successfully." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = encodeSavedPlaylists(profiles).toByteArray(Charsets.UTF_8)
        check(prefs.edit().putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP))
            .putInt("selected_index", selectedIndex).commit())
    }
    fun selectedIndex(): Int = prefs.getInt("selected_index", 0) // Existing saved playlists predate selection persistence.
    fun select(index: Int) {
        check(loadedSuccessfully) { "Playlist store has not been loaded successfully." }
        check(prefs.edit().putInt("selected_index", index).commit())
    }
    fun clear() {
        check(loadedSuccessfully) { "Playlist store has not been loaded successfully." }
        check(prefs.edit().clear().commit())
    }
    fun load(): List<SavedPlaylist> {
        loadedSuccessfully = false
        val data = prefs.getString("data", null) ?: return emptyList<SavedPlaylist>().also {
            loadedSuccessfully = true
        }
        val iv = prefs.getString("iv", null) ?: error("Missing IV")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return decodeSavedPlaylists(String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8))
            .also { loadedSuccessfully = true }
    }
}

internal fun encodeSavedPlaylists(profiles: List<SavedPlaylist>): String = JSONArray().apply {
    profiles.forEach { profile ->
        val row = JSONObject().put("name", profile.name).put("id", profile.id)
            .put("owner_profile_id", profile.ownerProfileId ?: JSONObject.NULL)
        when (profile) {
            is PortalProfile -> row.put("protocol", "stalker")
                .put("serial", profile.serial).put("host", profile.host).put("mac", profile.mac)
                .put("device_id", profile.deviceId).put("device_id2", profile.deviceId2)
            is XtreamPlaylist -> row.put("protocol", "xtream")
                .put("host", profile.host).put("username", profile.username).put("password", profile.password)
        }
        put(row)
    }
}.toString()

internal fun decodeSavedPlaylists(plaintext: String): List<SavedPlaylist> {
    // Preserve profiles saved by the original single-profile implementation.
    val entries = if (plaintext.trimStart().startsWith("[")) JSONArray(plaintext)
        else JSONArray().put(JSONObject(plaintext))
    return (0 until entries.length()).map { index ->
        val json = entries.getJSONObject(index)
        val host = json.getString("host")
        val name = json.optString("name").ifBlank { host }
        val id = json.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
        val owner = json.optString("owner_profile_id").takeUnless { it.isBlank() || it == "null" }
        when (json.optString("protocol", "stalker")) {
            "stalker" -> PortalProfile(json.getString("serial"), host, json.getString("mac"),
                name, id, owner, json.optString("device_id"), json.optString("device_id2"))
            "xtream" -> XtreamPlaylist(id, name, owner, host,
                json.getString("username"), json.getString("password"))
            else -> error("Unsupported playlist protocol.")
        }
    }
}

internal fun encodePortalProfiles(profiles: List<PortalProfile>): String = encodeSavedPlaylists(profiles)

internal fun decodePortalProfiles(plaintext: String): List<PortalProfile> =
    decodeSavedPlaylists(plaintext).map {
        require(it is PortalProfile) { "This app version cannot open this playlist protocol." }
        it
    }

internal fun endpoint(host: String): String {
    val uri = URI(if (host.contains("://")) host else "http://$host")
    require(uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()
        && uri.userInfo == null && uri.query == null && uri.fragment == null
        && (uri.port == -1 || uri.port in 1..65535)) { "Enter a portal URL without credentials, a query or a fragment." }
    return uri.toString()
}

internal class PortalResponseFormatException : IllegalStateException("Portal returned non-JSON data.")
internal class PortalHttpException(val status: Int) : IllegalStateException("Portal returned HTTP $status.")
internal data class VerifiedPortal(val apiHost: String, val token: String, val watchdogSeconds: Int?)
internal data class PortalSession(val token: String, val watchdogSeconds: Int?)
internal data class PortalCounts(val channels: Int?, val moviesAndShows: Int?)

/** Route class only: never print a playlist URL or an API query in diagnostics. */
private fun routeKind(address: URI): String = when {
    address.path.isNullOrEmpty() || address.path == "/" -> "host"
    address.path.trimEnd('/').endsWith("/c", ignoreCase = true) -> "browser"
    address.path.endsWith(".php", ignoreCase = true) -> "api"
    else -> "other"
}

/** Local debug-only comparison identity; never store provider identifiers in source control. */
internal data class CapturedIdentity(val mac: String, val serial: String, val adid: String,
    val random: String, val hwVersion2: String, val handshakePrehash: String, val profilePrehash: String)

private fun capturedIdentity(profile: PortalProfile): CapturedIdentity? {
    if (!BuildConfig.DEBUG || BuildConfig.CAPTURED_HOST.isBlank() ||
        !URI(profile.host).host.equals(BuildConfig.CAPTURED_HOST, ignoreCase = true) ||
        !profile.mac.equals(BuildConfig.CAPTURED_MAC, ignoreCase = true)) return null
    val identity = CapturedIdentity(BuildConfig.CAPTURED_MAC, BuildConfig.CAPTURED_SERIAL,
        BuildConfig.CAPTURED_ADID, BuildConfig.CAPTURED_RANDOM, BuildConfig.CAPTURED_HW_VERSION_2,
        BuildConfig.CAPTURED_HANDSHAKE_PREHASH, BuildConfig.CAPTURED_PROFILE_PREHASH)
    return identity.takeIf { listOf(it.mac, it.serial, it.adid, it.random, it.hwVersion2,
        it.handshakePrehash, it.profilePrehash).all(String::isNotBlank) }
}

private fun encoded(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun capturedHandshakeQuery(identity: CapturedIdentity): String =
    "type=stb&action=handshake&token=&prehash=${encoded(identity.handshakePrehash)}"

internal fun capturedProfileQuery(identity: CapturedIdentity, timestamp: Long,
    deviceId: String = "", deviceId2: String = ""): String {
    val version = "ImageDescription: 0.2.18-r22-pub-270; ImageDate: Tue Dec 19 11:33:53 EET 2017; " +
        "PORTAL version: 5.6.1; API Version: JS API version: 328; " +
        "STB API version: 134; Player Engine version: 0x566"
    val metrics = JSONObject().put("mac", identity.mac).put("sn", identity.serial)
        .put("model", "MAG270").put("type", "STB").put("uid", "")
        .put("random", identity.random).toString()
    return "type=stb&action=get_profile&ver=${encoded(version)}&sn=${encoded(identity.serial)}" +
        "&stb_type=MAG270&client_type=STB&image_version=0.2.18" +
        "&device_id=${encoded(deviceId)}&device_id2=${encoded(deviceId2)}" +
        "&auth_second_step=1&hw_version=1.7-BD-00&not_valid_token=0" +
        "&metrics=${encoded(metrics)}&hw_version_2=${encoded(identity.hwVersion2)}" +
        "&timestamp=$timestamp&api_signature=262&prehash=${encoded(identity.profilePrehash)}"
}

internal fun capturedHeaders(builder: Request.Builder, identity: CapturedIdentity): Request.Builder =
    builder.apply { capturedHeaderValues(identity).forEach { (name, value) -> header(name, value) } }

private fun capturedHeaderValues(identity: CapturedIdentity): Map<String, String> = mapOf(
    "Cookie" to "mac=${identity.mac}; timezone=America%2FMontreal; adid=${identity.adid}",
    "User-Agent" to "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3",
    "X-User-Agent" to "Model: MAG270; Link: WiFi",
    "Connection" to "Keep-Alive",
)

/** Identical explicit portal identity headers for API and opted-in direct movie playback. */
internal fun portalHeaders(profile: PortalProfile, token: String?): Map<String, String> {
    val identity = capturedIdentity(profile)
    val headers = if (identity == null) mapOf(
        "Cookie" to "mac=${profile.mac}; stb_lang=en; timezone=${encoded(TimeZone.getDefault().id)}",
        "User-Agent" to "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG250 stbapp ver: 4 rev: 1812 Safari/533.3",
        "Accept" to "application/json, text/javascript, */*; q=0.01",
    ) else capturedHeaderValues(identity)
    return if (token == null) headers else headers + ("Authorization" to "Bearer $token")
}

/** STB browser-entry headers for VOD; Host must remain the actual request destination. */
internal fun vodHeaders(profile: PortalProfile, token: String?): Map<String, String> {
    val uri = URI(profile.host)
    val path = uri.path.removeSuffix("/server/load.php").removeSuffix("/portal.php")
    val browser = if (path != uri.path) "${uri.scheme}://${uri.rawAuthority}${path.trimEnd('/')}/c/" else null
    // OkHttp adds Accept-Encoding: gzip on the wire and transparently decompresses
    // responses only if we leave this header unset on the application request.
    return portalHeaders(profile, token) + (browser?.let { mapOf("Referer" to it) } ?: emptyMap())
}

internal fun portalRequest(profile: PortalProfile, query: String, token: String? = null,
    container: AppContainer = AppContainer(), clientOverride: OkHttpClient? = null): Any {
    // Routine diagnostics remain sanitized. A dedicated debug-only wire stream is
    // enabled below for episode/detail and VOD create_link troubleshooting.
    val params = "https://localhost/?$query".toHttpUrl()
    val type = params.queryParameter("type")?.takeIf {
        it in setOf("stb", "itv", "vod", "series", "account_info", "watchdog", "epg")
    } ?: "other"
    val action = params.queryParameter("action")?.takeIf {
        it in setOf("handshake", "get_profile", "get_main_info", "get_genres",
            "get_categories", "get_all_channels", "get_ordered_list", "get_info", "get_seasons",
            "get_series_info", "get_episodes", "get_series_data", "create_link",
            "get_short_epg", "get_epg_info", "get_simple_data_table", "get_events")
    } ?: "other"
    val stage = "$type.$action"
    val wireRequestId = if (BuildConfig.DEBUG && type == "vod" &&
        ((action == "get_ordered_list" && params.queryParameter("movie_id") != null) ||
            action == "get_info" || action == "create_link")) wireRequestSequence.incrementAndGet() else null
    var address = URI("${profile.host}?$query")
    val visited = mutableSetOf<URI>()
    try {
        repeat(6) { hop ->
            check(visited.add(address)) { "Portal redirect loop." }
            val started = System.nanoTime()
            val request = Request.Builder().url(address.toString()).apply {
                val headers = if (type == "vod" && action != "create_link") vodHeaders(profile, token)
                    else portalHeaders(profile, token)
                headers.forEach { (name, value) -> header(name, value) }
            }.build()
            wireRequestId?.let { requestId ->
                logWireChunks(requestId, "request.method", request.method)
                logWireChunks(requestId, "request.url", request.url.toString())
                // Portal operations use GET. Authentication headers and cookies
                // are intentionally excluded from this diagnostic stream.
                logWireChunks(requestId, "request.body", "<empty: GET request>")
            }
            val client = clientOverride
                ?: if (type == "stb") container.handshakeClient else container.portalClient
            client.newCall(request).execute().use { response ->
                val status = response.code
                wireRequestId?.let { requestId ->
                    logWireChunks(requestId, "response.status", status.toString())
                }
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                    "stage=$stage http=$status hop=$hop route=${routeKind(address)} " +
                        "content=${when {
                            response.header("Content-Type")?.startsWith("application/json", ignoreCase = true) == true -> "json"
                            response.header("Content-Type")?.startsWith("text/html", ignoreCase = true) == true -> "html"
                            response.header("Content-Type") == null -> "missing"
                            else -> "other"
                        }} elapsedMs=${(System.nanoTime() - started) / 1_000_000}")
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = response.header("Location")
                    check(hop < 5) { "Too many portal redirects." }
                    address = portalRedirect(address, location)
                    wireRequestId?.let { requestId ->
                        logWireChunks(requestId, "response.body", "<not read: redirect>")
                    }
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                        "stage=$stage redirectHop=${hop + 1} targetRoute=${routeKind(address)}")
                    return@repeat
                }
                if (status != 200) {
                    wireRequestId?.let { requestId ->
                        val errorBuffer = Buffer()
                        response.body?.source()?.let { source ->
                            while (errorBuffer.size <= 1024L * 1024 &&
                                source.read(errorBuffer, 1024L * 1024 + 1 - errorBuffer.size) != -1L) { }
                        }
                        val errorBody = if (errorBuffer.size <= 1024L * 1024)
                            errorBuffer.readString(Charsets.UTF_8)
                        else "<response body exceeds 1 MiB limit>"
                        logWireChunks(requestId, "response.body", errorBody)
                    }
                }
                if (status != 200) throw PortalHttpException(status)
                val buffer = Buffer()
                response.body?.source()?.let { source ->
                    while (buffer.size <= 1024L * 1024 &&
                        source.read(buffer, 1024L * 1024 + 1 - buffer.size) != -1L) { }
                }
                check(buffer.size <= 1024 * 1024) { "Portal response is too large." }
                val body = buffer.readByteArray()
                val response = String(body, Charsets.UTF_8)
                wireRequestId?.let { requestId ->
                    logWireChunks(requestId, "response.body", response)
                }
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=$stage bytes=${body.size} hop=$hop")
                if (!response.trimStart().startsWith("{")) {
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=$stage format=nonJson hop=$hop")
                    throw PortalResponseFormatException()
                }
                val result = try {
                    JSONObject(response).get("js")
                } catch (error: JSONException) {
                    if (stage == "stb.handshake") throw PortalResponseFormatException()
                    throw error
                }
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=$stage parsed=${result.javaClass.simpleName}")
                return result
            }
        }
        error("Too many portal redirects.")
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
        throw error
    }
}

internal fun testPortal(profile: PortalProfile, container: AppContainer): VerifiedPortal {
    var lastFailure: Exception? = null
    for ((index, candidate) in portalApiCandidates(profile.host).withIndex()) {
        val apiProfile = profile.copy(host = candidate)
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
            "stage=portal.discovery candidate=$index route=${routeKind(URI(candidate))} trying=true")
        try {
            val session = verifyPortal(apiProfile, container)
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=portal.discovery candidate=$index verified=true")
            return VerifiedPortal(candidate, session.token, session.watchdogSeconds)
        } catch (error: PortalResponseFormatException) {
            lastFailure = error
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                "stage=portal.discovery candidate=$index rejected=invalidResponse")
        } catch (error: PortalHttpException) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                "stage=portal.discovery candidate=$index rejected=http status=${error.status}")
            if (error.status !in listOf(404, 405, 500, 502, 503, 504)) throw error
            lastFailure = error
        }
    }
    throw lastFailure ?: PortalResponseFormatException()
}

/** Read the server-reported totals from each filtered first page. */
internal fun portalCounts(profile: PortalProfile, verified: VerifiedPortal,
    container: AppContainer): PortalCounts {
    val apiProfile = profile.copy(host = verified.apiHost)
    fun total(kind: String, filter: String): Int? = try {
        val result = portalRequest(apiProfile,
            "type=$kind&action=get_ordered_list&$filter&p=1" +
                (if (kind == "itv") "&sortby=number&fav=0&search=" else "") +
                "&JsHttpRequest=1-xml", verified.token, container)
        (result as? JSONObject)?.optInt("total_items", -1)?.takeIf { it >= 0 }.also {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                "stage=portal.counts kind=$kind totalKnown=${it != null}")
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
            "stage=portal.counts kind=$kind failure=${error.javaClass.simpleName}")
        null
    }
    return PortalCounts(total("itv", "genre=*"), total("vod", "category=*"))
}

/** The same authenticated profile query is used for verification and resume health checks. */
internal fun portalProfileQuery(profile: PortalProfile): String {
    val identity = capturedIdentity(profile)
    if (identity != null) return capturedProfileQuery(identity, System.currentTimeMillis() / 1000,
        profile.deviceId, profile.deviceId2)
    val serialParam = if (profile.serial.isBlank()) "" else "&sn=${URLEncoder.encode(profile.serial, "UTF-8")}"
    val deviceIdParam = if (profile.deviceId.isBlank()) "" else "&device_id=${encoded(profile.deviceId)}"
    val deviceId2Param = if (profile.deviceId2.isBlank()) "" else "&device_id2=${encoded(profile.deviceId2)}"
    return "type=stb&action=get_profile${serialParam}${deviceIdParam}${deviceId2Param}" +
        "&stb_type=MAG250&hw_version=1.7-BD-00&image_version=218&client_type=STB" +
        "&JsHttpRequest=1-xml"
}

internal fun verifyPortal(profile: PortalProfile, container: AppContainer): PortalSession {
    fun request(query: String, token: String? = null) =
        portalRequest(profile, query, token, container) as? JSONObject ?: throw PortalResponseFormatException()
    val identity = capturedIdentity(profile)
    val token = try {
        request(identity?.let(::capturedHandshakeQuery)
            ?: "type=stb&action=handshake&token=&JsHttpRequest=1-xml").getString("token")
            .also { check(it.isNotBlank() && it.none { char -> char == '\r' || char == '\n' }) }
    } catch (error: Exception) {
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=stb.handshake.validate failure=${error.javaClass.simpleName}")
        throw error
    }
    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=stb.handshake.validate tokenPresent=true")
    val profileResult = try {
        val profileResult = request(portalProfileQuery(profile), token)
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
            "stage=stb.get_profile.validate hasId=${profileResult.has("id")} " +
                "hasError=${profileResult.has("error")} status=${profileResult.optInt("status", -1)} " +
                "messageKind=${when (profileResult.optString("msg")) {
                    "Authentication request" -> "registration"
                    "Time out of sync" -> "clock"
                    else -> "other"
                }}")
        if (profileResult.has("error") || !profileResult.has("id")) {
            // A browser /c entry may answer with JSON that is not a usable API
            // profile. Try discovered routes only in that case, not for an API
            // endpoint that rejected the account.
            if (URI(profile.host).path.trimEnd('/').endsWith("/c", ignoreCase = true))
                throw PortalResponseFormatException()
            error("Portal did not return a valid profile.")
        }
        profileResult
    } catch (error: Exception) {
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=stb.get_profile.validate failure=${error.javaClass.simpleName}")
        throw error
    }
    return PortalSession(token, profileResult.optInt("watchdog_timeout", 0).takeIf { it in 15..3600 })
}

/** Android often hides hardware MACs; never substitute the platform's placeholder or a fabricated MAC. */
private fun availableDeviceMac(): String? = try {
    NetworkInterface.getNetworkInterfaces()?.toList()
        ?.filter { it.name == "eth0" || it.name == "wlan0" }
        ?.firstNotNullOfOrNull { network ->
            network.hardwareAddress?.takeIf { it.size == 6 }?.joinToString(":") {
                "%02X".format(it.toInt() and 0xFF)
            }?.takeUnless { it == "02:00:00:00:00:00" || it == "00:00:00:00:00:00" }
        }
} catch (_: Exception) { null }

@Composable
fun ProfileSetup() {
    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as TvApplication).container }
    val providerFactory = remember(container) { PlaylistProviderFactory(container) }
    val stalkerProvider = remember(providerFactory) { providerFactory.stalker() }
    val store = remember { ProfileStore(context) }
    val viewerStore = remember { ViewerProfileStore(context) }
    val categoryStore = remember { VodCategoryKindStore(context) }
    val channelIndexStore = remember { ChannelIndexStore(context) }
    var viewerProfiles by remember { mutableStateOf<List<ViewerProfile>>(emptyList()) }
    var activeViewer by remember { mutableStateOf<ViewerProfile?>(null) }
    var viewerName by remember { mutableStateOf("") }
    var playlists by remember { mutableStateOf<List<SavedPlaylist>>(emptyList()) }
    var loadingProfiles by remember { mutableStateOf(true) }
    var screen by remember { mutableStateOf("viewerChooser") }
    var privacyReturnScreen by remember { mutableStateOf("viewerChooser") }
    var settingsReturnScreen by remember { mutableStateOf("landing") }
    var settingsOrigin by remember { mutableStateOf("landing") }
    var playlistReturnScreen by remember { mutableStateOf("landing") }
    var playlistForEveryone by remember { mutableStateOf(false) }
    var playlistProtocol by remember { mutableStateOf("stalker") }
    var xtreamUsername by remember { mutableStateOf("") }
    var xtreamPassword by remember { mutableStateOf("") }
    var xtreamConnected by remember { mutableStateOf<XtreamPlaylist?>(null) }
    var xtreamRepository by remember { mutableStateOf<XtreamContentRepository?>(null) }
    var reconnectXtream by remember { mutableStateOf<XtreamPlaylist?>(null) }
    var reconnectXtreamForce by remember { mutableStateOf(false) }
    var xtreamProgress by remember { mutableStateOf(XtreamPreparationProgress()) }
    DisposableEffect(xtreamRepository) {
        val repository = xtreamRepository
        onDispose { repository?.close() }
    }
    var serial by remember { mutableStateOf("") }
    var deviceId by remember { mutableStateOf("") }
    var deviceId2 by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var mac by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var selectedProfile by remember { mutableStateOf<PortalProfile?>(null) }
    var sessionToken by remember { mutableStateOf<String?>(null) }
    var sessionApiHost by remember { mutableStateOf<String?>(null) }
    var sessionWatchdogSeconds by remember { mutableStateOf<Int?>(null) }
    // Bumped only by a manual Connect / Refresh playlist so those actions always
    // install a new token instead of reusing the current in-memory session.
    var sessionEpoch by remember { mutableIntStateOf(0) }
    var sessionCategoryKinds by remember { mutableStateOf<Map<String, ContentKind>>(emptyMap()) }
    var sessionVodCategories by remember { mutableStateOf<List<Category>?>(null) }
    var sessionChannelIndex by remember { mutableStateOf<List<ChannelIndexEntry>?>(null) }
    var scanningCategories by remember { mutableStateOf(false) }
    var scannedCategories by remember { mutableIntStateOf(0) }
    var totalCategories by remember { mutableIntStateOf(0) }
    var indexingChannels by remember { mutableStateOf(false) }
    var indexedChannels by remember { mutableIntStateOf(0) }
    var channelIndexNotice by remember { mutableStateOf<String?>(null) }
    var processedNotice by remember { mutableStateOf<String?>(null) }
    var reconnectProfile by remember { mutableStateOf<PortalProfile?>(null) }
    var reconnectRefreshCategories by remember { mutableStateOf(false) }
    var reconnectRefreshChannels by remember { mutableStateOf(false) }
    var processedCounts by remember { mutableStateOf<PortalCounts?>(null) }
    var processedName by remember { mutableStateOf("") }
    var editingIndex by remember { mutableIntStateOf(-1) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var editingViewerIndex by remember { mutableIntStateOf(-1) }
    var confirmingViewerDelete by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editHost by remember { mutableStateOf("") }
    var editMac by remember { mutableStateOf("") }
    var editSerial by remember { mutableStateOf("") }
    var editDeviceId by remember { mutableStateOf("") }
    var editDeviceId2 by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val firstFocus = remember { FocusRequester() }
    // A newly created activity starts at Home, not a restored player/details route.
    val homeInstance = remember { java.util.UUID.randomUUID().toString() }
    fun connectXtream(profile: XtreamPlaylist, force: Boolean = false) {
        reconnectXtream = profile
        reconnectXtreamForce = force
        xtreamProgress = XtreamPreparationProgress()
        busy = true
        message = "Testing connection…"
        screen = "connecting"
        scope.launch {
            var preparing: XtreamContentRepository? = null
            try {
                when (XtreamClient(container.portalClient).verify(profile)) {
                    XtreamVerification.Connected -> {
                        val index = playlists.indexOf(profile)
                        if (index < 0) {
                            val updated = playlists + profile
                            withContext(Dispatchers.IO) { store.save(updated, updated.lastIndex) }
                            playlists = updated
                        } else withContext(Dispatchers.IO) { store.select(index) }
                        val repository = withContext(Dispatchers.IO) {
                            XtreamContentRepository(profile, XtreamClient(container.channelIndexClient),
                                SqliteXtreamVodIndex(context.applicationContext, profile, force))
                        }
                        preparing = repository
                        xtreamProgress = repository.prepareCatalogue { update ->
                            scope.launch {
                                if (reconnectXtream == profile && !xtreamProgress.complete) xtreamProgress = update
                            }
                        }
                        selectedProfile = null
                        xtreamRepository = repository
                        preparing = null
                        xtreamConnected = profile
                        xtreamUsername = ""
                        xtreamPassword = ""
                        message = ""
                        screen = "xtreamPrepared"
                    }
                    XtreamVerification.Rejected -> message = "Account rejected or inactive. Check your credentials."
                    XtreamVerification.Unavailable -> message = "Cannot verify the server. Check the address and connection."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Could not prepare the playlist. Check your connection and retry."
            } finally {
                preparing?.close()
                busy = false
            }
        }
    }
    /**
     * Keep checkpoints while a scan runs and replace the completed map only when
     * every category probe finishes. An interrupted scan resumes on the next
     * connection instead of starting over.
     */
    suspend fun scanAndStoreCategoryKinds(profile: PortalProfile,
        verified: VerifiedPortal): ScannedVodCategories {
        scanningCategories = true
        scannedCategories = 0
        totalCategories = 0
        return try {
            val resume = try {
                withContext(Dispatchers.IO) { categoryStore.loadCheckpoint(profile) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            resume?.let {
                scannedCategories = it.checked.size
                totalCategories = maxOf(totalCategories, it.checked.size)
            }
            val scanned = scanVodCategoryKinds(
                profile = profile,
                verified = verified,
                container = container,
                resume = resume,
                onCheckpoint = { checkpoint ->
                    withContext(Dispatchers.IO) { categoryStore.saveCheckpoint(profile, checkpoint) }
                },
                onProgress = { done, total ->
                    scannedCategories = done
                    totalCategories = total
                },
            )
            withContext(Dispatchers.IO) {
                if (scanned.complete) categoryStore.save(profile, scanned)
                else categoryStore.saveCheckpoint(profile,
                    VodCategoryScanCheckpoint(scanned.categories, scanned.kinds, scanned.checked))
            }
            scanned
        } finally {
            scanningCategories = false
        }
    }
    /**
     * Reuses a completed index, or builds and persists it once. A failed build
     * never replaces a previous index and never blocks the playlist connection.
     */
    suspend fun loadOrBuildChannelIndex(profile: PortalProfile, verified: VerifiedPortal,
        force: Boolean): List<ChannelIndexEntry>? {
        val existing = try {
            withContext(Dispatchers.IO) { channelIndexStore.load(profile) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (!force && existing != null && !indexRefreshDue(
                withContext(Dispatchers.IO) { channelIndexStore.builtAt(profile) },
                System.currentTimeMillis())) return existing
        indexingChannels = true
        indexedChannels = existing?.size ?: 0
        channelIndexNotice = null
        return try {
            val entries = coroutineScope {
                val updates = kotlinx.coroutines.channels.Channel<Int>(kotlinx.coroutines.channels.Channel.CONFLATED)
                val receiver = launch { for (count in updates) indexedChannels = count }
                try {
                    scanChannelIndex(profile, verified, container) { updates.trySend(it) }
                } finally {
                    updates.close()
                    receiver.join()
                }
            }
            withContext(Dispatchers.IO) { channelIndexStore.save(profile, entries) }
            indexedChannels = entries.size
            entries
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                "stage=channel.index failure=${error.javaClass.simpleName}")
            channelIndexNotice = if (existing == null)
                "Connected, but channel search is unavailable. Refresh channels to retry."
            else "Connected, but channels could not be refreshed. Using the previous index."
            existing
        } finally {
            indexingChannels = false
        }
    }
    /** Connect and Refresh playlist both replace the whole in-memory session. */
    fun installSession(verified: VerifiedPortal) {
        sessionApiHost = verified.apiHost
        sessionWatchdogSeconds = verified.watchdogSeconds
        sessionToken = verified.token
        sessionEpoch++
    }
    fun connect(profile: PortalProfile, refreshCategoryMap: Boolean = false, refreshChannels: Boolean = false) {
        reconnectXtream = null
        val viewer = activeViewer ?: return
        xtreamConnected = null
        selectedProfile = profile
        sessionToken = null
        sessionApiHost = null
        sessionWatchdogSeconds = null
        sessionCategoryKinds = emptyMap()
        sessionVodCategories = null
        sessionChannelIndex = null
        scanningCategories = false
        scannedCategories = 0
        totalCategories = 0
        indexingChannels = false
        indexedChannels = 0
        channelIndexNotice = null
        processedNotice = null
        reconnectProfile = profile
        reconnectRefreshCategories = refreshCategoryMap
        reconnectRefreshChannels = refreshChannels
        busy = true
        screen = "connecting"
        message = "Connecting…"
        scope.launch {
            var stage = "portal.verify"
            try {
                val verified = withContext(Dispatchers.IO) { stalkerProvider.verify(profile) }
                installSession(verified)
                var refreshNotice: String? = null
                try {
                    withContext(Dispatchers.IO) {
                    stage = "profile.store.select"
                    val index = playlists.indexOf(profile).also { require(it >= 0) }
                    require(profile.ownerProfileId == null || profile.ownerProfileId == viewer.id)
                    if (store.selectedIndex() != index) store.select(index)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    refreshNotice = "Connected, but the playlist selection could not be saved."
                }
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=playlist.connect verified=true")
                val stored = try {
                    withContext(Dispatchers.IO) {
                        Triple(categoryStore.load(profile), categoryStore.loadCategories(profile),
                            categoryStore.loadCheckpoint(profile))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Triple<Map<String, ContentKind>?, List<Category>?, VodCategoryScanCheckpoint?>(
                        null, null, null)
                }
                val completedKinds = stored.first
                val categoryCheckpoint = stored.third
                sessionCategoryKinds = completedKinds ?: categoryCheckpoint?.kinds.orEmpty()
                sessionVodCategories = stored.second
                val refreshCategories = refreshCategoryMap || categoryCheckpoint != null ||
                    completedKinds == null && stored.second == null ||
                    indexRefreshDue(withContext(Dispatchers.IO) { categoryStore.builtAt(profile) },
                        System.currentTimeMillis())
                if (refreshCategories) {
                    stage = "playlist.scan"
                    // The category scan and the complete channel index are independent.
                    coroutineScope {
                        val categories = async {
                            try {
                                scanAndStoreCategoryKinds(profile, verified)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                                    "stage=playlist.scan failure=${error.javaClass.simpleName}")
                                null
                            }
                        }
                        val channels = async {
                            loadOrBuildChannelIndex(profile, verified, force = refreshCategoryMap || refreshChannels)
                        }
                        val scan = categories.await()
                        if (scan != null) {
                            // A partial scan adds the categories it just checked but
                            // keeps previous labels for categories it has not reached.
                            sessionCategoryKinds = if (scan.complete) scan.kinds
                            else completedKinds.orEmpty() + scan.kinds
                            sessionVodCategories = scan.categories
                            if (!scan.complete) refreshNotice =
                                "Connected. Category preparation will continue on the next connection or refresh."
                        } else {
                            refreshNotice = "Connected, but playlist categories could not be refreshed."
                        }
                        sessionChannelIndex = channels.await()
                    }
                } else {
                    stage = "channel.index"
                    sessionChannelIndex = loadOrBuildChannelIndex(profile, verified, force = refreshChannels)
                }
                reconnectProfile = null
                message = "Connection successful."
                screen = "home"
                listOfNotNull(refreshNotice, channelIndexNotice).takeIf { it.isNotEmpty() }?.let {
                    android.widget.Toast.makeText(context, it.joinToString("\n"),
                        android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
                if (sessionToken != null) {
                    reconnectProfile = null
                    screen = "home"
                    android.widget.Toast.makeText(context,
                        "Connected, but playlist preparation could not be completed.",
                        android.widget.Toast.LENGTH_LONG).show()
                } else {
                    selectedProfile = null
                    message = if (error is PortalHttpException && error.status == 429)
                        "The portal is limiting requests (HTTP 429). Wait before retrying."
                    else "Connection failed. Check the host, registration and server, then retry."
                }
            } finally {
                scanningCategories = false
                indexingChannels = false
                busy = false
            }
        }
    }
    fun edit(index: Int) {
        val profile = playlists[index] as? PortalProfile
        editingIndex = index
        confirmingDelete = false
        message = ""
        if (profile == null) return
        editName = profile.name
        editHost = profile.host
        editMac = profile.mac
        editSerial = profile.serial
        editDeviceId = profile.deviceId
        editDeviceId2 = profile.deviceId2
        message = ""
    }
    LaunchedEffect(Unit) {
        val detected = withContext(Dispatchers.IO) { availableDeviceMac() }
        if (mac.isBlank() && detected != null) mac = detected
    }
    LaunchedEffect(Unit) {
        try {
            val (savedViewers, savedPlaylists) = withContext(Dispatchers.IO) {
                // Older playlists have no owner and remain available to every viewer.
                // Never erase portal data or cached indexes during viewer setup.
                val saved = viewerStore.load() to store.load()
                if (!viewerStore.initialized()) viewerStore.initialize()
                saved
            }
            viewerProfiles = savedViewers
            playlists = savedPlaylists
            screen = if (savedViewers.isEmpty()) "viewerCreate" else "viewerChooser"
        } catch (error: Exception) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=profile.store.load failure=${error.javaClass.simpleName}")
            message = "Saved playlists could not be read. Existing data has not been replaced."
        }
        finally { loadingProfiles = false }
    }
    LaunchedEffect(screen, busy, loadingProfiles) {
        if (screen != "home" && !confirmingDelete && !confirmingViewerDelete &&
            !(screen == "connecting" && busy)) {
            withFrameNanos { }
            // Connection and playlist loading can replace the screen before its
            // first focus target is attached. Do not crash during that transition.
            try { firstFocus.requestFocus() } catch (_: IllegalStateException) { }
        }
    }
    val connectedProfile = selectedProfile
    val connectedToken = sessionToken
    val activeApiHost = sessionApiHost
    // Manual Connect / Refresh playlist bumps sessionEpoch and replaces the whole
    // holder. Silent recovery only swaps the token inside the current holder.
    val portalSession = remember(connectedProfile, connectedToken, activeApiHost, sessionEpoch) {
        if (connectedProfile == null || connectedToken == null || activeApiHost == null) null else {
            stalkerProvider.openSession(connectedProfile,
                VerifiedPortal(activeApiHost, connectedToken, sessionWatchdogSeconds))
        }
    }
    LaunchedEffect(portalSession, sessionWatchdogSeconds) {
        val session = portalSession ?: return@LaunchedEffect
        val interval = sessionWatchdogSeconds ?: return@LaunchedEffect
        while (true) {
            delay(interval * 1_000L)
            try {
                withContext(Dispatchers.IO) { session.keepAlive() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                    "stage=watchdog.get_events failure=${error.javaClass.simpleName}")
            }
        }
    }
    // Keep-alive timers do not survive process suspension. Revalidate on resume
    // so a returned TV does not discover an expired token on its first action.
    LifecycleResumeEffect(portalSession) {
        val session = portalSession
        if (session != null) scope.launch(Dispatchers.IO) { session.healthCheck() }
        onPauseOrDispose { }
    }
    BackHandler(screen == "landing" && !busy) {
        activeViewer = null
        selectedProfile = null
        sessionToken = null
        sessionApiHost = null
        sessionWatchdogSeconds = null
        sessionCategoryKinds = emptyMap()
        sessionVodCategories = null
        sessionChannelIndex = null
        screen = "viewerChooser"
    }
    BackHandler(screen !in listOf("landing", "home", "demo", "connecting", "viewerChooser", "viewerCreate")) {
        if (!busy) screen = when (screen) {
            "settings" -> if (confirmingDelete) {
                confirmingDelete = false
                "settings"
            } else if (editingIndex >= 0) {
                editingIndex = -1
                "settings"
            } else if (settingsReturnScreen == "home" && sessionToken == null && xtreamConnected == null) "landing"
            else settingsReturnScreen
            "profiles" -> "mainSettings"
            "profile" -> if (confirmingViewerDelete) {
                confirmingViewerDelete = false
                "profile"
            } else {
                editingViewerIndex = -1
                "profiles"
            }
            "mainSettings" -> if (settingsOrigin == "home" &&
                sessionToken == null && xtreamConnected == null) "landing" else settingsOrigin
            "form", "xtreamForm" -> "playlistScope"
            "playlistScope" -> "protocol"
            "protocol" -> playlistReturnScreen
            "privacy" -> privacyReturnScreen
            "xtreamPrepared" -> "home"
            "demoIntro" -> if (viewerProfiles.isEmpty()) "viewerCreate" else "viewerChooser"
            "home" -> "settings"
            else -> "landing"
        }
    }
    val viewer = activeViewer
    val visiblePlaylists = remember(playlists, viewer) {
        if (viewer == null) emptyList()
        else playlistsForViewer(playlists, viewer.id)
    }
    LaunchedEffect(screen) {
        if (screen != "settings") confirmingDelete = false
        if (screen != "profile") confirmingViewerDelete = false
    }
    if (screen == "demo") {
        BackHandler { screen = "viewerChooser" }
        val demoContainer = remember { com.ykinger.vibetv.AppContainer(com.ykinger.vibetv.core.MockContentRepository()) }
        TvApp(demoContainer, profileName = "Demo",
            onProfileSettings = {
                settingsOrigin = "demo"; settingsReturnScreen = "mainSettings"
                editingIndex = -1; screen = "mainSettings"
            },
            onSwitchProfile = { screen = "viewerChooser" })
        return
    }
    val activeXtream = xtreamConnected
    val settingsOverHome = settingsOrigin == "home" &&
        (screen == "mainSettings" || screen == "settings" || screen == "profiles" ||
            screen == "profile" || (screen == "privacy" && privacyReturnScreen == "mainSettings"))
    val settingsOverDemo = settingsOrigin == "demo" &&
        (screen == "mainSettings" || screen == "settings" || screen == "profiles" ||
            screen == "profile" || (screen == "privacy" && privacyReturnScreen == "mainSettings"))
    if (settingsOverDemo) {
        val demoContainer = remember { com.ykinger.vibetv.AppContainer(com.ykinger.vibetv.core.MockContentRepository()) }
        TvApp(demoContainer, profileName = "Demo",
            onProfileSettings = { screen = "mainSettings" },
            onSwitchProfile = { screen = "viewerChooser" })
    }
    if ((screen == "home" || settingsOverHome) && activeXtream != null) {
        val repository = requireNotNull(xtreamRepository)
        val xtreamContainer = remember(repository) { AppContainer(repository) }
        key(homeInstance, activeXtream.id) {
            TvApp(xtreamContainer, profileName = viewer?.name.orEmpty(),
                onProfileSettings = {
                    settingsOrigin = "home"; settingsReturnScreen = "mainSettings"
                    editingIndex = -1; screen = "mainSettings"
                },
                onSwitchProfile = { xtreamConnected = null; xtreamRepository = null; activeViewer = null; screen = "viewerChooser" })
        }
        if (screen == "home") return
    }
    if ((screen == "home" || settingsOverHome) && activeXtream == null &&
        connectedProfile != null && connectedToken != null &&
        activeApiHost != null && portalSession != null) {
        val session = portalSession
        val repository = remember(session, sessionCategoryKinds, sessionVodCategories, sessionChannelIndex) {
            stalkerProvider.createRepository(connectedProfile,
                VerifiedPortal(activeApiHost, connectedToken, sessionWatchdogSeconds), session,
                StalkerPreparation(sessionCategoryKinds, vodCategories = sessionVodCategories,
                onVodCategoriesLoaded = { categories ->
                    categoryStore.saveCategories(connectedProfile, categories)
                }, channelIndex = sessionChannelIndex))
        }
        val container = remember(repository) { com.ykinger.vibetv.AppContainer(repository) }
        key(homeInstance) {
            TvApp(container, profileName = viewer?.name.orEmpty(),
                sessionStatus = session.status,
                onProfileSettings = {
                    settingsOrigin = "home"; settingsReturnScreen = "mainSettings"
                    editingIndex = -1; screen = "mainSettings"
                },
                onSwitchProfile = {
                    selectedProfile = null
                    sessionToken = null
                    sessionApiHost = null
                    sessionWatchdogSeconds = null
                    sessionCategoryKinds = emptyMap()
                    sessionVodCategories = null
                    sessionChannelIndex = null
                    activeViewer = null
                    screen = "viewerChooser"
                })
        }
        if (screen == "home") return
    }
    when (screen) {
        "privacy" -> PrivacyPolicyScreen(modal = settingsOverHome || settingsOverDemo,
            onBack = { screen = privacyReturnScreen })
        "mainSettings" -> SettingsPanel("Settings", modal = settingsOverHome || settingsOverDemo,
            onDismiss = { screen = if (settingsOrigin == "home" &&
                sessionToken == null && xtreamConnected == null) "landing" else settingsOrigin }) {
            SettingsItem("Playlists", modifier = Modifier.focusRequester(firstFocus)) {
                settingsReturnScreen = "mainSettings"
                editingIndex = -1
                screen = "settings"
            }
            SettingsItem("Profiles") {
                message = ""
                editingViewerIndex = -1
                screen = "profiles"
            }
            SettingsItem("Privacy policy") {
                privacyReturnScreen = "mainSettings"
                screen = "privacy"
            }
        }
        "demoIntro" -> Box(Modifier.fillMaxSize().background(settingsBackground),
            contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth(0.8f), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Text("Explore the demo", fontSize = 30.sp, color = Color.White)
                Text("The catalogue is fictional. All playable items use the same bundled sample video.",
                    color = Color.White)
                Text("Sample excerpt: Big Buck Bunny © Blender Foundation, CC BY 3.0. Excerpted from the original.",
                    color = Color.White)
                Text("https://peach.blender.org/  ·  https://creativecommons.org/licenses/by/3.0/",
                    color = settingsMuted)
                Button(onClick = { screen = "demo" }, modifier = Modifier.focusRequester(firstFocus)) {
                    Text("Start demo")
                }
                Button(onClick = { screen = if (viewerProfiles.isEmpty()) "viewerCreate" else "viewerChooser" }) {
                    Text("Back")
                }
            }
        }
        "viewerChooser" -> Box(Modifier.fillMaxSize().background(settingsBackground),
            contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth(0.72f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Image(painterResource(R.drawable.logo_full), contentDescription = "VibeTV",
                    contentScale = ContentScale.Fit, modifier = Modifier.height(96.dp))
                Text("Who's watching?", fontSize = 30.sp, color = Color.White)
                if (loadingProfiles) TvInlineStatus("Loading profiles…", loading = true)
                else {
                    viewerProfiles.forEachIndexed { index, profile ->
                        Button(onClick = {
                            activeViewer = profile
                            selectedProfile = null
                            message = ""
                            screen = "landing"
                        }, modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier) {
                            Text(profile.name)
                        }
                    }
                    if (viewerProfiles.isEmpty()) {
                        Button(onClick = { viewerName = ""; message = ""; screen = "viewerCreate" },
                            modifier = Modifier.focusRequester(firstFocus)) {
                            Text("Create profile")
                        }
                    }
                    Button(onClick = { screen = "demoIntro" }) { Text("Explore demo") }
                }
            }
        }
        "viewerCreate" -> Row(Modifier.fillMaxSize().background(settingsBackground)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(settingsHeader).padding(40.dp),
                contentAlignment = Alignment.CenterStart) {
                Text("Create profile", fontSize = 32.sp, color = Color.White)
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(36.dp),
                verticalArrangement = Arrangement.Center) {
                Text("Name this viewer", fontSize = 24.sp, color = Color.White)
                Spacer(Modifier.height(18.dp))
                ProfileField("Profile name", viewerName, !busy, Modifier.focusRequester(firstFocus)) {
                    viewerName = it
                }
                if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(enabled = !busy, onClick = {
                        val name = viewerName.trim()
                        if (name.isEmpty() || name.length > 50 ||
                            viewerProfiles.any { it.name.equals(name, ignoreCase = true) }) {
                            message = "Enter a unique profile name (up to 50 characters)."
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            try {
                                val created = ViewerProfile(java.util.UUID.randomUUID().toString(), name)
                                val updated = viewerProfiles + created
                                withContext(Dispatchers.IO) { viewerStore.save(updated) }
                                viewerProfiles = updated
                                activeViewer = created
                                viewerName = ""
                                message = ""
                                val hasAvailable = playlists.any {
                                    it.ownerProfileId == null || it.ownerProfileId == created.id
                                }
                                screen = if (hasAvailable) "landing" else {
                                    playlistReturnScreen = "landing"
                                    "protocol"
                                }
                            } catch (_: Exception) {
                                message = "Could not save this profile. Please retry."
                            } finally { busy = false }
                        }
                    }) { Text("Create") }
                    if (viewerProfiles.isNotEmpty()) Button(enabled = !busy, onClick = {
                        message = ""; screen = "viewerChooser"
                    }) { Text("Cancel") }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(enabled = !busy && !loadingProfiles, onClick = { screen = "demoIntro" }) {
                        Text("Explore demo")
                    }
                }
            }
        }
        "processed" -> Row(Modifier.fillMaxSize().background(settingsBackground)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(settingsHeader).padding(40.dp),
                contentAlignment = Alignment.CenterStart) {
                Text("Playlist is processed", fontSize = 32.sp, color = Color.White)
            }
            Column(Modifier.weight(0.8f).fillMaxHeight().padding(36.dp),
                verticalArrangement = Arrangement.Center) {
                Text("Playlist saved · Portal catalogue", fontSize = 21.sp, color = Color.White)
                Text("Channels: ${processedCounts?.channels ?: "Count unavailable"}", color = Color.White)
                Text("Movies + shows: ${processedCounts?.moviesAndShows ?: "Count unavailable"}", color = Color.White)
                Text("Movie and show categories classified during scan", color = settingsMuted)
                Text("Channel search index: ${sessionChannelIndex?.size?.toString() ?: "Unavailable"}",
                    color = settingsMuted)
                channelIndexNotice?.let { Text(it, color = Color(0xFFF3D5B3)) }
                processedNotice?.let { Text(it, color = Color(0xFFF3D5B3)) }
                Spacer(Modifier.height(24.dp))
                ProfileField("Playlist name", processedName, !busy) { processedName = it }
                if (message.startsWith("Could not save playlist name") || message.startsWith("Enter a playlist name"))
                    Text(message, color = Color.White)
            }
            Column(Modifier.width(160.dp).fillMaxHeight().padding(24.dp),
                verticalArrangement = Arrangement.Center) {
                Button(enabled = !busy, onClick = {
                    val profile = connectedProfile ?: return@Button
                    val name = processedName.trim()
                    if (name.isEmpty() || name.length > 100) {
                        message = "Enter a playlist name (up to 100 characters)."
                        return@Button
                    }
                    busy = true
                    scope.launch {
                        try {
                            val renamed = profile.copy(name = name)
                            val updated = playlists.map { if (it == profile) renamed else it }
                            withContext(Dispatchers.IO) { store.save(updated, updated.indexOf(renamed)) }
                            playlists = updated
                            selectedProfile = renamed
                            screen = "home"
                        } catch (_: Exception) {
                            message = "Could not save playlist name. Please retry."
                        } finally { busy = false }
                    }
                }, modifier = Modifier.focusRequester(firstFocus)) { Text("Done") }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { settingsReturnScreen = "landing"; screen = "settings" }) { Text("Playlists") }
            }
        }
        "connecting" -> Box(Modifier.fillMaxSize().background(settingsBackground), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val preparingXtream = reconnectXtream != null
                val scanning = busy && scanningCategories
                val indexing = busy && indexingChannels
                val preparing = scanning || indexing
                TvStatusPanel(
                    when {
                        !busy -> "Could not connect"
                        preparingXtream -> "Preparing Xtream playlist…"
                        preparing -> "Preparing playlist…"
                        else -> "Connecting to playlist…"
                    },
                    when {
                        !busy -> message
                        preparingXtream -> "${xtreamProgress.stage} • " +
                            "${xtreamProgress.channels} channels • ${xtreamProgress.movies} movies • " +
                            "${xtreamProgress.shows} shows"
                        preparing -> playlistPreparationDetail(scanning, indexing,
                            scannedCategories, totalCategories, indexedChannels)
                        else -> "Checking your portal and preparing the guide"
                    },
                    loading = busy, modifier = Modifier.width(480.dp), shape = TvStatusShape.NONE,
                    retryLabel = "Retry connection",
                    onRetry = if (busy) null else {
                        { if (preparingXtream) reconnectXtream?.let { connectXtream(it, reconnectXtreamForce) }
                          else reconnectProfile?.let { connect(it, reconnectRefreshCategories, reconnectRefreshChannels) } }
                    },
                    retryModifier = Modifier.focusRequester(firstFocus),
                    showIndeterminateProgress = true)
                channelIndexNotice?.let { Text(it, color = Color(0xFFF3D5B3)) }
                if (!busy) {
                    Button(onClick = { settingsReturnScreen = "landing"; screen = "settings" }) { Text("Manage playlists") }
                }
            }
        }
        "xtreamPrepared" -> Box(Modifier.fillMaxSize().background(settingsBackground),
            contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Text("Playlist ready", color = Color.White, fontSize = 28.sp)
                Text("${xtreamProgress.channels} channels • ${xtreamProgress.movies} movies • " +
                    "${xtreamProgress.shows} shows", color = settingsMuted, fontSize = 20.sp)
                Button(onClick = { screen = "home" }, modifier = Modifier.focusRequester(firstFocus)) {
                    Text("Continue")
                }
            }
        }
        "landing" -> Box(Modifier.fillMaxSize().background(settingsBackground), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth(0.82f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(22.dp)) {
                Image(painterResource(R.drawable.logo_full), contentDescription = "VibeTV",
                    contentScale = ContentScale.Fit, modifier = Modifier.height(96.dp))
                Text(viewer?.name.orEmpty(), fontSize = 18.sp, color = settingsMuted)
                if (loadingProfiles) TvInlineStatus("Loading playlists…", loading = true)
                else if (visiblePlaylists.isEmpty()) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("VibeTV does not provide any content", fontSize = 25.sp, color = Color.White)
                    Text("Add your own playlist to start watching", color = settingsMuted)
                }
                else {
                    Text("Choose a playlist", fontSize = 28.sp, color = Color.White)
                    visiblePlaylists.forEachIndexed { index, playlist ->
                        ActionRow(enabled = !busy, onClick = {
                            when (playlist) {
                                is PortalProfile -> { xtreamConnected = null; connect(playlist) }
                                is XtreamPlaylist -> connectXtream(playlist)
                            }
                        }, modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier) {
                             Text(playlist.name + if (playlist.ownerProfileId == null) " · Everyone" else "")
                        }
                    }
                }
                if (visiblePlaylists.isEmpty()) {
                    ActionRow(enabled = !loadingProfiles, onClick = {
                        playlistReturnScreen = "landing"
                        screen = "protocol"
                    }, modifier = Modifier.focusRequester(firstFocus)) { Text("Add playlist") }
                }
                ActionRow(onClick = { settingsOrigin = "landing"; screen = "mainSettings" }) {
                    Text("Settings")
                }
                ActionRow(onClick = { activeViewer = null; screen = "viewerChooser" }) {
                    Text("Switch profile")
                }
                if (message.isNotEmpty()) Text(message, color = settingsMuted)
            }
        }
        "profiles" -> SettingsPanel("Profiles", modal = settingsOverHome || settingsOverDemo,
            onDismiss = { screen = "mainSettings" }) {
            Text("Viewer profiles", color = settingsBlue, fontSize = 18.sp)
            Text("Delete a profile and the playlists that are private to it. " +
                "Playlists available to everyone are kept.", color = settingsMuted)
            if (loadingProfiles) TvInlineStatus("Loading profiles…", loading = true)
            else if (viewerProfiles.isEmpty()) Text("No profiles available.", color = settingsMuted)
            viewerProfiles.forEachIndexed { index, profile ->
                val privateCount = playlists.count { it.ownerProfileId == profile.id }
                val subtitle = buildList {
                    if (activeViewer?.id == profile.id) add("Current profile")
                    add(when (privateCount) {
                        0 -> "No private playlists"
                        1 -> "1 private playlist"
                        else -> "$privateCount private playlists"
                    })
                }.joinToString(" · ")
                SettingsItem(profile.name, subtitle = subtitle,
                    modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    enabled = !busy) {
                    message = ""
                    confirmingViewerDelete = false
                    editingViewerIndex = index
                    screen = "profile"
                }
            }
            SettingsItem("Back to settings",
                modifier = if (viewerProfiles.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier) {
                screen = "mainSettings"
            }
            if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
        }
        "profile" -> {
            val editingViewer = viewerProfiles.getOrNull(editingViewerIndex)
            SettingsPanel(editingViewer?.name ?: "Profile",
                modal = settingsOverHome || settingsOverDemo,
                onDismiss = {
                    if (confirmingViewerDelete) confirmingViewerDelete = false
                    else {
                        editingViewerIndex = -1
                        screen = "profiles"
                    }
                }) {
                if (editingViewer == null) {
                    Text("This profile is no longer available.", color = settingsMuted)
                    SettingsItem("Back to profiles",
                        modifier = Modifier.focusRequester(firstFocus)) {
                        editingViewerIndex = -1
                        screen = "profiles"
                    }
                } else {
                    val privatePlaylists = playlists.filter { it.ownerProfileId == editingViewer.id }
                    Text(if (activeViewer?.id == editingViewer.id) "Current profile" else "Viewer profile",
                        color = settingsBlue, fontSize = 18.sp)
                    Text(when (privatePlaylists.size) {
                        0 -> "No private playlists"
                        1 -> "1 private playlist"
                        else -> "${privatePlaylists.size} private playlists"
                    }, color = settingsMuted)
                    Text("Playlists marked Everyone remain available to the other profiles.",
                        color = settingsMuted)
                    SettingsItem("Delete profile", enabled = !busy) {
                        confirmingViewerDelete = true
                        message = ""
                    }
                    SettingsItem("Back to profiles",
                        modifier = Modifier.focusRequester(firstFocus), enabled = !busy) {
                        editingViewerIndex = -1
                        screen = "profiles"
                    }
                    if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                    if (confirmingViewerDelete) {
                        val cancelFocus = remember { FocusRequester() }
                        LaunchedEffect(Unit) {
                            withFrameNanos { }
                            cancelFocus.requestFocus()
                        }
                        Dialog(onDismissRequest = {
                            if (!busy) { confirmingViewerDelete = false; message = "" }
                        }) {
                            Column(Modifier.fillMaxWidth().background(settingsPanel).padding(28.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text("Delete profile?", color = Color.White, fontSize = 26.sp)
                                Text("Delete ${editingViewer.name}? " + when (privatePlaylists.size) {
                                    0 -> "This profile has no private playlists. "
                                    1 -> "Its private playlist and saved channel and catalogue data will be removed. "
                                    else -> "Its ${privatePlaylists.size} private playlists and saved channel and catalogue data will be removed. "
                                } + "Playlists available to everyone are kept. This cannot be undone.",
                                    color = Color(0xFFF3D5B3))
                                if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Button(enabled = !busy, onClick = {
                                        busy = true
                                        message = ""
                                        scope.launch {
                                            try {
                                                val removedPlaylists = playlists.filter {
                                                    it.ownerProfileId == editingViewer.id
                                                }
                                                val remainingPlaylists = playlists.filterNot {
                                                    it.ownerProfileId == editingViewer.id
                                                }
                                                val remainingViewers = viewerProfiles.filterNot {
                                                    it.id == editingViewer.id
                                                }
                                                withContext(Dispatchers.IO) {
                                                    val selected = playlists.getOrNull(store.selectedIndex())
                                                    val selectedIndex = selected?.let {
                                                        remainingPlaylists.indexOf(it)
                                                    } ?: -1
                                                    store.save(remainingPlaylists,
                                                        if (selectedIndex >= 0) selectedIndex else -1)
                                                    viewerStore.save(remainingViewers)
                                                    val remainingPortalKeys = remainingPlaylists
                                                        .filterIsInstance<PortalProfile>()
                                                        .map(::playlistStorageKey).toSet()
                                                    removedPlaylists.forEach { removed ->
                                                        when (removed) {
                                                            is PortalProfile ->
                                                                if (playlistStorageKey(removed) !in remainingPortalKeys) {
                                                                    channelIndexStore.remove(removed)
                                                                    categoryStore.remove(removed)
                                                                }
                                                            is XtreamPlaylist ->
                                                                SqliteXtreamVodIndex.remove(context, removed)
                                                        }
                                                    }
                                                }
                                                val removedIds = removedPlaylists.map { it.id }.toSet()
                                                val deletingCurrent = activeViewer?.id == editingViewer.id
                                                if (deletingCurrent || selectedProfile?.id in removedIds) {
                                                    selectedProfile = null
                                                    sessionToken = null
                                                    sessionApiHost = null
                                                    sessionWatchdogSeconds = null
                                                    sessionCategoryKinds = emptyMap()
                                                    sessionVodCategories = null
                                                    sessionChannelIndex = null
                                                    reconnectProfile = null
                                                }
                                                if (deletingCurrent || xtreamConnected?.id in removedIds) {
                                                    xtreamConnected = null
                                                    xtreamRepository = null
                                                    reconnectXtream = null
                                                }
                                                viewerProfiles = remainingViewers
                                                playlists = remainingPlaylists
                                                if (deletingCurrent) {
                                                    activeViewer = null
                                                    screen = "viewerChooser"
                                                } else {
                                                    editingViewerIndex = -1
                                                    confirmingViewerDelete = false
                                                    screen = "profiles"
                                                    message = "Profile deleted."
                                                }
                                            } catch (_: Exception) {
                                                message = "Could not delete this profile. Please retry."
                                            } finally { busy = false }
                                        }
                                    }) { Text("Confirm delete") }
                                    Button(enabled = !busy, onClick = {
                                        confirmingViewerDelete = false
                                        message = ""
                                    }, modifier = Modifier.focusRequester(cancelFocus)) {
                                        Text("Cancel")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        "settings" -> SettingsPanel(playlists.getOrNull(editingIndex)?.name ?: "Playlists",
            modal = settingsOverHome || settingsOverDemo,
            onDismiss = {
                if (confirmingDelete) confirmingDelete = false
                else if (editingIndex >= 0) editingIndex = -1
                else screen = settingsReturnScreen
            }) {
            if (editingIndex < 0) {
                if (loadingProfiles) TvInlineStatus("Loading playlists…", loading = true)
                else if (visiblePlaylists.isEmpty()) Text("No playlists available.", color = settingsMuted)
                visiblePlaylists.forEachIndexed { visibleIndex, profile ->
                    val index = playlists.indexOf(profile)
                    SettingsItem(profile.name,
                        subtitle = (if (profile is XtreamPlaylist) "Xtream" else "Stalker") +
                            if (profile.ownerProfileId == null) " · Everyone" else " · Private",
                        modifier = if (visibleIndex == 0) Modifier.focusRequester(firstFocus) else Modifier,
                        enabled = !busy) {
                        edit(index)
                    }
                }
                SettingsItem("Add playlist",
                    modifier = if (visiblePlaylists.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier,
                    enabled = !loadingProfiles && !busy) {
                        editingIndex = -1
                        message = ""
                        playlistReturnScreen = "settings"
                        screen = "protocol"
                }
                if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
            } else {
                val original = playlists.getOrNull(editingIndex)
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (original == null) {
                    Text("Select a playlist to view or edit its details", color = Color.White, fontSize = 23.sp)
                    Text("Connection details stay hidden until you choose a playlist.", color = Color(0xFFB7C8C6))
                    if (selectedProfile == null) Text("No playlist selected. Not connected.", color = Color(0xFFB7C8C6))
                } else if (original is XtreamPlaylist) {
                    Text("Xtream playlist", color = settingsBlue, fontSize = 18.sp)
                    Text("Server: ${original.host}", color = settingsMuted)
                    Text("Username: ${original.username}", color = settingsMuted)
                    SettingsItem("Connect", modifier = Modifier.focusRequester(firstFocus),
                        enabled = !busy) { connectXtream(original) }
                    SettingsItem("Refresh playlist", enabled = !busy) { connectXtream(original, force = true) }
                    if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                } else if (original is PortalProfile) {
                    Text("Stalker Portal parameters", color = settingsBlue, fontSize = 18.sp)
                    Text(if (original.ownerProfileId == null) "Available to everyone"
                        else "Private to ${viewer?.name.orEmpty()}", color = settingsMuted)
                    if (selectedProfile == original && sessionToken != null)
                        Text("Selected · Connected", color = Color(0xFFACB6BB))
                    ProfileField("Playlist name", editName, !busy,
                        modifier = Modifier.focusRequester(firstFocus)) { editName = it }
                    ProfileField("Portal URL/host", editHost, !busy) { editHost = it }
                    ProfileField("MAC address", editMac, !busy) { editMac = it }
                    ProfileField("Serial ID (optional)", editSerial, !busy) { editSerial = it }
                    ProfileField("Device ID 1 (optional)", editDeviceId, !busy) { editDeviceId = it }
                    ProfileField("Device ID 2 (optional)", editDeviceId2, !busy) { editDeviceId2 = it }
                    if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = {
                        val candidate = try {
                            val name = editName.trim()
                            require(name.isNotEmpty() && name.length <= 100 &&
                                listOf(editSerial, editDeviceId, editDeviceId2).all { it.length <= 256 })
                            require(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}").matches(editMac.trim()))
                            val address = editHost.trim()
                            original.copy(name = name,
                                host = if (address == original.host) original.host else endpoint(address),
                                mac = editMac.trim().uppercase(), serial = editSerial.trim(),
                                deviceId = editDeviceId.trim(), deviceId2 = editDeviceId2.trim())
                        } catch (_: Exception) {
                            message = "Enter a name (up to 100 characters), valid HTTP(S) portal URL, and MAC in AA:BB:CC:DD:EE:FF format. Optional IDs must be at most 256 characters."
                            return@Button
                        }
                        if (playlists.withIndex().any { indexed ->
                                val other = indexed.value as? PortalProfile
                                indexed.index != editingIndex && other != null &&
                                    (other.ownerProfileId == null || other.ownerProfileId == viewer?.id) &&
                                    other.host == candidate.host && other.mac == candidate.mac &&
                                    other.serial == candidate.serial && other.deviceId == candidate.deviceId &&
                                    other.deviceId2 == candidate.deviceId2 }) {
                            message = "This playlist is already saved."
                            return@Button
                        }
                        val index = editingIndex
                        val wasSelected = selectedProfile == original
                        val credentialsChanged = candidate.host != original.host || candidate.mac != original.mac ||
                            candidate.serial != original.serial ||
                            candidate.deviceId != original.deviceId || candidate.deviceId2 != original.deviceId2
                        busy = true
                        scope.launch {
                            var reconnect = false
                            try {
                                val updated = playlists.toMutableList().apply { this[index] = candidate }
                                withContext(Dispatchers.IO) {
                                    store.save(updated, if (wasSelected) index else store.selectedIndex())
                                    if (credentialsChanged) channelIndexStore.remove(original)
                                }
                                playlists = updated
                                if (wasSelected) {
                                    selectedProfile = candidate
                                    if (credentialsChanged) {
                                        sessionToken = null
                                        sessionApiHost = null
                                        sessionWatchdogSeconds = null
                                        sessionCategoryKinds = emptyMap()
                                        sessionVodCategories = null
                                        sessionChannelIndex = null
                                        reconnectProfile = candidate
                                    }
                                }
                                if (reconnectProfile == original) reconnectProfile = candidate
                                editingIndex = -1
                                message = "Playlist saved securely."
                                reconnect = wasSelected && credentialsChanged
                            } catch (error: Exception) {
                                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=profile.store.edit failure=${error.javaClass.simpleName}")
                                message = "Could not save playlist. Please retry."
                            } finally { busy = false }
                            if (reconnect) connect(candidate, refreshCategoryMap = true)
                        }
                    }) { Text("Save") }
                    SettingsItem("Connect", enabled = !busy) { connect(original) }
                    SettingsItem("Refresh playlist", enabled = !busy) {
                        connect(original, refreshCategoryMap = true)
                    }
                    SettingsItem("Refresh channels", enabled = !busy) {
                        connect(original, refreshChannels = true)
                    }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && selectedProfile == original, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { store.select(-1) }
                                selectedProfile = null
                                sessionToken = null
                                sessionApiHost = null
                                sessionWatchdogSeconds = null
                                sessionCategoryKinds = emptyMap()
                                sessionVodCategories = null
                                sessionChannelIndex = null
                                reconnectProfile = null
                                message = "No playlist selected. Not connected."
                            } catch (_: Exception) {
                                message = "Could not update playlist selection. Please retry."
                            } finally { busy = false }
                        }
                    }) { Text("Deselect") }
                    SettingsItem("Back to playlists", enabled = !busy) {
                        editingIndex = -1; message = ""
                    }
                    }
                }
                if (original != null) {
                    Spacer(Modifier.height(12.dp))
                    val deleteFocus = remember { FocusRequester() }
                    SettingsItem("Delete playlist", modifier = Modifier.focusRequester(deleteFocus),
                        enabled = !busy) { confirmingDelete = true; message = "" }
                    if (confirmingDelete) {
                        val cancelFocus = remember { FocusRequester() }
                        LaunchedEffect(Unit) {
                            withFrameNanos { }
                            cancelFocus.requestFocus()
                        }
                        Dialog(onDismissRequest = {
                            if (!busy) { confirmingDelete = false; message = "" }
                        }) {
                        Column(Modifier.fillMaxWidth().background(settingsPanel).padding(28.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Delete playlist?", color = Color.White, fontSize = 26.sp)
                        Text("Delete ${original.name} and its saved local content? This cannot be undone.",
                            color = Color(0xFFF3D5B3))
                        if (original.ownerProfileId == null) {
                            Text("This playlist is available to everyone and will be removed for all profiles.",
                                color = Color(0xFFF3D5B3))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        val index = playlists.indexOfFirst { it.id == original.id }
                                        check(index >= 0)
                                        val updated = playlists.toMutableList().apply { removeAt(index) }
                                        withContext(Dispatchers.IO) {
                                            if (original is PortalProfile && updated.filterIsInstance<PortalProfile>()
                                                    .none { playlistStorageKey(it) == playlistStorageKey(original) }) {
                                                channelIndexStore.remove(original)
                                                categoryStore.remove(original)
                                            }
                                            if (original is XtreamPlaylist)
                                                SqliteXtreamVodIndex.remove(context, original)
                                            val selected = store.selectedIndex()
                                            val newSelected = when {
                                                selected == index -> -1
                                                selected > index -> selected - 1
                                                else -> selected
                                            }
                                            store.save(updated, newSelected)
                                        }
                                        playlists = updated
                                        if (selectedProfile?.id == original.id) {
                                            selectedProfile = null
                                            sessionToken = null
                                            sessionApiHost = null
                                            sessionWatchdogSeconds = null
                                            sessionCategoryKinds = emptyMap()
                                            sessionVodCategories = null
                                            sessionChannelIndex = null
                                            reconnectProfile = null
                                        }
                                        if (xtreamConnected?.id == original.id) xtreamConnected = null
                                        editingIndex = -1
                                        confirmingDelete = false
                                        message = "Playlist deleted."
                                        val next = activeViewer?.let { playlistsForViewer(updated, it.id).firstOrNull() }
                                        if (next != null) {
                                            edit(updated.indexOf(next))
                                            message = "Playlist deleted."
                                        }
                                    } catch (_: Exception) {
                                        message = "Could not delete playlist or its local content. Please retry."
                                    } finally { busy = false }
                                }
                            }) { Text("Confirm delete") }
                            Button(enabled = !busy, onClick = {
                                confirmingDelete = false
                                message = ""
                                deleteFocus.requestFocus()
                            }, modifier = Modifier.focusRequester(cancelFocus)) {
                                Text("Cancel")
                            }
                        }
                        if (message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                        }
                        }
                    }
                }
                if (original == null && message.isNotEmpty()) Text(message, color = Color(0xFFF3D5B3))
                }
            }
        }
        "playlistScope" -> Row(Modifier.fillMaxSize().background(settingsBackground)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(settingsHeader).padding(40.dp),
                contentAlignment = Alignment.CenterStart) {
                Text("Who can use this playlist?", fontSize = 32.sp, color = Color.White)
            }
            Column(Modifier.weight(1f).fillMaxHeight().background(settingsPanel).padding(36.dp),
                verticalArrangement = Arrangement.Center) {
                Text("Playlist access", fontSize = 24.sp, color = Color.White)
                Text("You can change connection details later from Settings.", color = settingsMuted)
                Spacer(Modifier.height(22.dp))
                Button(onClick = {
                    playlistForEveryone = false
                    message = ""
                    screen = if (playlistProtocol == "xtream") "xtreamForm" else "form"
                }, modifier = Modifier.focusRequester(firstFocus)) {
                    Text("Just me")
                }
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    playlistForEveryone = true
                    message = ""
                    screen = if (playlistProtocol == "xtream") "xtreamForm" else "form"
                }) { Text("Everyone") }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { screen = "protocol" }) { Text("Back") }
            }
        }
        "protocol", "form", "xtreamForm" -> Row(Modifier.fillMaxSize().background(settingsBackground)) {
            Column(Modifier.weight(1.1f).fillMaxHeight().background(settingsHeader).padding(30.dp),
                verticalArrangement = Arrangement.Center) {
                Text(if (screen == "protocol") "Add playlist" else if (screen == "xtreamForm") "Xtream" else "Stalker Portal", fontSize = 32.sp, color = Color.White)
                if (screen == "form" && busy) {
                    Spacer(Modifier.height(18.dp))
                    Text(if (scanningCategories || indexingChannels)
                        playlistPreparationDetail(scanningCategories, indexingChannels,
                            scannedCategories, totalCategories, indexedChannels)
                        else "Testing connection…", color = settingsMuted)
                    Spacer(Modifier.height(12.dp))
                    val progress = playlistPreparationProgress(scanningCategories, indexingChannels,
                        scannedCategories, totalCategories)
                    if (progress == null) TvIndeterminateProgressBar() else TvProgressBar(progress)
                }
                // Keep validation and connection errors visible beside the form
                // instead of below its scrolling fields.
                if (screen != "protocol" && !busy && message.isNotEmpty()) {
                    Spacer(Modifier.height(20.dp))
                    Text(message, color = Color(0xFFF3D5B3), fontSize = 15.sp)
                }
            }
            if (screen == "protocol") {
                Column(Modifier.weight(1f).fillMaxHeight().background(settingsPanel).padding(32.dp),
                    verticalArrangement = Arrangement.Center) {
                    Text("Playlist type", fontSize = 24.sp, color = Color.White)
                    Spacer(Modifier.height(22.dp))
                    Button(onClick = { playlistProtocol = "stalker"; message = ""; screen = "playlistScope" }, modifier = Modifier.focusRequester(firstFocus)) { Text("Stalker Portal") }
                    Button(onClick = { playlistProtocol = "xtream"; message = ""; screen = "playlistScope" }) { Text("Xtream") }
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { screen = playlistReturnScreen }) { Text("Back") }
                }
            } else if (screen == "xtreamForm") {
                CenteredScrollArea(Modifier.weight(1.15f).fillMaxHeight().background(settingsPanel).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Connection details", fontSize = 22.sp, color = Color.White)
                    ProfileField("Server URL", host, !busy, Modifier.focusRequester(firstFocus)) { host = it }
                    ProfileField("Username", xtreamUsername, !busy) { xtreamUsername = it }
                    ProfileField("Password", xtreamPassword, !busy, secret = true) { xtreamPassword = it }
                }
                Column(Modifier.weight(0.55f).fillMaxHeight().background(settingsBackground).padding(20.dp),
                    verticalArrangement = Arrangement.Center) {
                    Button(enabled = !busy, onClick = {
                        val candidate = try {
                            require(xtreamUsername.isNotBlank() && xtreamPassword.isNotEmpty())
                            XtreamPlaylist(java.util.UUID.randomUUID().toString(), "Xtream",
                                if (playlistForEveryone) null else requireNotNull(viewer).id,
                                endpoint(host.trim()), xtreamUsername.trim(), xtreamPassword)
                        } catch (_: Exception) {
                            message = "Enter a valid server URL, username, and password."
                            return@Button
                        }
                        if (visiblePlaylists.filterIsInstance<XtreamPlaylist>().any {
                                it.host == candidate.host && it.username == candidate.username }) {
                            message = "This playlist is already saved."
                            return@Button
                        }
                        connectXtream(candidate)
                    }) { Text(if (busy) "Testing…" else "Next") }
                    Spacer(Modifier.height(12.dp))
                    Button(enabled = !busy, onClick = { screen = "playlistScope" }) { Text("Back") }
                }
            } else {
                CenteredScrollArea(Modifier.weight(1.15f).fillMaxHeight().background(settingsPanel).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Connection details", fontSize = 22.sp, color = Color.White)
                    ProfileField("Portal URL/host", host, !busy, Modifier.focusRequester(firstFocus)) { host = it }
                    Text("Enter your provider URL or host, for example https://portal.example.com/c/", fontSize = 12.sp, color = settingsMuted)
                    ProfileField("MAC address", mac, !busy) { mac = it }
                    Text("Use the MAC address registered with your provider.", fontSize = 12.sp, color = settingsMuted)
                    ProfileField("Serial ID (optional)", serial, !busy) { serial = it }
                    ProfileField("Device ID 1 (optional)", deviceId, !busy) { deviceId = it }
                    ProfileField("Device ID 2 (optional)", deviceId2, !busy) { deviceId2 = it }
                }
                Column(Modifier.weight(0.55f).fillMaxHeight().background(settingsBackground).padding(20.dp),
                    verticalArrangement = Arrangement.Center) {
                    Button(enabled = !busy, onClick = {
                    val candidate = try {
                        require(listOf(serial, deviceId, deviceId2).all { it.length <= 256 })
                        require(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}").matches(mac.trim()))
                        PortalProfile(serial.trim(), endpoint(host.trim()), mac.trim().uppercase(),
                            id = java.util.UUID.randomUUID().toString(),
                            ownerProfileId = if (playlistForEveryone) null else viewer?.id
                                ?: error("No viewer selected"),
                            deviceId = deviceId.trim(), deviceId2 = deviceId2.trim())
                    } catch (_: Exception) {
                        message = "Enter a valid HTTP(S) portal URL and MAC in AA:BB:CC:DD:EE:FF format. Optional IDs must be at most 256 characters."
                        return@Button
                    }
                    if (visiblePlaylists.filterIsInstance<PortalProfile>().any { it.host == candidate.host && it.mac == candidate.mac &&
                            it.serial == candidate.serial && it.deviceId == candidate.deviceId &&
                            it.deviceId2 == candidate.deviceId2 }) {
                        message = "This playlist is already saved."
                        return@Button
                    }
                    busy = true
                    processedCounts = null
                    processedNotice = null
                    selectedProfile = candidate
                    sessionToken = null
                    sessionApiHost = null
                    sessionWatchdogSeconds = null
                    sessionCategoryKinds = emptyMap()
                    sessionVodCategories = null
                    sessionChannelIndex = null
                    scanningCategories = false
                    scannedCategories = 0
                    totalCategories = 0
                    indexingChannels = false
                    indexedChannels = 0
                    channelIndexNotice = null
                    message = "Testing connection…"
                    scope.launch {
                        var stage = "portal.verify"
                        try {
                            val verified = withContext(Dispatchers.IO) { stalkerProvider.verify(candidate) }
                            // Save the verified login before the long preparation.
                            // A timeout later must never discard a playlist that works.
                            stage = "profile.store.save"
                            val updated = playlists + candidate
                            withContext(Dispatchers.IO) { store.save(updated, updated.lastIndex) }
                            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=$stage saved=true")
                            playlists = updated
                            installSession(verified)
                            var prepNotice: String? = null
                            stage = "playlist.scan"
                            // First Add builds both indexes concurrently; an index
                            // failure leaves the saved playlist usable.
                            val (scan, channelIndex) = coroutineScope {
                                val categories = async {
                                    try {
                                        scanAndStoreCategoryKinds(candidate, verified)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                                            "stage=playlist.scan failure=${error.javaClass.simpleName}")
                                        prepNotice = "Playlist saved, but categories could not be prepared."
                                        null
                                    }
                                }
                                val channels = async {
                                    loadOrBuildChannelIndex(candidate, verified, force = true)
                                }
                                categories.await() to channels.await()
                            }
                            stage = "portal.counts"
                            val counts = try {
                                withContext(Dispatchers.IO) {
                                    portalCounts(candidate, verified, container)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                                    "stage=portal.counts failure=${error.javaClass.simpleName}")
                                null
                            }
                            sessionCategoryKinds = scan?.kinds ?: emptyMap()
                            sessionVodCategories = scan?.categories
                            sessionChannelIndex = channelIndex
                            processedCounts = counts
                            if (scan != null && !scan.complete && prepNotice == null)
                                prepNotice = "Playlist saved. Category preparation will continue on the next connection."
                            processedNotice = prepNotice
                            processedName = URI(candidate.host).host ?: "Stalker Portal"
                            serial = ""; deviceId = ""; deviceId2 = ""; host = ""; mac = ""
                            message = "Connection verified. Playlist saved securely."
                            screen = "processed"
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: java.net.SocketTimeoutException) {
                            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
                            message = "Connection timed out. Check the host and retry."
                        } catch (error: java.net.ConnectException) {
                            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
                            message = "Cannot connect. Check the host and that Docker is running."
                        } catch (error: PortalResponseFormatException) {
                            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
                            message = "The portal returned non-JSON data, not a Stalker API response. Check the provider's portal address."
                        } catch (error: PortalHttpException) {
                            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
                            message = if (error.status == 429)
                                "The portal is limiting requests (HTTP 429). Wait before retrying."
                            else "Connection failed (HTTP ${error.status}). Check the provider's portal response."
                        } catch (error: Exception) {
                            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG, "stage=$stage failure=${error.javaClass.simpleName}")
                            message = "Connection or save failed. Check registration, host, and portal response."
                        } finally {
                            indexingChannels = false
                            busy = false
                        }
                    }
                    }) { Text(if (busy) "Testing…" else "Next") }
                    Spacer(Modifier.height(12.dp))
                    Button(enabled = !busy, onClick = { screen = "playlistScope" }) { Text("Back") }
                }
            }
        }
    }
}

@Composable
private fun ProfileField(label: String, value: String, enabled: Boolean, modifier: Modifier = Modifier,
    secret: Boolean = false, onChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val editorFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    var returnAfterEditing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(editing) {
        if (editing) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=profile.input field=$label event=keyboard_request")
            editorFocus.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(editing, returnAfterEditing) {
        if (!editing && returnAfterEditing) {
            fieldFocus.requestFocus()
            returnAfterEditing = false
        }
    }
    BackHandler(editing) {
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=profile.input field=$label event=back")
        editing = false; returnAfterEditing = true; keyboard?.hide()
    }
    Text(label, color = settingsMuted)
    Box(modifier.fillMaxWidth().focusRequester(fieldFocus)
        .onFocusChanged {
            focused = it.hasFocus
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                "stage=profile.input field=$label event=field_focus active=${it.hasFocus} editing=$editing")
            if (!it.hasFocus) editing = false
        }
        .semantics { contentDescription = "Edit $label" }
        .clickable(enabled = enabled) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=profile.input field=$label event=activate")
            editing = true
        }
        .background(if (focused) Color(0xFFE0E3E4) else Color(0xFF292E31),
            androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
        .padding(16.dp)) {
        if (editing) {
            BasicTextField(value = value, onValueChange = {
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG, "stage=profile.input field=$label event=text_change")
                onChange(it)
            }, enabled = enabled,
                singleLine = true, textStyle = TextStyle(color = Color.Black),
                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
                    else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = if (secret) androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password)
                    else androidx.compose.foundation.text.KeyboardOptions.Default,
                modifier = Modifier.fillMaxWidth().focusRequester(editorFocus).onFocusChanged {
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                        "stage=profile.input field=$label event=editor_focus active=${it.isFocused}")
                })
        } else {
            Text(if (secret && value.isNotBlank()) "••••••••" else value.ifBlank { "Press OK to edit" },
                color = if (focused) Color.Black else if (value.isBlank()) settingsMuted else Color.White)
        }
    }
}
