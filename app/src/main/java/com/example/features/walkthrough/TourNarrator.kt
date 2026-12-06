package com.example.features.walkthrough

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Voice-over for the tours, using the phone's own text-to-speech: nothing is downloaded or sent
 * anywhere, and it plays at media volume. Prefers an Indian English voice, then any English one,
 * and the best-sounding voice of that language already on the phone (never a network voice,
 * which would send the text off the phone). A touch brisker and brighter than the default,
 * so the tour sounds upbeat.
 * When text-to-speech is missing or fails, [isAvailable] stays false and the tour runs silently
 * with its captions.
 */
class TourNarrator(context: Context, private val onSpeakingChanged: (Boolean) -> Unit = {}) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null

    var isAvailable = false
        private set

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            val engine = tts
            if (status == TextToSpeech.SUCCESS && engine != null) {
                val locale = listOf(Locale("en", "IN"), Locale.UK, Locale.US, Locale.ENGLISH)
                    .firstOrNull { engine.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
                if (locale != null) {
                    engine.setLanguage(locale)
                    pickBestLocalVoice(engine, locale)
                    engine.setSpeechRate(SPEECH_RATE)
                    engine.setPitch(SPEECH_PITCH)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            Log.d(TAG, "Narration started: $utteranceId")
                            onSpeakingChanged(true)
                        }
                        override fun onDone(utteranceId: String?) {
                            Log.d(TAG, "Narration finished: $utteranceId")
                            onSpeakingChanged(false)
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            Log.w(TAG, "Narration failed: $utteranceId")
                            onSpeakingChanged(false)
                        }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            onSpeakingChanged(false)
                        }
                    })
                    ready = true
                    isAvailable = true
                    Log.d(TAG, "Text-to-speech ready (${locale.toLanguageTag()})")
                    pending?.let { speak(it, "pending") }
                    pending = null
                    return@TextToSpeech
                }
            }
            Log.w(TAG, "Text-to-speech unavailable (status $status); the tour continues with captions only")
        }
    }

    /** Speaks [text], replacing whatever was being said. Queued until the engine is ready. */
    fun speak(text: String, utteranceId: String) {
        val engine = tts ?: return
        if (!ready) {
            pending = text
            return
        }
        val params = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC) }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
    }

    fun stop() {
        pending = null
        if (ready) tts?.stop()
        onSpeakingChanged(false)
    }

    fun shutdown() {
        pending = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun pickBestLocalVoice(engine: TextToSpeech, locale: Locale) {
        val best = runCatching { engine.voices }.getOrNull().orEmpty()
            .filter {
                it.locale.language == locale.language &&
                    (locale.country.isEmpty() || it.locale.country == locale.country) &&
                    !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
            }
            .maxWithOrNull(compareBy<android.speech.tts.Voice>({ it.quality }, { -it.latency }))
        if (best != null) {
            engine.voice = best
            Log.d(TAG, "Voice: ${best.name} (quality ${best.quality})")
        }
    }

    companion object {
        const val TAG = "YosanTour"
        /** Slightly quicker and brighter than normal speech, for an upbeat tour. */
        const val SPEECH_RATE = 1.08f
        const val SPEECH_PITCH = 1.1f
    }
}
