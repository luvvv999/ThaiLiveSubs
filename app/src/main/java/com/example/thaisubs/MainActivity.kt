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
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var keyInput: EditText
    private lateinit var langInput: EditText
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, pad / 2, 0, 0) }

        root.addView(TextView(this).apply { text = "Thai Live Subs"; textSize = 26f })
        root.addView(label("Google Cloud API key (Speech-to-Text + Translation enabled)"))
        keyInput = EditText(this).apply {
            setText(prefs.getString("key", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "API key"
        }
        root.addView(keyInput, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(label("Subtitle language code (en, ru, uz, es ...)"))
        langInput = EditText(this).apply { setText(prefs.getString("lang", "en")) }
        root.addView(langInput, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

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
            "How to use: tap Start, allow the permissions, then open Instagram Live. " +
            "Thai speech will be translated into subtitles on top of the screen."
        ))
        setContentView(root)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun start() {
        val key = keyInput.text.toString().trim()
        val lang = langInput.text.toString().trim().ifEmpty { "en" }
        if (key.isEmpty()) { toast("Enter your API key first"); return }
        prefs.edit().putString("key", key).putString("lang", lang).apply()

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
                    .putExtra("key", prefs.getString("key", ""))
                    .putExtra("lang", prefs.getString("lang", "en"))
                startForegroundService(i)
                toast("Subtitles started. Open Instagram Live!")
            } else toast("Screen capture permission was denied")
        }
    }
}
