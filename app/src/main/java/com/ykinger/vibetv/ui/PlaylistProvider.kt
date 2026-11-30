package com.ykinger.vibetv.ui

import com.ykinger.vibetv.AppContainer
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.ContentRepository

/** Playlist identity and visibility are independent of the connection protocol. */
internal sealed interface SavedPlaylist {
    val id: String
    val name: String
    val ownerProfileId: String?
}

/** Credentials are encrypted at rest; never include them in generated log output. */
internal class XtreamPlaylist(
    override val id: String,
    override val name: String,
    override val ownerProfileId: String?,
    val host: String,
    val username: String,
    val password: String,
) : SavedPlaylist {
    override fun toString(): String = "XtreamPlaylist(id=$id, name=$name, credentials=[redacted])"
}

/**
 * A provider owns verification, session creation and its repository. Its types
 * remain specific so one protocol cannot accidentally consume another's session.
 */
internal interface PlaylistProvider<P : SavedPlaylist, V, S, C> {
    fun verify(playlist: P): V
    fun openSession(playlist: P, verified: V): S
    fun createRepository(playlist: P, verified: V, session: S, preparation: C): ContentRepository
}

/** Protocol selection belongs here, not in catalogue or playback screens. */
internal class PlaylistProviderFactory(private val container: AppContainer) {
    fun stalker(): StalkerPlaylistProvider = StalkerPlaylistProvider(container)

    fun supports(playlist: SavedPlaylist): Boolean = when (playlist) {
        is PortalProfile -> true
        is XtreamPlaylist -> true
    }
}

internal data class StalkerPreparation(
    val categoryKinds: Map<String, ContentKind> = emptyMap(),
    val vodCategories: List<Category>? = null,
    val channelIndex: List<ChannelIndexEntry>? = null,
    val onVodCategoriesLoaded: (List<Category>) -> Unit = {},
)

internal class StalkerPlaylistProvider(private val container: AppContainer) :
    PlaylistProvider<PortalProfile, VerifiedPortal, PortalSessionHolder, StalkerPreparation> {
    override fun verify(playlist: PortalProfile): VerifiedPortal = testPortal(playlist, container)

    override fun openSession(playlist: PortalProfile, verified: VerifiedPortal): PortalSessionHolder {
        val active = playlist.copy(host = verified.apiHost)
        return PortalSessionHolder(
            initialToken = verified.token,
            healthQuery = portalProfileQuery(active),
            transport = { query, token -> portalRequest(active, query, token, container) },
            refreshSession = { verifyPortal(active, container).token },
        )
    }

    override fun createRepository(
        playlist: PortalProfile,
        verified: VerifiedPortal,
        session: PortalSessionHolder,
        preparation: StalkerPreparation,
    ): ContentRepository = StalkerContentRepository(
        playlist.copy(host = verified.apiHost), session, preparation.categoryKinds,
        initialVodCategories = preparation.vodCategories,
        onVodCategoriesLoaded = preparation.onVodCategoriesLoaded,
        initialChannelIndex = preparation.channelIndex,
    )
}
