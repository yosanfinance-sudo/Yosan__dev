package com.example

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.example.ui.screens.LaunchSoundPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaunchSoundPlayerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @After
    fun tearDown() = ShadowMediaPlayer.setCreateListener(null)

    @Test
    fun canPlay_onlyWithNormalRingerNoCallAndNoMusic() {
        val normal = AudioManager.RINGER_MODE_NORMAL
        assertTrue(LaunchSoundPlayer.canPlay(normal, AudioManager.MODE_NORMAL, false))

        assertFalse(LaunchSoundPlayer.canPlay(AudioManager.RINGER_MODE_SILENT, AudioManager.MODE_NORMAL, false))
        assertFalse(LaunchSoundPlayer.canPlay(AudioManager.RINGER_MODE_VIBRATE, AudioManager.MODE_NORMAL, false))
        assertFalse(LaunchSoundPlayer.canPlay(normal, AudioManager.MODE_IN_CALL, false))
        assertFalse(LaunchSoundPlayer.canPlay(normal, AudioManager.MODE_IN_COMMUNICATION, false))
        assertFalse(LaunchSoundPlayer.canPlay(normal, AudioManager.MODE_RINGTONE, false))
        assertFalse(LaunchSoundPlayer.canPlay(normal, AudioManager.MODE_NORMAL, true))
    }

    @Test
    fun soundPlaysOnEveryStartup() {
        var playersCreated = 0
        ShadowMediaPlayer.setCreateListener { _, _ -> playersCreated++ }

        LaunchSoundPlayer(context).play()
        assertEquals(1, playersCreated)

        LaunchSoundPlayer(context).play()
        assertEquals(2, playersCreated)
    }

    @Test
    fun silentStartupStaysQuietButTheNextOnePlays() {
        var playersCreated = 0
        ShadowMediaPlayer.setCreateListener { _, _ -> playersCreated++ }
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        LaunchSoundPlayer(context).play()
        assertEquals(0, playersCreated)

        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        LaunchSoundPlayer(context).play()
        assertEquals(1, playersCreated)
    }

    @Test
    fun stopIsHarmlessWhenRepeatedOrNeverStarted() {
        val sound = LaunchSoundPlayer(context)
        sound.stop()
        sound.play()
        sound.stop()
        sound.stop()
    }
}
