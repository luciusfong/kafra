package com.zlhng.kafra

import kotlinx.coroutines.*
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.serialization.Serializable

internal const val LISTEN = "discover.listening"
private const val BIND_PLAYER = "com.zlhng.kafra.bindPlayer"

@Serializable
internal data class Listening(
    val queue: List<Story> = emptyList(),
    val positions: Map<String, Long> = emptyMap(),
    val speed: Float = 1f
) {
    fun playNow(episode: Story) =
        copy(queue = listOf(episode) + queue.drop(1).filterNot { it.url == episode.url })

    fun append(episode: Story) = copy(queue = (queue + episode).distinctBy { it.url })

    fun record(url: String, position: Long): Listening {
        val updated = positions - url
        val keep = if (position > 0L) updated + (url to position) else updated
        return copy(positions = keep.entries.toList().takeLast(250).associate { it.toPair() })
    }

    fun finished(url: String): Listening =
        record(url, 0).copy(queue = queue.filterNot { it.url == url })
}

internal data class PlaybackStatus(
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val elapsed: Long = 0,
    val duration: Long = 0,
    val failed: Boolean = false
)

/** The service owns the player and all queue changes, including advancement while the UI is gone. */
class KafraPlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private val vault by lazy { Vault.get(applicationContext) }
    private val initialization = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private var changingItem = false
    internal var status by mutableStateOf(PlaybackStatus())
        private set

    internal inner class LocalBinder : Binder() {
        val service get() = this@KafraPlaybackService
    }

    override fun onBind(intent: Intent?): IBinder? =
        super.onBind(intent) ?: if (intent?.action == BIND_PLAYER) LocalBinder() else null

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    private val callbacks = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying && !changingItem) savePosition()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED) return
            val ended = player.currentMediaItem?.mediaId ?: return
            main.post {
                if (player.currentMediaItem?.mediaId == ended && player.playbackState == Player.STATE_ENDED) {
                    update { it.finished(ended) }
                    loadCurrent(play = true)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true
            )
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setHandleAudioBecomingNoisy(true)
            .build()
        session = MediaSession.Builder(this, player).build()
        addSession(session)
        player.addListener(callbacks)
        initialization.launch {
            try {
                withContext(Dispatchers.IO) { vault }
                if (player.currentMediaItem == null) loadCurrent(play = false)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = PlaybackStatus(failed = true) }
        }
        main.post(object : Runnable {
            private var ticks = 0
            override fun run() {
                if (player.isPlaying) {
                    publish()
                    if (++ticks % 10 == 0) savePosition()
                }
                main.postDelayed(this, 1000L)
            }
        })
    }

    private fun publish() {
        status = PlaybackStatus(
            player.playWhenReady && player.playerError == null,
            player.playbackState == Player.STATE_BUFFERING,
            player.currentPosition.coerceAtLeast(0L),
            player.duration.coerceAtLeast(0L),
            player.playerError != null
        )
    }

    private fun update(change: (Listening) -> Listening) = vault.update(LISTEN, Listening(), change)

    private fun savePosition() {
        val id = player.currentMediaItem?.mediaId ?: return
        val position = player.currentPosition
        if (player.playbackState != Player.STATE_ENDED && position >= 0L) {
            update { if (it.queue.firstOrNull()?.url == id) it.record(id, position) else it }
        }
    }

    private fun loadCurrent(play: Boolean) {
        changingItem = true
        try {
            player.pause()
            val state = vault.read(LISTEN, Listening())
            val episode = state.queue.firstOrNull()
            if (episode == null || secureFeedUrl(episode.url) == null) {
                player.stop()
                player.clearMediaItems()
                return
            }
            val info = MediaMetadata.Builder().setTitle(episode.title).setArtist(episode.publisher)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).build()
            val item = MediaItem.Builder().setMediaId(episode.url).setUri(episode.url).setMediaMetadata(info).build()
            player.setMediaItem(item, state.positions[episode.url] ?: 0L)
            player.setPlaybackSpeed(state.speed.coerceIn(0.5f, 3f))
            if (play) {
                player.prepare()
                player.play()
            }
        } finally {
            changingItem = false
            publish()
        }
    }

    internal fun play(episode: Story) {
        if (episode.url == player.currentMediaItem?.mediaId) return togglePlayback()
        savePosition()
        update { it.playNow(episode) }
        loadCurrent(play = true)
    }

    internal fun togglePlayback() {
        val item = vault.read(LISTEN, Listening()).queue.firstOrNull() ?: return
        if (player.currentMediaItem?.mediaId != item.url) return loadCurrent(play = true)
        if (status.playing) player.pause() else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
    }

    internal fun enqueue(episode: Story) {
        update { it.append(episode) }
        if (player.currentMediaItem == null) loadCurrent(play = false)
    }

    internal fun remove(episode: Story) {
        val removingCurrent = episode.url == player.currentMediaItem?.mediaId
        val continuePlaying = status.playing
        if (removingCurrent) savePosition()
        update { state -> state.copy(queue = state.queue.filterNot { it.url == episode.url }) }
        if (removingCurrent) loadCurrent(play = continuePlaying)
    }

    internal fun seek(position: Long) {
        player.seekTo(position.coerceIn(0L, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
        savePosition()
    }

    internal fun speed(rate: Float) {
        update { it.copy(speed = rate) }
        player.setPlaybackSpeed(rate)
    }

    override fun onDestroy() {
        initialization.cancel()
        main.removeCallbacksAndMessages(null)
        savePosition()
        player.removeListener(callbacks)
        session.release()
        player.release()
        super.onDestroy()
    }
}

@Composable
internal fun rememberPlayback(): KafraPlaybackService? {
    val context = LocalContext.current.applicationContext
    var service by remember { mutableStateOf<KafraPlaybackService?>(null) }
    DisposableEffect(context) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = (binder as? KafraPlaybackService.LocalBinder)?.service
            }
            override fun onServiceDisconnected(name: ComponentName) { service = null }
        }
        val intent = Intent(context, KafraPlaybackService::class.java).setAction(BIND_PLAYER)
        val bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        onDispose {
            if (bound) context.unbindService(connection)
            service = null
        }
    }
    return service
}
