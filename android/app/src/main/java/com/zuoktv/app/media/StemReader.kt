package com.zuoktv.app.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

/** Streams a stem file as interleaved 16-bit stereo PCM, with seeking. Not thread-safe. */
class StemReader(file: File) {
    private val extractor = MediaExtractor().apply { setDataSource(file.path); selectTrack(0) }
    private val format = extractor.getTrackFormat(0)
    private val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
    private val info = MediaCodec.BufferInfo()
    private var pending = ShortArray(0)
    private var pendingAt = 0
    private var inputDone = false
    var ended = false; private set
    private var skipFrames = 0L
    private var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    /** Frames per second (48 kHz for the server's Opus stems). */
    val rate: Int = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val durationUs: Long = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

    /** Jump to [frame]: decode from the sync sample before it and drop what comes earlier. */
    fun seek(frame: Long) {
        val us = frame * 1_000_000L / rate
        extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec.flush()
        val landed = extractor.sampleTime.coerceAtLeast(0)
        skipFrames = (frame - landed * rate / 1_000_000L).coerceAtLeast(0)
        pending = ShortArray(0); pendingAt = 0
        inputDone = false; ended = false
    }

    /** Fill [out] with up to out.size/2 stereo frames; returns frames written (0 at the end). */
    fun read(out: ShortArray): Int {
        var written = 0
        val want = out.size / 2
        while (written < want) {
            if (pendingAt < pending.size) {
                val n = minOf((pending.size - pendingAt) / 2, want - written)
                System.arraycopy(pending, pendingAt, out, written * 2, n * 2)
                pendingAt += n * 2; written += n
                continue
            }
            if (ended) break
            decodeMore()
        }
        return written
    }

    private fun decodeMore() {
        while (true) {
            if (!inputDone) {
                val inIndex = codec.dequeueInputBuffer(5_000)
                if (inIndex >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(inIndex)!!, 0)
                    if (size < 0) { codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0); extractor.advance() }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, 5_000)
            if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT); continue }
            if (outIndex < 0) continue
            val buffer = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder())
            buffer.position(info.offset); buffer.limit(info.offset + info.size)
            val sb = buffer.asShortBuffer()
            val frames = sb.remaining() / channels
            val data = ShortArray(frames * 2)
            for (f in 0 until frames) {
                val l = sb.get(); val r = if (channels > 1) sb.get() else l
                repeat(channels - 2) { sb.get() }
                data[2 * f] = l; data[2 * f + 1] = r
            }
            codec.releaseOutputBuffer(outIndex, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
            val drop = minOf(skipFrames, frames.toLong()).toInt()
            skipFrames -= drop
            pending = data; pendingAt = drop * 2
            if (pending.size > pendingAt || ended) return
        }
    }

    fun close() { try { codec.stop() } catch (_: Exception) {}; codec.release(); extractor.release() }
}
