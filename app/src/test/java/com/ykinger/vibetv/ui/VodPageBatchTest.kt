package com.ykinger.vibetv.ui

import com.ykinger.vibetv.core.Catalogue
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.ProviderResult
import com.ykinger.vibetv.core.Title
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VodPageBatchTest {
    private fun title(id: String, kind: ContentKind) = Title(id, id, kind, "")
    private fun page(vararg titles: Title, more: Boolean = true) =
        ProviderResult.Success(Catalogue(listOf(Category("a", "All")), titles.toList(), more))

    @Test fun skipsOtherKindUntilMatchingTitleForEitherSection() = runBlocking {
        for (kind in listOf(ContentKind.MOVIE, ContentKind.SERIES)) {
            val other = if (kind == ContentKind.MOVIE) ContentKind.SERIES else ContentKind.MOVIE
            val calls = mutableListOf<Int>()
            val result = loadVodPageBatch(1, kind) { number ->
                calls += number
                if (number < 3) page(title("other$number", other))
                else page(title("match", kind))
            }
            assertEquals(listOf(1, 2, 3), calls)
            assertEquals(3, result.lastPage)
            assertEquals("All", (result.result as ProviderResult.Success).value.categories.single().name)
        }
    }

    @Test fun limitsRequestsAndContinuesAfterDuplicates() = runBlocking {
        val result = loadVodPageBatch(8, ContentKind.MOVIE, setOf("seen"), maxPages = 3) {
            page(title("seen", ContentKind.MOVIE))
        }
        assertEquals(10, result.lastPage)
        assertTrue((result.result as ProviderResult.Success).value.hasMore)
    }

    @Test fun stopsAtEndAndKeepsProgressOnFailure() = runBlocking {
        val end = loadVodPageBatch(1, ContentKind.MOVIE) { page(title("show", ContentKind.SERIES), more = false) }
        assertEquals(1, end.lastPage)
        assertFalse((end.result as ProviderResult.Success).value.hasMore)

        val failed = loadVodPageBatch(1, ContentKind.MOVIE) {
            if (it == 1) page(title("show", ContentKind.SERIES)) else ProviderResult.Failure("offline")
        }
        assertEquals(1, failed.lastPage)
        assertTrue(failed.failedAfterProgress)
        assertTrue((failed.result as ProviderResult.Success).value.hasMore)
    }
}
