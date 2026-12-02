package com.ykinger.vibetv.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StalkerIndexRefreshTest {
    @Test fun completedCategoryScanGetsTimestampAndRemovalClearsIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PortalProfile(serial = java.util.UUID.randomUUID().toString(),
            host = "https://example.com/c/", mac = "00:1A:79:00:00:01", name = "Test")
        val store = VodCategoryKindStore(context)
        try {
            assertNull(store.builtAt(profile))
            store.save(profile, ScannedVodCategories(
                listOf(Category("1", "Movies")), mapOf("1" to ContentKind.MOVIE)))
            assertFalse(indexRefreshDue(store.builtAt(profile), System.currentTimeMillis()))
        } finally {
            store.remove(profile)
        }
        assertNull(store.builtAt(profile))
    }

    @Test fun interruptedCategoryScanCheckpointResumesWithoutCompletingRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = PortalProfile(serial = java.util.UUID.randomUUID().toString(),
            host = "https://example.com/c/", mac = "00:1A:79:00:00:01", name = "Test")
        val store = VodCategoryKindStore(context)
        val categories = listOf(Category("*", "All"), Category("1", "Movies"),
            Category("2", "Shows"))
        try {
            store.saveCheckpoint(profile, VodCategoryScanCheckpoint(
                categories, mapOf("1" to ContentKind.MOVIE), setOf("1")))
            assertNull(store.builtAt(profile))
            val checkpoint = store.loadCheckpoint(profile)
            assertEquals(categories, checkpoint?.categories)
            assertEquals(mapOf("1" to ContentKind.MOVIE), checkpoint?.kinds)
            assertEquals(setOf("1"), checkpoint?.checked)
            assertEquals(categories, store.loadCategories(profile))

            store.save(profile, ScannedVodCategories(categories,
                mapOf("1" to ContentKind.MOVIE, "2" to ContentKind.SERIES)))
            assertNull(store.loadCheckpoint(profile))
            assertFalse(indexRefreshDue(store.builtAt(profile), System.currentTimeMillis()))
        } finally {
            store.remove(profile)
        }
    }
}
