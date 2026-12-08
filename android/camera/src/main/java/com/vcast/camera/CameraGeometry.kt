package com.vcast.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure size / orientation math for [CameraCapture] (no Android types, unit tested).
 *
 * Coordinate conventions: frames from a camera connected straight to a SurfaceTexture come
 * with a transform matrix ([android.graphics.SurfaceTexture.getTransformMatrix]) that already
 * turns them upright for the device's *natural* orientation (sensor orientation compensated;
 * the front camera mirrored). What is left is the physical rotation of the device away from
 * its natural orientation, and undoing the front camera's mirror.
 */
object CameraGeometry {
    /** Camera output aspect we look for. */
    private const val ASPECT = 16.0 / 9.0
    private const val ASPECT_TOLERANCE = 0.01

    /**
     * Quantizes an [android.view.OrientationEventListener] reading (0..359 degrees clockwise
     * from the natural orientation, or negative when unknown, e.g. lying flat) to 0, 90, 180
     * or 270. Keeps [current] while the reading is unknown or within [hysteresis] degrees of
     * the boundary between two quadrants, so it does not flicker around 45 degrees.
     */
    fun quantizeOrientation(degrees: Int, current: Int, hysteresis: Int = 15): Int {
        if (degrees < 0) return current
        val d = ((degrees % 360) + 360) % 360
        val nearest = ((d + 45) / 90 % 4) * 90
        if (nearest == current) return current
        // distance from the nearest quadrant's centre; switch only well inside it
        var diff = abs(d - nearest)
        if (diff > 180) diff = 360 - diff
        return if (diff <= 45 - hysteresis) nearest else current
    }

    /**
     * Size of the upright picture: the camera buffer ([cameraWidth] x [cameraHeight], in sensor
     * orientation) turned by [sensorOrientation] (to the natural orientation) and by
     * [deviceRotation] (to how the device is held now).
     */
    fun uprightSize(cameraWidth: Int, cameraHeight: Int, sensorOrientation: Int, deviceRotation: Int): Pair<Int, Int> {
        val quarterTurns = (normalize(sensorOrientation) + normalize(deviceRotation)) / 90
        return if (quarterTurns % 2 == 1) cameraHeight to cameraWidth else cameraWidth to cameraHeight
    }

    /**
     * Picks the camera output size from [sizes] (width x height, sensor orientation): 16:9 with
     * the long side equal to [maxLongSide] if offered, else the largest 16:9 below it, else the
     * smallest 16:9 above it (scaled down by the encoder), else the size with the aspect closest
     * to 16:9 not above [maxLongSide] (largest first), else the smallest size. Null if empty.
     */
    fun chooseCameraSize(sizes: List<Pair<Int, Int>>, maxLongSide: Int): Pair<Int, Int>? {
        if (sizes.isEmpty()) return null
        fun long(s: Pair<Int, Int>) = max(s.first, s.second)
        fun short(s: Pair<Int, Int>) = min(s.first, s.second)
        fun aspect(s: Pair<Int, Int>) = long(s).toDouble() / max(1, short(s))
        val wide = sizes.filter { abs(aspect(it) - ASPECT) < ASPECT_TOLERANCE }
        wide.firstOrNull { long(it) == maxLongSide }?.let { return it }
        wide.filter { long(it) < maxLongSide }.maxByOrNull { long(it) }?.let { return it }
        wide.filter { long(it) > maxLongSide }.minByOrNull { long(it) }?.let { return it }
        val fitting = sizes.filter { long(it) <= maxLongSide && short(it) >= 240 }
        if (fitting.isNotEmpty()) {
            return fitting.minWith(
                compareBy<Pair<Int, Int>> { Math.round(abs(aspect(it) - ASPECT) * 100) }.thenByDescending { long(it) },
            )
        }
        return sizes.minByOrNull { long(it).toLong() * short(it) }
    }

    /**
     * Picks an auto-exposure frame-rate range ([lower], [upper]) from [ranges]: the one whose
     * upper bound is closest to [fps] (not above it if possible), then with the highest lower
     * bound (steadier frame rate). Null if empty.
     */
    fun chooseFpsRange(ranges: List<Pair<Int, Int>>, fps: Int = 30): Pair<Int, Int>? {
        if (ranges.isEmpty()) return null
        val notAbove = ranges.filter { it.second <= fps }
        val pool = notAbove.ifEmpty { ranges }
        val bestUpper = pool.minOf { abs(it.second - fps) }
        return pool.filter { abs(it.second - fps) == bestUpper }.maxByOrNull { it.first }
    }

    /**
     * Texture coordinates (u, v pairs, before the SurfaceTexture transform) for the four
     * corners of a full-viewport quad, in the vertex order bottom-left, bottom-right, top-left,
     * top-right (GL convention: v grows upwards).
     *
     * The upright picture is the natural-orientation frame rotated clockwise by
     * [deviceRotation] degrees; [unmirror] flips it horizontally (front camera, so viewers see
     * true text); the picture ([pictureWidth] x [pictureHeight], upright) is centre-cropped
     * to fill a viewport of [viewWidth] x [viewHeight].
     */
    fun texCoords(
        deviceRotation: Int,
        unmirror: Boolean,
        pictureWidth: Int,
        pictureHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
    ): FloatArray {
        // centre crop: visible fraction of the picture along x and y
        val pa = pictureWidth.toDouble() / max(1, pictureHeight)
        val va = viewWidth.toDouble() / max(1, viewHeight)
        val sx = if (va < pa) va / pa else 1.0
        val sy = if (va > pa) pa / va else 1.0
        val rot = normalize(deviceRotation)
        val out = FloatArray(8)
        val corners = arrayOf(-0.5 to -0.5, 0.5 to -0.5, -0.5 to 0.5, 0.5 to 0.5)
        for ((i, c) in corners.withIndex()) {
            var x = c.first * sx
            val y = c.second * sy
            if (unmirror) x = -x
            // picture = frame rotated clockwise by rot, so frame = picture rotated counter-clockwise
            val (fx, fy) = when (rot) {
                90 -> -y to x
                180 -> -x to -y
                270 -> y to -x
                else -> x to y
            }
            out[i * 2] = (fx + 0.5).toFloat()
            out[i * 2 + 1] = (fy + 0.5).toFloat()
        }
        return out
    }

    /**
     * The largest rectangle of aspect [pictureWidth]:[pictureHeight] centred in a
     * [viewWidth] x [viewHeight] surface: (x, y, width, height), for letterboxed previews.
     */
    fun fitRect(pictureWidth: Int, pictureHeight: Int, viewWidth: Int, viewHeight: Int): IntArray {
        if (pictureWidth <= 0 || pictureHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return intArrayOf(0, 0, max(0, viewWidth), max(0, viewHeight))
        }
        val scale = min(viewWidth.toDouble() / pictureWidth, viewHeight.toDouble() / pictureHeight)
        val w = min(viewWidth, Math.round(pictureWidth * scale).toInt())
        val h = min(viewHeight, Math.round(pictureHeight * scale).toInt())
        return intArrayOf((viewWidth - w) / 2, (viewHeight - h) / 2, w, h)
    }

    // --- camera settings math ---

    /** Zoom for a slider position [progress] of 0..[steps], logarithmic between [min] and [max]. */
    fun zoomFromProgress(progress: Int, steps: Int, min: Float, max: Float): Float {
        if (max <= min || steps <= 0) return min
        val p = progress.coerceIn(0, steps).toDouble() / steps
        return (min * Math.pow((max / min).toDouble(), p)).toFloat().coerceIn(min, max)
    }

    /** Inverse of [zoomFromProgress]. */
    fun progressFromZoom(zoom: Float, steps: Int, min: Float, max: Float): Int {
        if (max <= min || steps <= 0 || min <= 0f) return 0
        val z = zoom.coerceIn(min, max)
        return Math.round(Math.log((z / min).toDouble()) / Math.log((max / min).toDouble()) * steps).toInt()
            .coerceIn(0, steps)
    }

    /**
     * SCALER_CROP_REGION for digital [zoom] (>= 1) of an active array of [activeWidth] x
     * [activeHeight]: (left, top, right, bottom), centred.
     */
    fun cropRegion(activeWidth: Int, activeHeight: Int, zoom: Float): IntArray {
        val z = max(1f, zoom)
        val w = Math.round(activeWidth / z).coerceIn(1, activeWidth)
        val h = Math.round(activeHeight / z).coerceIn(1, activeHeight)
        val left = (activeWidth - w) / 2
        val top = (activeHeight - h) / 2
        return intArrayOf(left, top, left + w, top + h)
    }

    /** Exposure compensation for slider position [progress] (0 .. max - min). */
    fun exposureFromProgress(progress: Int, min: Int, max: Int): Int = (min + progress).coerceIn(min, max)

    /** Slider position for exposure compensation [steps]. */
    fun progressFromExposure(steps: Int, min: Int, max: Int): Int = steps.coerceIn(min, max) - min

    /** Exposure value in EV for [steps] compensation steps of [stepEv] each, e.g. "+0.7 EV". */
    fun evLabel(steps: Int, stepEv: Float): String {
        val ev = steps * stepEv
        val rounded = Math.round(ev * 10) / 10.0
        return when {
            rounded > 0 -> String.format(java.util.Locale.ROOT, "+%.1f EV", rounded)
            rounded < 0 -> String.format(java.util.Locale.ROOT, "%.1f EV", rounded)
            else -> "0 EV"
        }
    }

    /**
     * Maps a point of the sent picture ([u], [v] in 0..1, v downwards) to the camera sensor
     * (0..1 in sensor orientation, y downwards). Undoes, in reverse order: the horizontal flip
     * of the picture ([flipPicture], the front camera un-mirroring), the device rotation, and
     * the camera's own transform (sensor orientation, then the front camera's mirror).
     */
    fun pictureToSensor(
        u: Double,
        v: Double,
        deviceRotation: Int,
        flipPicture: Boolean,
        front: Boolean,
        sensorOrientation: Int,
    ): Pair<Double, Double> {
        var x = u - 0.5
        var y = v - 0.5
        if (flipPicture) x = -x
        rotateCcw(x, y, normalize(deviceRotation)).let { x = it.first; y = it.second }
        rotateCcw(x, y, normalize(sensorOrientation)).let { x = it.first; y = it.second }
        if (front) x = -x
        return (x + 0.5) to (y + 0.5)
    }

    /** Counter-clockwise (as seen) rotation of a centred point, y downwards. */
    private fun rotateCcw(x: Double, y: Double, degrees: Int): Pair<Double, Double> = when (degrees) {
        90 -> y to -x
        180 -> -x to -y
        270 -> -y to x
        else -> x to y
    }

    /**
     * Focus / metering rectangle (left, top, right, bottom in active-array pixels) around the
     * sensor point ([nx], [ny], 0..1 of the visible picture). The visible picture is the part
     * of the [activeWidth] x [activeHeight] array left after a digital crop of [cropZoom] (1
     * when the camera zooms with CONTROL_ZOOM_RATIO, whose region coordinates already follow
     * the zoom) and after cropping to the stream aspect [streamWidth]:[streamHeight].
     */
    fun meteringRect(
        nx: Double,
        ny: Double,
        activeWidth: Int,
        activeHeight: Int,
        cropZoom: Float,
        streamWidth: Int,
        streamHeight: Int,
    ): IntArray {
        val crop = cropRegion(activeWidth, activeHeight, cropZoom)
        var vw = (crop[2] - crop[0]).toDouble()
        var vh = (crop[3] - crop[1]).toDouble()
        val streamAspect = streamWidth.toDouble() / max(1, streamHeight)
        if (vw / vh > streamAspect) vw = vh * streamAspect else vh = vw / streamAspect
        val vl = (crop[0] + crop[2]) / 2.0 - vw / 2
        val vt = (crop[1] + crop[3]) / 2.0 - vh / 2
        val cx = vl + nx.coerceIn(0.0, 1.0) * vw
        val cy = vt + ny.coerceIn(0.0, 1.0) * vh
        val half = min(vw, vh) / 10 // a fifth of the short side
        val l = (cx - half).toInt().coerceIn(0, activeWidth - 1)
        val t = (cy - half).toInt().coerceIn(0, activeHeight - 1)
        val r = (cx + half).toInt().coerceIn(l + 1, activeWidth)
        val b = (cy + half).toInt().coerceIn(t + 1, activeHeight)
        return intArrayOf(l, t, r, b)
    }

    // --- orientation lock ---

    /**
     * Rotation (clockwise from the natural-orientation frame) the sent picture uses: the held
     * rotation in auto mode; fixed for the portrait / landscape locks. [naturalPortrait]: the
     * frame is portrait in the device's natural orientation (phones). Landscape uses the
     * standard landscape (device turned counter-clockwise, 270), portrait on a natural-landscape
     * device the standard portrait (90).
     */
    fun effectiveRotation(mode: String, deviceRotation: Int, naturalPortrait: Boolean): Int = when (mode) {
        CameraSettings.ORIENTATION_PORTRAIT -> if (naturalPortrait) 0 else 90
        CameraSettings.ORIENTATION_LANDSCAPE -> if (naturalPortrait) 270 else 0
        else -> normalize(deviceRotation)
    }

    /** Sent picture size for an orientation [mode] (see [effectiveRotation]). */
    fun pictureSize(
        cameraWidth: Int,
        cameraHeight: Int,
        sensorOrientation: Int,
        mode: String,
        deviceRotation: Int,
    ): Pair<Int, Int> {
        val natural = uprightSize(cameraWidth, cameraHeight, sensorOrientation, 0)
        val rot = effectiveRotation(mode, deviceRotation, natural.second > natural.first)
        return uprightSize(cameraWidth, cameraHeight, sensorOrientation, rot)
    }

    // --- manual white balance / ISO / shutter ---

    /**
     * Approximate RGB (0..1) of a black body at [kelvin] (Tanner Helland's fit, 1000-40000 K).
     */
    fun blackBodyRgb(kelvin: Int): DoubleArray {
        val t = kelvin.coerceIn(1000, 40000) / 100.0
        val r = if (t <= 66) 255.0 else 329.698727446 * Math.pow(t - 60, -0.1332047592)
        val g = if (t <= 66) 99.4708025861 * Math.log(t) - 161.1195681661 else 288.1221695283 * Math.pow(t - 60, -0.0755148492)
        val b = when {
            t >= 66 -> 255.0
            t <= 19 -> 0.0
            else -> 138.5177312231 * Math.log(t - 10) - 305.0447927307
        }
        return doubleArrayOf(r, g, b).map { (it / 255.0).coerceIn(0.001, 1.0) }.toDoubleArray()
    }

    /**
     * White-balance gains (R, Gr, Gb, B) that make light of colour temperature [kelvin] look
     * neutral (warm light gets more blue gain), relative to a [referenceKelvin] light that
     * [base] gains (e.g. the camera's own auto white balance, or 1s) already neutralize. The
     * result is scaled so the smallest gain is 1 (camera gains must not be below 1).
     */
    fun kelvinToGains(kelvin: Int, base: FloatArray = floatArrayOf(1f, 1f, 1f, 1f), referenceKelvin: Int = 6500): FloatArray {
        val light = blackBodyRgb(kelvin)
        val ref = blackBodyRgb(referenceKelvin)
        // correction relative to the reference light, green fixed
        val cr = (light[1] / light[0]) / (ref[1] / ref[0])
        val cb = (light[1] / light[2]) / (ref[1] / ref[2])
        val g = doubleArrayOf(base[0] * cr, base[1].toDouble(), base[2].toDouble(), base[3] * cb)
        val m = g.minOrNull()!!.coerceAtLeast(1e-6)
        return FloatArray(4) { (g[it] / m).toFloat() }
    }

    /** Kelvin for slider position [progress] of 0..[steps] (linear, 100 K steps). */
    fun kelvinFromProgress(progress: Int, steps: Int): Int {
        if (steps <= 0) return CameraSettings.KELVIN_MIN
        val k = CameraSettings.KELVIN_MIN + (CameraSettings.KELVIN_MAX - CameraSettings.KELVIN_MIN) * progress.coerceIn(0, steps) / steps
        return (k + 50) / 100 * 100
    }

    fun progressFromKelvin(kelvin: Int, steps: Int): Int {
        val k = kelvin.coerceIn(CameraSettings.KELVIN_MIN, CameraSettings.KELVIN_MAX)
        return Math.round((k - CameraSettings.KELVIN_MIN).toDouble() / (CameraSettings.KELVIN_MAX - CameraSettings.KELVIN_MIN) * steps).toInt()
    }

    /** Logarithmic slider mapping between [min] and [max] (ISO, exposure time). */
    fun logFromProgress(progress: Int, steps: Int, min: Double, max: Double): Double {
        if (max <= min || steps <= 0 || min <= 0) return min
        return (min * Math.pow(max / min, progress.coerceIn(0, steps).toDouble() / steps)).coerceIn(min, max)
    }

    fun progressFromLog(value: Double, steps: Int, min: Double, max: Double): Int {
        if (max <= min || steps <= 0 || min <= 0) return 0
        val v = value.coerceIn(min, max)
        return Math.round(Math.log(v / min) / Math.log(max / min) * steps).toInt().coerceIn(0, steps)
    }

    /** Longest exposure time that still allows [fps] frames per second, within the sensor range. */
    fun maxExposureNs(fps: Int, sensorMaxNs: Long): Long = min(sensorMaxNs, 1_000_000_000L / max(1, fps))

    /** "1/60 s" (or "0.5 s" for long exposures). */
    fun shutterLabel(ns: Long): String {
        if (ns <= 0) return "?"
        return if (ns >= 500_000_000L) {
            String.format(java.util.Locale.ROOT, "%.1f s", ns / 1e9)
        } else {
            "1/${Math.round(1e9 / ns)} s"
        }
    }

    private fun normalize(degrees: Int): Int = ((degrees / 90 * 90) % 360 + 360) % 360
}
