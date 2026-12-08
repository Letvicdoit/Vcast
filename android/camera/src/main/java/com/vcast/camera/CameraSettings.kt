package com.vcast.camera

/**
 * User camera settings (remembered in [com.vcast.sender.Prefs]). Values are requests: the
 * camera clamps or ignores what the current lens does not support ([CameraCaps]).
 *
 * Applied live (also during a cast): [zoom], [torch], [focus], [exposure], [whiteBalance] /
 * [kelvin], [iso] / [exposureTimeNs], [stabilization], [mirrorFront], [bitrateMbps],
 * [orientation]. Applied when the camera restarts (not during a cast): [fps] and the
 * resolution (kept in Prefs). [grid] only affects the app screen, never the sent video.
 */
data class CameraSettings(
    val fps: Int = 30,
    val zoom: Float = 1f,
    val torch: Boolean = false,
    val focus: String = FOCUS_AUTO,
    /** Exposure compensation in the camera's steps (see [CameraCaps.exposureStep]). */
    val exposure: Int = 0,
    val whiteBalance: String = WB_AUTO,
    val stabilization: Boolean = false,
    val mirrorFront: Boolean = false,
    /** 0 = automatic (by resolution). */
    val bitrateMbps: Int = 0,
    /** Colour temperature for [WB_MANUAL]. */
    val kelvin: Int = 5600,
    /** 0 = auto exposure; else manual ISO with [exposureTimeNs]. */
    val iso: Int = 0,
    val exposureTimeNs: Long = 16_666_667L,
    val orientation: String = ORIENTATION_AUTO,
    val grid: Boolean = false,
) {
    companion object {
        const val FOCUS_AUTO = "auto"
        const val FOCUS_TAP = "tap"
        const val FOCUS_LOCKED = "locked"

        const val WB_AUTO = "auto"
        const val WB_DAYLIGHT = "daylight"
        const val WB_CLOUDY = "cloudy"
        const val WB_INCANDESCENT = "incandescent"
        const val WB_FLUORESCENT = "fluorescent"
        const val WB_MANUAL = "manual"
        val WHITE_BALANCES = listOf(WB_AUTO, WB_DAYLIGHT, WB_CLOUDY, WB_INCANDESCENT, WB_FLUORESCENT, WB_MANUAL)
        const val KELVIN_MIN = 2500
        const val KELVIN_MAX = 8000

        const val ORIENTATION_AUTO = "auto"
        const val ORIENTATION_PORTRAIT = "portrait"
        const val ORIENTATION_LANDSCAPE = "landscape"
        val ORIENTATIONS = listOf(ORIENTATION_AUTO, ORIENTATION_PORTRAIT, ORIENTATION_LANDSCAPE)

        val BITRATES_MBPS = listOf(0, 4, 8, 12)

        /** Encoder bitrate in bit/s: the chosen one, or by resolution when automatic. */
        fun bitrateBps(mbps: Int, maxLongSide: Int): Int =
            if (mbps > 0) mbps * 1_000_000 else if (maxLongSide > 1280) 8_000_000 else 4_000_000
    }
}

/**
 * What the camera of one facing supports (only these controls are shown / used).
 * Built from CameraCharacteristics by [CameraCapture.queryCaps].
 */
data class CameraCaps(
    val front: Boolean,
    val zoomMin: Float = 1f,
    val zoomMax: Float = 1f,
    /** CONTROL_ZOOM_RATIO (Android 11+) rather than SCALER_CROP_REGION. */
    val zoomRatio: Boolean = false,
    val flash: Boolean = false,
    /** Has an adjustable focus with continuous video AF or auto AF. */
    val autoFocus: Boolean = false,
    val continuousVideoFocus: Boolean = false,
    /** Can focus on a tapped point (AF regions). */
    val tapFocus: Boolean = false,
    val exposureMin: Int = 0,
    val exposureMax: Int = 0,
    val exposureStep: Float = 0f,
    /** Supported [CameraSettings] white-balance keys (always includes auto; manual = colour temperature). */
    val whiteBalances: List<String> = listOf(CameraSettings.WB_AUTO),
    val videoStabilization: Boolean = false,
    val opticalStabilization: Boolean = false,
    val fps60: Boolean = false,
    val activeWidth: Int = 0,
    val activeHeight: Int = 0,
    /** MANUAL_SENSOR: manual ISO and exposure time. */
    val manualSensor: Boolean = false,
    val isoMin: Int = 0,
    val isoMax: Int = 0,
    val exposureTimeMinNs: Long = 0L,
    val exposureTimeMaxNs: Long = 0L,
) {
    val manualWhiteBalance: Boolean get() = CameraSettings.WB_MANUAL in whiteBalances
    val zoom: Boolean get() = zoomMax > zoomMin + 0.01f
    val exposure: Boolean get() = exposureMax > exposureMin && exposureStep > 0f
    val stabilization: Boolean get() = videoStabilization || opticalStabilization
    val focusChoice: Boolean get() = autoFocus
}
