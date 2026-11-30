package com.umbrellaguard.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 페어링(본딩) 진행 단계 */
enum class PairPhase {
    /** 기기가 근처에 있는지 스캔 중 (최대 10 초) */
    SEARCHING,

    /** createBond() 후 결과를 기다리는 중 (최대 30 초) */
    BONDING,
}

/** 페어링 결과 (APP_SPEC 5.3.1, F-1a) */
enum class PairResult {
    SUCCESS,

    /** 10 초 스캔에서 기기를 찾지 못함 -> "기기를 가까이 두고 전원을 확인하세요" */
    NOT_FOUND,

    /** BONDING -> NONE: PIN 틀림 또는 사용자가 취소 -> "PIN을 확인하세요" */
    REJECTED,

    /** 30 초 안에 본딩되지 않음 */
    TIMEOUT,

    /** createBond() 가 바로 실패함 */
    START_FAILED,
    PERMISSION,
    BLUETOOTH_OFF,
}

/**
 * 기기 등록용 본딩 (APP_SPEC 5.3.1-1).
 *
 * 1. 이미 본딩되어 있으면 바로 성공
 * 2. 해당 MAC 필터로 최대 10 초 스캔해 기기가 근처에 있는지 확인
 * 3. createBond(). [pin] 이 있으면(QR 등록) ACTION_PAIRING_REQUEST 에서 setPin() 으로 자동 입력한다.
 *    제조사에 따라 자동 입력이 무시되고 시스템 PIN 창이 뜰 수 있으므로, 화면은 이 동안 PIN 을 보여 준다(대체 흐름).
 * 4. ACTION_BOND_STATE_CHANGED: BONDED 면 성공, BONDING -> NONE 이면 실패. 30 초 넘으면 실패.
 *
 * PIN 은 로그에 남기지 않는다. 호출한 쪽이 끝난 뒤 PIN 배열을 지운다.
 */
@SuppressLint("MissingPermission") // pair() 시작에서 권한을 확인한다
class DevicePairer(context: Context) {

    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter

    suspend fun pair(
        address: String,
        pin: ByteArray?,
        onPhase: (PairPhase) -> Unit,
    ): PairResult = withContext(Dispatchers.Main) {
        if (!hasPermissions()) return@withContext PairResult.PERMISSION
        val a = adapter?.takeIf { it.isEnabled } ?: return@withContext PairResult.BLUETOOTH_OFF
        val device = a.getRemoteDevice(address)
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            BleLog.evt("페어링: 이미 본딩된 기기 $address")
            return@withContext PairResult.SUCCESS
        }

        onPhase(PairPhase.SEARCHING)
        BleLog.evt("페어링: 기기 찾는 중 $address (최대 ${Hm10.SCAN_TIMEOUT_MS / 1000}초)")
        if (!findNearby(a, address)) {
            BleLog.err("페어링: 기기를 찾지 못함 $address")
            return@withContext PairResult.NOT_FOUND
        }

        onPhase(PairPhase.BONDING)
        bond(device, pin)
    }

    private suspend fun findNearby(a: BluetoothAdapter, address: String): Boolean {
        val scanner = a.bluetoothLeScanner ?: return false
        val found = CompletableDeferred<Boolean>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                found.complete(true)
            }

            override fun onScanFailed(errorCode: Int) {
                BleLog.err("페어링: 스캔 실패 code=$errorCode")
                found.complete(false)
            }
        }
        val filter = ScanFilter.Builder().setDeviceAddress(address).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, callback)
        return try {
            withTimeoutOrNull(Hm10.SCAN_TIMEOUT_MS) { found.await() } ?: false
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    private suspend fun bond(device: BluetoothDevice, pin: ByteArray?): PairResult {
        val result = CompletableDeferred<PairResult>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val d = IntentCompat.getParcelableExtra(
                    intent,
                    BluetoothDevice.EXTRA_DEVICE,
                    BluetoothDevice::class.java,
                )
                if (d?.address != device.address) return
                when (intent.action) {
                    BluetoothDevice.ACTION_PAIRING_REQUEST -> onPairingRequest(d, intent)
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                        val prev = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                        if (state == BluetoothDevice.BOND_BONDED) {
                            result.complete(PairResult.SUCCESS)
                        } else if (state == BluetoothDevice.BOND_NONE && prev == BluetoothDevice.BOND_BONDING) {
                            result.complete(PairResult.REJECTED)
                        }
                    }
                }
            }

            private fun onPairingRequest(d: BluetoothDevice, intent: Intent) {
                val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR)
                if (pin == null || variant != BluetoothDevice.PAIRING_VARIANT_PIN) {
                    BleLog.evt("페어링 요청(variant=$variant) - 시스템 창에서 PIN 입력")
                    return
                }
                val ok = runCatching { d.setPin(pin) }.getOrDefault(false)
                if (ok) {
                    BleLog.evt("페어링 요청 - PIN 자동 입력함")
                    // 시스템 PIN 창을 띄우지 않게 한다. 기기에 따라 무시될 수 있다(그때는 화면의 PIN 을 보고 입력).
                    if (isOrderedBroadcast) abortBroadcast()
                } else {
                    BleLog.err("페어링 요청 - PIN 자동 입력 실패, 시스템 창에서 입력 필요")
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            // 시스템 설정 앱보다 먼저 받아야 PIN 창 없이 자동 입력할 수 있다 (APP_SPEC 5.3.1)
            priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
        }
        // 두 방송 모두 블루투스 시스템만 보낼 수 있는 보호된 방송이다 (BleClient 의 리시버와 같은 이유로 EXPORTED)
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            BleLog.evt("페어링: createBond ${device.address}" + if (pin != null) " (PIN 자동 입력)" else " (시스템 창 입력)")
            if (!device.createBond()) {
                return if (device.bondState == BluetoothDevice.BOND_BONDED) {
                    PairResult.SUCCESS
                } else {
                    BleLog.err("페어링: createBond 시작 실패")
                    PairResult.START_FAILED
                }
            }
            val r = withTimeoutOrNull(BOND_TIMEOUT_MS) { result.await() } ?: PairResult.TIMEOUT
            if (r == PairResult.SUCCESS) BleLog.evt("페어링 성공") else BleLog.err("페어링 실패: $r")
            return r
        } finally {
            appContext.unregisterReceiver(receiver)
        }
    }

    private fun hasPermissions(): Boolean = BleClient.requiredPermissions().all {
        ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
    }

    private companion object {
        /** APP_SPEC 5.3.1: 30 초 안에 본딩되지 않으면 실패 */
        const val BOND_TIMEOUT_MS = 30_000L
    }
}
