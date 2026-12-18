package com.zuoktv.app.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.zuoktv.app.core.RoomState
import com.zuoktv.app.net.KtvClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * Plays what the server says is on stage: the two stems through [StemPlayer], the music video muted and kept in
 * step, the ambient videos on an empty stage, and reports progress and the end of each song (as static/tv.js does).
 */
@OptIn(UnstableApi::class)
class Stage(context: Context, private val client: KtvClient, private val scope: CoroutineScope) {
    val video: ExoPlayer = ExoPlayer.Builder(context).build().apply { volume = 0f; repeatMode = Player.REPEAT_MODE_OFF }
    val status = MutableStateFlow("")
    /** Classic theme: a song sung to the end shows a score. */
    val scored = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val videoShown = MutableStateFlow(false)
    val ambientShown = MutableStateFlow(false)
    private val prefs = context.getSharedPreferences("zuoktv", Context.MODE_PRIVATE)
    /** The TV's own output volume in percent (▲/▼ on the remote), kept between sessions. */
    val volume = MutableStateFlow(prefs.getInt("volume", 100))

    private var player: StemPlayer? = null
    private var playerKey: String? = null
    private var currentKey: String? = null
    private var finishedKey: String? = null
    private var lastSeek = -1
    private var lastReport = 0L
    private var lastVideoSeek = 0L
    private var state: RoomState? = null
    private var loadJob: Job? = null
    private var videoKey: String? = null
    private var ambientIds = emptyList<String>()
    private var ambientOn = false
    private var ambientId: String? = null

    init {
        video.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && ambientOn) nextAmbient()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Log.w("Stage", "Video failed", error)
                if (ambientOn) { ambientIds = ambientIds - (ambientId ?: ""); nextAmbient() } else videoKey = "failed"
            }
        })
        scope.launch { while (isActive) { tick(); delay(50) } }
    }

    private fun skew(s: RoomState) = s.serverTime - s.receivedAt
    fun serverNow(s: RoomState) = System.currentTimeMillis() / 1000.0 + skew(s)
    /** When the song on stage starts. The server pauses [BREATHER] s between songs; this TV shows who's up next
     *  for [UP_NEXT] s and then starts. Classic keeps the full pause, which also holds the score. */
    fun startsAt(s: RoomState) = if (s.theme == "classic") s.transitionUntil else s.transitionUntil - (BREATHER - UP_NEXT)
    fun waiting(s: RoomState) = s.current != null && serverNow(s) < startsAt(s)

    fun changeVolume(delta: Int) {
        val v = (volume.value + delta).coerceIn(0, 150)
        volume.value = v
        prefs.edit().putInt("volume", v).apply()
        state?.let(::applyLevels)
    }

    private fun applyLevels(s: RoomState) {
        val p = player ?: return
        val item = s.current ?: return
        p.vocalLevel = s.vocal.toFloat(); p.musicLevel = s.music.toFloat(); p.gain = item.gain.toFloat() * volume.value / 100f
    }

    /** Seconds into the song on stage (the instrumental clock), or the server's last position before it loads. */
    fun position(): Double = player?.takeIf { playerKey == currentKey }?.position() ?: state?.position ?: 0.0

    fun onState(s: RoomState) {
        state = s
        val key = s.current?.key
        if (key != currentKey) {
            currentKey = key
            loadJob?.cancel()
            player?.release(); player = null; playerKey = null
            status.value = ""
            lastSeek = s.seekId
            val item = s.current
            if (item != null) {
                setAmbient(false)
                if (item.video) { videoKey = item.key; video.setMediaItem(MediaItem.fromUri(client.videoUrl(item.id))); video.prepare(); video.seekTo((s.position * 1000).toLong()) }
                else { videoKey = null; video.stop(); video.clearMediaItems() }
                loadJob = scope.launch { load(item.key, item.id, s.position) }
            } else {
                videoKey = null
                video.stop(); video.clearMediaItems()
                setAmbient(true)
            }
        }
        val p = player
        if (p != null && s.current != null) {
            applyLevels(s)
            p.setTempo(s.speed, s.key)
            if (s.seekId != lastSeek) {
                lastSeek = s.seekId
                p.seek(s.position)
                if (finishedKey == currentKey) finishedKey = null
                video.seekTo((s.position * 1000).toLong())
            }
        }
        video.playbackParameters = PlaybackParameters(s.speed.toFloat())
    }

    private suspend fun load(key: String, id: String, position: Double) {
        status.value = "Loading the song from your PC…"
        try {
            val (vocals, music) = client.stems(id)
            if (key != currentKey) return
            val p = withContext(Dispatchers.IO) { StemPlayer(vocals, music) { scope.launch { finish(key) } } }
            if (key != currentKey) { p.release(); return }
            val s = state
            p.seek(s?.takeIf { it.current?.key == key }?.position ?: position)
            lastSeek = s?.seekId ?: lastSeek
            player = p; playerKey = key
            status.value = ""
            s?.let(::onState)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.e("Stage", "Could not load $id", e)
            status.value = "Couldn't load this song from the PC: ${e.message}. Skip it from the remote, or check the PC."
        }
    }

    private fun finish(key: String) {
        val s = state ?: return
        if (key != currentKey || finishedKey == key) return
        finishedKey = key
        player?.pause(); video.pause()
        if (s.theme == "classic") scored.tryEmit(key)
        client.send("ended") { put("key", key) }
    }

    private fun tick() {
        val s = state ?: return
        val p = player?.takeIf { playerKey == currentKey }
        val waiting = waiting(s)
        val item = s.current
        val run = item != null && !waiting && s.playing && finishedKey != currentKey
        if (p != null) { if (run && !p.isPlaying) p.play() else if (!run && p.isPlaying) p.pause() }
        val show = item != null && item.video && s.videoMode != "hide" && !waiting && videoKey == item.key
        videoShown.value = show
        if (item != null && p != null) {
            val pos = p.position()
            if (show && run) {
                // Seeking a video takes a moment, so after one, give it time to settle before checking again.
                val now = System.currentTimeMillis()
                if (abs(video.currentPosition / 1000.0 - pos) > 0.25 && now - lastVideoSeek > 2000 && video.playbackState == Player.STATE_READY) {
                    lastVideoSeek = now
                    video.seekTo((pos * 1000).toLong())
                }
                video.playWhenReady = true
            } else if (!ambientOn) video.playWhenReady = false
            val now = System.currentTimeMillis()
            if (run && now - lastReport > 2000) { lastReport = now; client.send("progress") { put("key", item.key); put("position", pos) } }
            if (s.theme == "classic" && run && item.musicEnd != null && pos >= item.musicEnd) finish(item.key)
        } else if (!ambientOn) video.playWhenReady = false
    }

    private fun setAmbient(on: Boolean) {
        if (on == ambientOn) return
        ambientOn = on
        ambientShown.value = false
        if (!on) return
        scope.launch {
            ambientIds = client.ambient()
            if (ambientOn) nextAmbient()
        }
    }

    private fun nextAmbient() {
        if (!ambientOn || ambientIds.isEmpty()) { ambientShown.value = false; return }
        val choices = if (ambientIds.size > 1) ambientIds.filter { it != ambientId } else ambientIds
        val id = choices.random()
        ambientId = id
        video.setMediaItem(MediaItem.fromUri(client.videoUrl(id)))
        video.prepare()
        video.playWhenReady = true
        ambientShown.value = true
    }

    fun release() { player?.release(); video.release() }

    companion object {
        const val BREATHER = 4.0 // ktvibes/queue.py BREATHER
        const val UP_NEXT = 1.0
    }
}
