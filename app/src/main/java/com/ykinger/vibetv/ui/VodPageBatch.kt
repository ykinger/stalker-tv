package com.ykinger.vibetv.ui

import com.ykinger.vibetv.core.Catalogue
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.ProviderResult

internal data class VodPageBatch(
    val result: ProviderResult<Catalogue>,
    val lastPage: Int,
    val failedAfterProgress: Boolean = false,
)

/** Skip a bounded run of mixed pages that do not add a visible title. */
internal suspend fun loadVodPageBatch(
    startPage: Int,
    kind: ContentKind,
    existingIds: Set<String> = emptySet(),
    maxPages: Int = 10,
    load: suspend (Int) -> ProviderResult<Catalogue>,
): VodPageBatch {
    require(maxPages > 0)
    var combined: Catalogue? = null
    var lastPage = startPage - 1
    for (number in startPage until startPage + maxPages) {
        when (val result = load(number)) {
            is ProviderResult.Success -> {
                val previous = combined
                combined = if (previous == null) result.value else previous.copy(
                    titles = (previous.titles + result.value.titles).distinctBy { it.id },
                    hasMore = result.value.hasMore,
                )
                lastPage = number
                if (!combined.hasMore || combined.titles.any { it.kind == kind && it.id !in existingIds })
                    break
            }
            is ProviderResult.Failure -> return if (combined == null) VodPageBatch(result, lastPage)
                else VodPageBatch(ProviderResult.Success(combined), lastPage, failedAfterProgress = true)
            else -> return if (combined == null) VodPageBatch(result, lastPage)
                else VodPageBatch(ProviderResult.Success(combined.copy(hasMore = false)), lastPage)
        }
    }
    return VodPageBatch(ProviderResult.Success(requireNotNull(combined)), lastPage)
}
