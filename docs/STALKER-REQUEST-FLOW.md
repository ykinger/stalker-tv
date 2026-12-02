# Stalker Portal: screen and request flow

This describes the current VibeTV implementation, not a universal Stalker API specification. Examples are fictional, shortened and illustrative; provider fields, ordering and behavior can differ. See `ProfileSetup.kt`, `PortalSession.kt`, `StalkerContentRepository.kt`, `ChannelIndex.kt` and `VodCategoryKinds.kt` for the source of truth.

## Transport and safety

- Requests are HTTP GETs to the discovered portal API endpoint, such as `https://portal.example.test/server/load.php`. The app tries candidate API routes when connecting; some portals use `portal.php`.
- Most responses are JSON objects with a `js` property. The app reads the value inside `js`. Examples below show the **complete wire response**, including `js`.
- The request identifies the device with a MAC cookie and MAG-style user agent. After handshake it also sends `Authorization: Bearer <token>`. VOD catalogue requests can include a portal browser `Referer`.
- Values in these examples are placeholders. Real MACs, tokens, commands, stream URLs, provider responses and credentials must not be pasted into issues or committed. Use HTTPS where the provider supports it.

## Add playlist / connect / refresh

1. **Test connection:** the app discovers an API route and sends a handshake:

   ```http
   GET /server/load.php?type=stb&action=handshake&token=&JsHttpRequest=1-xml
   ```

   ```json
   {"js":{"token":"<session-token>"}}
   ```

2. **Verify the device:** sends `type=stb&action=get_profile` with MAG identity parameters and optional serial/device IDs, using the token. A successful profile must contain an `id` and no error.

   ```json
   {"js":{"id":"123","watchdog_timeout":60}}
   ```

   The exact profile parameters can differ for the explicitly configured debug captured-identity path.

3. **Prepare the playlist:** on initial add, the app downloads `type=vod&action=get_categories&JsHttpRequest=1-xml`, then probes the first page of each non-`*` category with `type=vod&action=get_ordered_list&category=<id>&genre=0&sortby=&p=1&JsHttpRequest=1-xml`. It classifies using returned `is_series` flags; unclassified categories stay unclassified. Each completed probe is checkpointed, so an interrupted scan resumes with only the unchecked categories. A probe is retried once after a timeout or server error; three consecutive failures stop the scan until the next connection, and HTTP 429 stops it immediately. In parallel it downloads `type=itv&action=get_all_channels&genre=*&JsHttpRequest=1-xml` for the local channel search index.

   ```json
   {"js":[{"id":"10","title":"Example Movies"}]}
   ```
   ```json
   {"js":{"data":[{"id":"101","name":"Example Movie","category_id":"10","is_series":0}],"total_items":1,"max_page_items":14}}
   ```
   ```json
   {"js":{"data":[{"id":"1","name":"Example Channel","tv_genre_id":"2","cmd":"<channel-command>"}]}}
   ```

4. A playlist whose login verifies is saved before category and channel preparation starts, so a timeout during preparation cannot discard it. The initial add also requests first-page ITV and VOD totals with `get_ordered_list`, respectively `genre=*` and `category=*`; those counts are optional. The connection screen then shows the processed result. Subsequent connections reuse each saved channel index and category scan until its last successful build is at least 24 hours old. **Refresh channels** forces the channel index; **Refresh playlist** forces both. Failed refreshes retain the previous index or category scan and do not advance its successful-build time. An interrupted category scan keeps its checkpoint and resumes on the next connection.

## Live TV / guide

On the first channel page, the app requests `type=itv&action=get_genres&JsHttpRequest=1-xml` unless categories are cached:

```json
{"js":[{"id":"2","title":"Example Channels"}]}
```

It then requests the visible page, for example:

```http
GET /server/load.php?type=itv&action=get_ordered_list&genre=*&p=1&sortby=number&fav=0&search=&JsHttpRequest=1-xml
```
```json
{"js":{"data":[{"id":"1","name":"Example Channel","tv_genre_id":"2","cmd":"<channel-command>"}],"total_items":1,"max_page_items":14}}
```

Selecting a category substitutes its ID for `*`; moving through the list can request later `p` values. For a known channel, programme data uses `type=epg&action=get_simple_data_table&ch_id=<id>&JsHttpRequest=1-xml`; if that request or parsing fails, it falls back to `type=itv&action=get_short_epg&ch_id=<id>&size=4`.

```json
{"js":{"data":[{"id":"7","name":"Example Programme","start_timestamp":1800000000,"stop_timestamp":1800003600}]}}
```

To play a channel, the app sends `type=itv&action=create_link&cmd=<encoded-command>&series=0&forced_storage=undefined&disable_ad=0&download=0&JsHttpRequest=1-xml`. A typical response is `{"js":{"cmd":"ffmpeg https://media.example.test/live/example.ts"}}`. The app extracts a playable URL; the player then makes separate media requests.

## Movies and Shows

The first VOD page loads `type=vod&action=get_categories&JsHttpRequest=1-xml` if not already cached. Browsing uses `type=vod&action=get_ordered_list`:

- **All:** `p=1` with no category filter; the server can return movies and shows together. The app filters the requested kind locally and can load additional pages to fill the screen.
- **Selected category:** `category=<id>&p=1&is_series=0` for movies or `is_series=1` for shows.
- Sort and search add `sortby=<value>` and `search=<encoded-text>` when selected; scrolling can request subsequent pages.

Each request also includes `JsHttpRequest=1-xml`. A typical response:

```json
{"js":{"data":[{"id":"101","name":"Example Movie","category_id":"10","is_series":0,"cmd":"<vod-command>"},{"id":"201","name":"Example Show","category_id":"20","is_series":1}],"total_items":2,"max_page_items":14}}
```

An empty page can also be `{"js":[]}`. The app uses `total_items` and `max_page_items` when available to determine whether more pages exist.

Opening a VOD detail can request `type=vod&action=get_info&movie_id=<id>&JsHttpRequest=1-xml` for enriched metadata. Failure falls back to the catalogue title:

```json
{"js":{"info":{"name":"Example Movie","description":"A fictional example.","year":"2024"}}}
```

Opening a show requests `type=vod&action=get_ordered_list&movie_id=<show-id>&p=1` and subsequent pages as needed for seasons (up to 10 pages). Rows marked `is_season` become seasons:

```json
{"js":{"data":[{"id":"301","is_season":1,"season_number":1}],"total_items":1,"max_page_items":14}}
```

Opening a season requests `type=vod&action=get_ordered_list&movie_id=<show-id>&season_id=<season-id>&p=1`; later episode pages are loaded as needed.

```json
{"js":{"data":[{"id":"401","name":"Pilot","episode_number":1,"cmd":"<episode-command>"}],"total_items":1,"max_page_items":14}}
```

For movie playback the app may first request `get_ordered_list&movie_id=<movie-id>` to find a file command, then sends `type=vod&action=create_link&cmd=<encoded-command>&force_ch_link_check=0`. Episode playback may request a detail filtered by show, season and episode when a distinct episode command is unavailable; the `create_link` options vary with the resolved command and episode number. The link response has the same `js.cmd` shape shown for live TV. Stream addresses are sensitive.

## Global search and session maintenance

- **Channels:** search uses the saved complete channel index locally; it does not send a query for each typed term. If no index exists, the UI asks for a playlist refresh.
- **Movies and shows:** each VOD result page sends `type=vod&action=get_ordered_list&category=0&sortby=name&search=<encoded-text>&p=<page>&JsHttpRequest=1-xml`. The response is a mixed VOD page, like the example above; the app separates kinds.
- **Session:** after inactivity, resume can send `get_profile` as a health check. The watchdog can send `type=watchdog&action=get_events&cur_play_type=0&init_num=0&buffering_err=0&need_quality=0&JsHttpRequest=1-xml`. On recognized session expiry or HTTP 401/403, the session holder re-handshakes, verifies and retries the original request.
