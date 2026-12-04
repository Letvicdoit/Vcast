package com.vcast.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.vcast.tv.dlna.SsdpServer
import com.vcast.tv.tif.TifChannels

/** Home screen (10-foot UI): receiver name, IP address, status and how to cast. */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var nameView: TextView
    private lateinit var ipView: TextView
    private lateinit var statusView: TextView
    private lateinit var bootButton: Button
    private lateinit var overlayButton: Button
    private val listener: () -> Unit = { refresh() }
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            CastHub.main.postDelayed(this, 5000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CastHub.init(application)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)
        nameView = findViewById(R.id.name)
        ipView = findViewById(R.id.ip)
        statusView = findViewById(R.id.status)
        bootButton = findViewById(R.id.boot)
        overlayButton = findViewById(R.id.overlay)
        val rename = findViewById<Button>(R.id.rename)
        rename.setOnClickListener { showRename() }
        bootButton.setOnClickListener {
            prefs.startOnBoot = !prefs.startOnBoot
            refresh()
        }
        overlayButton.setOnClickListener { openOverlaySettings() }
        findViewById<Button>(R.id.picture).setOnClickListener {
            prefs.pictureMode = prefs.pictureMode.next()
            refresh()
        }
        rename.requestFocus()

        ReceiverService.start(this)
        // Register the "Vcast" TV input channel without making the user run setup.
        TifChannels.ensureAsync(this)
        findViewById<View>(R.id.instr_inputs).visibility = if (TifChannels.isSupported(this)) View.VISIBLE else View.GONE
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        CastHub.addListener(listener)
        CastHub.main.post(ticker)
        if (!CastHub.running) ReceiverService.start(this)
    }

    override fun onPause() {
        CastHub.removeListener(listener)
        CastHub.main.removeCallbacks(ticker)
        super.onPause()
    }

    private fun refresh() {
        val name = prefs.name
        val ip = SsdpServer.primaryIpv4()
        nameView.text = name
        ipView.text = if (ip != null) getString(R.string.ip_address, ip) else getString(R.string.ip_unknown)
        statusView.text = when {
            ip == null -> getString(R.string.status_no_network)
            !CastHub.running -> getString(R.string.status_starting)
            CastHub.mode == CastHub.Mode.DLNA -> getString(R.string.status_dlna, CastHub.detail)
            CastHub.mode == CastHub.Mode.MIRROR -> getString(R.string.status_mirror, CastHub.detail)
            else -> getString(R.string.status_ready)
        }
        findViewById<TextView>(R.id.instr_obs).text = getString(R.string.instr_obs, name)
        findViewById<TextView>(R.id.instr_phone).text = getString(R.string.instr_phone, name)
        findViewById<TextView>(R.id.instr_other).text = getString(R.string.instr_other, name)
        findViewById<TextView>(R.id.instr_ip).text = getString(R.string.instr_ip, name, ip ?: "?")
        bootButton.text = getString(if (prefs.startOnBoot) R.string.boot_on else R.string.boot_off)
        findViewById<Button>(R.id.picture).text = getString(R.string.picture_label, getString(prefs.pictureMode.labelRes))
        overlayButton.visibility = if (Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(this)) View.VISIBLE else View.GONE
    }

    private fun showRename() {
        val input = EditText(this).apply {
            setText(prefs.name)
            setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_DONE
            maxLines = 1
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.rename_title)
            .setView(input)
            .setPositiveButton(R.string.ok) { _, _ -> applyName(input.text.toString()) }
            .setNeutralButton(R.string.reset_default) { _, _ -> applyName("") }
            .setNegativeButton(R.string.cancel, null)
            .create()
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                applyName(input.text.toString())
                dialog.dismiss()
                true
            } else {
                false
            }
        }
        dialog.show()
    }

    private fun applyName(name: String) {
        prefs.name = name
        CastHub.rename(prefs.name)
        refresh()
    }

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.overlay_unavailable, Toast.LENGTH_LONG).show()
        }
    }
}
