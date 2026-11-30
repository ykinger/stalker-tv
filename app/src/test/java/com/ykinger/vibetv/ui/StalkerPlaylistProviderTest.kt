package com.ykinger.vibetv.ui

import com.ykinger.vibetv.AppContainer
import com.ykinger.vibetv.core.ProviderResult
import com.ykinger.vibetv.core.SearchContentRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StalkerPlaylistProviderTest {
    @Test fun factoryPreservesPreparedChannelIndexForSearchAndNavigation() = runBlocking {
        val playlist = PortalProfile("", "https://portal.example/c", "00:1A:79:00:00:01",
            name = "Test", id = "playlist")
        val provider = StalkerPlaylistProvider(AppContainer())
        val verified = VerifiedPortal("https://portal.example/server/load.php", "token", null)
        val session = provider.openSession(playlist, verified)
        val repository = provider.createRepository(playlist, verified, session,
            StalkerPreparation(channelIndex = listOf(
                ChannelIndexEntry("1", "Example News", "news", null, "ffmpeg /ch/1.ts"),
                ChannelIndexEntry("2", "Example Sports", "sports", null, null),
            )))

        assertTrue(repository is SearchContentRepository)
        val results = (repository as SearchContentRepository).searchChannels("news") as ProviderResult.Success
        assertEquals(listOf("1"), results.value.titles.map { it.id })
        assertEquals(listOf("2"),
            (repository as ChannelNavigationSource).navigationChannels("sports").map { it.id })
    }
}
