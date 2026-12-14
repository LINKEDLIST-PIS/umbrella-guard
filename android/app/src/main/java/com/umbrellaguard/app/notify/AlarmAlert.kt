package com.umbrellaguard.app.notify

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.ContextCompat
import com.umbrellaguard.app.ble.BleLog
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * 도난 경보의 소리와 진동: 해제([stop])할 때까지 반복한다. 휴대폰 모드를 따른다.
 *
 * 소리는 우산 부저와 같은 리듬(0.2초 울림, 0.2초 쉼, 펌웨어 BEEP_ON_MS/BEEP_OFF_MS)의 비프음을
 * 앱이 직접 만들어 반복 재생한다. 소리 파일이 없다.
 *
 * | 휴대폰 모드 | 소리 | 진동 |
 * |---|---|---|
 * | 소리 | 비프음 반복 (벨소리 볼륨) | 반복 |
 * | 진동 | 없음 | 반복 |
 * | 무음, 방해 금지 | 없음 | 없음 |
 *
 * 경보 중에 모드를 바꾸면 바로 따라간다. 화면 알림은 모드와 상관없이 [Notifications.alarm] 이 띄운다.
 */
class AlarmAlert(context: Context) {

    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Vibrator::class.java)
        }

    private var player: AudioTrack? = null
    private var vibrating = false

    var running = false
        private set

    private val modeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (running) apply()
        }
    }

    fun start() {
        if (running) return
        running = true
        val filter = IntentFilter().apply {
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        ContextCompat.registerReceiver(appContext, modeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        apply()
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { appContext.unregisterReceiver(modeReceiver) }
        setSound(false)
        setVibration(false)
    }

    /** 지금 휴대폰 모드에 맞춰 소리와 진동을 켜고 끈다. */
    private fun apply() {
        val dnd = notificationManager.currentInterruptionFilter.let {
            it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
        val mode = if (dnd) AudioManager.RINGER_MODE_SILENT else audio.ringerMode
        BleLog.evt("경보 소리/진동: 휴대폰 모드 ${modeName(mode)}")
        setSound(mode == AudioManager.RINGER_MODE_NORMAL)
        setVibration(mode == AudioManager.RINGER_MODE_NORMAL || mode == AudioManager.RINGER_MODE_VIBRATE)
    }

    private fun setSound(on: Boolean) {
        if (!on) {
            player?.run { runCatching { stop() }; release() }
            player = null
            return
        }
        if (player != null) return
        player = try {
            val pcm = beepCycle()
            AudioTrack.Builder()
                .setAudioAttributes(SOUND_ATTRIBUTES)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
                .apply {
                    write(pcm, 0, pcm.size)
                    setLoopPoints(0, pcm.size, -1)  // 해제할 때까지 무한 반복
                    play()
                }
        } catch (e: Exception) {
            BleLog.err("경보음 재생 실패: ${e.message}")
            null
        }
    }

    private fun setVibration(on: Boolean) {
        val v = vibrator ?: return
        if (!on) {
            if (vibrating) v.cancel()
            vibrating = false
            return
        }
        if (vibrating || !v.hasVibrator()) return
        // 0.8초 진동, 0.4초 쉼을 처음(인덱스 0)부터 계속 반복
        val effect = VibrationEffect.createWaveform(PATTERN, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
        vibrating = true
    }

    private fun modeName(mode: Int) = when (mode) {
        AudioManager.RINGER_MODE_NORMAL -> "소리"
        AudioManager.RINGER_MODE_VIBRATE -> "진동"
        else -> "무음"
    }

    private companion object {
        val PATTERN = longArrayOf(0, 800, 400)

        // 벨소리 용도: 벨소리 볼륨을 따른다. 소리 모드일 때만 재생하므로 알람 용도(무음 무시)는 쓰지 않는다.
        val SOUND_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        const val SAMPLE_RATE = 44_100
        const val BEEP_HZ = 2_400.0       // 압전 부저와 비슷한 높이
        const val BEEP_ON_MS = 200        // 펌웨어 BEEP_ON_MS 와 같게
        const val BEEP_OFF_MS = 200       // 펌웨어 BEEP_OFF_MS 와 같게
        const val FADE_MS = 5             // 켜고 끌 때 딸깍 소리가 나지 않게
        const val AMPLITUDE = 0.8

        /** 비프음 한 주기(울림 + 쉼)의 16비트 PCM. 반복 재생하면 부저와 같은 리듬이 된다. */
        fun beepCycle(): ShortArray {
            val on = SAMPLE_RATE * BEEP_ON_MS / 1000
            val total = SAMPLE_RATE * (BEEP_ON_MS + BEEP_OFF_MS) / 1000
            val fade = SAMPLE_RATE * FADE_MS / 1000
            return ShortArray(total) { i ->
                if (i >= on) return@ShortArray 0
                val envelope = min(1.0, min(i, on - 1 - i).toDouble() / fade)
                val sample = sin(2 * PI * BEEP_HZ * i / SAMPLE_RATE) * AMPLITUDE * envelope
                (sample * Short.MAX_VALUE).toInt().toShort()
            }
        }
    }
}
