package com.vcast.camera

import android.content.Context
import android.content.SharedPreferences
import com.vcast.sender.net.Receiver

/** Vcast Camera settings, shared by the camera screen and [CameraService]. */
object Prefs {
    private const val FILE = "vcast-camera"
    private const val QUALITY = "quality"
    private const val AUDIO = "audio"
    private const val MANUAL = "manual"
    private const val LAST_NAME = "lastName"
    private const val LAST_ADDRESS = "lastAddress"
    private const val LAST_PORT = "lastPort"
    private const val FACING = "facing"

    private fun p(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 720 or 1080. */
    fun quality(c: Context): Int = if (p(c).getInt(QUALITY, 1080) == 720) 720 else 1080
    fun setQuality(c: Context, q: Int) = p(c).edit().putInt(QUALITY, q).apply()
    fun maxLongSide(c: Context): Int = if (quality(c) == 720) 1280 else 1920

    /** Send the microphone. */
    fun audio(c: Context): Boolean = p(c).getBoolean(AUDIO, true)
    fun setAudio(c: Context, on: Boolean) = p(c).edit().putBoolean(AUDIO, on).apply()

    fun front(c: Context): Boolean = p(c).getBoolean(FACING, false)
    fun setFront(c: Context, front: Boolean) = p(c).edit().putBoolean(FACING, front).apply()

    fun manualAddress(c: Context): String = p(c).getString(MANUAL, "") ?: ""
    fun setManualAddress(c: Context, s: String) = p(c).edit().putString(MANUAL, s).apply()

    /** The receiver used most recently, if any. */
    fun lastReceiver(c: Context): Receiver? {
        val prefs = p(c)
        val address = prefs.getString(LAST_ADDRESS, null) ?: return null
        val name = prefs.getString(LAST_NAME, null) ?: address
        val port = prefs.getInt(LAST_PORT, 0).takeIf { it in 1..65535 } ?: return null
        return Receiver(name, address, port)
    }

    fun setLastReceiver(c: Context, r: Receiver) {
        p(c).edit().putString(LAST_NAME, r.name).putString(LAST_ADDRESS, r.address).putInt(LAST_PORT, r.port).apply()
    }

    /** True if [r] looks like the last receiver (same address:port, or same name after a DHCP change). */
    fun isLast(c: Context, r: Receiver): Boolean {
        val last = lastReceiver(c) ?: return false
        return r.key == last.key || (r.name == last.name && last.name != last.address)
    }

    fun cameraSettings(c: Context): CameraSettings {
        val prefs = p(c)
        val d = CameraSettings()
        val focus = prefs.getString("camFocus", d.focus)
        val wb = prefs.getString("camWb", d.whiteBalance) ?: d.whiteBalance
        val bitrate = prefs.getInt("camBitrate", d.bitrateMbps)
        val orientation = prefs.getString("camOrientation", d.orientation) ?: d.orientation
        return CameraSettings(
            fps = if (prefs.getInt("camFps", d.fps) == 60) 60 else 30,
            zoom = prefs.getFloat("camZoom", d.zoom).takeIf { it > 0f && it.isFinite() } ?: d.zoom,
            torch = prefs.getBoolean("camTorch", d.torch),
            focus = if (focus == CameraSettings.FOCUS_TAP || focus == CameraSettings.FOCUS_LOCKED) focus else d.focus,
            exposure = prefs.getInt("camExposure", d.exposure),
            whiteBalance = if (wb in CameraSettings.WHITE_BALANCES) wb else d.whiteBalance,
            stabilization = prefs.getBoolean("camStab", d.stabilization),
            mirrorFront = prefs.getBoolean("camMirror", d.mirrorFront),
            bitrateMbps = if (bitrate in CameraSettings.BITRATES_MBPS) bitrate else d.bitrateMbps,
            kelvin = prefs.getInt("camKelvin", d.kelvin).coerceIn(CameraSettings.KELVIN_MIN, CameraSettings.KELVIN_MAX),
            iso = prefs.getInt("camIso", d.iso).coerceAtLeast(0),
            exposureTimeNs = prefs.getLong("camShutter", d.exposureTimeNs).takeIf { it > 0 } ?: d.exposureTimeNs,
            orientation = if (orientation in CameraSettings.ORIENTATIONS) orientation else d.orientation,
            grid = prefs.getBoolean("camGrid", d.grid),
        )
    }

    fun setCameraSettings(c: Context, s: CameraSettings) {
        p(c).edit()
            .putInt("camFps", s.fps)
            .putFloat("camZoom", s.zoom)
            .putBoolean("camTorch", s.torch)
            .putString("camFocus", s.focus)
            .putInt("camExposure", s.exposure)
            .putString("camWb", s.whiteBalance)
            .putBoolean("camStab", s.stabilization)
            .putBoolean("camMirror", s.mirrorFront)
            .putInt("camBitrate", s.bitrateMbps)
            .putInt("camKelvin", s.kelvin)
            .putInt("camIso", s.iso)
            .putLong("camShutter", s.exposureTimeNs)
            .putString("camOrientation", s.orientation)
            .putBoolean("camGrid", s.grid)
            .apply()
    }
}
