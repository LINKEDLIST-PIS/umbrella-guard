package com.umbrellaguard.app

import android.app.Application
import com.umbrellaguard.app.ble.BleClient
import com.umbrellaguard.app.notify.Notifications

class UmbrellaGuardApp : Application() {

    /** 앱 전체에서 하나만 쓰는 BLE 연결. GuardService 와 화면이 함께 쓴다. */
    val bleClient: BleClient by lazy { BleClient(this) }

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }
}
