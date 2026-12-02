package com.ykinger.vibetv.ui

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDiagnosticsTest {
    @Test fun reportsOnlyKnownFormatsAndKindsWithoutLeakingCredentialsOrIds() {
        val secret = "https://example.test/movie/private-user/private-pass/12345.mkv"
        val diagnostic = "${safePlaybackKind(secret)} ${safePlaybackFormat(secret)}"
        assertEquals("movie mkv", diagnostic)
        assertFalse(diagnostic.contains("private-user"))
        assertFalse(diagnostic.contains("private-pass"))
        assertFalse(diagnostic.contains("12345"))
        assertEquals("other", safePlaybackFormat("https://example.test/movie/user/pass/id.secret"))
        assertEquals("other", safePlaybackKind("https://example.test/movie/user/pass/id.mkv/extra"))
    }

    @Test fun responseContentTypeIsClassifiedRatherThanLogged() {
        assertEquals("video", safeMediaType("video/mp4; token=secret"))
        assertEquals("binary", safeMediaType("application/octet-stream"))
        assertEquals("other", safeMediaType("secret-value"))
    }

    @Test fun activePlaybackKeepsTheScreenOnAndInactiveStatesReleaseIt() {
        assertTrue(keepScreenOnDuringPlayback(true, Player.STATE_BUFFERING))
        assertTrue(keepScreenOnDuringPlayback(true, Player.STATE_READY))
        assertFalse(keepScreenOnDuringPlayback(false, Player.STATE_READY))
        assertFalse(keepScreenOnDuringPlayback(true, Player.STATE_IDLE))
        assertFalse(keepScreenOnDuringPlayback(true, Player.STATE_ENDED))
    }
}
