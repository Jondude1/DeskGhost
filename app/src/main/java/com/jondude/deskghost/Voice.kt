package com.jondude.deskghost

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Speaks answers — but only into headphones. If no Bluetooth or wired headphones are
 * connected to this phone it stays silent, and if they drop mid-sentence it stops at once.
 */
class Voice(ctx: Context) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var onDone: (() -> Unit)? = null
    private lateinit var tts: TextToSpeech
    private fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            ready = true
        }
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            // Headphones gone: cut off right away so nothing ever plays from the speaker.
            if (!headphonesIn() && tts.isSpeaking) tts.stop()
        }
    }

    init {
        tts = TextToSpeech(ctx.applicationContext) { onInit(it) }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = finish()
            @Deprecated("old API") override fun onError(id: String?) = finish()
            override fun onStop(id: String?, interrupted: Boolean) = finish()
        })
        audio.registerAudioDeviceCallback(devices, main)
    }

    fun headphonesIn(): Boolean =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADPHONE_TYPES }

    /**
     * Say [text] if headphones are in. Returns true if it's speaking; [whenDone] runs on the
     * main thread when it finishes or is cut off. Returns false (and never calls back) otherwise.
     */
    fun say(text: String, whenDone: () -> Unit = {}): Boolean {
        if (!ready || !headphonesIn()) return false
        val clean = spoken(text)
        if (clean.isBlank()) return false
        onDone = whenDone
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "answer")
        return true
    }

    val speaking get() = tts.isSpeaking

    /** Hush without running the finished callback (a new question is starting). */
    fun stop() { onDone = null; if (tts.isSpeaking) tts.stop() }

    fun release() {
        audio.unregisterAudioDeviceCallback(devices)
        onDone = null
        tts.stop(); tts.shutdown()
    }

    private fun finish() {
        val cb = onDone ?: return
        onDone = null
        main.post(cb)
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
    }
}
