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
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val RATE = 16000
        private const val CHUNK_SECONDS = 6
        private const val SILENCE_RMS = 250.0
        private const val MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    private var overlay: TextView? = null
    private var translator: Translator? = null
    private val pending = AtomicReference<ShortArray?>(null)
    @Volatile private var running = false
    @Volatile private var ready = false
    @Volatile private var whisperCtx = 0L
    private var lastText = ""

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
        val lang = intent.getStringExtra("lang") ?: "en"
        val model = intent.getStringExtra("model") ?: "base"

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, main)

        running = true
        showOverlay()
        status("Starting...")
        prepare(model, lang)
        startCapture()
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

    private fun status(text: String) {
        main.post { overlay?.text = text }
    }

    private fun showPair(thai: String, translated: String?) {
        main.post {
            val sb = SpannableStringBuilder()
            if (translated == null) {
                sb.append(thai)
            } else {
                sb.append(thai)
                sb.setSpan(RelativeSizeSpan(0.7f), 0, thai.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(Color.LTGRAY), 0, thai.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("\n").append(translated)
            }
            overlay?.text = sb
        }
    }

    private fun prepare(model: String, lang: String) {
        Thread {
            try {
                val name = "ggml-$model-q5_1.bin"
                val file = File(filesDir, name)
                if (!file.exists() || file.length() < 10_000_000L) download(MODEL_URL + name, file)
                status("Loading speech model...")
                val ctx = Whisper.nativeLoad(file.absolutePath)
                if (ctx == 0L) { file.delete(); throw Exception("Could not load the speech model") }
                whisperCtx = ctx
                if (lang != "th") {
                    val target = TranslateLanguage.fromLanguageTag(lang)
                        ?: throw Exception("Language '$lang' is not supported offline")
                    val t = Translation.getClient(
                        TranslatorOptions.Builder()
                            .setSourceLanguage(TranslateLanguage.THAI)
                            .setTargetLanguage(target)
                            .build()
                    )
                    translator = t
                    status("Downloading translation model...")
                    Tasks.await(t.downloadModelIfNeeded(DownloadConditions.Builder().build()))
                }
                if (!running) return@Thread
                ready = true
                status("Listening...")
            } catch (e: Exception) {
                status("Error: ${e.message}")
            }
        }.start()
    }

    private fun download(url: String, dest: File) {
        val tmp = File(dest.path + ".part")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.setRequestProperty("User-Agent", "ThaiLiveSubs")
        if (c.responseCode !in 200..299) throw Exception("Download failed (${c.responseCode})")
        val total = c.contentLengthLong
        var done = 0L
        var lastPct = -1
        c.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(65536)
                while (running) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct && pct % 2 == 0) {
                            lastPct = pct
                            status("Downloading speech model... $pct%")
                        }
                    }
                }
            }
        }
        if (!running) { tmp.delete(); throw Exception("Stopped") }
        if (total > 0 && done < total) { tmp.delete(); throw Exception("Download incomplete, try again") }
        if (!tmp.renameTo(dest)) throw Exception("Could not save the model")
    }

    private fun startCapture() {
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
        rec.startRecording()

        Thread {
            val buf = ShortArray(RATE / 5)
            val chunkSamples = RATE * CHUNK_SECONDS
            var chunk = ShortArray(chunkSamples)
            var filled = 0
            var sumSq = 0.0
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                for (i in 0 until n) {
                    if (filled < chunkSamples) {
                        chunk[filled++] = buf[i]
                        sumSq += buf[i].toDouble() * buf[i].toDouble()
                    }
                }
                if (filled >= chunkSamples) {
                    val rms = sqrt(sumSq / filled)
                    if (ready && rms > SILENCE_RMS) {
                        pending.set(chunk)
                        worker.execute {
                            val c = pending.getAndSet(null)
                            if (c != null) process(c)
                        }
                    }
                    chunk = ShortArray(chunkSamples)
                    filled = 0
                    sumSq = 0.0
                }
            }
        }.start()
    }

    private fun process(chunk: ShortArray) {
        if (!ready || whisperCtx == 0L) return
        try {
            val audio = FloatArray(chunk.size) { chunk[it] / 32768f }
            val bytes = Whisper.nativeRun(whisperCtx, audio, 4)
            val thai = String(bytes, Charsets.UTF_8).trim()
            if (thai.isEmpty() || thai == lastText) return
            if ((thai.startsWith("[") && thai.endsWith("]")) || (thai.startsWith("(") && thai.endsWith(")"))) return
            lastText = thai
            val t = translator
            if (t == null) {
                showPair(thai, null)
            } else {
                val translated = Tasks.await(t.translate(thai))
                showPair(thai, translated)
            }
        } catch (e: Exception) {
            status("Error: ${e.message}")
        }
    }

    override fun onDestroy() {
        running = false
        ready = false
        try { record?.stop(); record?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        overlay?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        overlay = null
        try { translator?.close() } catch (_: Exception) {}
        worker.shutdown()
        val ctx = whisperCtx
        whisperCtx = 0L
        Thread {
            try { worker.awaitTermination(60, TimeUnit.SECONDS) } catch (_: Exception) {}
            if (ctx != 0L) Whisper.nativeFree(ctx)
        }.start()
        super.onDestroy()
    }
}
