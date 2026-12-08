package com.vcast.sender.media

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import com.vcast.sender.protocol.Protocol
import kotlin.math.abs
import kotlin.math.max

/**
 * Records PCM from an [AudioRecord] made by [recordFactory] and encodes it to AAC-LC 48 kHz
 * stereo 128 kbps. Sources: [playbackCapture] (the audio other apps play, Android 10+; apps
 * can opt out, in which case their audio is simply not included) or [microphone].
 * Mono recordings are upmixed to stereo.
 */
class AudioEncoder(
    private val recordFactory: () -> AudioRecord,
    private val sink: Sink,
) {
    interface Sink {
        fun onAudioFrame(type: Int, frame: ByteArray)
        fun onAudioError(message: String)
    }

    @Volatile private var running = false

    /** Sends silence instead of the recording (live mute). Thread-safe. */
    @Volatile var muted = false
    private var thread: Thread? = null

    /** The caller must hold RECORD_AUDIO. */
    fun start() {
        running = true
        thread = Thread(::loop, "vcast-audio").apply { start() }
    }

    fun stop() {
        running = false
        thread?.let {
            if (it !== Thread.currentThread()) {
                try {
                    it.join(2000)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        thread = null
    }

    private fun loop() {
        var record: AudioRecord? = null
        var codec: MediaCodec? = null
        try {
            val r = recordFactory()
            record = r
            if (r.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("AudioRecord not initialized")
            if (r.sampleRate != SAMPLE_RATE || r.audioFormat != AudioFormat.ENCODING_PCM_16BIT || r.channelCount !in 1..2) {
                throw IllegalStateException("unsupported AudioRecord format")
            }
            val mono = r.channelCount == 1
            val monoBuf = if (mono) ByteArray(CHUNK_BYTES / 2) else null
            val stereoBuf = if (mono) ByteArray(CHUNK_BYTES) else null

            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_BYTES * 2)
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
            r.startRecording()

            val info = MediaCodec.BufferInfo()
            var baseUs = -1L
            var samples = 0L
            var lastPts = Long.MIN_VALUE
            while (running) {
                val inIndex = c.dequeueInputBuffer(20_000)
                if (inIndex >= 0) {
                    val inBuf = c.getInputBuffer(inIndex)!!
                    inBuf.clear()
                    val want = minOf(CHUNK_BYTES, inBuf.remaining()) and 3.inv() // whole stereo frames
                    val n = if (monoBuf != null && stereoBuf != null) {
                        var m = r.read(monoBuf, 0, want / 2, AudioRecord.READ_BLOCKING)
                        if (m > 0) m = m and 1.inv() // whole 16-bit samples
                        if (m > 0) {
                            upmixMonoToStereo(monoBuf, m, stereoBuf)
                            inBuf.put(stereoBuf, 0, m * 2)
                        }
                        if (m < 0) m else m * 2
                    } else {
                        r.read(inBuf, want, AudioRecord.READ_BLOCKING)
                    }
                    if (n < 0) throw IllegalStateException("AudioRecord.read failed: $n")
                    if (muted) for (i in 0 until n) inBuf.put(i, 0)
                    val nowUs = System.nanoTime() / 1000
                    val chunkUs = (n / BYTES_PER_FRAME) * 1_000_000L / SAMPLE_RATE
                    // Timestamps follow the sample count, re-anchored to the monotonic clock
                    // when they drift (e.g. after the capture stalled).
                    var pts = if (baseUs < 0) -1 else baseUs + samples * 1_000_000L / SAMPLE_RATE
                    if (pts < 0 || abs(pts - (nowUs - chunkUs)) > 200_000) {
                        baseUs = nowUs - chunkUs
                        samples = 0
                        pts = baseUs
                    }
                    if (pts <= lastPts) pts = lastPts + 1
                    lastPts = pts
                    samples += n / BYTES_PER_FRAME
                    c.queueInputBuffer(inIndex, 0, max(n, 0), pts, 0)
                }
                drain(c, info)
            }
        } catch (e: Exception) {
            Log.e(TAG, "audio capture failed", e)
            if (running) sink.onAudioError("Audio capture stopped: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try {
                record?.stop()
            } catch (_: Exception) {
            }
            record?.release()
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            codec?.release()
        }
    }

    private fun drain(c: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val index = c.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // csd-0 normally also arrives as a CODEC_CONFIG buffer; this covers encoders
                // that only put it in the format.
                c.outputFormat.getByteBuffer("csd-0")?.let { b ->
                    if (!configSent) {
                        val asc = ByteArray(b.remaining())
                        b.duplicate().get(asc)
                        sendConfig(asc)
                    }
                }
                continue
            }
            if (index < 0) return
            try {
                if (info.size <= 0) continue
                val buf = c.getOutputBuffer(index) ?: continue
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    val asc = ByteArray(info.size)
                    buf.get(asc)
                    sendConfig(asc)
                } else {
                    if (!configSent) lastAsc?.let { sendConfig(it) }
                    if (!configSent) continue
                    val frame = Protocol.newFrame(Protocol.TYPE_AUDIO_FRAME, info.size, info.presentationTimeUs)
                    buf.get(frame, Protocol.HEADER_SIZE, info.size)
                    sink.onAudioFrame(Protocol.TYPE_AUDIO_FRAME, frame)
                }
            } finally {
                c.releaseOutputBuffer(index, false)
            }
        }
    }

    @Volatile private var configSent = false
    @Volatile private var lastAsc: ByteArray? = null

    /** The stream starts again on a new connection: AUDIO_CONFIG is sent again first. Thread-safe. */
    fun restartStream() {
        configSent = false
    }

    private fun sendConfig(asc: ByteArray) {
        lastAsc = asc
        val payload = Protocol.audioConfigPayload(Protocol.AUDIO_CODEC_AAC, SAMPLE_RATE, CHANNELS, asc)
        sink.onAudioFrame(
            Protocol.TYPE_AUDIO_CONFIG,
            Protocol.encodeFrame(Protocol.TYPE_AUDIO_CONFIG, payload, System.nanoTime() / 1000),
        )
        configSent = true
    }

    companion object {
        private const val TAG = "VcastAudio"
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val BITRATE = 128_000
        private const val BYTES_PER_FRAME = 4 // 16-bit stereo
        private const val CHUNK_BYTES = 1024 * BYTES_PER_FRAME // one AAC frame worth of samples

        /**
         * Factory for the audio other apps play (Android 10+). Call it (start the encoder)
         * only while holding RECORD_AUDIO.
         */
        @TargetApi(Build.VERSION_CODES.Q)
        fun playbackCapture(projection: MediaProjection): () -> AudioRecord = {
            playbackCaptureRecord(projection)
        }

        /**
         * Factory for the microphone: the camcorder source (tuned for video recording), falling
         * back to the plain microphone, in stereo or else mono (upmixed by the encoder).
         * Call it (start the encoder) only while holding RECORD_AUDIO.
         */
        fun microphone(): () -> AudioRecord = { microphoneRecord() }

        @TargetApi(Build.VERSION_CODES.Q)
        @SuppressLint("MissingPermission") // checked by the caller before start()
        private fun playbackCaptureRecord(projection: MediaProjection): AudioRecord {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            return AudioRecord.Builder()
                .setAudioFormat(pcmFormat(AudioFormat.CHANNEL_IN_STEREO))
                .setBufferSizeInBytes(bufferSize(AudioFormat.CHANNEL_IN_STEREO))
                .setAudioPlaybackCaptureConfig(config)
                .build()
        }

        @SuppressLint("MissingPermission") // checked by the caller before start()
        private fun microphoneRecord(): AudioRecord {
            var lastError: Exception? = null
            for (source in intArrayOf(MediaRecorder.AudioSource.CAMCORDER, MediaRecorder.AudioSource.MIC)) {
                for (mask in intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) {
                    try {
                        val r = AudioRecord.Builder()
                            .setAudioSource(source)
                            .setAudioFormat(pcmFormat(mask))
                            .setBufferSizeInBytes(bufferSize(mask))
                            .build()
                        if (r.state == AudioRecord.STATE_INITIALIZED) return r
                        r.release()
                    } catch (e: Exception) {
                        lastError = e
                    }
                    Log.w(TAG, "microphone source $source mask $mask unavailable")
                }
            }
            throw IllegalStateException("no usable microphone", lastError)
        }

        private fun pcmFormat(channelMask: Int): AudioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(channelMask)
            .build()

        private fun bufferSize(channelMask: Int): Int {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            return max(minBuf, 4 * CHUNK_BYTES)
        }

        /**
         * Duplicates each 16-bit sample of [src] (first [bytes] bytes, mono) into left and
         * right of [dst] (needs 2 * [bytes] bytes). Odd trailing bytes are ignored.
         */
        fun upmixMonoToStereo(src: ByteArray, bytes: Int, dst: ByteArray) {
            var i = 0
            var o = 0
            while (i + 1 < bytes) {
                val lo = src[i]
                val hi = src[i + 1]
                dst[o] = lo
                dst[o + 1] = hi
                dst[o + 2] = lo
                dst[o + 3] = hi
                i += 2
                o += 4
            }
        }
    }
}
