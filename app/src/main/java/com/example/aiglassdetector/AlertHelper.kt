package com.example.aiglassdetector

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 알림. 시험장은 조용해야 하므로 기본은 진동만, 소리는 선택.
 */
class AlertHelper(context: Context) {

    var soundEnabled = false

    private val tone: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_MUSIC, 90)
    } catch (e: RuntimeException) {
        null
    }

    private val vibrator: Vibrator? = getVibrator(context)

    /** 새 의심 기기 발견 */
    fun alarm() {
        if (soundEnabled) tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 500)
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
    }

    /** 추적 모드의 '삐' 한 번 */
    fun tick() {
        if (soundEnabled) {
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 60)
        } else {
            vibrator?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    fun release() {
        tone?.release()
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
}
