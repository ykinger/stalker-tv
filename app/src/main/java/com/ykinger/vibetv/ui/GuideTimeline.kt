package com.ykinger.vibetv.ui

import java.time.Duration
import java.time.Instant

internal data class GuideSpan(val startFraction: Float, val widthFraction: Float)

/** Clip a programme to the visible window, then express both edges on the same scale. */
internal fun guideSpan(start: Instant, end: Instant, windowStart: Instant, windowEnd: Instant): GuideSpan? {
    if (end <= start || windowEnd <= windowStart || end <= windowStart || start >= windowEnd) return null
    val duration = Duration.between(windowStart, windowEnd).toMillis().toDouble()
    val left = Duration.between(windowStart, maxOf(start, windowStart)).toMillis() / duration
    val right = Duration.between(windowStart, minOf(end, windowEnd)).toMillis() / duration
    return GuideSpan(left.toFloat(), (right - left).toFloat())
}
