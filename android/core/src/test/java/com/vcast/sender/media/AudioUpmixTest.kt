package com.vcast.sender.media

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class AudioUpmixTest {
    @Test
    fun duplicatesEachSampleIntoBothChannels() {
        val mono = byteArrayOf(1, 2, 3, 4, 9)
        val stereo = ByteArray(10)
        AudioEncoder.upmixMonoToStereo(mono, 5, stereo) // odd trailing byte ignored
        assertArrayEquals(byteArrayOf(1, 2, 1, 2, 3, 4, 3, 4, 0, 0), stereo)
    }
}
