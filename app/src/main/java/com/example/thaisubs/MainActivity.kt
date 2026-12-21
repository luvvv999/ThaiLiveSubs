package com.example.thaisubs

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var langInput: EditText
    private lateinit var rBase: RadioButton
    private lateinit var rSmall: RadioButton
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, pad / 2, 0, 0) }

        root.addView(TextView(this).apply { text = "Thai Live Subs (offline)"; textSize = 26f })
        root.addView(label("Subtitle language code: en, ru, es, zh, ko ... (Uzbek is not available offline)"))
        langInput = EditText(this).apply { setText(prefs.getString("lang", "en")) }
        root.addView(langInput, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        root.addView(label("Thai speech model (downloaded once)"))
        val group = RadioGroup(this)
        rBase = RadioButton(this).apply { text = "Base: 60 MB, faster, rougher Thai"; id = View.generateViewId() }
        rSmall = RadioButton(this).apply { text = "Small: 180 MB, better Thai, slower"; id = View.generateViewId() }
        group.addView(rBase)
        group.addView(rSmall)
        if (prefs.getString("model", "base") == "small") rSmall.isChecked = true else rBase.isChecked = true
        root.addView(group)

        root.addView(Button(this).apply {
            text = "Start subtitles"
            setOnClickListener { start() }
        })
        root.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            }
        })
        root.addView(label(
            "How to use: tap Start, allow the permissions, wait for the models to download " +
            "(first time only, use Wi-Fi), then open Instagram Live. Subtitles appear over the screen."
        ))
        setContentView(root)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun start() {
        val lang = langInput.text.toString().trim().lowercase().ifEmpty { "en" }
        val model = if (rSmall.isChecked) "small" else "base"
        prefs.edit().putString("lang", lang).putString("model", model).apply()

        if (!Settings.canDrawOverlays(this)) {
            toast("Allow 'Display over other apps', then tap Start again")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) {
            toast("Allow permissions, then tap Start again")
            requestPermissions(need.toTypedArray(), 1)
            return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), 42)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) {
            if (resultCode == RESULT_OK && data != null) {
                val i = Intent(this, CaptureService::class.java)
                    .setAction(CaptureService.ACTION_START)
                    .putExtra("code", resultCode)
                    .putExtra("data", data)
                    .putExtra("lang", prefs.getString("lang", "en"))
                    .putExtra("model", prefs.getString("model", "base"))
                startForegroundService(i)
                toast("Started. Open Instagram Live!")
            } else toast("Screen capture permission was denied")
        }
    }
}
