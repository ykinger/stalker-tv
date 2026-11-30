package com.ykinger.vibetv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFailureMessageTest {
    @Test fun providerRefusalExplainsHttp406WithoutBlamingTheAudioTrack() {
        val message = playbackFailureMessage(406)
        assertTrue(message.contains("provider refused"))
        assertTrue(message.contains("HTTP 406"))
        assertTrue(!message.contains("audio"))
    }

    @Test fun otherPlaybackErrorsRetainRetryPrompt() {
        assertTrue(playbackFailureMessage(403).contains("denied access"))
        assertEquals("Playback failed. Retry or go back.", playbackFailureMessage(null))
        assertEquals("Playback failed. Retry or go back.", playbackFailureMessage(404))
    }
}
