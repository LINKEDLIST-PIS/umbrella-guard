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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.umbrellaguard.app.R
import com.umbrellaguard.app.UmbrellaGuardApp
import com.umbrellaguard.app.notify.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
 * TODO(다음 단계):
 *  - ALARM 수신 시 경보 알림 1 회 + "해제" 액션 -> DISARM 전송 (F-5)
 *  - 끊김 10 초 경고(F-6), 재시작 안내(F-8) 구현 뒤 START_STICKY 로 바꿀지 결정
 *  - DISARMED 가 되면 stopSelf() 할지 결정 (APP_SPEC 5.4)
 */
class GuardService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null
    private var gaveUpJob: Job? = null

    private val client: BleClient get() = (application as UmbrellaGuardApp).bleClient

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        scope.cancel()
        super.onDestroy()
    }

    private fun statusText(s: GuardUiState): String = when {
        s.connection != Connection.CONNECTED -> getString(R.string.status_connecting)
        s.mode == Mode.ALARM -> getString(R.string.status_alarm)
        s.mode == Mode.SETTLING || s.mode == Mode.ARMED -> getString(R.string.status_guarding)
        else -> getString(R.string.status_connected)
    }

    private fun updateStatusNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(Notifications.ID_STATUS, Notifications.status(this, text))
    }

    companion object {
        private const val EXTRA_ADDRESS = "address"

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
