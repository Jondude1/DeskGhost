package com.jondude.deskghost

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Speaks answers in the Kokoro voice from Obelisk — but only into headphones. With no
 * Bluetooth or wired headphones connected it stays silent, and if they drop mid-sentence
 * it stops at once. Long answers go sentence by sentence so speech starts quickly.
 * If Kokoro can't be reached, the phone's own voice fills in.
 */
class Voice(ctx: Context) {
    private val app = ctx.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val fetch = Executors.newSingleThreadExecutor()
    private val dir = File(app.cacheDir, "voice").apply { mkdirs() }
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private var onDone: (() -> Unit)? = null
    private var gen = 0
    private val ready = ArrayDeque<File>()
    private var player: MediaPlayer? = null
    private var fetching = false

    /** What spoke last: "Kokoro", "phone voice", or why it couldn't. Shown on the info card. */
    var lastEngine = "Kokoro"; private set

    private var ttsReady = false
    private lateinit var tts: TextToSpeech

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            // Headphones gone: cut off right away so nothing ever plays from the speaker.
            if (!headphonesIn() && speaking) { cutOff(); finish() }
        }
    }

    init {
        tts = TextToSpeech(app) { st ->
            if (st == TextToSpeech.SUCCESS) { tts.language = Locale.US; tts.setAudioAttributes(attrs); ttsReady = true }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { main.post { finish() } }
            @Deprecated("old API") override fun onError(id: String?) { main.post { finish() } }
            override fun onStop(id: String?, interrupted: Boolean) {}
        })
        audio.registerAudioDeviceCallback(devices, main)
    }

    fun headphonesIn(): Boolean =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONE_TYPES }

    val speaking get() = player != null || fetching || ready.isNotEmpty() || tts.isSpeaking

    /**
     * Say [text] if headphones are in. Returns true if it's going to speak; [whenDone] runs on
     * the main thread when it finishes or is cut off. Returns false (and never calls back) otherwise.
     */
    fun say(text: String, whenDone: () -> Unit = {}): Boolean {
        if (!headphonesIn()) return false
        val chunks = sentences(spoken(text))
        if (chunks.isEmpty()) return false
        cutOff()
        onDone = whenDone
        val g = ++gen
        fetching = true
        fetch.execute {
            chunks.forEachIndexed { i, chunk ->
                if (g != gen) return@execute
                val bytes = kokoro(chunk)
                if (bytes == null) {
                    // Kokoro's unreachable: the phone voice says whatever hasn't been said yet.
                    val rest = chunks.drop(i).joinToString(" ")
                    main.post { if (g == gen) { fetching = false; fallback(rest) } }
                    return@execute
                }
                val f = File(dir, "g${g}_$i.mp3").apply { writeBytes(bytes) }
                main.post { if (g == gen) { lastEngine = "Kokoro"; ready.addLast(f); if (player == null) playNext() } }
            }
            main.post { if (g == gen) { fetching = false; if (player == null && ready.isEmpty()) finish() } }
        }
        return true
    }

    private fun playNext() {
        val f = ready.removeFirstOrNull() ?: run { if (!fetching) finish(); return }
        if (!headphonesIn()) { cutOff(); finish(); return }
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(attrs)
            mp.setDataSource(f.path)
            mp.setOnCompletionListener { it.release(); f.delete(); if (player === it) { player = null; playNext() } }
            mp.setOnErrorListener { it, _, _ -> it.release(); f.delete(); if (player === it) { player = null; playNext() }; true }
            mp.prepare()
            mp.start()
        } catch (_: Exception) {
            mp.release(); f.delete(); player = null; playNext()
        }
    }

    private fun fallback(text: String) {
        if (!ttsReady || !headphonesIn()) { lastEngine = "Kokoro unreachable"; finish(); return }
        lastEngine = "phone voice (Kokoro unreachable)"
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer")
    }

    /** Blocking. MP3 bytes from Kokoro, or null. */
    private fun kokoro(text: String): ByteArray? = try {
        val c = URL("$KOKORO/audio/speech").openConnection() as HttpURLConnection
        c.connectTimeout = 5_000; c.readTimeout = 30_000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject().put("model", "kokoro").put("voice", KOKORO_VOICE)
            .put("input", text).put("response_format", "mp3").toString()
        c.outputStream.use { it.write(body.toByteArray()) }
        if (c.responseCode in 200..299) c.inputStream.use { it.readBytes() }.takeIf { it.size > 100 } else null
    } catch (_: Exception) { null }

    /** Stop everything now, without running the finished callback. */
    private fun cutOff() {
        gen++
        fetching = false
        ready.forEach { it.delete() }; ready.clear()
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }; player = null
        if (tts.isSpeaking) tts.stop()
    }

    /** Hush without running the finished callback (a new question is starting). */
    fun stop() { onDone = null; cutOff() }

    fun release() {
        audio.unregisterAudioDeviceCallback(devices)
        stop()
        tts.shutdown()
        fetch.shutdownNow()
    }

    private fun finish() {
        val cb = onDone ?: return
        onDone = null
        cb()
    }

    companion object {
        private val HEADPHONE_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            26, // TYPE_BLE_HEADSET (API 31)
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )

        /** Card text as it should sound: no symbols, bullets or links read aloud. */
        fun spoken(text: String): String = text
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*_#`>•]"), "")
            .replace("°F", " degrees").replace("°", " degrees")
            .replace(Regex("\\s*\\n+\\s*"), ". ")
            .replace(Regex("\\.{2,}"), ".")
            .replace(Regex("\\s{2,}"), " ")
            .trim()

        /** Sentence-sized pieces, so the first one can play while the rest are made. */
        fun sentences(text: String): List<String> {
            val out = ArrayList<String>()
            var start = 0
            for (i in text.indices) {
                val c = text[i]
                if ((c == '.' || c == '!' || c == '?') && (i + 1 == text.length || text[i + 1].isWhitespace())) {
                    out.add(text.substring(start, i + 1)); start = i + 1
                }
            }
            out.add(text.substring(start))
            return out.map { it.trim() }.filter { it.isNotEmpty() }
        }
    }
}
