package com.vcast.tv

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import com.vcast.tv.vcast.Nal
import com.vcast.tv.vcast.VcastProtocol
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Decodes the Vcast phone app's stream: H.264/H.265 with MediaCodec straight onto a Surface,
 * AAC with MediaCodec into an AudioTrack. Frames are rendered as soon as they are decoded
 * (live mirroring: lowest latency wins over smoothness). Thread-safe; [feed] is called from
 * the network thread.
 */
class MirrorDecoder(private val onVideoSize: (width: Int, height: Int) -> Unit) {
    private sealed class Item {
        class Frame(val frame: VcastProtocol.Frame) : Item()
        class SetSurface(val surface: Surface?, val done: CountDownLatch) : Item()
        object Reset : Item()
    }

    private val videoQueue = LinkedBlockingQueue<Item>()
    private val audioQueue = LinkedBlockingQueue<Item>()
    @Volatile private var started = false

    @Synchronized
    private fun ensureStarted() {
        if (started) return
        started = true
        Thread(::videoLoop, "vcast-video-dec").apply {
            isDaemon = true
            start()
        }
        Thread(::audioLoop, "vcast-audio-dec").apply {
            isDaemon = true
            start()
        }
    }

    fun feed(frame: VcastProtocol.Frame) {
        ensureStarted()
        when (frame.type) {
            VcastProtocol.TYPE_AUDIO_CONFIG, VcastProtocol.TYPE_AUDIO_FRAME -> {
                audioQueue.add(Item.Frame(frame))
                // Keep audio latency bounded (~25 AAC frames is about half a second).
                while (audioQueue.size > MAX_AUDIO_BACKLOG) {
                    val head = audioQueue.peek() ?: break
                    if (head !is Item.Frame || head.frame.type != VcastProtocol.TYPE_AUDIO_FRAME) break // never lose a config
                    audioQueue.remove(head)
                }
            }
            VcastProtocol.TYPE_VIDEO_CONFIG, VcastProtocol.TYPE_VIDEO_FRAME, VcastProtocol.TYPE_VIDEO_KEYFRAME ->
                videoQueue.add(Item.Frame(frame))
            else -> {}
        }
    }

    private var surfaceOwner: Any? = null

    /**
     * Sets the output surface for [owner] (the mirror activity or the TV input session); blocks
     * until the decoder has let go of the previous one.
     */
    fun setSurface(surface: Surface, owner: Any) {
        synchronized(this) { surfaceOwner = owner }
        postSurface(surface)
    }

    /** Clears the surface if [owner] still holds it (a newer owner keeps its surface). */
    fun clearSurface(owner: Any) {
        synchronized(this) {
            if (surfaceOwner !== owner) return
            surfaceOwner = null
        }
        postSurface(null)
    }

    private fun postSurface(surface: Surface?) {
        ensureStarted()
        val done = CountDownLatch(1)
        videoQueue.add(Item.SetSurface(surface, done))
        done.await(1, TimeUnit.SECONDS)
    }

    /** Playback volume 0..1 (TV input stream volume). */
    @Volatile var volume = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            try {
                track?.setVolume(field)
            } catch (e: Exception) {
                // released concurrently
            }
        }

    /** Drops all state (new or ended phone session). */
    fun reset() {
        ensureStarted()
        videoQueue.clear()
        audioQueue.clear()
        videoQueue.add(Item.Reset)
        audioQueue.add(Item.Reset)
    }

    // ------------------------------------------------------------------ video

    private var surface: Surface? = null
    private var videoConfig: VcastProtocol.VideoConfig? = null
    private var video: MediaCodec? = null
    private var needKeyframe = true
    private var lastWidth = 0
    private var lastHeight = 0

    private fun videoLoop() {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val item = videoQueue.poll(10, TimeUnit.MILLISECONDS)
            try {
                when (item) {
                    null -> {}
                    is Item.SetSurface -> {
                        releaseVideo()
                        surface = item.surface
                        item.done.countDown()
                    }
                    is Item.Reset -> {
                        releaseVideo()
                        videoConfig = null
                        lastWidth = 0
                        lastHeight = 0
                    }
                    is Item.Frame -> handleVideo(item.frame)
                }
                drainVideo(info)
            } catch (e: Exception) {
                Log.w(TAG, "video decoder error", e)
                releaseVideo()
            }
        }
    }

    private fun handleVideo(f: VcastProtocol.Frame) {
        if (f.type == VcastProtocol.TYPE_VIDEO_CONFIG) {
            val cfg = VcastProtocol.parseVideoConfig(f.payload) ?: return
            val old = videoConfig
            if (old == null || old.codec != cfg.codec || !old.parameterSets.contentEquals(cfg.parameterSets)) {
                releaseVideo() // rotation / resolution change: start over with the new parameters
                videoConfig = cfg
            }
            return
        }
        val key = f.type == VcastProtocol.TYPE_VIDEO_KEYFRAME
        // Too far behind (slow decoder or a burst after a Wi-Fi stall): skip to the next keyframe.
        if (videoQueue.size > MAX_VIDEO_BACKLOG && !key) {
            needKeyframe = true
            return
        }
        val s = surface ?: return
        val cfg = videoConfig ?: return
        if (video == null) {
            if (!key) return
            video = createVideoCodec(cfg, s)
            needKeyframe = false
        }
        if (needKeyframe) {
            if (!key) return
            needKeyframe = false
        }
        val codec = video ?: return
        val idx = codec.dequeueInputBuffer(50_000)
        if (idx < 0) {
            needKeyframe = true
            return
        }
        val buf = codec.getInputBuffer(idx) ?: return
        buf.clear()
        if (f.payload.size > buf.capacity()) {
            codec.queueInputBuffer(idx, 0, 0, f.ptsUs, 0)
            needKeyframe = true
            return
        }
        buf.put(f.payload)
        codec.queueInputBuffer(idx, 0, f.payload.size, f.ptsUs.coerceAtLeast(0), 0)
    }

    private fun createVideoCodec(cfg: VcastProtocol.VideoConfig, s: Surface): MediaCodec {
        val nals = Nal.split(cfg.parameterSets)
        val mime = if (cfg.codec == VcastProtocol.VIDEO_CODEC_H265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        var size: Nal.Size? = null
        val format: MediaFormat
        if (cfg.codec == VcastProtocol.VIDEO_CODEC_H265) {
            format = MediaFormat.createVideoFormat(mime, DEFAULT_W, DEFAULT_H)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(cfg.parameterSets))
        } else {
            val sps = nals.firstOrNull { Nal.h264Type(it) == 7 }
            val pps = nals.firstOrNull { Nal.h264Type(it) == 8 }
            size = sps?.let { Nal.h264SpsSize(it) }
            format = MediaFormat.createVideoFormat(mime, size?.width ?: DEFAULT_W, size?.height ?: DEFAULT_H)
            if (sps != null && pps != null) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
            } else {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(cfg.parameterSets))
            }
        }
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)
        format.setInteger(MediaFormat.KEY_PRIORITY, 0)
        if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        size?.let { reportSize(it.width, it.height) }
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, s, null, 0)
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= 30) {
                // Some decoders reject KEY_LOW_LATENCY; retry without it.
                format.removeKey(MediaFormat.KEY_LOW_LATENCY)
                codec.configure(format, s, null, 0)
            } else {
                throw e
            }
        }
        codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)
        codec.start()
        Log.i(TAG, "video decoder ${codec.name} started ${size ?: "?"}")
        return codec
    }

    private fun drainVideo(info: MediaCodec.BufferInfo) {
        val codec = video ?: return
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx >= 0 -> codec.releaseOutputBuffer(idx, true)
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    var w = f.getInteger(MediaFormat.KEY_WIDTH)
                    var h = f.getInteger(MediaFormat.KEY_HEIGHT)
                    if (f.containsKey("crop-right") && f.containsKey("crop-left")) w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1
                    if (f.containsKey("crop-bottom") && f.containsKey("crop-top")) h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1
                    reportSize(w, h)
                }
                else -> return
            }
        }
    }

    private fun reportSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == lastWidth && h == lastHeight)) return
        lastWidth = w
        lastHeight = h
        onVideoSize(w, h)
    }

    private fun releaseVideo() {
        val c = video ?: return
        video = null
        needKeyframe = true
        try {
            c.stop()
        } catch (e: Exception) {
            // ignore
        }
        c.release()
    }

    // ------------------------------------------------------------------ audio

    private var audio: MediaCodec? = null
    @Volatile private var track: AudioTrack? = null

    private fun audioLoop() {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val item = audioQueue.poll(10, TimeUnit.MILLISECONDS)
            try {
                when (item) {
                    is Item.Reset -> releaseAudio()
                    is Item.Frame -> handleAudio(item.frame)
                    else -> {}
                }
                drainAudio(info)
            } catch (e: Exception) {
                Log.w(TAG, "audio decoder error", e)
                releaseAudio()
            }
        }
    }

    private fun handleAudio(f: VcastProtocol.Frame) {
        if (f.type == VcastProtocol.TYPE_AUDIO_CONFIG) {
            val cfg = VcastProtocol.parseAudioConfig(f.payload) ?: return
            if (cfg.codec != VcastProtocol.AUDIO_CODEC_AAC || cfg.sampleRate <= 0 || cfg.channels !in 1..8) return
            releaseAudio()
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, cfg.sampleRate, cfg.channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(cfg.asc))
            format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, 0)
            codec.start()
            audio = codec
            return
        }
        val codec = audio ?: return
        val idx = codec.dequeueInputBuffer(20_000)
        if (idx < 0) return
        val buf = codec.getInputBuffer(idx) ?: return
        buf.clear()
        if (f.payload.size > buf.capacity()) {
            codec.queueInputBuffer(idx, 0, 0, 0, 0)
            return
        }
        buf.put(f.payload)
        codec.queueInputBuffer(idx, 0, f.payload.size, f.ptsUs.coerceAtLeast(0), 0)
    }

    private fun drainAudio(info: MediaCodec.BufferInfo) {
        val codec = audio ?: return
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx >= 0 -> {
                    val out = codec.getOutputBuffer(idx)
                    val t = track
                    if (out != null && t != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        t.write(out, info.size, AudioTrack.WRITE_BLOCKING)
                    }
                    codec.releaseOutputBuffer(idx, false)
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    createTrack(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                }
                else -> return
            }
        }
    }

    private fun createTrack(rate: Int, channels: Int) {
        track?.release()
        val mask = when (channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            6 -> AudioFormat.CHANNEL_OUT_5POINT1
            else -> AudioFormat.CHANNEL_OUT_STEREO
        }
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val bytes = maxOf(min, rate * channels * 2 / 10) // ~100 ms
        val t = AudioTrack(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
            AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            bytes, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        t.setVolume(volume)
        t.play()
        track = t
    }

    private fun releaseAudio() {
        audio?.let {
            try {
                it.stop()
            } catch (e: Exception) {
                // ignore
            }
            it.release()
        }
        audio = null
        track?.let {
            try {
                it.pause()
                it.flush()
            } catch (e: Exception) {
                // ignore
            }
            it.release()
        }
        track = null
    }

    companion object {
        private const val TAG = "VcastMirror"
        private const val DEFAULT_W = 1920
        private const val DEFAULT_H = 1080
        private const val MAX_VIDEO_BACKLOG = 30
        private const val MAX_AUDIO_BACKLOG = 25
    }
}
