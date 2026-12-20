package com.example.thaisubs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.sqrt

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val RATE = 16000
        private const val CHUNK_SECONDS = 4
        private const val SILENCE_RMS = 250.0
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor() // keeps subtitles in order
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    @Volatile private var running = false
    private var overlay: TextView? = null
    private val lines = ArrayDeque<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action != ACTION_START || running) return START_NOT_STICKY

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("subs", "Subtitles", NotificationManager.IMPORTANCE_LOW))
        val notif = Notification.Builder(this, "subs")
            .setContentTitle("Thai Live Subs running")
            .setContentText("Translating audio to subtitles")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent.getIntExtra("code", 0)
        val data = intent.getParcelableExtra<Intent>("data") ?: run { stopSelf(); return START_NOT_STICKY }
        val key = intent.getStringExtra("key") ?: ""
        val lang = intent.getStringExtra("lang") ?: "en"

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, main)

        showOverlay()
        setSubtitle("Listening...")
        startCapture(key, lang)
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
            y = (140 * d).toInt()
        }
        wm.addView(tv, lp)
        overlay = tv
    }

    private fun setSubtitle(text: String) {
        main.post {
            lines.addLast(text)
            while (lines.size > 2) lines.removeFirst()
            overlay?.text = lines.joinToString("\n")
        }
    }

    private fun startCapture(key: String, lang: String) {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(minBuf * 4)
            .setAudioPlaybackCaptureConfig(config)
            .build()
        record = rec
        running = true
        rec.startRecording()

        Thread {
            val buf = ShortArray(RATE / 5)
            val chunk = ByteArrayOutputStream()
            var sumSq = 0.0
            var count = 0L
            val chunkSamples = RATE * CHUNK_SECONDS
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                for (i in 0 until n) {
                    val s = buf[i].toInt()
                    chunk.write(s and 0xff); chunk.write((s shr 8) and 0xff)
                    sumSq += (s * s).toDouble()
                }
                count += n
                if (count >= chunkSamples) {
                    val rms = sqrt(sumSq / count)
                    val pcm = chunk.toByteArray()
                    chunk.reset(); sumSq = 0.0; count = 0
                    if (rms > SILENCE_RMS) worker.execute { process(pcm, key, lang) }
                }
            }
        }.start()
    }

    private fun process(pcm: ByteArray, key: String, lang: String) {
        try {
            val thai = speechToText(pcm, key)
            if (thai.isBlank()) return
            val out = if (lang == "th") thai else translate(thai, key, lang)
            setSubtitle(out)
        } catch (e: Exception) {
            setSubtitle("Error: ${e.message}")
        }
    }

    private fun post(url: String, contentType: String, body: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 10000; c.readTimeout = 20000
        c.doOutput = true
        c.setRequestProperty("Content-Type", contentType)
        c.outputStream.use { it.write(body.toByteArray()) }
        val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        val text = stream.bufferedReader().readText()
        if (c.responseCode !in 200..299) {
            val msg = try { JSONObject(text).getJSONObject("error").getString("message") } catch (e: Exception) { text.take(120) }
            throw Exception(msg)
        }
        return text
    }

    private fun speechToText(pcm: ByteArray, key: String): String {
        val body = JSONObject()
            .put("config", JSONObject()
                .put("encoding", "LINEAR16")
                .put("sampleRateHertz", RATE)
                .put("languageCode", "th-TH"))
            .put("audio", JSONObject().put("content", Base64.encodeToString(pcm, Base64.NO_WRAP)))
        val res = JSONObject(post("https://speech.googleapis.com/v1/speech:recognize?key=$key", "application/json", body.toString()))
        val results = res.optJSONArray("results") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until results.length()) {
            sb.append(results.getJSONObject(i).getJSONArray("alternatives").getJSONObject(0).getString("transcript")).append(' ')
        }
        return sb.toString().trim()
    }

    private fun translate(text: String, key: String, lang: String): String {
        val form = "q=" + URLEncoder.encode(text, "UTF-8") + "&source=th&target=" + lang + "&format=text"
        val res = JSONObject(post("https://translation.googleapis.com/language/translate/v2?key=$key", "application/x-www-form-urlencoded", form))
        return res.getJSONObject("data").getJSONArray("translations").getJSONObject(0).getString("translatedText")
    }

    override fun onDestroy() {
        running = false
        try { record?.stop(); record?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        overlay?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        overlay = null
        worker.shutdownNow()
        super.onDestroy()
    }
}
