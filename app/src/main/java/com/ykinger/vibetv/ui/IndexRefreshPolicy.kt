package com.ykinger.vibetv.ui

internal const val INDEX_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L

/** Missing, future-dated and expired indexes are eligible for an automatic refresh. */
internal fun indexRefreshDue(builtAt: Long?, now: Long): Boolean =
    builtAt == null || builtAt <= 0L || builtAt > now ||
        now - builtAt >= INDEX_REFRESH_INTERVAL_MS
