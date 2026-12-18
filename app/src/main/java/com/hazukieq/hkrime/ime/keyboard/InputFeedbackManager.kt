package com.hazukieq.hkrime.ime.keyboard

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import com.hazukieq.hkrime.data.AppPrefs
import kotlin.math.ln

/**
 * Manage the key press effects, such as vibration and sound.
 */
class InputFeedbackManager(
    private val ims: InputMethodService
) {
    private val prefs: AppPrefs = AppPrefs.defaultInstance()

    private var vibrator: Vibrator? = null
    private var audioManager: AudioManager? = null

    init {
        try {
            vibrator = ims.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            audioManager = ims.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        } catch (e: Exception) {
            timber.log.Timber.w(e, "InputFeedbackManager init failed")
        }
    }

    /**
     * Makes a key press vibration if the user has this feature enabled in the preferences.
     */
    fun keyPressVibrate() {
        if (prefs.keyboard.vibrationEnabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(
                    VibrationEffect.createOneShot(
                        DEFAULT_VIBRATION_DURATION_MS,
                        VibrationEffect.DEFAULT_AMPLITUDE,
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(DEFAULT_VIBRATION_DURATION_MS)
            }
        }
    }

    /**
     * Makes a key press sound if the user has this feature enabled in the preferences.
     */
    fun keyPressSound(keyCode: Int? = null) {
        if (prefs.keyboard.soundEnabled) {
            val soundVolume = prefs.keyboard.soundVolume
            if (soundVolume != 0) {
                val effect = when (keyCode) {
                    KeyEvent.KEYCODE_SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                    KeyEvent.KEYCODE_DEL -> AudioManager.FX_KEYPRESS_DELETE
                    KeyEvent.KEYCODE_ENTER -> AudioManager.FX_KEYPRESS_RETURN
                    else -> AudioManager.FX_KEYPRESS_STANDARD
                }
                val volume = if (soundVolume < 0) {
                    -1f
                } else {
                    (1 - (ln((101.0 - soundVolume.coerceAtMost(100))) / ln(101.0))).toFloat()
                }
                audioManager?.playSoundEffect(effect, volume)
            }
        }
    }

    fun destroy() {
        vibrator = null
        audioManager = null
    }

    companion object {
        private const val DEFAULT_VIBRATION_DURATION_MS = 10L
    }
}
