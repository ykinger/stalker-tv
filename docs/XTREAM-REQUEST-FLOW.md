# Xtream Codes API: screen and request flow

This describes VibeTV's current Xtream adapter, not every Xtream-compatible server. Examples are fictional and abbreviated. The independent local KPTV test server returns `null` for some empty lists; it is not the original Xtream Codes implementation. See `XtreamClient.kt`, `XtreamContentRepository.kt` and `ProfileSetup.kt` for the source of truth.

## Transport and credentials

The app sends HTTP GETs to `<server>/player_api.php`. Login supplies `username` and `password` as query parameters; catalogue calls add `action`. Values are URL-encoded. API requests do not follow redirects, to avoid forwarding credentials to another destination. Authentication is limited to 256 KiB, ordinary category lists to 32 MiB and 100,000 rows, index-building VOD lists to 256 MiB and 500,000 rows each, and detail/guide responses to 8 MiB.

**Xtream credentials appear in request and playback URLs.** Never share real URLs, provider captures or logs. The examples use placeholders. Prefer HTTPS with an authorized provider. The local KPTV fixture uses HTTP only in the debug app.

## Add playlist / connect

The Xtream form's **Next** button verifies the account:

```http
GET /player_api.php?username=<username>&password=<password>
```
```json
{"user_info":{"auth":1,"status":"Active"},"server_info":{"url":"example.test","port":"443"}}
```

The app requires `user_info.auth` equal to `1` and status `Active` or blank. Rejected credentials or an inactive account show an error; an invalid/unavailable response shows a connection error. After verification it saves the playlist. When no completed index exists, or its last successful build is at least 24 hours old, it fetches movie and show categories, loads the complete live channel list, then streams the complete movie and show title lists into a private SQLite index. **Refresh playlist** bypasses the 24-hour limit. The connecting screen displays the current stage, an indeterminate progress bar (the provider does not supply a total), and live counts. Once preparation completes, a summary shows unique channel/movie/show counts; **Continue** opens Home. A failed first preparation stays on the connecting screen for retry; a failed refresh retains the previous completed snapshot. Browsing still fetches and caches selected VOD categories.

## Live TV

The first request fetches categories, then the first category's channels:

```http
GET /player_api.php?username=<username>&password=<password>&action=get_live_categories
GET /player_api.php?username=<username>&password=<password>&action=get_live_streams&category_id=1
```
```json
[{"category_id":"1","category_name":"Example Channels"}]
```
```json
[{"stream_id":10,"name":"Example Channel","category_id":"1","stream_icon":"https://example.test/channel.png"}]
```

**All channels** reads local pages of 40 from the completed playlist index without an extra catalogue request. Named categories are cached for the repository session and paged locally. A new category triggers another request. The server may ignore `category_id` (KPTV does); the app also filters locally but must still download the response. Either list may be an explicit JSON `null`, treated as an empty list; other unexpected response types fail the request.

For playback, there is no `create_link` API call: the adapter constructs `/live/<username>/<password>/<stream_id>.ts`, and the player requests that URL. This URL contains credentials.

When a channel is selected, the app requests its short guide:

```http
GET /player_api.php?username=<username>&password=<password>&action=get_short_epg&stream_id=10&limit=20
```
```json
{"epg_listings":[{"id":"1","title":"RmljdGlvbmFsIFByb2dyYW1tZQ==","start_timestamp":"1795971600","stop_timestamp":"1795975200"}]}
```

Titles are commonly Base64-encoded UTF-8; the app decodes them and tolerates plain text when decoding fails. It uses Unix-second timestamps, skips invalid rows, and sorts by start time. Empty lists are displayed as no information. The current UI requests the selected channel, not the entire channel list; successful and empty results are cached in the screen session.

## Movies

Connection prepares the complete movie index and categories. **All Movies** uses local pages of 40 from that index; selecting a named category fetches its titles and pages them locally:

```http
GET /player_api.php?username=<username>&password=<password>&action=get_vod_categories
GET /player_api.php?username=<username>&password=<password>&action=get_vod_streams&category_id=2
```
```json
[{"category_id":"2","category_name":"Example Movies"}]
```
```json
[{"stream_id":20,"name":"Example Movie","category_id":"2","stream_icon":"","container_extension":"mp4"}]
```

The UI uses IDs such as `movie:20`; category selection, search, name and rating sorting, and 40-item pages operate on the cached list. Rating uses only numeric values supplied in catalogue rows (including `rating_5`, normalized to a ten-point scale); unrated titles appear last. The local **All** index sorts before paging. Opening details requests `get_vod_info&vod_id=20` and caches usable metadata for the session. Playback constructs `/movie/<username>/<password>/<stream_id>.<container_extension>`. If no valid extension was returned, resolution is unsupported.

## Shows, seasons and episodes

Connection prepares the complete show index and categories. **All Shows** uses local pages of 40 from that index; selecting a named category requests and caches its titles:

```http
GET /player_api.php?username=<username>&password=<password>&action=get_series_categories
GET /player_api.php?username=<username>&password=<password>&action=get_series&category_id=3
```
```json
[{"category_id":"3","category_name":"Example Shows"}]
```
```json
[{"series_id":30,"name":"Example Show","category_id":"3","cover":"https://example.test/show.png"}]
```

When seasons are requested for a show:

```http
GET /player_api.php?username=<username>&password=<password>&action=get_series_info&series_id=30
```
```json
{"episodes":{"1":[{"id":"40","title":"Pilot","episode_num":1,"container_extension":"mp4"}]}}
```

Opening a show requests `get_series_info` for its supplied metadata and shares a usable response with season loading. The adapter builds seasons from the `episodes` object keys and caches the episode lists. Episode pages are sliced locally in groups of 40. Playback constructs `/series/<username>/<password>/<episode-id>.<container_extension>`.

## Global search, cache and failures

- Global VOD search uses a per-playlist private SQLite index built from unfiltered `get_vod_streams` and `get_series` responses. Its snapshot also stores channel titles, category lists, and provider-supplied catalogue ratings for subsequent connections. The parser streams only selected title fields into the index; it never retains the entire JSON response or the full VOD title list in memory. Search results are read in local pages of up to 20 movies and 20 shows. Each index response has a 256 MiB/500,000-row safety limit; ordinary category browsing retains its 32 MiB/100,000-row limit. Older snapshots lacking ratings rebuild on the next connection even if less than 24 hours old. Refreshes build a separate snapshot, which replaces the active snapshot only after all requests complete. A failed refresh continues using the old index and keeps its original successful-build time. A change of server or credentials invalidates reuse.
- Channel search filters the already prepared unfiltered live list locally.
- Selected VOD browsing lists and detail responses remain per-session caches, not a complete offline catalogue. Reconnecting creates a new repository; it reuses the saved channel/search snapshot while fresh and fetches selected VOD category lists as needed.
- A failed list request is not cached as a successful library. Explicit `null` is considered an empty list, but malformed JSON, unexpected objects, HTTP errors and oversized responses fail. For example, if either movie or show library fails, combined VOD search fails rather than silently returning partial results.
- Automated fictional-server tests also cover unavailable and ambiguous authentication responses, inactive accounts, redirect refusal, a verification timeout and size limit, catalogue retry after a malformed response, concurrent library loads, local paging boundaries, and playback URL validation. A missing or unrecognized authentication flag is treated as an unavailable response rather than a confirmed account rejection.
- Cancelling an Xtream API request now cancels its underlying HTTP call. Tests also exercise chunked oversized authentication, an oversized declared catalogue, missing and malformed series/guide data, and ordering of valid episodes and programmes. Malformed `episodes` roots are failures rather than empty series.
- Catalogue lists are parsed incrementally and retain only fields needed for browsing; a response or row limit fails the load rather than saving partial data. Oversized selected fields are ignored, and rows without a usable ID are skipped. Mapped titles remain cached in memory, and detail/guide responses are still parsed in full. Peak memory on real large accounts remains to be verified.
- KPTV has a sample movie, a fictional live channel, a time-limited fictional XMLTV guide and a fictional two-season series configured. The channel and guide use a temporary local server. Channel preview and fullscreen, season browsing, and episodes from both seasons were verified in the emulator. These tests do not establish real-provider compatibility.
