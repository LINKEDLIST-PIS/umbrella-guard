package com.umbrellaguard.app.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import com.umbrellaguard.app.R

/** 알림 채널 두 개 (APP_SPEC 5.4) */
object Notifications {
    const val CH_STATUS = "guard_status"
    const val CH_ALARM = "guard_alarm"
    const val ID_STATUS = 1
    const val ID_ALARM = 2
    const val ID_DISCONNECT = 3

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
     * 경보 알림 (APP_SPEC F-5). 높은 우선순위, 소리·진동, 잠금 화면 표시.
     * 누르면 앱을 열고, "해제" 버튼은 [disarm] 으로 DISARM 을 보낸다.
     */
    fun alarm(context: Context, open: PendingIntent, disarm: PendingIntent): Notification =
        NotificationCompat.Builder(context, CH_ALARM)
            .setSmallIcon(R.drawable.ic_umbrella)
            .setColor(ALARM_COLOR)
            .setContentTitle(context.getString(R.string.alarm_title))
            .setContentText(context.getString(R.string.alarm_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.action_disarm), disarm)
            .build()

    /** 연결 끊김 알림 (APP_SPEC F-6). 경보 채널(높은 우선순위)을 쓴다. 누르면 앱을 연다. */
    fun disconnected(context: Context, open: PendingIntent): Notification =
        NotificationCompat.Builder(context, CH_ALARM)
            .setSmallIcon(R.drawable.ic_umbrella)
            .setColor(ALARM_COLOR)
            .setContentTitle(context.getString(R.string.disconnect_title))
            .setContentText(context.getString(R.string.disconnect_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()

    private const val ALARM_COLOR = 0xFFD9463E.toInt()

    // TODO(F-8): 재시작 안내 알림
}
