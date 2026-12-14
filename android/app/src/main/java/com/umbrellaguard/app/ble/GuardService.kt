package com.umbrellaguard.app.ble

import android.Manifest
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.umbrellaguard.app.R
import com.umbrellaguard.app.UmbrellaGuardApp
import com.umbrellaguard.app.notify.AlarmVibrator
import com.umbrellaguard.app.notify.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import android.app.PendingIntent
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/**
 * 연결을 유지하는 동안 실행되는 Foreground Service (APP_SPEC 5.4, F-7).
 *
 * BleClient 는 앱에 하나만 있고(UmbrellaGuardApp.bleClient), 이 서비스는
 * 앱이 백그라운드로 가거나 화면이 꺼져도 프로세스와 연결이 살아 있게 붙잡아 두는 역할을 한다.
 * 상태 알림 문구는 BleClient 상태에 따라 바뀐다("기기 연결 확인 중" -> "연결됨" -> "우산 보관 중").
 *
 * 시작: [start] (BLUETOOTH_CONNECT 권한이 있을 때만), 중지: [stop]
 * BleClient 가 복구 불가 오류로 재연결을 포기하면([BleClient.gaveUp]) 스스로 멈춘다.
 *
 * 경보 알림(F-5): 앱이 백그라운드일 때 경보가 나면 알림 1 회 + "해제" 액션 -> DISARM 전송 ([watchAlarm])
 *
 * 연결 끊김 알림(F-6): 보호 중 10 초 넘게 끊기면 알림, 다시 연결되면 닫음 ([watchDisconnect])
 *
 * 재시작 안내(F-8): 해제를 누르지 않았는데 보호 중에서 해제 상태로 바뀌면 알림 ([watchRestart])
 *
 * TODO(다음 단계):
 *  - START_STICKY 로 바꿀지 결정 (시스템이 재시작한 서비스는 주소를 모름)
 *  - DISARMED 가 되면 stopSelf() 할지 결정 (APP_SPEC 5.4)
 */
class GuardService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null
    private var gaveUpJob: Job? = null
    private var alarmJob: Job? = null
    private var disconnectJob: Job? = null
    private var restartJob: Job? = null
    private val vibrator by lazy { AlarmVibrator(this) }

    private val client: BleClient get() = (application as UmbrellaGuardApp).bleClient

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 경보 알림의 "해제" 버튼 (F-5). 알림은 기기가 STATE:DISARMED 를 보내면 닫는다.
        if (intent?.action == ACTION_DISARM) {
            BleLog.evt("경보 알림에서 해제 요청")
            vibrator.stop()
            client.send(Command.DISARM)
            if (watchJob == null) stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!hasConnectPermission(this)) {
            BleLog.err("BLUETOOTH_CONNECT 권한 없음 - 서비스를 시작하지 않음")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // 실제 연결과 STATE 를 확인하기 전이므로 "보관 중" 이 아니라 "연결 확인 중" 으로 시작한다.
        val notification = Notifications.status(this, getString(R.string.status_connecting))
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(this, Notifications.ID_STATUS, notification, type)

        if (watchJob == null) {
            watchJob = scope.launch {
                client.state
                    .map { statusText(it) }
                    .distinctUntilChanged()
                    .collect { text -> updateStatusNotification(text) }
            }
        }
        if (alarmJob == null) alarmJob = scope.launch { watchAlarm() }
        if (disconnectJob == null) disconnectJob = scope.launch { watchDisconnect() }
        if (restartJob == null) restartJob = scope.launch { watchRestart() }
        if (gaveUpJob == null) {
            // 복구 불가 오류(본딩 없음, 인증 오류 등)로 BleClient 가 재연결을 포기하면 서비스도 멈춘다.
            // 그대로 두면 "기기 연결 확인 중" 알림이 계속 떠 있다.
            // UNDISPATCHED: 아래 connect() 보다 먼저 구독해서, 연결 직후 나는 오류(NOT_BONDED)도 놓치지 않는다.
            gaveUpJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                client.gaveUp.collect { error ->
                    BleLog.evt("복구 불가 오류($error) -> 서비스 중지")
                    stopSelf()
                }
            }
        }

        intent?.getStringExtra(EXTRA_ADDRESS)?.let { client.connect(it) }

        // START_STICKY 로 재시작되면 연결이 없는데도 알림만 떠 있게 된다.
        // 재연결과 F-8(재시작 안내)을 구현하기 전까지는 재시작하지 않는다.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        vibrator.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun statusText(s: GuardUiState): String = when {
        s.connection != Connection.CONNECTED -> getString(R.string.status_connecting)
        s.mode == Mode.ALARM -> getString(R.string.status_alarm)
        s.mode == Mode.SETTLING || s.mode == Mode.ARMED -> getString(R.string.status_guarding)
        else -> getString(R.string.status_connected)
    }

    /**
     * 경보 알림 (F-5): 앱이 백그라운드일 때 경보가 나면 한 번만 띄운다.
     * - 경보 중에 앱을 백그라운드로 보내도 그때 한 번 띄운다.
     * - 기기가 경보가 아닌 상태(해제, 보호 중)를 알려 오면 닫는다.
     * - 연결이 끊겨 상태를 모르면(우산을 들고 멀어진 경우 등) 알림을 그대로 둔다.
     */
    private suspend fun watchAlarm() {
        val app = application as UmbrellaGuardApp
        var notified = false
        val alarm = client.state
            .mapNotNull { s ->
                when {
                    s.mode == Mode.ALARM -> true
                    s.connection == Connection.CONNECTED && s.mode != null -> false
                    else -> null
                }
            }
            .distinctUntilChanged()
        combine(alarm, app.foreground) { a, fg -> a to fg }.collectLatest { (inAlarm, foreground) ->
            if (!inAlarm) {
                notified = false
                vibrator.stop()
                notifications().cancel(Notifications.ID_ALARM)
                return@collectLatest
            }
            // 진동은 앱이 화면에 있든 없든 해제할 때까지 계속
            vibrator.start()
            if (!foreground && !notified) {
                // 화면 회전처럼 잠깐 Activity 가 멈추는 경우는 무시한다
                delay(BACKGROUND_SETTLE_MILLIS)
                showAlarmNotification()
                notified = true
            }
        }
    }

    private fun showAlarmNotification() {
        if (!canNotify("경보")) return
        val disarm = PendingIntent.getService(
            this, 1,
            Intent(this, GuardService::class.java).setAction(ACTION_DISARM),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        notifications().notify(Notifications.ID_ALARM, Notifications.alarm(this, openAppIntent(), disarm))
        BleLog.evt("경보 알림 표시")
    }

    /**
     * 연결 끊김 알림 (F-6): 보호 중(준비 중·보호 중·경보)에 연결이 끊기고
     * [DISCONNECT_WARN_MILLIS] 안에 다시 연결되지 않으면 띄운다. 다시 연결되면 닫는다.
     * 해제 상태에서 끊긴 경우는 알리지 않는다. 재연결 자체는 BleClient 가 한다.
     */
    private suspend fun watchDisconnect() {
        var guarding = false
        scope.launch {
            // 마지막으로 연결돼 있을 때의 모드를 기억한다 (끊기면 모드를 알 수 없으므로)
            client.state.collect { s ->
                if (s.connection == Connection.CONNECTED && s.mode != null) guarding = s.mode != Mode.DISARMED
            }
        }
        client.state
            .map { it.connection == Connection.CONNECTED }
            .distinctUntilChanged()
            .collectLatest { connected ->
                if (connected) {
                    notifications().cancel(Notifications.ID_DISCONNECT)
                    return@collectLatest
                }
                if (!guarding) return@collectLatest
                delay(DISCONNECT_WARN_MILLIS)
                if (guarding && canNotify("연결 끊김")) {
                    notifications().notify(Notifications.ID_DISCONNECT, Notifications.disconnected(this, openAppIntent()))
                    BleLog.evt("연결 끊김 알림 표시")
                }
            }
    }

    /**
     * 재시작 안내 (F-8, APP_SPEC 3.4): 기기는 재부팅하면 항상 DISARMED 로 시작한다.
     * 그래서 사용자가 해제(DISARM)를 보내지 않았는데 보호 중(준비 중·보호 중·경보)에서
     * DISARMED 로 바뀌면 기기가 재시작된 것으로 보고 알린다.
     * - 전원을 완전히 끈 경우: 끊겼다가 다시 연결된 뒤 STATUS 응답으로 DISARMED 를 받음
     * - 아두이노만 리셋된 경우: 연결이 유지된 채 펌웨어가 부팅하며 STATE:DISARMED 를 보냄
     * 앱에서(알림의 "해제" 포함) DISARM 을 보낸 직후 [USER_DISARM_WINDOW_MILLIS] 안의 해제는 제외한다.
     * 다시 보호를 시작하면 알림을 닫는다.
     */
    private suspend fun watchRestart() {
        var guarding = false
        var userDisarmAt = Long.MIN_VALUE / 2
        client.state.collect { s ->
            val now = SystemClock.elapsedRealtime()
            if (s.pendingCommand == Command.DISARM) userDisarmAt = now
            // 끊긴 동안이나 모드를 모를 때는 마지막으로 연결돼 있을 때의 모드를 그대로 둔다
            if (s.connection != Connection.CONNECTED || s.mode == null) return@collect
            val nowGuarding = s.mode != Mode.DISARMED
            if (nowGuarding) {
                notifications().cancel(Notifications.ID_RESTART)
            } else if (guarding && now - userDisarmAt > USER_DISARM_WINDOW_MILLIS) {
                BleLog.evt("해제 요청 없이 DISARMED -> 기기 재시작으로 판단")
                if (canNotify("재시작")) {
                    notifications().notify(Notifications.ID_RESTART, Notifications.restarted(this, openAppIntent()))
                }
            }
            guarding = nowGuarding
        }
    }

    private fun canNotify(what: String): Boolean {
        val ok = NotificationManagerCompat.from(this).areNotificationsEnabled()
        if (!ok) BleLog.err("알림 권한이 없어 $what 알림을 띄우지 못함")
        return ok
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        packageManager.getLaunchIntentForPackage(packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notifications() = getSystemService(NotificationManager::class.java)

    private fun updateStatusNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(Notifications.ID_STATUS, Notifications.status(this, text))
    }

    companion object {
        private const val EXTRA_ADDRESS = "address"
        private const val ACTION_DISARM = "com.umbrellaguard.app.action.DISARM"
        private const val BACKGROUND_SETTLE_MILLIS = 700L
        private const val DISCONNECT_WARN_MILLIS = 10_000L  // APP_SPEC F-6: 10 초
        // DISARM 전송부터 STATE:DISARMED 수신까지 (1 초 무응답 시 재전송 1 회를 넉넉히 포함)
        private const val USER_DISARM_WINDOW_MILLIS = 5_000L

        /** 서비스를 시작하고 [address] 기기에 연결한다. 권한이 없으면 시작하지 않고 false. */
        fun start(context: Context, address: String): Boolean {
            if (!hasConnectPermission(context)) {
                BleLog.err("BLUETOOTH_CONNECT 권한 없음 - 서비스를 시작하지 않음")
                return false
            }
            val intent = Intent(context, GuardService::class.java).putExtra(EXTRA_ADDRESS, address)
            ContextCompat.startForegroundService(context, intent)
            return true
        }

        /** 연결을 끊고 서비스를 멈춘다. */
        fun stop(context: Context) {
            (context.applicationContext as UmbrellaGuardApp).bleClient.disconnect()
            context.stopService(Intent(context, GuardService::class.java))
        }

        private fun hasConnectPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
    }
}
