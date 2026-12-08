package com.vcast.sender.media

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoSizeTest {
    @Test
    fun cameraPicturesScaleToQuality() {
        // the upright camera sizes the encoder receives
        assertEquals(1080 to 1920, VideoEncoder.computeSize(1080, 1920, 1920))
        assertEquals(720 to 1280, VideoEncoder.computeSize(1080, 1920, 1280))
        assertEquals(1280 to 720, VideoEncoder.computeSize(1920, 1080, 1280, 16))
        assertEquals(720 to 1280, VideoEncoder.computeSize(720, 1280, 1920))
    }
}
