package com.mlcoach.app

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

class CoachSpeaker(context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var speaking = false
    @Volatile private var lastSpokenMs = 0L
    private val minIntervalMs = 3500L

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready = true
                tts?.setLanguage(Locale.US)
                tts?.setSpeechRate(1.05f)
                tts?.setPitch(1.0f)
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { speaking = true }
            override fun onDone(utteranceId: String?) { speaking = false }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { speaking = false }
        })
    }

    fun speak(text: String) {
        val engine = tts ?: return
        if (!ready) return
        val now = System.currentTimeMillis()
        if (speaking || now - lastSpokenMs < minIntervalMs) return
        lastSpokenMs = now
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
