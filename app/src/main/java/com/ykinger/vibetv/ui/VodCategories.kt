package com.ykinger.vibetv.ui

import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.Title

private val movieLabel = Regex("\\b(?:movies?|films?)\\b", RegexOption.IGNORE_CASE)
private val showLabel = Regex("\\b(?:tv[\\s-]*shows?|shows|series|serials?|k[\\s-]*dramas?)\\b", RegexOption.IGNORE_CASE)
private val collectionLabel = Regex("\\bcollections?\\b", RegexOption.IGNORE_CASE)

/** Category metadata has no type field. Exclude names that only fit the other section. */
internal fun vodCategoryVisible(category: Category, kind: ContentKind, loadedTitles: List<Title>): Boolean {
    if (category.id == "*" || loadedTitles.any { it.categoryId == category.id && it.kind == kind }) return true
    val movies = movieLabel.containsMatchIn(category.name)
    val shows = showLabel.containsMatchIn(category.name)
    val collections = collectionLabel.containsMatchIn(category.name)
    return when (kind) {
        ContentKind.MOVIE -> (!shows && !collections) || movies
        ContentKind.SERIES -> !movies || shows
        else -> true
    }
}
