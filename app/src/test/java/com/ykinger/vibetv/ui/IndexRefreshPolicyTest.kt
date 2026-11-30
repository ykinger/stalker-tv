package com.ykinger.vibetv.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexRefreshPolicyTest {
    @Test fun automaticRefreshIsPerSuccessfulBuildAndDueAtExactlyOneDay() {
        val now = 1_800_000_000_000L
        assertTrue(indexRefreshDue(null, now))
        assertTrue(indexRefreshDue(0L, now))
        assertTrue(indexRefreshDue(now + 1, now))
        assertFalse(indexRefreshDue(now, now))
        assertFalse(indexRefreshDue(now - INDEX_REFRESH_INTERVAL_MS + 1, now))
        assertTrue(indexRefreshDue(now - INDEX_REFRESH_INTERVAL_MS, now))
    }
}
