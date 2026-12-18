package com.zuoktv.app.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.zuoktv.app.media.StemReader
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * Plays the two stems of a song in lockstep: one decoder thread mixes vocals and instrumental with their own
 * volumes, Sonic changes tempo and key, and one AudioTrack plays the result. The position is the song's own clock.
 */
@OptIn(UnstableApi::class)
class StemPlayer(vocalsFile: File, musicFile: File, private val onEnded: () -> Unit) {
    private val vocals = StemReader(vocalsFile)
    private val music = StemReader(musicFile)
    private val rate = music.rate
    private val bufferBytes = maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT), 8192) * 2
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(bufferBytes).setTransferMode(AudioTrack.MODE_STREAM).build()
    private val sonic = SonicAudioProcessor()
    private val lock = Object()

    @Volatile var vocalLevel = 0.1f
    @Volatile var musicLevel = 1f
    @Volatile var gain = 1f
    @Volatile private var speed = 1f
    @Volatile private var key = 0
    @Volatile private var playing = false
    @Volatile private var released = false
    @Volatile private var pendingSeek: Long = -1
    @Volatile private var paramsChanged = true
    @Volatile var ended = false; private set

    // Clock: source frame at the moment the AudioTrack had played `writtenAtMark` frames.
    private var sourceFrames = 0L // source frames handed to the output
    private var written = 0L // frames written to the AudioTrack since the last flush
    @Volatile private var anchorSource = 0L
    @Volatile private var anchorWritten = 0L
    @Volatile private var anchorSpeed = 1f

    private val thread = Thread(::loop, "stems").apply { priority = Thread.MAX_PRIORITY; start() }

    fun play() { synchronized(lock) { playing = true; if (!ended) track.play(); lock.notifyAll() } }
    fun pause() { synchronized(lock) { playing = false; track.pause() } }
    val isPlaying get() = playing

    fun seek(seconds: Double) { synchronized(lock) { pendingSeek = (seconds * rate).toLong().coerceAtLeast(0); ended = false; lock.notifyAll() } }

    fun setTempo(newSpeed: Double, newKey: Int) {
        val s = newSpeed.toFloat()
        if (s != speed || newKey != key) { speed = s; key = newKey; paramsChanged = true }
    }

    /** Seconds into the song now playing. */
    fun position(): Double {
        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
        val behind = (anchorWritten - head).coerceAtLeast(0)
        return (anchorSource - behind * anchorSpeed.toDouble()).coerceAtLeast(0.0) / rate
    }

    fun release() {
        synchronized(lock) { released = true; lock.notifyAll() }
        thread.join(1000)
        track.release(); vocals.close(); music.close()
    }

    private fun configureSonic() {
        sonic.setSpeed(speed)
        sonic.setPitch(2.0.pow(key / 12.0).toFloat())
        sonic.configure(AudioProcessor.AudioFormat(rate, 2, androidx.media3.common.C.ENCODING_PCM_16BIT))
        sonic.flush()
    }

    private fun loop() {
        val frames = 2048
        val v = ShortArray(frames * 2)
        val m = ShortArray(frames * 2)
        val mixed = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        val out = ByteArray(frames * 16)
        try {
            while (true) {
                synchronized(lock) {
                    while (!released && (!playing || ended) && pendingSeek < 0) lock.wait()
                }
                if (released) return
                val seekTo = pendingSeek
                if (seekTo >= 0) {
                    pendingSeek = -1
                    vocals.seek(seekTo); music.seek(seekTo)
                    synchronized(lock) { track.pause(); track.flush(); if (playing) track.play() }
                    sourceFrames = seekTo; written = 0
                    anchorSource = seekTo; anchorWritten = 0
                    paramsChanged = true
                    continue
                }
                if (!playing) continue
                if (paramsChanged) { paramsChanged = false; configureSonic() }
                val nv = vocals.read(v)
                val nm = music.read(m)
                val n = maxOf(nv, nm)
                if (n == 0) {
                    // Drain Sonic, then let the AudioTrack play out before reporting the end.
                    if (sonic.isActive) { sonic.queueEndOfStream(); writeOutput(out) }
                    val target = written
                    while (!released && playing && (track.playbackHeadPosition.toLong() and 0xffffffffL) < target && pendingSeek < 0) Thread.sleep(20)
                    if (pendingSeek >= 0 || !playing || released) continue
                    ended = true
                    onEnded()
                    continue
                }
                val vl = vocalLevel * gain; val ml = musicLevel * gain
                mixed.clear()
                for (i in 0 until n * 2) {
                    val a = if (i < nv * 2) v[i] * vl else 0f
                    val b = if (i < nm * 2) m[i] * ml else 0f
                    mixed.putShort(limit(a + b))
                }
                mixed.flip()
                sourceFrames += n
                if (sonic.isActive) {
                    sonic.queueInput(mixed)
                    writeOutput(out)
                } else {
                    val bytes = n * 4
                    mixed.get(out, 0, bytes)
                    writeTrack(out, bytes)
                }
                anchorSource = sourceFrames
                anchorWritten = written
                anchorSpeed = if (sonic.isActive) speed else 1f
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            Log.e("StemPlayer", "Playback failed", e)
        }
    }

    private fun writeOutput(out: ByteArray) {
        while (true) {
            val buf = sonic.output
            if (!buf.hasRemaining()) break
            val bytes = minOf(buf.remaining(), out.size)
            buf.get(out, 0, bytes)
            writeTrack(out, bytes)
        }
    }

    private fun writeTrack(out: ByteArray, bytes: Int) {
        var offset = 0
        while (offset < bytes && !released && pendingSeek < 0) {
            // Non-blocking, so a pause (the track stops draining) never holds up a seek or release.
            val r = track.write(out, offset, bytes - offset, AudioTrack.WRITE_NON_BLOCKING)
            if (r < 0) return
            if (r == 0) { Thread.sleep(5); continue }
            offset += r
        }
        written += offset / 4
    }

    /** Above 75% of full scale, rounds peaks off smoothly instead of clipping them (volume above 100% can push there). */
    private fun limit(x: Float): Short {
        val knee = 24576f
        val ax = kotlin.math.abs(x)
        if (ax <= knee) return x.toInt().toShort()
        val y = knee + 8191f * kotlin.math.tanh((ax - knee) / 8191f)
        return (if (x < 0) -y else y).toInt().toShort()
    }
}
