package com.vcast.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraGeometryTest {
    @Test
    fun quantizeSnapsToQuadrants() {
        assertEquals(0, CameraGeometry.quantizeOrientation(10, 0))
        assertEquals(0, CameraGeometry.quantizeOrientation(350, 0))
        assertEquals(90, CameraGeometry.quantizeOrientation(80, 0))
        assertEquals(180, CameraGeometry.quantizeOrientation(185, 90))
        assertEquals(270, CameraGeometry.quantizeOrientation(271, 0))
        assertEquals(0, CameraGeometry.quantizeOrientation(359, 270))
    }

    @Test
    fun quantizeKeepsCurrentWhenUnknownOrNearBoundary() {
        assertEquals(90, CameraGeometry.quantizeOrientation(-1, 90))
        // 50 degrees is just past the 45 degree boundary: stay in portrait (hysteresis)
        assertEquals(0, CameraGeometry.quantizeOrientation(50, 0))
        assertEquals(90, CameraGeometry.quantizeOrientation(40, 90))
        // well inside the next quadrant: switch
        assertEquals(90, CameraGeometry.quantizeOrientation(61, 0))
        assertEquals(0, CameraGeometry.quantizeOrientation(29, 90))
    }

    @Test
    fun uprightSizeFollowsSensorAndDevice() {
        // typical phone: 1920x1080 sensor output mounted at 90 degrees
        assertEquals(1080 to 1920, CameraGeometry.uprightSize(1920, 1080, 90, 0)) // portrait
        assertEquals(1920 to 1080, CameraGeometry.uprightSize(1920, 1080, 90, 90)) // landscape
        assertEquals(1080 to 1920, CameraGeometry.uprightSize(1920, 1080, 90, 180))
        assertEquals(1920 to 1080, CameraGeometry.uprightSize(1920, 1080, 270, 270))
        // tablet / landscape-natural device with a sensor at 0
        assertEquals(1280 to 720, CameraGeometry.uprightSize(1280, 720, 0, 0))
        assertEquals(720 to 1280, CameraGeometry.uprightSize(1280, 720, 0, 90))
    }

    @Test
    fun cameraSizePrefersExact16by9() {
        val sizes = listOf(4032 to 3024, 3840 to 2160, 1920 to 1080, 1440 to 1080, 1280 to 720, 640 to 480)
        assertEquals(1920 to 1080, CameraGeometry.chooseCameraSize(sizes, 1920))
        assertEquals(1280 to 720, CameraGeometry.chooseCameraSize(sizes, 1280))
    }

    @Test
    fun cameraSizeFallsBack() {
        // no exact match: largest 16:9 below the limit
        assertEquals(1280 to 720, CameraGeometry.chooseCameraSize(listOf(3840 to 2160, 1280 to 720, 960 to 540), 1920))
        // only larger 16:9: the smallest of them
        assertEquals(2560 to 1440, CameraGeometry.chooseCameraSize(listOf(3840 to 2160, 2560 to 1440, 640 to 480), 1280))
        // no 16:9 at all: closest aspect within the limit, largest first
        assertEquals(1280 to 768, CameraGeometry.chooseCameraSize(listOf(1280 to 960, 1280 to 768, 800 to 480, 4000 to 3000), 1280))
        // nothing within the limit and no 16:9: the smallest size
        assertEquals(2000 to 1500, CameraGeometry.chooseCameraSize(listOf(4000 to 3000, 2000 to 1500), 1280))
        assertNull(CameraGeometry.chooseCameraSize(emptyList(), 1920))
    }

    @Test
    fun fpsRangePrefersSteady30() {
        val ranges = listOf(15 to 15, 15 to 30, 24 to 30, 30 to 30, 7 to 60)
        assertEquals(30 to 30, CameraGeometry.chooseFpsRange(ranges))
        assertEquals(15 to 30, CameraGeometry.chooseFpsRange(listOf(15 to 30, 10 to 20)))
        assertEquals(15 to 24, CameraGeometry.chooseFpsRange(listOf(15 to 24, 10 to 15)))
        assertEquals(30 to 60, CameraGeometry.chooseFpsRange(listOf(30 to 60, 60 to 120)))
        assertNull(CameraGeometry.chooseFpsRange(emptyList()))
    }

    private fun assertTex(expected: FloatArray, actual: FloatArray) = assertArrayEquals(expected, actual, 1e-5f)

    // corner order: bottom-left, bottom-right, top-left, top-right
    @Test
    fun texCoordsIdentityInNaturalOrientation() {
        assertTex(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), CameraGeometry.texCoords(0, false, 1080, 1920, 1080, 1920))
    }

    @Test
    fun texCoordsRotateForLandscape() {
        // Device turned clockwise (left side up): the top of the picture is the frame's left edge.
        val t = CameraGeometry.texCoords(90, false, 1920, 1080, 1920, 1080)
        // top-left of the output samples the frame's bottom-left, top-right the frame's top-left
        assertTex(floatArrayOf(1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f), t)
        // top-centre of the output samples the frame's left-centre
        val topCentreU = (t[4] + t[6]) / 2
        val topCentreV = (t[5] + t[7]) / 2
        assertEquals(0f, topCentreU, 1e-5f)
        assertEquals(0.5f, topCentreV, 1e-5f)
        assertTex(floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 0f, 0f), CameraGeometry.texCoords(180, false, 1080, 1920, 1080, 1920))
        assertTex(floatArrayOf(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f), CameraGeometry.texCoords(270, false, 1920, 1080, 1920, 1080))
    }

    @Test
    fun texCoordsUnmirrorFlipsHorizontally() {
        assertTex(floatArrayOf(1f, 0f, 0f, 0f, 1f, 1f, 0f, 1f), CameraGeometry.texCoords(0, true, 1080, 1920, 1080, 1920))
        // landscape + unmirror: flip in the output, then rotate
        assertTex(floatArrayOf(1f, 1f, 1f, 0f, 0f, 1f, 0f, 0f), CameraGeometry.texCoords(90, true, 1920, 1080, 1920, 1080))
    }

    @Test
    fun texCoordsCentreCropToFill() {
        // 16:9 picture into a 4:3 view: keep the full height, crop the sides
        val t = CameraGeometry.texCoords(0, false, 1920, 1080, 1440, 1080)
        val visible = 0.75f // (4/3) / (16/9)
        assertTex(floatArrayOf(0.5f - visible / 2, 0f, 0.5f + visible / 2, 0f, 0.5f - visible / 2, 1f, 0.5f + visible / 2, 1f), t)
        // 16:9 picture into a 1:1 view: crop the sides to 9/16
        val sq = CameraGeometry.texCoords(0, false, 1920, 1080, 500, 500)
        assertEquals(0.5f - 9f / 32f, sq[0], 1e-5f)
        assertEquals(0f, sq[1], 1e-5f)
        // portrait picture into a landscape view: crop top and bottom
        val pl = CameraGeometry.texCoords(0, false, 1080, 1920, 1920, 1080)
        assertEquals(0f, pl[0], 1e-5f)
        assertEquals(0.5f - (1080f / 1920f) * (1080f / 1920f) / 2, pl[1], 1e-5f)
    }

    @Test
    fun fitRectLetterboxes() {
        assertArrayEquals(intArrayOf(0, 0, 1080, 1920), CameraGeometry.fitRect(720, 1280, 1080, 1920))
        // portrait picture in a wide preview: pillarbox
        assertArrayEquals(intArrayOf(415, 0, 169, 300), CameraGeometry.fitRect(1080, 1920, 1000, 300))
        // landscape picture in a tall preview: letterbox
        assertArrayEquals(intArrayOf(0, 359, 1080, 608), CameraGeometry.fitRect(1920, 1080, 1080, 1326))
    }
}

class CameraSettingsMathTest {
    private val sensorW = 1920
    private val sensorH = 1080

    @Test
    fun orientationAutoFollowsThePhone() {
        val auto = CameraSettings.ORIENTATION_AUTO
        assertEquals(1080 to 1920, CameraGeometry.pictureSize(sensorW, sensorH, 90, auto, 0))
        assertEquals(1920 to 1080, CameraGeometry.pictureSize(sensorW, sensorH, 90, auto, 90))
        assertEquals(1920 to 1080, CameraGeometry.pictureSize(sensorW, sensorH, 90, auto, 270))
        assertEquals(90, CameraGeometry.effectiveRotation(auto, 90, true))
    }

    @Test
    fun orientationPortraitIsAlwaysPortrait() {
        val p = CameraSettings.ORIENTATION_PORTRAIT
        for (rot in intArrayOf(0, 90, 180, 270)) {
            assertEquals(1080 to 1920, CameraGeometry.pictureSize(sensorW, sensorH, 90, p, rot))
            assertEquals(1080 to 1920, CameraGeometry.pictureSize(sensorW, sensorH, 270, p, rot))
            // landscape-natural device (sensor at 0)
            assertEquals(1080 to 1920, CameraGeometry.pictureSize(sensorW, sensorH, 0, p, rot))
            assertEquals(0, CameraGeometry.effectiveRotation(p, rot, true))
            assertEquals(90, CameraGeometry.effectiveRotation(p, rot, false))
        }
    }

    @Test
    fun orientationLandscapeIsAlwaysLandscape() {
        val l = CameraSettings.ORIENTATION_LANDSCAPE
        for (rot in intArrayOf(0, 90, 180, 270)) {
            assertEquals(1920 to 1080, CameraGeometry.pictureSize(sensorW, sensorH, 90, l, rot))
            assertEquals(1920 to 1080, CameraGeometry.pictureSize(sensorW, sensorH, 0, l, rot))
            assertEquals(270, CameraGeometry.effectiveRotation(l, rot, true))
            assertEquals(0, CameraGeometry.effectiveRotation(l, rot, false))
        }
    }

    @Test
    fun zoomSliderIsLogarithmicAndInvertible() {
        assertEquals(1f, CameraGeometry.zoomFromProgress(0, 100, 1f, 8f), 1e-4f)
        assertEquals(8f, CameraGeometry.zoomFromProgress(100, 100, 1f, 8f), 1e-4f)
        assertEquals(2f, CameraGeometry.zoomFromProgress(33, 99, 1f, 8f), 1e-3f) // 8^(1/3)
        for (p in 0..100 step 7) {
            assertEquals(p, CameraGeometry.progressFromZoom(CameraGeometry.zoomFromProgress(p, 100, 0.6f, 10f), 100, 0.6f, 10f))
        }
        assertEquals(1f, CameraGeometry.zoomFromProgress(50, 100, 1f, 1f), 0f)
    }

    @Test
    fun cropRegionIsCentred() {
        assertArrayEquals(intArrayOf(0, 0, 4000, 3000), CameraGeometry.cropRegion(4000, 3000, 1f))
        assertArrayEquals(intArrayOf(1000, 750, 3000, 2250), CameraGeometry.cropRegion(4000, 3000, 2f))
        assertArrayEquals(intArrayOf(0, 0, 4000, 3000), CameraGeometry.cropRegion(4000, 3000, 0.5f)) // never below 1x
    }

    @Test
    fun exposureMapping() {
        assertEquals(-12, CameraGeometry.exposureFromProgress(0, -12, 12))
        assertEquals(0, CameraGeometry.exposureFromProgress(12, -12, 12))
        assertEquals(12, CameraGeometry.exposureFromProgress(99, -12, 12))
        assertEquals(12, CameraGeometry.progressFromExposure(0, -12, 12))
        assertEquals(24, CameraGeometry.progressFromExposure(30, -12, 12))
        assertEquals("+0.7 EV", CameraGeometry.evLabel(2, 1f / 3))
        assertEquals("-2.0 EV", CameraGeometry.evLabel(-6, 1f / 3))
        assertEquals("0 EV", CameraGeometry.evLabel(0, 1f / 6))
    }

    @Test
    fun kelvinGains() {
        // reference light: neutral gains
        val ref = CameraGeometry.kelvinToGains(6500)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f, 1f), ref, 0.02f)
        // warm (indoor) light: more blue gain than red; cool light the other way round
        val warm = CameraGeometry.kelvinToGains(2700)
        assertTrue(warm[3] > 1.5f && warm[0] == 1f || warm[3] > warm[0])
        val cool = CameraGeometry.kelvinToGains(8000)
        assertTrue(cool[0] > cool[3])
        // never below 1, greens equal
        for (k in intArrayOf(2500, 4000, 5600, 8000)) {
            val g = CameraGeometry.kelvinToGains(k, floatArrayOf(2f, 1f, 1f, 1.6f), 5500)
            assertTrue(g.all { it >= 1f })
            assertEquals(g[1], g[2], 1e-6f)
        }
        // at the base's own temperature the base is kept
        assertArrayEquals(floatArrayOf(2f, 1f, 1f, 1.6f), CameraGeometry.kelvinToGains(5500, floatArrayOf(2f, 1f, 1f, 1.6f), 5500), 1e-4f)
    }

    @Test
    fun kelvinSlider() {
        assertEquals(2500, CameraGeometry.kelvinFromProgress(0, 55))
        assertEquals(8000, CameraGeometry.kelvinFromProgress(55, 55))
        assertEquals(5600, CameraGeometry.kelvinFromProgress(31, 55))
        assertEquals(31, CameraGeometry.progressFromKelvin(5600, 55))
    }

    @Test
    fun isoAndShutter() {
        assertEquals(100.0, CameraGeometry.logFromProgress(0, 100, 100.0, 3200.0), 1e-6)
        assertEquals(3200.0, CameraGeometry.logFromProgress(100, 100, 100.0, 3200.0), 1e-6)
        assertEquals(400.0, CameraGeometry.logFromProgress(40, 100, 100.0, 3200.0), 1.0)
        assertEquals(40, CameraGeometry.progressFromLog(400.0, 100, 100.0, 3200.0))
        // shutter limited by the frame rate
        assertEquals(33_333_333L, CameraGeometry.maxExposureNs(30, 500_000_000L))
        assertEquals(16_666_666L, CameraGeometry.maxExposureNs(60, 500_000_000L))
        assertEquals(10_000_000L, CameraGeometry.maxExposureNs(30, 10_000_000L))
        assertEquals("1/60 s", CameraGeometry.shutterLabel(16_666_667L))
        assertEquals("1/1000 s", CameraGeometry.shutterLabel(1_000_000L))
        assertEquals("0.5 s", CameraGeometry.shutterLabel(500_000_000L))
    }

    @Test
    fun tapMapsToTheSensor() {
        // back camera, sensor 90, phone upright: picture top-centre is the sensor's left-centre... rotated
        val (x, y) = CameraGeometry.pictureToSensor(0.5, 0.0, 0, false, false, 90)
        assertEquals(0.0, x, 1e-9)
        assertEquals(0.5, y, 1e-9)
        // centre stays centre in every case
        for (rot in intArrayOf(0, 90, 180, 270)) {
            val c = CameraGeometry.pictureToSensor(0.5, 0.5, rot, true, true, 270)
            assertEquals(0.5, c.first, 1e-9)
            assertEquals(0.5, c.second, 1e-9)
        }
        // sensor 0, no rotation: identity
        val id = CameraGeometry.pictureToSensor(0.2, 0.7, 0, false, false, 0)
        assertEquals(0.2, id.first, 1e-9)
        assertEquals(0.7, id.second, 1e-9)
    }

    @Test
    fun meteringRectInsideArray() {
        val r = CameraGeometry.meteringRect(0.5, 0.5, 4000, 3000, 1f, 1920, 1080)
        assertEquals(2000, (r[0] + r[2]) / 2)
        assertEquals(1500, (r[1] + r[3]) / 2)
        val corner = CameraGeometry.meteringRect(0.0, 0.0, 4000, 3000, 1f, 1920, 1080)
        assertEquals(0, corner[0])
        // 16:9 stream from a 4:3 array: the visible top edge is below the array's top
        assertTrue(corner[1] >= 0)
        val zoomed = CameraGeometry.meteringRect(0.0, 0.0, 4000, 3000, 2f, 1920, 1080)
        // centred on the zoomed picture's corner (1000, 750 + 16:9 crop), a fifth of the short side wide
        assertEquals(887, zoomed[0]) // 1000 - 112.5
        assertEquals(1112, zoomed[2])
    }
}
