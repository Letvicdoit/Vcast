package com.vcast.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.vcast.sender.net.Discovery
import com.vcast.sender.net.LocalNetwork
import com.vcast.sender.net.Receiver
import com.vcast.sender.protocol.Protocol
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The camera screen: full-screen live preview (before and while sending), a big start / stop
 * button, receiver picker, front / back switch, microphone, quick toggles (orientation, grid,
 * flashlight) and the camera settings sheet. Sending itself runs in [CameraService].
 */
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var preview: TextureView
    private lateinit var gridOverlay: GridOverlay
    private lateinit var statusText: TextView
    private lateinit var receiverButton: Button
    private lateinit var startButton: Button
    private lateinit var micButton: ImageButton
    private lateinit var switchButton: ImageButton
    private lateinit var gridToggle: ImageButton
    private lateinit var torchToggle: ImageButton
    private lateinit var orientationToggle: Button
    private lateinit var sheet: View
    private lateinit var discovery: Discovery

    // settings sheet
    private lateinit var resolutionGroup: RadioGroup
    private lateinit var fpsRow: View
    private lateinit var fpsGroup: RadioGroup
    private lateinit var orientationGroup: RadioGroup
    private lateinit var gridSwitch: Switch
    private lateinit var zoomRow: View
    private lateinit var zoomLabel: TextView
    private lateinit var zoomBar: SeekBar
    private lateinit var torchSwitch: Switch
    private lateinit var focusRow: View
    private lateinit var focusGroup: RadioGroup
    private lateinit var isoRow: View
    private lateinit var manualIsoSwitch: Switch
    private lateinit var manualIsoControls: View
    private lateinit var isoLabel: TextView
    private lateinit var isoBar: SeekBar
    private lateinit var shutterLabel: TextView
    private lateinit var shutterBar: SeekBar
    private lateinit var exposureRow: View
    private lateinit var exposureLabel: TextView
    private lateinit var exposureBar: SeekBar
    private lateinit var wbRow: View
    private lateinit var wbSpinner: Spinner
    private lateinit var kelvinRow: View
    private lateinit var kelvinLabel: TextView
    private lateinit var kelvinBar: SeekBar
    private lateinit var stabilizationSwitch: Switch
    private lateinit var mirrorSwitch: Switch
    private lateinit var audioSwitch: Switch
    private lateinit var bitrateSpinner: Spinner

    private var settings = CameraSettings()
    private var caps: CameraCaps? = null
    private var wbKeys: List<String> = emptyList()
    private var receivers: List<Receiver> = emptyList()
    private var castActive = false
    private var castWithMic = false
    private var visible = false
    private var previewSurface: Surface? = null
    private var previewConnected = false
    private var updatingUi = false
    private var pendingCast: Receiver? = null

    private val statusListener: (CastState.Status) -> Unit = { showStatus(it) }
    private val main = Handler(Looper.getMainLooper())
    private var networkLabel = ""

    /** Refreshes which network is used (Wi-Fi, Wi-Fi without internet, own hotspot...). */
    private val networkCheck = object : Runnable {
        override fun run() {
            if (!visible) return
            val label = getString(
                when (LocalNetwork.describe(this@MainActivity)) {
                    LocalNetwork.Kind.WIFI -> R.string.network_wifi
                    LocalNetwork.Kind.WIFI_NO_INTERNET -> R.string.network_wifi_no_internet
                    LocalNetwork.Kind.ETHERNET -> R.string.network_ethernet
                    LocalNetwork.Kind.HOTSPOT -> R.string.network_hotspot
                    LocalNetwork.Kind.MOBILE_ONLY -> R.string.network_mobile
                    LocalNetwork.Kind.NONE -> R.string.network_none
                },
            )
            if (label != networkLabel) {
                networkLabel = label
                showStatus(CastState.status)
            }
            main.postDelayed(this, NETWORK_CHECK_MS)
        }
    }

    private val engineListener = object : CameraCapture.Listener {
        override fun onSourceSizeChanged(width: Int, height: Int) {
            runOnUiThread { gridOverlay.setPictureSize(width, height) }
        }

        override fun onCameraError(message: String) {
            runOnUiThread {
                if (!castActive) statusText.text = message
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }

        override fun onCameraChanged(front: Boolean) {
            runOnUiThread { refreshCaps() }
        }

        override fun onSettingsChanged(settings: CameraSettings) {}
    }

    private val previewListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
            previewSurface = Surface(texture)
            updatePreviewConnection()
        }

        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            // Waits until the camera stopped drawing into it.
            if (previewConnected) CameraLink.setSurface(null)
            previewConnected = false
            previewSurface?.release()
            previewSurface = null
            return true
        }

        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        settings = Prefs.cameraSettings(this)

        root = view(R.id.root)
        preview = view(R.id.preview)
        gridOverlay = view(R.id.grid_overlay)
        statusText = view(R.id.status)
        receiverButton = view(R.id.receiver)
        startButton = view(R.id.start)
        micButton = view(R.id.mic)
        switchButton = view(R.id.switch_camera)
        gridToggle = view(R.id.grid_toggle)
        torchToggle = view(R.id.torch_toggle)
        orientationToggle = view(R.id.orientation_toggle)
        sheet = view(R.id.settings_sheet)
        bindSheet()

        preview.surfaceTextureListener = previewListener
        setUpGestures()
        receiverButton.setOnClickListener { showReceiverPicker(startAfter = false) }
        startButton.setOnClickListener { onStartPressed() }
        micButton.setOnClickListener { setMic(!Prefs.audio(this)) }
        switchButton.setOnClickListener { switchCamera() }
        gridToggle.setOnClickListener { applySettings(settings.copy(grid = !settings.grid)) }
        torchToggle.setOnClickListener { applySettings(settings.copy(torch = !settings.torch)) }
        orientationToggle.setOnClickListener {
            val all = CameraSettings.ORIENTATIONS
            applySettings(settings.copy(orientation = all[(all.indexOf(settings.orientation) + 1) % all.size]))
        }
        view<View>(R.id.settings_button).setOnClickListener { toggleSheet() }
        view<View>(R.id.close_settings).setOnClickListener { toggleSheet() }

        discovery = Discovery(this) { list ->
            receivers = list
            // Follow the last receiver to a new address (DHCP) when it shows up under its name.
            list.firstOrNull { Prefs.isLast(this, it) }?.let { r ->
                if (Prefs.lastReceiver(this)?.key != r.key) Prefs.setLastReceiver(this, r)
            }
            updateReceiverButton()
        }
        applyOrientationLock()
        layoutSheet()
        updateQuickToggles()
        updateReceiverButton()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        settings = Prefs.cameraSettings(this)
        CastState.addListener(statusListener)
        CameraEngine.addListener(engineListener)
        discovery.start()
        main.post(networkCheck)
        if (granted(Manifest.permission.CAMERA)) {
            startPreview()
        } else {
            requestPermissions(castPermissions().toTypedArray(), REQ_INITIAL)
        }
        refreshCaps()
    }

    override fun onStop() {
        discovery.stop()
        main.removeCallbacks(networkCheck)
        CastState.removeListener(statusListener)
        CameraEngine.removeListener(engineListener)
        visible = false
        updatePreviewConnection()
        CameraEngine.release(CameraEngine.USER_PREVIEW) // keeps running while sending
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutSheet()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sheet.visibility == View.VISIBLE) {
            toggleSheet()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // --- camera / preview ---

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun startPreview() {
        try {
            val cam = CameraEngine.acquire(this, CameraEngine.USER_PREVIEW)
            cam.currentSize()?.let { gridOverlay.setPictureSize(it.first, it.second) }
        } catch (e: Exception) {
            statusText.text = getString(R.string.error_camera_open, e.message ?: e.javaClass.simpleName)
        }
        updatePreviewConnection()
    }

    /** Hands the preview surface to the camera while the screen is visible. */
    private fun updatePreviewConnection() {
        val surface = previewSurface
        val want = visible && surface != null
        if (want == previewConnected) return
        previewConnected = want
        CameraLink.setSurface(if (want) surface else null)
    }

    private fun switchCamera() {
        val cam = CameraEngine.current()
        if (cam != null) {
            cam.switchCamera() // the engine remembers the new facing and calls onCameraChanged
        } else {
            Prefs.setFront(this, !Prefs.front(this))
            refreshCaps()
        }
    }

    @SuppressLint("ClickableViewAccessibility") // taps call performClick() from the gesture detector
    private fun setUpGestures() {
        val scale = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val c = caps ?: return false
                    if (!c.zoom) return false
                    val z = (settings.zoom * detector.scaleFactor).coerceIn(c.zoomMin, c.zoomMax)
                    applySettings(settings.copy(zoom = z))
                    return true
                }
            },
        )
        val taps = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    preview.performClick()
                    if (sheet.visibility == View.VISIBLE) {
                        toggleSheet()
                    } else if (settings.focus == CameraSettings.FOCUS_TAP && preview.width > 0 && preview.height > 0) {
                        CameraLink.focusAt(e.x / preview.width, e.y / preview.height)
                    }
                    return true
                }
            },
        )
        preview.setOnTouchListener { _, e ->
            scale.onTouchEvent(e)
            if (!scale.isInProgress) taps.onTouchEvent(e)
            true
        }
        preview.setOnClickListener { } // accessibility: the tap is handled by the gesture detector
    }

    // --- sending ---

    private fun castPermissions(): List<String> {
        val needed = ArrayList<String>()
        if (!granted(Manifest.permission.CAMERA)) needed.add(Manifest.permission.CAMERA)
        if (Prefs.audio(this) && !granted(Manifest.permission.RECORD_AUDIO)) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return needed
    }

    private fun onStartPressed() {
        if (castActive) {
            CameraService.stop(this)
            return
        }
        val target = Prefs.lastReceiver(this)
        if (target == null) {
            showReceiverPicker(startAfter = true)
            return
        }
        val needed = castPermissions()
        if (needed.isEmpty()) {
            startCast(target)
        } else {
            pendingCast = target
            requestPermissions(needed.toTypedArray(), REQ_CAST)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val target = pendingCast
        pendingCast = null
        if (!granted(Manifest.permission.CAMERA)) {
            statusText.setText(R.string.status_camera_permission)
            Toast.makeText(this, R.string.camera_permission_denied, Toast.LENGTH_LONG).show()
            return
        }
        if (visible) startPreview()
        if (requestCode == REQ_CAST && target != null) {
            if (Prefs.audio(this) && !granted(Manifest.permission.RECORD_AUDIO)) {
                Toast.makeText(this, R.string.mic_permission_denied, Toast.LENGTH_LONG).show()
            }
            startCast(target)
        }
    }

    private fun startCast(target: Receiver) {
        val audio = Prefs.audio(this) && granted(Manifest.permission.RECORD_AUDIO)
        val intent = Intent(this, CameraService::class.java)
            .setAction(CameraService.ACTION_START)
            .putExtra(CameraService.EXTRA_HOST, target.address)
            .putExtra(CameraService.EXTRA_PORT, target.port)
            .putExtra(CameraService.EXTRA_NAME, target.name)
            .putExtra(CameraService.EXTRA_AUDIO, audio)
        Prefs.setLastReceiver(this, target)
        CastState.post(CastState.Status.Connecting(target.name))
        try {
            startForegroundService(intent)
            castWithMic = audio
        } catch (e: Exception) {
            CastState.post(CastState.Status.Error(e.message ?: e.javaClass.simpleName))
        }
    }

    private fun setMic(on: Boolean) {
        Prefs.setAudio(this, on)
        updateQuickToggles()
        updatingUi = true
        audioSwitch.isChecked = on
        updatingUi = false
        if (castActive) {
            if (castWithMic) {
                CameraService.setMic(this, on)
            } else if (on) {
                Toast.makeText(this, R.string.mic_next_cast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showStatus(s: CastState.Status) {
        castActive = s.isActive
        val text = when (s) {
            is CastState.Status.Idle -> {
                val r = Prefs.lastReceiver(this)
                val ready = if (r != null) getString(R.string.status_ready, r.name) else getString(R.string.status_no_receiver)
                if (s.message != null) s.message + " · " + ready else ready
            }
            is CastState.Status.Connecting -> getString(R.string.status_connecting, s.target)
            is CastState.Status.Casting ->
                getString(R.string.status_casting, s.receiver) + if (s.detail.isNotEmpty()) "\n" + s.detail else ""
            is CastState.Status.Error -> s.message
        }
        statusText.text = if (networkLabel.isNotEmpty()) "$text\n$networkLabel" else text
        startButton.isActivated = castActive
        startButton.setText(if (castActive) R.string.stop else R.string.start)
        startButton.contentDescription = getString(if (castActive) R.string.stop_sending else R.string.start_sending)
        receiverButton.isEnabled = !castActive
    }

    private fun updateReceiverButton() {
        receiverButton.text = Prefs.lastReceiver(this)?.name ?: getString(R.string.choose_receiver)
        if (!castActive) showStatus(CastState.status)
    }

    private fun showReceiverPicker(startAfter: Boolean) {
        val list = receivers
        val labels = ArrayList<String>()
        if (list.isEmpty()) labels.add(getString(R.string.searching)) else list.forEach { labels.add("${it.name}  (${it.key})") }
        labels.add(getString(R.string.enter_address))
        AlertDialog.Builder(this)
            .setTitle(R.string.receivers)
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which == labels.size - 1 -> showManualAddress(startAfter)
                    list.isEmpty() -> showReceiverPicker(startAfter) // "Searching…": look again
                    else -> pick(list[which], startAfter)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showManualAddress(startAfter: Boolean) {
        val edit = EditText(this).apply {
            setText(Prefs.manualAddress(this@MainActivity))
            hint = getString(R.string.manual_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val pad = (20 * resources.displayMetrics.density).roundToInt()
        val box = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(edit)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.manual)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                val text = edit.text.toString()
                val hp = Protocol.parseHostPort(text)
                if (hp == null) {
                    Toast.makeText(this, R.string.invalid_address, Toast.LENGTH_LONG).show()
                } else {
                    Prefs.setManualAddress(this, text.trim())
                    pick(Receiver(hp.host, hp.host, hp.port), startAfter)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pick(r: Receiver, startAfter: Boolean) {
        Prefs.setLastReceiver(this, r)
        updateReceiverButton()
        if (startAfter) onStartPressed()
    }

    // --- settings ---

    /** Applies a live setting: remembered, sent to the running camera, reflected in the UI. */
    private fun applySettings(new: CameraSettings) {
        val orientationChanged = new.orientation != settings.orientation
        settings = new
        Prefs.setCameraSettings(this, new)
        CameraEngine.current()?.updateSettings(new)
        if (orientationChanged) applyOrientationLock()
        updateQuickToggles()
        updateSheet()
    }

    /** Resolution / frame rate: the camera restarts (now, or once sending stops). */
    private fun applyRestartSetting() {
        settings = Prefs.cameraSettings(this)
        if (!CameraEngine.restartIfIdle(this) && castActive) {
            Toast.makeText(this, R.string.restart_after_cast, Toast.LENGTH_SHORT).show()
        }
        CameraEngine.current()?.currentSize()?.let { gridOverlay.setPictureSize(it.first, it.second) }
        refreshCaps()
    }

    private fun applyOrientationLock() {
        requestedOrientation = when (settings.orientation) {
            CameraSettings.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            CameraSettings.ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            // Follows the phone even with the system rotation lock on, so the preview window
            // always matches the (rotation-following) picture that is sent.
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    private fun updateQuickToggles() {
        gridOverlay.visibility = if (settings.grid) View.VISIBLE else View.GONE
        gridToggle.alpha = if (settings.grid) 1f else 0.5f
        val c = caps
        torchToggle.visibility = if (c?.flash == true) View.VISIBLE else View.GONE
        torchToggle.alpha = if (settings.torch) 1f else 0.5f
        orientationToggle.text = getString(
            when (settings.orientation) {
                CameraSettings.ORIENTATION_PORTRAIT -> R.string.orientation_short_portrait
                CameraSettings.ORIENTATION_LANDSCAPE -> R.string.orientation_short_landscape
                else -> R.string.orientation_short_auto
            },
        )
        orientationToggle.contentDescription = getString(R.string.orientation_toggle, orientationToggle.text)
        val mic = Prefs.audio(this)
        micButton.setImageResource(if (mic) R.drawable.ic_mic else R.drawable.ic_mic_off)
        micButton.contentDescription = getString(if (mic) R.string.mic_on else R.string.mic_off)
    }

    private fun toggleSheet() {
        if (sheet.visibility == View.VISIBLE) {
            sheet.visibility = View.GONE
        } else {
            refreshCaps()
            sheet.visibility = View.VISIBLE
        }
    }

    /** The sheet covers the lower part of the screen in portrait and the right half in landscape. */
    private fun layoutSheet() {
        val dm = resources.displayMetrics
        val lp = sheet.layoutParams as FrameLayout.LayoutParams
        if (dm.widthPixels > dm.heightPixels) {
            lp.width = (dm.widthPixels * 0.5f).roundToInt()
            lp.height = FrameLayout.LayoutParams.MATCH_PARENT
        } else {
            lp.width = FrameLayout.LayoutParams.MATCH_PARENT
            lp.height = (dm.heightPixels * 0.6f).roundToInt()
        }
        sheet.layoutParams = lp
    }

    /** Re-reads what the current camera supports (start, camera switch, resolution change). */
    private fun refreshCaps() {
        caps = CameraCapture.queryCaps(this, Prefs.front(this), Prefs.maxLongSide(this))
        updateQuickToggles()
        updateSheet()
    }

    private fun runningFps(): Int = CameraEngine.current()?.fps ?: settings.fps

    private fun bindSheet() {
        resolutionGroup = view(R.id.resolution)
        fpsRow = view(R.id.fps_row)
        fpsGroup = view(R.id.fps)
        orientationGroup = view(R.id.orientation)
        gridSwitch = view(R.id.grid_switch)
        zoomRow = view(R.id.zoom_row)
        zoomLabel = view(R.id.zoom_label)
        zoomBar = view(R.id.zoom)
        torchSwitch = view(R.id.torch)
        focusRow = view(R.id.focus_row)
        focusGroup = view(R.id.focus)
        isoRow = view(R.id.iso_row)
        manualIsoSwitch = view(R.id.manual_iso)
        manualIsoControls = view(R.id.manual_iso_controls)
        isoLabel = view(R.id.iso_label)
        isoBar = view(R.id.iso)
        shutterLabel = view(R.id.shutter_label)
        shutterBar = view(R.id.shutter)
        exposureRow = view(R.id.exposure_row)
        exposureLabel = view(R.id.exposure_label)
        exposureBar = view(R.id.exposure)
        wbRow = view(R.id.wb_row)
        wbSpinner = view(R.id.wb)
        kelvinRow = view(R.id.kelvin_row)
        kelvinLabel = view(R.id.kelvin_label)
        kelvinBar = view(R.id.kelvin)
        stabilizationSwitch = view(R.id.stabilization)
        mirrorSwitch = view(R.id.mirror_front)
        audioSwitch = view(R.id.audio)
        bitrateSpinner = view(R.id.bitrate)

        resolutionGroup.setOnCheckedChangeListener { _, id ->
            if (updatingUi) return@setOnCheckedChangeListener
            Prefs.setQuality(this, if (id == R.id.res_720) 720 else 1080)
            applyRestartSetting()
        }
        fpsGroup.setOnCheckedChangeListener { _, id ->
            if (updatingUi) return@setOnCheckedChangeListener
            Prefs.setCameraSettings(this, settings.copy(fps = if (id == R.id.fps_60) 60 else 30))
            applyRestartSetting()
        }
        orientationGroup.setOnCheckedChangeListener { _, id ->
            if (updatingUi) return@setOnCheckedChangeListener
            val o = when (id) {
                R.id.orientation_portrait -> CameraSettings.ORIENTATION_PORTRAIT
                R.id.orientation_landscape -> CameraSettings.ORIENTATION_LANDSCAPE
                else -> CameraSettings.ORIENTATION_AUTO
            }
            applySettings(settings.copy(orientation = o))
        }
        gridSwitch.setOnCheckedChangeListener { _, on -> if (!updatingUi) applySettings(settings.copy(grid = on)) }
        torchSwitch.setOnCheckedChangeListener { _, on -> if (!updatingUi) applySettings(settings.copy(torch = on)) }
        stabilizationSwitch.setOnCheckedChangeListener { _, on ->
            if (!updatingUi) applySettings(settings.copy(stabilization = on))
        }
        mirrorSwitch.setOnCheckedChangeListener { _, on -> if (!updatingUi) applySettings(settings.copy(mirrorFront = on)) }
        audioSwitch.setOnCheckedChangeListener { _, on -> if (!updatingUi) setMic(on) }
        focusGroup.setOnCheckedChangeListener { _, id ->
            if (updatingUi) return@setOnCheckedChangeListener
            val f = when (id) {
                R.id.focus_tap -> CameraSettings.FOCUS_TAP
                R.id.focus_locked -> CameraSettings.FOCUS_LOCKED
                else -> CameraSettings.FOCUS_AUTO
            }
            applySettings(settings.copy(focus = f))
            if (f == CameraSettings.FOCUS_TAP) Toast.makeText(this, R.string.focus_tap_hint, Toast.LENGTH_SHORT).show()
        }
        manualIsoSwitch.setOnCheckedChangeListener { _, on ->
            if (updatingUi) return@setOnCheckedChangeListener
            val c = caps ?: return@setOnCheckedChangeListener
            if (on) {
                val maxNs = CameraGeometry.maxExposureNs(runningFps(), c.exposureTimeMaxNs)
                applySettings(
                    settings.copy(
                        iso = 400.coerceIn(c.isoMin, c.isoMax),
                        exposureTimeNs = settings.exposureTimeNs.coerceIn(c.exposureTimeMinNs, maxOf(c.exposureTimeMinNs, maxNs)),
                    ),
                )
            } else {
                applySettings(settings.copy(iso = 0))
            }
        }
        zoomBar.setOnSeekBarChangeListener(seek { p ->
            val c = caps ?: return@seek
            applySettings(settings.copy(zoom = CameraGeometry.zoomFromProgress(p, zoomBar.max, c.zoomMin, c.zoomMax)))
        })
        exposureBar.setOnSeekBarChangeListener(seek { p ->
            val c = caps ?: return@seek
            applySettings(settings.copy(exposure = CameraGeometry.exposureFromProgress(p, c.exposureMin, c.exposureMax)))
        })
        isoBar.setOnSeekBarChangeListener(seek { p ->
            val c = caps ?: return@seek
            val iso = CameraGeometry.logFromProgress(p, isoBar.max, c.isoMin.toDouble(), c.isoMax.toDouble()).roundToInt()
            applySettings(settings.copy(iso = iso.coerceIn(c.isoMin, c.isoMax).coerceAtLeast(1)))
        })
        shutterBar.setOnSeekBarChangeListener(seek { p ->
            val c = caps ?: return@seek
            val maxNs = CameraGeometry.maxExposureNs(runningFps(), c.exposureTimeMaxNs)
            val ns = CameraGeometry.logFromProgress(p, shutterBar.max, c.exposureTimeMinNs.toDouble(), maxNs.toDouble())
            applySettings(settings.copy(exposureTimeNs = ns.toLong()))
        })
        kelvinBar.setOnSeekBarChangeListener(seek { p ->
            applySettings(settings.copy(kelvin = CameraGeometry.kelvinFromProgress(p, kelvinBar.max)))
        })
        wbSpinner.onItemSelectedListener = selected { pos ->
            val key = wbKeys.getOrNull(pos) ?: return@selected
            if (key != settings.whiteBalance) applySettings(settings.copy(whiteBalance = key))
        }
        val bitrateLabels = CameraSettings.BITRATES_MBPS.map {
            if (it == 0) getString(R.string.bitrate_auto) else getString(R.string.bitrate_mbps, it)
        }
        bitrateSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, bitrateLabels)
        bitrateSpinner.onItemSelectedListener = selected { pos ->
            val mbps = CameraSettings.BITRATES_MBPS.getOrNull(pos) ?: return@selected
            if (mbps != settings.bitrateMbps) applySettings(settings.copy(bitrateMbps = mbps))
        }
    }

    /** Puts the settings sheet in line with [settings] and shows only what [caps] supports. */
    private fun updateSheet() {
        val c = caps ?: CameraCaps(front = Prefs.front(this))
        val s = settings
        updatingUi = true
        try {
            resolutionGroup.check(if (Prefs.quality(this) == 720) R.id.res_720 else R.id.res_1080)
            fpsRow.visibility = if (c.fps60) View.VISIBLE else View.GONE
            fpsGroup.check(if (s.fps == 60 && c.fps60) R.id.fps_60 else R.id.fps_30)
            orientationGroup.check(
                when (s.orientation) {
                    CameraSettings.ORIENTATION_PORTRAIT -> R.id.orientation_portrait
                    CameraSettings.ORIENTATION_LANDSCAPE -> R.id.orientation_landscape
                    else -> R.id.orientation_auto
                },
            )
            gridSwitch.isChecked = s.grid

            zoomRow.visibility = if (c.zoom) View.VISIBLE else View.GONE
            val zoom = s.zoom.coerceIn(c.zoomMin, c.zoomMax)
            zoomBar.progress = CameraGeometry.progressFromZoom(zoom, zoomBar.max, c.zoomMin, c.zoomMax)
            zoomLabel.text = getString(R.string.zoom_value, String.format(Locale.ROOT, "%.1f", zoom))

            torchSwitch.visibility = if (c.flash) View.VISIBLE else View.GONE
            torchSwitch.isChecked = s.torch

            focusRow.visibility = if (c.focusChoice) View.VISIBLE else View.GONE
            view<View>(R.id.focus_tap).visibility = if (c.tapFocus) View.VISIBLE else View.GONE
            focusGroup.check(
                when {
                    s.focus == CameraSettings.FOCUS_TAP && c.tapFocus -> R.id.focus_tap
                    s.focus == CameraSettings.FOCUS_LOCKED -> R.id.focus_locked
                    else -> R.id.focus_auto
                },
            )

            val manualIso = c.manualSensor && s.iso > 0
            isoRow.visibility = if (c.manualSensor) View.VISIBLE else View.GONE
            manualIsoSwitch.isChecked = manualIso
            manualIsoControls.visibility = if (manualIso) View.VISIBLE else View.GONE
            if (c.manualSensor) {
                val iso = s.iso.coerceIn(c.isoMin, c.isoMax)
                isoBar.progress = CameraGeometry.progressFromLog(iso.toDouble(), isoBar.max, c.isoMin.toDouble(), c.isoMax.toDouble())
                isoLabel.text = getString(R.string.iso_value, iso)
                val maxNs = maxOf(c.exposureTimeMinNs, CameraGeometry.maxExposureNs(runningFps(), c.exposureTimeMaxNs))
                val ns = s.exposureTimeNs.coerceIn(c.exposureTimeMinNs, maxNs)
                shutterBar.progress = CameraGeometry.progressFromLog(ns.toDouble(), shutterBar.max, c.exposureTimeMinNs.toDouble(), maxNs.toDouble())
                shutterLabel.text = getString(R.string.shutter_value, CameraGeometry.shutterLabel(ns))
            }

            // Exposure compensation only applies to auto exposure.
            exposureRow.visibility = if (c.exposure && !manualIso) View.VISIBLE else View.GONE
            if (c.exposure) {
                exposureBar.max = c.exposureMax - c.exposureMin
                val ev = s.exposure.coerceIn(c.exposureMin, c.exposureMax)
                exposureBar.progress = CameraGeometry.progressFromExposure(ev, c.exposureMin, c.exposureMax)
                exposureLabel.text = getString(R.string.exposure_value, CameraGeometry.evLabel(ev, c.exposureStep))
            }

            if (wbKeys != c.whiteBalances || wbSpinner.adapter == null) {
                wbKeys = c.whiteBalances
                wbSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, wbKeys.map { wbLabel(it) })
            }
            wbRow.visibility = if (wbKeys.size > 1) View.VISIBLE else View.GONE
            val wb = if (s.whiteBalance in wbKeys) s.whiteBalance else CameraSettings.WB_AUTO
            wbSpinner.setSelection(wbKeys.indexOf(wb).coerceAtLeast(0), false)
            kelvinRow.visibility = if (wb == CameraSettings.WB_MANUAL) View.VISIBLE else View.GONE
            kelvinBar.progress = CameraGeometry.progressFromKelvin(s.kelvin, kelvinBar.max)
            kelvinLabel.text = getString(R.string.kelvin_value, s.kelvin)

            stabilizationSwitch.visibility = if (c.stabilization) View.VISIBLE else View.GONE
            stabilizationSwitch.isChecked = s.stabilization
            mirrorSwitch.visibility = if (c.front) View.VISIBLE else View.GONE
            mirrorSwitch.isChecked = s.mirrorFront
            audioSwitch.isChecked = Prefs.audio(this)
            bitrateSpinner.setSelection(CameraSettings.BITRATES_MBPS.indexOf(s.bitrateMbps).coerceAtLeast(0), false)
        } finally {
            updatingUi = false
        }
    }

    private fun wbLabel(key: String): String = getString(
        when (key) {
            CameraSettings.WB_DAYLIGHT -> R.string.wb_daylight
            CameraSettings.WB_CLOUDY -> R.string.wb_cloudy
            CameraSettings.WB_INCANDESCENT -> R.string.wb_incandescent
            CameraSettings.WB_FLUORESCENT -> R.string.wb_fluorescent
            CameraSettings.WB_MANUAL -> R.string.wb_manual
            else -> R.string.wb_auto
        },
    )

    private fun seek(onUser: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
            if (fromUser && !updatingUi) onUser(progress)
        }

        override fun onStartTrackingTouch(bar: SeekBar) {}
        override fun onStopTrackingTouch(bar: SeekBar) {}
    }

    private fun selected(onUser: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
            if (!updatingUi) onUser(position)
        }

        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }

    private fun <T : View> view(id: Int): T = findViewById<T>(id)!!

    companion object {
        private const val REQ_INITIAL = 1
        private const val REQ_CAST = 2
        private const val NETWORK_CHECK_MS = 3000L
    }
}
