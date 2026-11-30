package com.ykinger.vibetv.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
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
}
