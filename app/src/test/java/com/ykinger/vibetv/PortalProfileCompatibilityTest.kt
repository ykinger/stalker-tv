package com.ykinger.vibetv

import com.ykinger.vibetv.ui.PortalProfile
import com.ykinger.vibetv.ui.decodePortalProfiles
import com.ykinger.vibetv.ui.encodePortalProfiles
import com.ykinger.vibetv.ui.playlistsForViewer
import com.ykinger.vibetv.ui.XtreamPlaylist
import com.ykinger.vibetv.ui.decodeSavedPlaylists
import com.ykinger.vibetv.ui.encodeSavedPlaylists
import org.junit.Assert.*
import org.junit.Test

class PortalProfileCompatibilityTest {
    @Test fun legacySingleObjectRemainsAGlobalPlaylist() {
        val profile = decodePortalProfiles(
            """{"serial":"old-serial","host":"https://portal.example/c","mac":"00:1A:79:00:00:01"}"""
        ).single()

        assertEquals("old-serial", profile.serial)
        assertEquals("https://portal.example/c", profile.host)
        assertEquals("00:1A:79:00:00:01", profile.mac)
        assertEquals(profile.host, profile.name)
        assertTrue(profile.id.isNotBlank())
        assertNull(profile.ownerProfileId)
        assertEquals("", profile.deviceId)
        assertEquals("", profile.deviceId2)
        assertEquals(listOf(profile), playlistsForViewer(listOf(profile), "viewer"))
    }

    @Test fun legacyArrayAndCurrentProfilesPreserveOrderOwnershipAndIdentity() {
        val legacy = """[
            {"serial":"","host":"https://one.example/c","mac":"00:1A:79:00:00:01","name":"Shared","id":"one"},
            {"serial":"serial-2","host":"https://two.example/c","mac":"00:1A:79:00:00:02",
             "name":"Private","id":"two","owner_profile_id":"viewer-1","device_id":"first","device_id2":"second"}
        ]"""
        val profiles = decodePortalProfiles(legacy)
        assertEquals(listOf(
            PortalProfile("", "https://one.example/c", "00:1A:79:00:00:01", "Shared", "one"),
            PortalProfile("serial-2", "https://two.example/c", "00:1A:79:00:00:02",
                "Private", "two", "viewer-1", "first", "second"),
        ), profiles)
        assertEquals(profiles, decodePortalProfiles(encodePortalProfiles(profiles)))
        assertEquals(listOf("one"), playlistsForViewer(profiles, "viewer-2").map { it.id })
        assertEquals(listOf("one", "two"), playlistsForViewer(profiles, "viewer-1").map { it.id })
    }

    @Test fun typedPlaylistsRoundTripWithoutLeakingXtreamCredentialsInToString() {
        val stalker = PortalProfile("", "https://one.example/c", "00:1A:79:00:00:01", "Stalker", "one")
        val xtream = XtreamPlaylist("two", "Xtream", "viewer", "https://two.example",
            "example-user", "example-password")
        val encoded = encodeSavedPlaylists(listOf(stalker, xtream))
        val decoded = decodeSavedPlaylists(encoded)

        assertEquals(stalker, decoded[0])
        val restored = decoded[1] as XtreamPlaylist
        assertEquals("two", restored.id)
        assertEquals("viewer", restored.ownerProfileId)
        assertEquals("https://two.example", restored.host)
        assertEquals("example-user", restored.username)
        assertEquals("example-password", restored.password)
        assertEquals(listOf("one"), playlistsForViewer(decoded, "another-viewer").map { it.id })
        assertEquals(listOf("one", "two"), playlistsForViewer(decoded, "viewer").map { it.id })
        assertFalse(restored.toString().contains("example-user"))
        assertFalse(restored.toString().contains("example-password"))
        assertThrows(IllegalArgumentException::class.java) { decodePortalProfiles(encoded) }
    }

    @Test fun unknownProtocolIsRejectedInsteadOfBeingReadAsStalker() {
        val unknown = """[{"protocol":"future","host":"https://example.test","serial":"","mac":"00:1A:79:00:00:01"}]"""
        assertThrows(IllegalStateException::class.java) { decodeSavedPlaylists(unknown) }
    }
}
