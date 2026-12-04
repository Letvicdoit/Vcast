package com.vcast.tv.vcast

/** Annex-B / H.264 helpers for configuring MediaCodec (plain JVM code). */
object Nal {
    /** Splits an Annex-B buffer into NAL units, each returned with a 4-byte start code. */
    fun split(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Pair<Int, Int>>() // (start code position, payload position)
        var i = 0
        while (i + 3 <= data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    starts.add(i to i + 3)
                    i += 3
                    continue
                }
                if (i + 4 <= data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    starts.add(i to i + 4)
                    i += 4
                    continue
                }
            }
            i++
        }
        val out = ArrayList<ByteArray>()
        for ((k, s) in starts.withIndex()) {
            var end = if (k + 1 < starts.size) starts[k + 1].first else data.size
            while (end > s.second && data[end - 1].toInt() == 0 && k + 1 < starts.size) end-- // trailing zeros
            if (end <= s.second) continue
            val nal = ByteArray(4 + end - s.second)
            nal[3] = 1
            System.arraycopy(data, s.second, nal, 4, end - s.second)
            out.add(nal)
        }
        return out
    }

    /** H.264 nal_unit_type of a NAL with a 4-byte start code. */
    fun h264Type(nal: ByteArray): Int = if (nal.size > 4) nal[4].toInt() and 0x1f else -1

    data class Size(val width: Int, val height: Int)

    /** Display size from an H.264 SPS (with or without start code), or null when unparseable. */
    fun h264SpsSize(spsNal: ByteArray): Size? {
        var off = 0
        if (spsNal.size > 4 && spsNal[0].toInt() == 0 && spsNal[1].toInt() == 0) {
            off = if (spsNal[2].toInt() == 1) 3 else 4
        }
        if (spsNal.size <= off + 4 || (spsNal[off].toInt() and 0x1f) != 7) return null
        val rbsp = unescape(spsNal, off + 1)
        return try {
            val r = BitReader(rbsp)
            val profile = r.u(8)
            r.u(8) // constraint flags
            r.u(8) // level
            r.ue() // seq_parameter_set_id
            var chromaFormat = 1
            var separateColourPlane = 0
            if (profile in intArrayOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
                chromaFormat = r.ue()
                if (chromaFormat == 3) separateColourPlane = r.u(1)
                r.ue() // bit_depth_luma
                r.ue() // bit_depth_chroma
                r.u(1) // qpprime_y_zero_transform_bypass
                if (r.u(1) == 1) { // seq_scaling_matrix_present
                    val count = if (chromaFormat != 3) 8 else 12
                    for (i in 0 until count) {
                        if (r.u(1) == 1) skipScalingList(r, if (i < 6) 16 else 64)
                    }
                }
            }
            r.ue() // log2_max_frame_num_minus4
            when (r.ue()) { // pic_order_cnt_type
                0 -> r.ue()
                1 -> {
                    r.u(1)
                    r.se()
                    r.se()
                    val n = r.ue()
                    for (i in 0 until n) r.se()
                }
            }
            r.ue() // max_num_ref_frames
            r.u(1) // gaps_in_frame_num_allowed
            val widthMbs = r.ue() + 1
            val heightMapUnits = r.ue() + 1
            val frameMbsOnly = r.u(1)
            if (frameMbsOnly == 0) r.u(1)
            r.u(1) // direct_8x8_inference
            var width = widthMbs * 16
            var height = (2 - frameMbsOnly) * heightMapUnits * 16
            if (r.u(1) == 1) { // frame_cropping
                val left = r.ue()
                val right = r.ue()
                val top = r.ue()
                val bottom = r.ue()
                val arrayType = if (separateColourPlane == 1) 0 else chromaFormat
                val cropX = if (arrayType == 0) 1 else if (arrayType == 3) 1 else 2
                val cropY = (if (arrayType == 0) 1 else if (arrayType == 1) 2 else 1) * (2 - frameMbsOnly)
                width -= (left + right) * cropX
                height -= (top + bottom) * cropY
            }
            if (width in 16..8192 && height in 16..8192) Size(width, height) else null
        } catch (e: IndexOutOfBoundsException) {
            null
        }
    }

    private fun skipScalingList(r: BitReader, size: Int) {
        var last = 8
        var next = 8
        for (j in 0 until size) {
            if (next != 0) next = (last + r.se() + 256) % 256
            last = if (next == 0) last else next
        }
    }

    /** Removes emulation-prevention bytes (00 00 03 -> 00 00). */
    private fun unescape(src: ByteArray, from: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(src.size)
        var zeros = 0
        for (i in from until src.size) {
            val b = src[i].toInt() and 0xff
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private class BitReader(private val data: ByteArray) {
        private var pos = 0
        fun u(n: Int): Int {
            var v = 0
            repeat(n) {
                val bit = (data[pos ushr 3].toInt() ushr (7 - (pos and 7))) and 1
                v = (v shl 1) or bit
                pos++
            }
            return v
        }

        fun ue(): Int {
            var zeros = 0
            while (u(1) == 0) {
                zeros++
                if (zeros > 31) throw IndexOutOfBoundsException()
            }
            return ((1L shl zeros) - 1 + u(zeros)).toInt()
        }

        fun se(): Int {
            val k = ue()
            return if (k and 1 == 1) (k + 1) / 2 else -(k / 2)
        }
    }
}
