package com.example.ui.screens

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.example.R
import com.example.utils.AppPreferences

/**
 * Plays the intro sound, timed to [LaunchAnimationScreen], on the first launch only.
 * Stays quiet when the phone is on silent or vibrate, in a call, or already playing audio.
 */
class LaunchSoundPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var isStopping = false

    /** The first launch counts as used even if the sound had to stay quiet, so it never surprises the user later. */
    fun playOnFirstLaunch() {
        val preferences = AppPreferences(appContext)
        if (preferences.isLaunchSoundHandled) return
        preferences.isLaunchSoundHandled = true

        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (!canPlay(audio.ringerMode, audio.mode, audio.isMusicActive)) return

        // A missing or busy audio device must never hold up the launch.
        runCatching {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            player = MediaPlayer.create(appContext, R.raw.yosan_launch, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)
            player?.setOnCompletionListener { release() }
            player?.start()
        }.onFailure { release() }
    }

    /** Fades out quickly, because cutting a bass note dead makes an audible click. Safe to call repeatedly. */
    fun stop() {
        if (player == null || isStopping) return
        isStopping = true
        for (step in 1..FADE_STEPS) {
            handler.postDelayed({
                val volume = 1f - step.toFloat() / FADE_STEPS
                runCatching { player?.setVolume(volume, volume) }
                if (step == FADE_STEPS) release()
            }, step * FADE_STEP_MS)
        }
    }

    private fun release() {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.release() }
        player = null
        isStopping = false
    }

    companion object {
        private const val FADE_STEPS = 8
        private const val FADE_STEP_MS = 15L

        internal fun canPlay(ringerMode: Int, audioMode: Int, isMusicActive: Boolean): Boolean =
            ringerMode == AudioManager.RINGER_MODE_NORMAL &&
                audioMode == AudioManager.MODE_NORMAL &&
                !isMusicActive
    }
}
