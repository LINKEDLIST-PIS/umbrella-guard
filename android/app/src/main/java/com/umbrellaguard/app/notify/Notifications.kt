package com.umbrellaguard.app.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import com.umbrellaguard.app.R

/**
 * 알림 채널 (APP_SPEC 5.4)
 * - [CH_STATUS]: 연결 유지 상태 (조용히)
 * - [CH_THEFT]: 도난 경보. 소리·진동은 [AlarmAlert] 가 해제할 때까지 직접 울리므로 채널은 조용히 화면에만 띄운다.
 * - [CH_ALARM]: 연결 끊김·재시작 경고. 시스템 기본 알림음과 진동이 한 번, 휴대폰 모드를 따른다.
 */
object Notifications {
    const val CH_STATUS = "guard_status"
    const val CH_THEFT = "guard_theft"
    const val CH_ALARM = "guard_alarm"  // 이미 설치된 앱의 채널 설정을 유지하려고 ID 는 그대로 둔다
    const val ID_STATUS = 1
    const val ID_ALARM = 2
    const val ID_DISCONNECT = 3
    const val ID_RESTART = 4

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CH_STATUS,
                context.getString(R.string.channel_status),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CH_THEFT,
                context.getString(R.string.channel_theft),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            },
        )
        // 이름은 다시 만들 때 바뀌지만, 소리·진동 설정은 처음 만들 때 값이 남는다
        nm.createNotificationChannel(
            NotificationChannel(
                CH_ALARM,
                context.getString(R.string.channel_alarm),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                enableVibration(true)
            },
        )
    }

    /** Foreground Service 상태 알림 (예: "우산 보호 중") */
    fun status(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, CH_STATUS)
            .setSmallIcon(R.drawable.ic_umbrella)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .build()

    /**
     * 경보 알림 (APP_SPEC F-5). 높은 우선순위, 잠금 화면 표시. 소리·진동은 [AlarmAlert] 가 맡는다.
     * 누르면 앱을 열고, "해제" 버튼은 [disarm] 으로 DISARM 을 보낸다.
     */
    fun alarm(context: Context, open: PendingIntent, disarm: PendingIntent): Notification =
        NotificationCompat.Builder(context, CH_THEFT)
            .setSmallIcon(R.drawable.ic_umbrella)
            .setColor(ALARM_COLOR)
            .setContentTitle(context.getString(R.string.alarm_title))
            .setContentText(context.getString(R.string.alarm_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.action_disarm), disarm)
            .build()

    /** 연결 끊김 알림 (APP_SPEC F-6). 경고 채널(높은 우선순위)을 쓴다. 누르면 앱을 연다. */
    fun disconnected(context: Context, open: PendingIntent): Notification =
        warning(context, open, R.string.disconnect_title, R.string.disconnect_text)

    /** 기기 재시작 안내 (APP_SPEC F-8, 3.4). 끊김 알림과 같은 모양. */
    fun restarted(context: Context, open: PendingIntent): Notification =
        warning(context, open, R.string.restart_title, R.string.restart_text)

    private fun warning(context: Context, open: PendingIntent, title: Int, text: Int): Notification =
        NotificationCompat.Builder(context, CH_ALARM)
            .setSmallIcon(R.drawable.ic_umbrella)
            .setColor(ALARM_COLOR)
            .setContentTitle(context.getString(title))
            .setContentText(context.getString(text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(text)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()

    private const val ALARM_COLOR = 0xFFD9463E.toInt()
}
