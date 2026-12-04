package com.vcast.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureModeTest {
    @Test
    fun fillCoversWideAndFitsUpright() {
        assertEquals(PictureMode.FILL, PictureMode.FILL.effective(1920, 1080)) // OBS
        assertEquals(PictureMode.FILL, PictureMode.FILL.effective(1280, 1024)) // stretched to fill
        assertEquals(PictureMode.FILL, PictureMode.FILL.effective(0, 0)) // size not known yet
        assertEquals(PictureMode.FIT, PictureMode.FILL.effective(1080, 2400)) // upright phone
        assertEquals(PictureMode.ZOOM, PictureMode.ZOOM.effective(1080, 2400))
    }

    @Test
    fun remoteCyclesModes() {
        assertEquals(PictureMode.FIT, PictureMode.FILL.next())
        assertEquals(PictureMode.ZOOM, PictureMode.FIT.next())
        assertEquals(PictureMode.FILL, PictureMode.ZOOM.next())
    }
}
