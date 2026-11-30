package com.ykinger.vibetv.ui

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class GuideTimelineTest {
    private val start = Instant.parse("2026-01-01T14:00:00Z")
    private val end = start.plusSeconds(5400)

    @Test fun positionsStartAndEndOnTimeline() {
        val span = guideSpan(start.plusSeconds(1800), start.plusSeconds(3600), start, end)!!
        assertEquals(1f / 3f, span.startFraction, 0.0001f)
        assertEquals(1f / 3f, span.widthFraction, 0.0001f)
    }

    @Test fun clipsProgrammesAndExcludesOutsideWindow() {
        val span = guideSpan(start.minusSeconds(600), start.plusSeconds(900), start, end)!!
        assertEquals(0f, span.startFraction, 0f)
        assertEquals(1f / 6f, span.widthFraction, 0.0001f)
        val last = guideSpan(start.plusSeconds(3600), end.plusSeconds(900), start, end)!!
        assertEquals(2f / 3f, last.startFraction, 0.0001f)
        assertEquals(1f / 3f, last.widthFraction, 0.0001f)
        assertNull(guideSpan(end, end.plusSeconds(60), start, end))
        assertNull(guideSpan(start, start, start, end))
    }
}
