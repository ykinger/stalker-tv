package com.ykinger.vibetv.ui

import android.content.Context
import android.util.Log
import com.ykinger.vibetv.AppContainer
import com.ykinger.vibetv.BuildConfig
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Classifies a VOD category from the movie/show flag on its first page.
 * Categories without a flag stay unclassified and are hidden until a manual refresh.
 */
internal fun classifyVodCategory(rows: JSONArray?): ContentKind? {
    if (rows == null) return null
    var movies = 0
    var shows = 0
    for (index in 0 until rows.length()) {
        when (rows.optJSONObject(index)?.optInt("is_series", -1)) {
            0 -> movies++
            1 -> shows++
        }
    }
    return when {
        movies == 0 && shows == 0 -> null
        // Mixed categories follow the majority. A tie keeps the show label,
        // since the series rows still represent a valid show browse entry.
        shows >= movies -> ContentKind.SERIES
        else -> ContentKind.MOVIE
    }
}

internal data class ScannedVodCategories(
    val categories: List<Category>,
    val kinds: Map<String, ContentKind>,
    val checked: Set<String> = emptySet(),
    val complete: Boolean = true,
)

/** Progress that survives a scan timeout: completed probes never have to run again. */
internal data class VodCategoryScanCheckpoint(
    val categories: List<Category>,
    val kinds: Map<String, ContentKind>,
    val checked: Set<String>,
)

private const val CATEGORY_SCAN_ATTEMPTS = 2
private const val CATEGORY_SCAN_RETRY_DELAY_MS = 750L
// A few slow categories should not abort a scan. Several failures in a row
// usually mean the provider or connection is unavailable, so stop and resume later.
private const val CATEGORY_SCAN_MAX_CONSECUTIVE_FAILURES = 3

/**
 * Reads every VOD category's first page once. This runs only while the playlist
 * connection is being prepared (or a refresh is due), never while browsing.
 *
 * Every completed probe is reported through [onCheckpoint], so a timeout preserves
 * the categories already classified. A resumed scan skips those probes. Failed
 * probes stay unchecked and are retried on the next scan instead of aborting it.
 */
internal suspend fun scanVodCategoryKinds(profile: PortalProfile, verified: VerifiedPortal,
    container: AppContainer,
    resume: VodCategoryScanCheckpoint? = null,
    onCheckpoint: suspend (VodCategoryScanCheckpoint) -> Unit = {},
    onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> }): ScannedVodCategories {
    val apiProfile = profile.copy(host = verified.apiHost)
    val categories = withContext(Dispatchers.IO) {
        val list = portalRequest(apiProfile, "type=vod&action=get_categories&JsHttpRequest=1-xml",
            verified.token, container, clientOverride = container.vodScanClient) as? JSONArray
            ?: return@withContext emptyList()
        (0 until list.length()).mapNotNull { index ->
            val row = list.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeUnless { it.isBlank() || it == "null" }
                ?: return@mapNotNull null
            Category(id, row.optString("title").ifBlank { "Other" })
        }.distinctBy { it.id }
    }
    val categoryIds = categories.map { it.id }.filter { it != "*" }
    val knownIds = categoryIds.toSet()
    val checked = resume?.checked.orEmpty().filterTo(mutableSetOf()) { it in knownIds }
    val result = resume?.kinds.orEmpty().filterKeys { it in knownIds }.toMutableMap()
    var processed = checked.size
    onProgress(processed, categoryIds.size)
    // Store the category list immediately, even if the first probe times out.
    onCheckpoint(VodCategoryScanCheckpoint(categories, result.toMap(), checked.toSet()))

    var consecutiveFailures = 0
    var rateLimited = false
    for (categoryId in categoryIds) {
        if (categoryId in checked) continue
        currentCoroutineContext().ensureActive()
        var rows: JSONArray? = null
        var completed = false
        var transientFailure = false
        for (attempt in 0 until CATEGORY_SCAN_ATTEMPTS) {
            try {
                rows = withContext(Dispatchers.IO) {
                    val response = portalRequest(apiProfile,
                        "type=vod&action=get_ordered_list&category=${URLEncoder.encode(categoryId, "UTF-8")}" +
                            "&genre=0&sortby=&p=1&JsHttpRequest=1-xml", verified.token, container,
                        clientOverride = container.vodScanClient)
                    when (response) {
                        is JSONObject -> response.optJSONArray("data")
                        is JSONArray -> response
                        else -> null
                    }
                }
                completed = true
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: PortalResponseFormatException) {
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                    "stage=vod.category_scan category=$categoryId failure=${error.javaClass.simpleName}")
                // A malformed category page will not improve by repeating it.
                completed = true
                break
            } catch (error: PortalHttpException) {
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                    "stage=vod.category_scan category=$categoryId attempt=${attempt + 1} " +
                        "failure=${error.javaClass.simpleName} status=${error.status}")
                if (error.status == 429) {
                    // Stop immediately when the provider asks for fewer requests.
                    rateLimited = true
                    break
                }
                if (error.status in 500..599 && attempt + 1 < CATEGORY_SCAN_ATTEMPTS) {
                    delay(CATEGORY_SCAN_RETRY_DELAY_MS)
                    continue
                }
                if (error.status in 400..499) {
                    // The provider rejected this category itself; retrying cannot help.
                    completed = true
                } else {
                    transientFailure = true
                }
                break
            } catch (error: IOException) {
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                    "stage=vod.category_scan category=$categoryId attempt=${attempt + 1} " +
                        "failure=${error.javaClass.simpleName}")
                if (attempt + 1 < CATEGORY_SCAN_ATTEMPTS) {
                    delay(CATEGORY_SCAN_RETRY_DELAY_MS)
                    continue
                }
                transientFailure = true
                break
            }
        }
        if (rateLimited) break
        if (completed) {
            checked += categoryId
            classifyVodCategory(rows)?.let { result[categoryId] = it }
            consecutiveFailures = 0
            onCheckpoint(VodCategoryScanCheckpoint(categories, result.toMap(), checked.toSet()))
        } else if (transientFailure) {
            consecutiveFailures++
        }
        processed++
        onProgress(processed, categoryIds.size)
        if (consecutiveFailures >= CATEGORY_SCAN_MAX_CONSECUTIVE_FAILURES) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.w(PORTAL_TAG,
                "stage=vod.category_scan stopped=connection checked=${checked.size} total=${categoryIds.size}")
            break
        }
    }
    val complete = checked.size == categoryIds.size
    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
        "stage=vod.category_scan classified=${result.size} checked=${checked.size} " +
            "total=${categoryIds.size} complete=$complete rateLimited=$rateLimited")
    return ScannedVodCategories(categories, result, checked.toSet(), complete)
}

private fun categoryKindsJson(kinds: Map<String, ContentKind>): JSONObject = JSONObject().apply {
    kinds.forEach { (categoryId, kind) ->
        when (kind) {
            ContentKind.MOVIE -> put(categoryId, "movie")
            ContentKind.SERIES -> put(categoryId, "series")
            else -> Unit
        }
    }
}

internal fun encodeCategoryKinds(kinds: Map<String, ContentKind>): String =
    categoryKindsJson(kinds).toString()

internal fun decodeCategoryKinds(raw: String): Map<String, ContentKind> = try {
    decodeCategoryKinds(JSONObject(raw))
} catch (_: Exception) {
    emptyMap()
}

private fun decodeCategoryKinds(json: JSONObject): Map<String, ContentKind> = buildMap {
    json.keys().forEach { categoryId ->
        when (json.optString(categoryId)) {
            "movie" -> put(categoryId, ContentKind.MOVIE)
            "series" -> put(categoryId, ContentKind.SERIES)
        }
    }
}

internal fun encodeVodCategories(categories: List<Category>): String = JSONArray().apply {
    categories.distinctBy { it.id }.forEach { category ->
        put(JSONObject().put("id", category.id).put("name", category.name))
    }
}.toString()

internal fun decodeVodCategories(raw: String): List<Category> = try {
    val data = JSONArray(raw)
    (0 until data.length()).mapNotNull { index ->
        val row = data.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optString("id").takeIf { it.isNotBlank() && it != "null" }
            ?: return@mapNotNull null
        Category(id, row.optString("name").ifBlank { "Other" })
    }.distinctBy { it.id }
} catch (_: Exception) {
    emptyList()
}

/** The stored key is a one-way digest, so credentials never enter plain storage. */
internal fun playlistStorageKey(profile: PortalProfile): String {
    val identity = "${profile.host}\n${profile.mac}\n${profile.serial}" +
        if (profile.deviceId.isBlank() && profile.deviceId2.isBlank()) "" else
            "\n${profile.deviceId}\n${profile.deviceId2}"
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
    return "playlist:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

internal fun categoryKindKey(profile: PortalProfile): String = playlistStorageKey(profile)

/** Plain app-private storage: category IDs, names, and movie/show labels only. */
internal class VodCategoryKindStore(context: Context) {
    private val prefs = context.getSharedPreferences("vod-category-kinds", Context.MODE_PRIVATE)

    private fun checkpointKey(profile: PortalProfile) = "${categoryKindKey(profile)}:partial"

    /** Null means no completed scan exists yet; an empty map is a completed scan with no matches. */
    fun load(profile: PortalProfile): Map<String, ContentKind>? {
        val key = categoryKindKey(profile)
        if (!prefs.contains(key)) return null
        return decodeCategoryKinds(prefs.getString(key, null) ?: return null)
    }

    fun loadCategories(profile: PortalProfile): List<Category>? {
        val key = "${categoryKindKey(profile)}:categories"
        if (!prefs.contains(key)) return null
        return decodeVodCategories(prefs.getString(key, null) ?: return null)
    }

    /**
     * Returns an interrupted scan. Its completed probes are skipped when the
     * scan resumes; [builtAt] is not advanced until the scan finishes.
     */
    fun loadCheckpoint(profile: PortalProfile): VodCategoryScanCheckpoint? {
        val categories = loadCategories(profile) ?: return null
        val raw = prefs.getString(checkpointKey(profile), null) ?: return null
        return try {
            val json = JSONObject(raw)
            val checkedJson = json.optJSONArray("checked") ?: JSONArray()
            val checked = buildSet {
                for (index in 0 until checkedJson.length()) {
                    checkedJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            VodCategoryScanCheckpoint(categories,
                decodeCategoryKinds(json.optJSONObject("kinds") ?: JSONObject()), checked)
        } catch (_: Exception) {
            null
        }
    }

    fun builtAt(profile: PortalProfile): Long? =
        prefs.getLong("${categoryKindKey(profile)}:builtAt", 0L).takeIf { it > 0L }

    fun save(profile: PortalProfile, scan: ScannedVodCategories) {
        val key = categoryKindKey(profile)
        check(prefs.edit()
            .putString(key, encodeCategoryKinds(scan.kinds))
            .putString("$key:categories", encodeVodCategories(scan.categories))
            .putLong("$key:builtAt", System.currentTimeMillis())
            .remove(checkpointKey(profile))
            .commit())
    }

    fun saveCheckpoint(profile: PortalProfile, checkpoint: VodCategoryScanCheckpoint) {
        val key = categoryKindKey(profile)
        val partial = JSONObject()
            .put("kinds", categoryKindsJson(checkpoint.kinds))
            .put("checked", JSONArray(checkpoint.checked.toList()))
        check(prefs.edit()
            .putString("$key:categories", encodeVodCategories(checkpoint.categories))
            .putString(checkpointKey(profile), partial.toString())
            .commit())
    }

    fun saveCategories(profile: PortalProfile, categories: List<Category>) {
        val key = "${categoryKindKey(profile)}:categories"
        check(prefs.edit().putString(key, encodeVodCategories(categories)).commit())
    }

    fun remove(profile: PortalProfile) {
        val key = categoryKindKey(profile)
        check(prefs.edit().remove(key).remove("$key:categories").remove("$key:builtAt")
            .remove(checkpointKey(profile)).commit())
    }

    fun clear() {
        check(prefs.edit().clear().commit())
    }
}
