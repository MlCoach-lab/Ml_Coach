package com.mlcoach.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

class CoachSpeaker(context: Context) : TextToSpeech.OnInitListener {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var ready = false
    private var lastSpokenText = ""
    private var lastSpokenAtMs = 0L

    init {
        tts = TextToSpeech(appContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale.US)
            ready = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setSpeechRate(1.05f)
        } else {
            ready = false
            Log.w("CoachSpeaker", "TTS init failed: $status")
        }
    }

    fun speakInMatch(text: String, minIntervalMs: Long = 9000L, force: Boolean = false) {
        if (!ready || text.isBlank()) return
        val now = System.currentTimeMillis()
        if (!force && text == lastSpokenText && (now - lastSpokenAtMs) < minIntervalMs * 2) return
        if (!force && (now - lastSpokenAtMs) < minIntervalMs) return

        lastSpokenText = text
        lastSpokenAtMs = now
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "mlc_${now}")
    }

    fun shutdown() {
        ready = false
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
