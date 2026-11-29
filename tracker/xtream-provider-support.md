# VibeTV: Xtream Codes API support

## Goal and scope

Support a user-supplied, authorized Xtream Codes API account (server URL, username, password) alongside the existing Stalker Portal and offline demo. One UI should browse live channels, movies, shows, seasons/episodes, search, guide information where available, and play supported streams. This is **not** M3U import, provider discovery, account resale, or a subscription service. Existing Stalker playlists and the current closed-test release must remain intact.

**Working assumption:** “Xtream” means the commonly deployed `player_api.php` API, not an M3U playlist URL. Confirm against an authorized test account and its actual response shapes; Xtream implementations vary. Never use real credentials or copyrighted provider responses as committed fixtures.

## Architectural assessment

- `core/.../ContentRepository.kt` already defines provider-neutral `ContentRepository`, `PagedContentRepository`, `SearchContentRepository`, `Title`, `Catalogue`, `Season`, `EpisodePage`, `Programme`, and `PlaybackSource`. Preserve this abstraction and put protocol-specific HTTP/JSON in adapters.
- `ProfileSetup.kt` is currently the integration bottleneck: `PortalProfile` contains Stalker MAC/serial/device IDs, encrypted persistence is Portal-specific, Connect/Refresh run Stalker verification and index scans, and Home directly instantiates `StalkerContentRepository`.
- `CatalogueViewModel.kt` calls `loadVodPageBatch()` for all paged repositories' unfiltered VOD. That helper assumes Stalker's mixed movie/show pages. Xtream's movie/series lists are distinct.
- `ConnectedTvScreen.kt` treats global VOD search as a single mixed page stream, uses `PagedContentRepository` as a proxy for already-filtered content, and optionally uses Stalker-backed navigation, episode-order, and metadata capabilities. Separate these *capabilities* from provider identity.
- Stalker `PortalSessionHolder`, redirect/handshake, category-kind scan and channel-index preparation are protocol-specific; do not make Xtream imitate them.
- Saved Stalker playlists have an existing encrypted JSON shape and cache keys. Do not clear or overwrite either during migration.

## Proposed contracts

### 1. Playlist configuration and connection lifecycle

- Add a versioned, typed saved-playlist model, for example `SavedPlaylist(id, name, ownerProfileId, connection)` where `connection` is `Stalker(host, mac, serial, deviceId, deviceId2)` or `Xtream(baseUrl, username, password)`. Preserve existing ID/name/ownership/selected-index behavior.
- Keep existing encrypted `ProfileStore` and Android Keystore key. Decode legacy JSON (single object or array without protocol) as Stalker; write the new discriminated shape only after an intentional save. Include explicit tests for legacy data and unknown protocol values. Never delete a valid old record on malformed new data.
- Define a small provider factory/connector interface outside Compose: `verify(config) -> VerifiedConnection`, `prepare(config, verified, refresh) -> PreparationResult`, `createRepository(config, verified, prepared) -> ContentRepository`. `VerifiedConnection` must not expose a Stalker token as a mandatory common field. Keep any in-memory session or account state implementation-private. Verification installs a valid connection before optional preparation; preparation failure should retain the connection and existing caches.
- Keep playlist ownership/Free-tier one-playlist rules protocol-agnostic. Duplicate detection compares canonical protocol-specific identities, without putting passwords in UI messages.
- Add protocol selection and Xtream-specific Add/Edit fields; do not show MAC/serial for Xtream. Preserve the existing Stalker path, demo, Connect, Refresh playlist, and failure messages. For Xtream, Refresh invalidates/rebuilds the appropriate caches without silently changing credentials.

### 2. Catalogue and search capabilities

- Keep `ContentRepository` as the UI entry point rather than introducing separate UI calls for each protocol. If useful, factor smaller provider-neutral capabilities (`ChannelCatalogue`, `MovieCatalogue`, `SeriesCatalogue`, `GuideSource`) behind it, but make the ViewModel depend on a unified repository/factory rather than protocol checks.
- Express paging semantics explicitly: Stalker “All” may need bounded mixed-page scanning; Xtream's movie/show lists are independently complete and locally paginated. Do not run `loadVodPageBatch()` merely because a repository implements `PagedContentRepository`. Add an explicit capability/strategy or move mixed-page scanning inside the Stalker adapter. Preserve existing bounded scan, failure and retry behavior.
- Replace the implicit shared search-page assumption with a provider-neutral search contract that describes either one mixed VOD stream or independent movie/show streams. Prefer `searchVod(kind, query, page)` with an explicit shared-vs-independent mode (or equivalent batch object) so Stalker still issues one mixed request and Xtream does not duplicate whole-list requests. Each row should fill visible space and prefetch as it scrolls; guard duplicate loads and stop on end/failure. Keep channel search independent.
- Standardize `loadPage(kind, categoryId, page, search, sort)` so the returned titles already match the requested kind/category, or explicitly advertise any exception. UI must not assume `is PagedContentRepository` implies correct filtering. Keep sort stable across pages; use actual provider metadata for genre/category labels, never guessed numeric mappings.
- Use stable, kind-qualified IDs within a connection and avoid ID collisions between Xtream live/movie/series/episode namespaces. Caches and repository instances must be scoped to playlist ID so two providers with overlapping raw IDs never share results.
- Keep optional `VodMetadataSource`, `EpisodeOrderSource`, `ChannelNavigationSource`, and `VodCategoryKindSource` only where genuinely supported; move them to neutral locations or rename if needed. Xtream should map its explicit movie/series categories by kind, not run Stalker's category-probing scan.

### 3. Xtream adapter

- Implement a dedicated `XtreamClient` with bounded connect/read timeouts, cancellation, bounded response sizes or streaming parsing for large lists, URL encoding, controlled redirects, and redacted errors/logging. Verify using `player_api.php?username=…&password=…`; inspect the account/auth status and server information without assuming every panel uses identical JSON. Reject an invalid account with a useful non-sensitive message.
- API mapping to confirm with live fixtures:
  - `get_live_categories` / `get_live_streams` for TV (filter by actual `category_id`).
  - `get_vod_categories` / `get_vod_streams` and `get_vod_info&vod_id=…` for movies.
  - `get_series_categories` / `get_series` and `get_series_info&series_id=…` for shows, seasons and episodes. Handle season/episode keys, episode numbers, extensions and detail shape variants.
  - Optional `get_short_epg&stream_id=…` (and/or documented panel alternative) for guide; return `Unsupported` or empty when absent, rather than fabricating programmes.
- Where endpoints return full arrays rather than numbered pages, fetch a kind's data once, parse incrementally/bound memory, cache per playlist/kind with an explicit refresh lifecycle, and expose deterministic, bounded local pages (`hasMore` based on filtered count). Consider persisted compact indexes only if observed list sizes warrant them; do not download all streams repeatedly on every scroll or keystroke. Apply category, name search and supported sort consistently before slicing.
- Map only verified fields to artwork/metadata (`stream_icon`, `cover`, `plot`, release date, rating, duration, etc. as present). Fetch detail lazily for selected titles; keep empty/unsupported data graceful. Ensure category IDs from live, VOD and series cannot be confused.
- Resolve media from the authorized account and actual API response: live `/live/{user}/{pass}/{stream_id}.{format}`, movie `/movie/{user}/{pass}/{stream_id}.{ext}`, episode `/series/{user}/{pass}/{episode_id}.{ext}` where the panel supports these forms. Select only allowed extension/format values; validate URL components and host, handle HTTP(S), redirects and unsupported codecs gracefully. Avoid logging or persisting full stream URLs: they contain credentials. Do not leak Xtream credentials in `PlaybackSource.label`, telemetry, screenshots, exceptions or debug output.
- `SamplePlayer.kt` uses Media3; validate HLS and MPEG-TS live playback, movie/episode formats, seeks, subtitles, and remote/touch controls on supported Android devices. A returned URL is not proof the stream is playable.

## Delivery sequence

1. **Characterization and migration tests.** Freeze Stalker add/connect/refresh, saved-playlist migration, paging, mixed search, playback, and demo expectations. Add tests for old single-record and array JSON. No behavior change yet.
2. **Typed playlists + factory.** Introduce protocol discriminator and connection abstraction; migrate on read without deleting old encrypted data. Route current Stalker path through the factory unchanged; update UI Add/Edit and duplicate checks. Validate with old installs.
3. **Xtream auth + live TV.** Implement client, secure request/error handling, live categories/streams and live playback; connect/refresh flow and live search. Verify with local synthetic fixtures first, then authorized account.
4. **Movies and shows.** Add kind-specific categories, local bounded pages, details, series-info season/episode mapping, stable sorting, playback, and page/retry semantics. Remove shared mixed-page assumptions from ViewModel without regressing Stalker.
5. **Global search + EPG.** Provide Xtream local-indexed search, viewport prefetch per Movies/Shows row, optional guide, and provider-independent status/retry UX.
6. **Hardening and release.** Test on phone/tablet/TV, offline/reconnect, process restart, invalid credentials, expired account, large catalogues and slow servers. Review privacy/Data safety text if credential handling or network behavior changes. Bump version code for a new signed Alpha build only after validation; do not alter the version-6 submission already in review without explicit approval.

## Test matrix and acceptance criteria

- **Migration:** Existing encrypted Stalker playlists, ownership, selected index, category/channel caches and demo remain usable after update; Stalker connection/token refresh and playback unchanged.
- **Authentication:** Valid Xtream login connects; wrong credentials, malformed URL, server error, timeouts, redirects and disabled/expired account fail safely. Credentials never enter logs, diagnostics or Git.
- **Browsing:** Live, Movies and Shows list the correct categories and titles; category IDs and title IDs never cross kinds; All and filtered lists have deterministic pages, no duplicates, correct `hasMore` and bounded fetches. Search and scrolling load more until viewport fills or true end/failure; no uncontrolled background loop.
- **Details/playback:** Movie and series metadata, seasons and ordered episodes display correctly where supplied; live/VOD/episode playback resolve and work on phone and TV for supported formats. Unsupported guide/codec/source has a clear non-sensitive message.
- **Reliability:** Cancellation on account/playlist/query switch prevents stale results; concurrent search/browse reuses caches safely; refresh failure preserves prior connection/data; no UI freeze or unbounded memory on large accounts.
- **Verification:** Unit tests for migration, mappings, sorting/paging/search, redaction and URL construction; HTTP fixture integration tests without real credentials; debug/release Gradle tests and build; authorized real-provider smoke tests on phone and TV before distributing a new bundle.

## Open decisions before coding

1. Confirm Xtream Codes API credentials (URL + username + password) rather than M3U import.
2. Obtain access to an authorized *test* account/panel or redacted response shapes for verification; do not commit captures or credentials.
3. Decide whether first release requires EPG and persistent offline catalogue indexes. Recommendation: EPG optional; start with bounded in-memory caching, measure real list sizes, then add persistence if needed.
4. Confirm preferred live output (HLS vs MPEG-TS) based on panel support and device playback results; negotiate/fallback instead of assuming one extension.
