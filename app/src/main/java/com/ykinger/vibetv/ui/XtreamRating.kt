package com.ykinger.vibetv.ui

/** Xtream catalogue ratings are optional; never infer them from unrelated metadata. */
internal fun xtreamRating(row: Map<String, String>): String? {
    for (key in listOf("rating", "rating_imdb", "imdb_rating", "rating_5")) {
        val value = row[key]?.trim()?.toDoubleOrNull()
        if (value != null && value.isFinite() && value in 0.0..(if (key == "rating_5") 5.0 else 10.0))
            return if (key == "rating_5") (value * 2).toString() else row.getValue(key).trim()
    }
    return null
}

internal fun ratingScore(rating: String?): Double? =
    rating?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..10.0 }
