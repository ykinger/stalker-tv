package com.ykinger.vibetv.ui

import android.util.Log
import android.content.Context
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import androidx.media3.ui.DefaultTimeBar
import androidx.tv.material3.Text
import com.ykinger.vibetv.R
import com.ykinger.vibetv.BuildConfig
import com.ykinger.vibetv.core.PlaybackSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Adjacent episode IDs; their expiring playback links are resolved on demand. */
data class EpisodeQueue(val currentId: String, val previous: String? = null,
    val next: String? = null)

internal fun playbackFailureMessage(httpStatus: Int?): String = when (httpStatus) {
    403 -> "The playlist provider denied access to this video (HTTP 403). " +
        "Check your account or contact your playlist provider."
    406 -> "The playlist provider refused this video (HTTP 406). " +
        "Try another title or contact your playlist provider."
    else -> "Playback failed. Retry or go back."
}

/**
 * Keep the TV awake while playback is active, including rebuffering. Pausing,
 * ending, idling, or showing a playback error releases the screen normally.
 */
internal fun keepScreenOnDuringPlayback(playWhenReady: Boolean, playbackState: Int): Boolean =
    playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED

internal fun playbackMediaItem(source: PlaybackSource, id: String = "playback",
    title: String? = null): MediaItem =
    MediaItem.Builder().setUri(source.uri).setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
        .setSubtitleConfigurations(source.subtitles.mapIndexed { index, track ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.uri))
                .setMimeType(track.mimeType)
                .setLanguage(track.language)
                .setLabel(track.label)
                .setSelectionFlags(if (index == 0) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }).build()

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun playbackMediaSource(source: PlaybackSource, id: String,
    factory: DefaultMediaSourceFactory, title: String? = null): MediaSource {
    val video = factory.createMediaSource(playbackMediaItem(source, id, title))
    if (source.audioTracks.isEmpty()) return video
    val audio = source.audioTracks.map { track ->
        factory.createMediaSource(MediaItem.fromUri(track.uri))
    }
    return MergingMediaSource(true, true, *(listOf(video) + audio).toTypedArray())
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun SamplePlayer(source: PlaybackSource, live: Boolean = false,
    title: String? = null,
    onChannelUp: () -> Unit = {}, onChannelDown: () -> Unit = {},
    episodeId: String? = null, episodeQueue: EpisodeQueue? = null,
    onEpisodeSelected: (String) -> Unit = {},
    episode: Boolean = false, status: String? = null, onBack: () -> Unit) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val currentEpisodeSelected by rememberUpdatedState(onEpisodeSelected)
    val currentQueue by rememberUpdatedState(episodeQueue)
    var error by remember(source) { mutableStateOf<String?>(null) }
    var resumePlayback by remember(source) { mutableStateOf(true) }
    var playerIsPlaying by remember(source) { mutableStateOf(false) }
    // Full-screen video must suppress the TV screensaver. The flag follows the
    // player rather than the screen so a paused or failed movie can sleep.
    var keepScreenOn by remember(source) { mutableStateOf(true) }
    var showTitle by remember(source, title) { mutableStateOf(false) }
    val headersByUri = remember(context, source) {
        ConcurrentHashMap<String, Map<String, String>>().apply {
            put(source.uri, source.headers)
            source.subtitles.forEach { put(it.uri, source.headers) }
            source.audioTracks.forEach { put(it.uri, source.headers) }
        }
    }
    val activeHeaders = remember(context, source) { AtomicReference(source.headers) }
    val initialEpisodeId = remember(context, source) { episodeId }
    val mediaSourceFactory = remember(context, source) {
            val http = DefaultHttpDataSource.Factory()
            val streamHttp = ResolvingDataSource.Factory(http, ResolvingDataSource.Resolver { spec ->
                // A playlist can contain links with different portal media headers.
                val headers = headersByUri[spec.uri.toString()] ?: activeHeaders.get()
                val builder = spec.buildUpon().setHttpRequestHeaders(headers + spec.httpRequestHeaders)
                // Media3 otherwise overrides configured Accept-Encoding with identity.
                // Allow gzip for HLS manifests only; keep segment/range requests unchanged.
                if (headers["Accept-Encoding"] == "gzip" &&
                    spec.uri.path?.endsWith(".m3u8", ignoreCase = true) == true)
                    builder.setFlags(spec.flags or DataSpec.FLAG_ALLOW_GZIP)
                builder.build()
            })
            DefaultMediaSourceFactory(DefaultDataSource.Factory(context, streamHttp))
    }
    val player =
        remember(context, source) {
            ExoPlayer.Builder(context).setMediaSourceFactory(mediaSourceFactory).build().apply {
                if (source.audioTracks.isEmpty())
                    setMediaItem(playbackMediaItem(source, initialEpisodeId ?: "playback", title))
                else setMediaSource(playbackMediaSource(source, initialEpisodeId ?: "playback",
                    mediaSourceFactory, title))
                prepare()
            }
        }
    LaunchedEffect(player, episodeQueue) {
        if (player.playbackState == Player.STATE_ENDED)
            episodeQueue?.takeIf { it.currentId == player.currentMediaItem?.mediaId }
                ?.next?.let(currentEpisodeSelected)
    }
    LaunchedEffect(player, title) {
        showTitle = false
        if (!title.isNullOrBlank()) {
            snapshotFlow { playerIsPlaying }.first { it }
            showTitle = true
            delay(5_000)
            showTitle = false
        }
    }
    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playerIsPlaying = isPlaying
                    keepScreenOn = keepScreenOnDuringPlayback(player.playWhenReady, player.playbackState)
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING)
                        Log.d(PORTAL_TAG, "stage=playback.player playing=$isPlaying")
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    keepScreenOn = keepScreenOnDuringPlayback(playWhenReady, player.playbackState)
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    keepScreenOn = keepScreenOnDuringPlayback(player.playWhenReady, playbackState)
                    if (playbackState == Player.STATE_ENDED) {
                        currentQueue?.takeIf { it.currentId == player.currentMediaItem?.mediaId }
                            ?.next?.let(currentEpisodeSelected)
                    }
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                        "stage=playback.player state=${when (playbackState) {
                            Player.STATE_IDLE -> "idle"
                            Player.STATE_BUFFERING -> "buffering"
                            Player.STATE_READY -> "ready"
                            Player.STATE_ENDED -> "ended"
                            else -> "other"
                        }}")
                }
                override fun onPlayerError(playbackError: PlaybackException) {
                    val cause = playbackError.cause
                    val status = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    error = playbackFailureMessage(status)
                    keepScreenOn = false
                    if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) {
                        val responseType = (cause as? HttpDataSource.InvalidResponseCodeException)
                            ?.headerFields?.entries?.firstOrNull { it.key.equals("Content-Type", true) }
                            ?.value?.firstOrNull()
                        val request = (cause as? HttpDataSource.InvalidResponseCodeException)?.dataSpec
                        Log.w(PORTAL_TAG, "stage=playback.player failure=${playbackError.errorCodeName} " +
                            "cause=${cause?.javaClass?.simpleName ?: "none"} " +
                            "http=${status ?: "none"} kind=${safePlaybackKind(source.uri)} " +
                            "catalogueFormat=${safePlaybackFormat(source.uri)} " +
                            "requestFormat=${request?.uri?.toString()?.let(::safePlaybackFormat) ?: "none"} " +
                            "responseType=${safeMediaType(responseType)} " +
                            "range=${if (request == null) "unknown" else if (request.position > 0) "nonzero" else "initial"} " +
                            "externalAudio=${source.audioTracks.size}")
                    }
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val id = mediaItem?.mediaId ?: return
                    activeHeaders.set(headersByUri[mediaItem.localConfiguration?.uri.toString()] ?: source.headers)
                }
            }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LifecycleStartEffect(player) {
        player.playWhenReady = resumePlayback
        onStopOrDispose {
            resumePlayback = player.playWhenReady
            player.playWhenReady = false
        }
    }
    // Keying the effect on the value makes playback changes recompose, which a
    // plain SideEffect reading the state would not do.
    DisposableEffect(hostView, keepScreenOn) {
        hostView.keepScreenOn = keepScreenOn
        onDispose { hostView.keepScreenOn = false }
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(Color.Black)
        .semantics { contentDescription = "Full-screen player" }) {
        if (error != null) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(requireNotNull(error))
                Button(
                    onClick = {
                        error = null
                        player.prepare()
                        player.play()
                    }
                ) {
                    Text("Retry playback")
                }
                Button(onClick = onBack) { Text("Back") }
            }
        } else {
            Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    RemotePlayerView(viewContext, live).apply {
                        id = R.id.sample_player
                        layoutParams =
                            ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        bindPlayer(player)
                        useTransparentSubtitles()
                        channelUp = onChannelUp
                        channelDown = onChannelDown
                        episodeControls = episode
                        this.episodeQueue = currentQueue
                        episodeSelected = { currentEpisodeSelected(it) }
                        useController = true
                        controllerAutoShow = !live
                        if (live) setControllerShowTimeoutMs(3_000)
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        // AndroidView is not attached yet in factory. Focus the player after
                        // attachment; its visibility listener restores focus when controls hide.
                        post {
                            if (isAttachedToWindow && !isControllerFullyVisible) requestFocus()
                        }
                    }
                },
                update = {
                    it.bindPlayer(player)
                    it.channelUp = onChannelUp
                    it.channelDown = onChannelDown
                    it.episodeControls = episode
                    it.episodeQueue = currentQueue
                    it.episodeSelected = { id -> currentEpisodeSelected(id) }
                    it.updateEpisodeButtons()
                },
                onRelease = { it.clearPlayer() },
            )
            if (showTitle && !title.isNullOrBlank()) Text(title,
                modifier = Modifier.align(Alignment.TopStart).padding(36.dp),
                color = Color.White,
                style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 5f)))
            if (status != null) Text(status, modifier = Modifier.align(Alignment.TopCenter)
                .background(Color.Black.copy(alpha = 0.8f)).padding(12.dp))
            }
        }
    }
}

/** TV remote shortcuts on the focused player surface. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class RemotePlayerView(context: Context, private val live: Boolean) : PlayerView(context) {
    var channelUp: () -> Unit = {}
    var channelDown: () -> Unit = {}
    var episodeControls: Boolean = false
    var episodeQueue: EpisodeQueue? = null
    var episodeSelected: (String) -> Unit = {}
    var restartedEpisode = false
    private var lastEpisodeId: String? = null
    private val episodeButtonListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            post { updateEpisodeButtons() }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId != lastEpisodeId) {
                restartedEpisode = false
                lastEpisodeId = mediaItem?.mediaId
            }
        }
    }

    fun bindPlayer(playback: Player) {
        if (player === playback) return
        if (isAttachedToWindow) player?.removeListener(episodeButtonListener)
        restartedEpisode = false
        lastEpisodeId = playback.currentMediaItem?.mediaId
        player = playback
        if (isAttachedToWindow) playback.addListener(episodeButtonListener)
    }

    fun clearPlayer() {
        if (isAttachedToWindow) player?.removeListener(episodeButtonListener)
        player = null
    }

    fun updateEpisodeButtons() {
        if (!episodeControls || !isControllerFullyVisible) return
        findViewById<View>(androidx.media3.ui.R.id.exo_prev)?.apply {
            isEnabled = true
            isFocusable = true
        }
        findViewById<View>(androidx.media3.ui.R.id.exo_next)?.apply {
            isEnabled = episodeQueue?.next != null
            isFocusable = isEnabled
            alpha = if (isEnabled) 1f else 0.3f
        }
    }
    private val focusLogger = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
            "stage=playback.remote focus=${focusTarget(old)}->${focusTarget(new)}")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        player?.addListener(episodeButtonListener)
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) viewTreeObserver.addOnGlobalFocusChangeListener(focusLogger)
        setShowSubtitleButton(true)
        if (live) {
            setShowRewindButton(false)
            setShowFastForwardButton(false)
            setShowPreviousButton(false)
            setShowNextButton(false)
            listOf(androidx.media3.ui.R.id.exo_time, androidx.media3.ui.R.id.exo_progress,
                androidx.media3.ui.R.id.exo_progress_placeholder,
                androidx.media3.ui.R.id.exo_center_controls,
                androidx.media3.ui.R.id.exo_minimal_controls,
                androidx.media3.ui.R.id.exo_controls_background).forEach { id ->
                findViewById<View>(id)?.visibility = View.GONE
            }
            findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)
                ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        } else {
            setShowPreviousButton(episodeControls)
            setShowNextButton(episodeControls)
            findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
                isFocusable = true
                setKeyTimeIncrement(10_000L)
            }
            if (episodeControls) {
                findViewById<View>(androidx.media3.ui.R.id.exo_prev)?.setOnClickListener {
                    val playback = player
                    if (!restartedEpisode) {
                        playback?.seekTo(0)
                        restartedEpisode = true
                    } else {
                        episodeQueue?.previous?.let(episodeSelected)
                    }
                }
                findViewById<View>(androidx.media3.ui.R.id.exo_next)?.setOnClickListener {
                    episodeQueue?.next?.let(episodeSelected)
                }
            }
            post { updateEpisodeButtons() }
        }
        if (isControllerFullyVisible) {
            findViewById<View>(if (live) androidx.media3.ui.R.id.exo_settings
                else androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
        } else {
            requestFocus()
        }
    }

    override fun onDetachedFromWindow() {
        player?.removeListener(episodeButtonListener)
        if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) viewTreeObserver.removeOnGlobalFocusChangeListener(focusLogger)
        super.onDetachedFromWindow()
    }

    init {
        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            val visible = visibility == View.VISIBLE
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                "stage=playback.remote controls=${if (visible) "visible" else "hidden"} " +
                    "focus=${focusTarget(findFocus())}")
            if (isAttachedToWindow) {
                if (visible) {
                    post { updateEpisodeButtons() }
                    // Focus Play/Pause before the newly visible controller is drawn.
                    findViewById<View>(if (live) androidx.media3.ui.R.id.exo_settings
                        else androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
                } else {
                    // A hidden controller cannot handle D-pad input. Return it to the
                    // player surface so the next arrow can reveal the controls again.
                    requestFocus()
                }
                if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                    "stage=playback.remote focus_restored=${focusTarget(findFocus())}")
            }
        })
    }

    private fun focusTarget(focused: View?): String = when (focused) {
        this -> "player"
        null -> "none"
        findViewById<View>(androidx.media3.ui.R.id.exo_play_pause) -> "play_pause"
        findViewById<View>(androidx.media3.ui.R.id.exo_progress) -> "progress"
        findViewById<View>(androidx.media3.ui.R.id.exo_prev) -> "previous"
        findViewById<View>(androidx.media3.ui.R.id.exo_next) -> "next"
        findViewById<View>(androidx.media3.ui.R.id.exo_settings) -> "settings"
        else -> "other"
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val playback = player ?: return super.dispatchKeyEvent(event)
        val key = event.keyCode
        val seek = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
        val reveal = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
        val toggle = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
        if (!seek && !reveal && !toggle) return super.dispatchKeyEvent(event)
        if (live) {
            val settings = findViewById<View>(androidx.media3.ui.R.id.exo_settings)
            if (isControllerFullyVisible && findFocus() !== this) {
                // Settings and its popup retain ordinary Media3 navigation. Never
                // pass seek keys from the settings icon to the player surface.
                if (seek && findFocus() === settings) return true
                return super.dispatchKeyEvent(event)
            }
            if (!isControllerFullyVisible && reveal) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    if (key == KeyEvent.KEYCODE_DPAD_UP) channelUp() else channelDown()
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN) {
                showController()
                settings?.requestFocus()
            }
            return true
        }
        // Visible controls own their D-pad and OK events. In particular, let
        // DefaultTimeBar seek and let each focused Media3 button handle OK.
        if (isControllerFullyVisible && findFocus() !== this) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING && event.action == KeyEvent.ACTION_DOWN) Log.d(PORTAL_TAG,
                "stage=playback.remote key=controller focus=${focusTarget(findFocus())}")
            return super.dispatchKeyEvent(event)
        }
        if (isControllerFullyVisible && !toggle) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (BuildConfig.DEBUG && DIAGNOSTIC_LOGGING) Log.d(PORTAL_TAG,
                "stage=playback.remote key=${when {
                    seek -> if (key == KeyEvent.KEYCODE_DPAD_LEFT) "left" else "right"
                    reveal -> if (key == KeyEvent.KEYCODE_DPAD_UP) "up" else "down"
                    else -> "select"
                }} controls=${isControllerFullyVisible} focus=${focusTarget(findFocus())} " +
                    "seekable=${playback.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)}")
            when {
                seek -> if (playback.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
                    val offset = if (key == KeyEvent.KEYCODE_DPAD_RIGHT) 10_000L else -10_000L
                    val position = (playback.currentPosition + offset).coerceAtLeast(0L)
                    playback.seekTo(if (playback.duration > 0) position.coerceAtMost(playback.duration) else position)
                }
                toggle -> if (playback.playWhenReady) playback.pause() else playback.play()
            }
            showController()
        }
        return true
    }
}
