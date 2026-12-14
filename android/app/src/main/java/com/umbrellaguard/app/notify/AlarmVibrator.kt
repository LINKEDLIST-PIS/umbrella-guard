package com.umbrellaguard.app.notify

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 경보 진동: 해제할 때까지 반복한다.
 * 경보용(USAGE_ALARM)으로 울려서 앱이 백그라운드이거나 화면이 꺼져 있어도 이어진다.
 */
class AlarmVibrator(context: Context) {

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    var running = false
        private set

    fun start() {
        val v = vibrator ?: return
        if (running || !v.hasVibrator()) return
        // 0.8초 진동, 0.4초 쉼을 처음(인덱스 0)부터 계속 반복
        val effect = VibrationEffect.createWaveform(PATTERN, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
        running = true
    }

    fun stop() {
        if (!running) return
        vibrator?.cancel()
        running = false
    }

    private companion object {
        val PATTERN = longArrayOf(0, 800, 400)
    }
}
