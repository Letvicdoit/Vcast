package com.vcast.tv.vcast

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Receiver side of the Vcast sender protocol, version 1 (docs/protocol.md), as implemented by
 * the OBS plugin in src/receiver/app-ingest.cpp. Plain JVM code. All integers are big-endian.
 */
object VcastProtocol {
    const val DISCOVERY_PORT = 48689
    const val STREAM_PORT = 48690
    const val VERSION = 1

    const val HEADER_SIZE = 13
    const val MAX_PAYLOAD = 16 * 1024 * 1024
    const val IDLE_TIMEOUT_MS = 10_000

    const val TYPE_HELLO = 0x01
    const val TYPE_VIDEO_CONFIG = 0x10
    const val TYPE_VIDEO_FRAME = 0x11
    const val TYPE_VIDEO_KEYFRAME = 0x12
    const val TYPE_AUDIO_CONFIG = 0x20
    const val TYPE_AUDIO_FRAME = 0x21
    const val TYPE_PING = 0x30
    const val TYPE_BYE = 0x31

    const val VIDEO_CODEC_H264 = 1
    const val VIDEO_CODEC_H265 = 2
    const val AUDIO_CODEC_AAC = 1

    val HANDSHAKE: ByteArray = "VCAST/1\n".toByteArray(StandardCharsets.US_ASCII)

    fun isDiscoveryQuery(data: ByteArray, length: Int): Boolean =
        length >= 6 && String(data, 0, 6, StandardCharsets.US_ASCII) == "VCAST?"

    fun discoveryReply(name: String, port: Int): ByteArray =
        ("VCAST!\n{\"name\":" + jsonQuote(name) + ",\"port\":" + port + ",\"version\":" + VERSION + "}")
            .toByteArray(StandardCharsets.UTF_8)

    fun handshakeOk(name: String): ByteArray =
        ("VCAST/1 OK " + name.replace('\n', ' ').replace('\r', ' ') + "\n").toByteArray(StandardCharsets.UTF_8)

    val HANDSHAKE_ERR: ByteArray = "VCAST/1 ERR unsupported protocol\n".toByteArray(StandardCharsets.US_ASCII)

    class Frame(val type: Int, val ptsUs: Long, val payload: ByteArray)

    data class VideoConfig(val codec: Int, val parameterSets: ByteArray)
    data class AudioConfig(val codec: Int, val sampleRate: Int, val channels: Int, val asc: ByteArray)

    fun parseVideoConfig(payload: ByteArray): VideoConfig? {
        if (payload.isEmpty()) return null
        return VideoConfig(payload[0].toInt() and 0xff, payload.copyOfRange(1, payload.size))
    }

    fun parseAudioConfig(payload: ByteArray): AudioConfig? {
        if (payload.size < 6) return null
        return AudioConfig(payload[0].toInt() and 0xff, getInt(payload, 1), payload[5].toInt() and 0xff, payload.copyOfRange(6, payload.size))
    }

    /** `device` field of a HELLO payload, like json_string_field() in app-ingest.cpp. */
    fun helloDevice(payload: ByteArray): String? {
        val json = String(payload, StandardCharsets.UTF_8)
        val m = Regex("\"device\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json) ?: return null
        return m.groupValues[1].replace(Regex("\\\\(.)"), "$1").take(64).takeIf { it.isNotBlank() }
    }

    fun getInt(src: ByteArray, offset: Int): Int =
        ((src[offset].toInt() and 0xff) shl 24) or ((src[offset + 1].toInt() and 0xff) shl 16) or
            ((src[offset + 2].toInt() and 0xff) shl 8) or (src[offset + 3].toInt() and 0xff)

    fun getLong(src: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (src[offset + i].toLong() and 0xff)
        return v
    }

    fun jsonQuote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    /** Reads frames; throws on malformed input, returns null on a clean EOF at a boundary. */
    class FrameReader(private val input: InputStream) {
        private val header = ByteArray(HEADER_SIZE)

        fun read(): Frame? {
            if (!readFully(input, header, HEADER_SIZE, allowEof = true)) return null
            val type = header[0].toInt() and 0xff
            val length = getInt(header, 1)
            if (length < 0 || length > MAX_PAYLOAD) throw IOException("bad frame length $length")
            val pts = getLong(header, 5)
            val payload = ByteArray(length)
            readFully(input, payload, length, allowEof = false)
            return Frame(type, pts, payload)
        }
    }

    fun readFully(input: InputStream, b: ByteArray, len: Int, allowEof: Boolean = false): Boolean {
        var n = 0
        while (n < len) {
            val r = input.read(b, n, len - n)
            if (r < 0) {
                if (allowEof && n == 0) return false
                throw EOFException("truncated")
            }
            n += r
        }
        return true
    }
}
