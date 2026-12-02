package com.ykinger.vibetv.ui

import java.net.URI
import java.util.Locale

/** Only fixed labels may leave this function; stream paths contain playlist credentials. */
internal fun safePlaybackFormat(uri: String): String {
    val path = runCatching { URI(uri).path }.getOrNull().orEmpty()
    val extension = path.substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
    return extension.takeIf { it in setOf("mp4", "mkv", "avi", "mov", "ts", "m3u8", "webm", "flv") }
        ?: "other"
}

internal fun safePlaybackKind(uri: String): String {
    val segments = runCatching { URI(uri).path }.getOrNull().orEmpty()
        .split('/').filter { it.isNotEmpty() }
    return segments.getOrNull(segments.size - 4)?.takeIf { it in setOf("movie", "series", "live") }
        ?: "other"
}

internal fun safeMediaType(value: String?): String = when {
    value?.startsWith("video/", ignoreCase = true) == true -> "video"
    value?.startsWith("audio/", ignoreCase = true) == true -> "audio"
    value?.startsWith("application/octet-stream", ignoreCase = true) == true -> "binary"
    value?.startsWith("text/", ignoreCase = true) == true -> "text"
    else -> "other"
}
