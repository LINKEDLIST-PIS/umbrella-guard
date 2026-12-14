package com.umbrellaguard.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.umbrellaguard.app.ble.BleClient
import com.umbrellaguard.app.notify.Notifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class UmbrellaGuardApp : Application() {

    /** 앱 전체에서 하나만 쓰는 BLE 연결. GuardService 와 화면이 함께 쓴다. */
    val bleClient: BleClient by lazy { BleClient(this) }

    private val _foreground = MutableStateFlow(false)

    /** 앱 화면이 사용자에게 보이는지. 경보 알림은 백그라운드일 때만 띄운다. */
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) {
                started++
                _foreground.value = true
            }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                _foreground.value = started > 0
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
