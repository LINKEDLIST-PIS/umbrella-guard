package com.umbrellaguard.simulator

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import kotlin.math.min

/** 시뮬레이터 화면 상태 */
data class SimState(
    val running: Boolean = false,
    val advertising: Boolean = false,
    /** 연결된 폰 주소. 없으면 null */
    val central: String? = null,
    /** 폰이 Notify 를 켰는지 (CCCD) */
    val notifyOn: Boolean = false,
    val mode: SimMode = SimMode.DISARMED,
    val sensorOk: Boolean = true,
    /** Notify 한 번에 보내는 최대 바이트. 20 이 실제 HM-10, 더 작게 하면 줄 재조립(F-4) 시험 */
    val packetSize: Int = Hm10Server.MAX_PAYLOAD,
    val adapterName: String? = null,
)

/**
 * 패드를 HM-10 처럼 보이게 하는 BLE 주변기기(peripheral).
 *
 * - 광고: 서비스 UUID FFE0 (+ 스캔 응답에 블루투스 이름)
 * - GATT 서버: 서비스 FFE0 / 특성 FFE1 (Read, Write, Write Without Response, Notify) / CCCD
 * - 폰이 FFE1 에 쓴 바이트 -> [FirmwareSim] -> 응답 줄을 Notify 로 보냄
 * - HM-10 처럼 한 번에 폰 한 대만 연결하고, 연결 중에는 광고를 멈춘다.
 *
 * 모든 처리는 메인 스레드(Handler)에서 한다. BLE 콜백은 메인 스레드로 옮긴다.
 */
@SuppressLint("MissingPermission") // start() 에서 권한을 먼저 확인한다
class Hm10Server private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = manager?.adapter
    private val handler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(SimState())
    val state: StateFlow<SimState> = _state.asStateFlow()

    private val sim = FirmwareSim(
        sendLine = { line -> sendLine(line) },
        schedule = { delayMs, action ->
            val r = Runnable(action)
            handler.postDelayed(r, delayMs)
            val cancel: () -> Unit = { handler.removeCallbacks(r) }
            cancel
        },
        onModeChanged = { m -> _state.update { it.copy(mode = m) } },
    )

    private var server: BluetoothGattServer? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var central: BluetoothDevice? = null
    private var notifyOn = false

    /** Notify 로 보낼 바이트. HM-10 처럼 줄 경계와 상관없이 packetSize 씩 잘라 보낸다. */
    private val outBuf = ArrayDeque<Byte>()
    private var inFlight = false
    private var pumpPosted = false

    private var originalName: String? = null

    // ---------------------------------------------------------------- 공개 함수

    fun hasPermissions(): Boolean = PERMISSIONS.all {
        appContext.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    fun start() {
        handler.post {
            if (_state.value.running) return@post
            if (!hasPermissions()) return@post SimLog.err("권한 없음 (BLUETOOTH_ADVERTISE / CONNECT)")
            val a = adapter?.takeIf { it.isEnabled } ?: return@post SimLog.err("블루투스가 꺼져 있음")
            if (a.bluetoothLeAdvertiser == null) return@post SimLog.err("이 기기는 BLE 광고를 지원하지 않음")

            val s = manager?.openGattServer(appContext, gattCallback)
                ?: return@post SimLog.err("GATT 서버를 열 수 없음")
            server = s
            _state.update { it.copy(running = true, adapterName = a.name) }
            SimLog.evt("GATT 서버 열림 -> 서비스 FFE0 등록")
            s.addService(buildService())
        }
    }

    fun stop() {
        handler.post {
            if (!_state.value.running) return@post
            stopAdvertising()
            central?.let { server?.cancelConnection(it) }
            server?.close()
            server = null
            characteristic = null
            resetLink()
            sim.reboot()
            _state.update { it.copy(running = false, central = null, notifyOn = false) }
            SimLog.evt("시뮬레이터 정지")
        }
    }

    /** 경보 시험: 보관 중(ARMED)이면 우산이 움직인 것처럼 */
    fun triggerMovement() {
        handler.post {
            if (sim.triggerMovement()) SimLog.evt("우산 움직임 -> 경보") else SimLog.err("보관 중(ARMED)이 아니라 경보가 나지 않음")
        }
    }

    fun setSensorOk(ok: Boolean) {
        handler.post {
            sim.sensorOk = ok
            _state.update { it.copy(sensorOk = ok) }
            SimLog.evt(if (ok) "센서 정상" else "센서 고장 상태 (ARM -> ERR:SENSOR)")
        }
    }

    /** 재부팅 시험 (F-8): 연결이 끊기고 DISARMED 로 돌아간다. */
    fun reboot() {
        handler.post {
            SimLog.evt("재부팅 -> 연결 끊고 DISARMED 로 초기화")
            central?.let { forceDisconnect(it) }
            sim.reboot()
        }
    }

    /** 연결 끊김 시험 (F-6): 기기 쪽에서 연결을 끊는다. 광고는 다시 시작되므로 앱이 재연결할 수 있다. */
    fun disconnectCentral() {
        handler.post {
            val c = central ?: return@post SimLog.err("연결된 폰 없음")
            SimLog.evt("기기 쪽에서 연결 끊기: ${c.address}")
            forceDisconnect(c)
        }
    }

    fun setPacketSize(size: Int) {
        handler.post {
            _state.update { it.copy(packetSize = size) }
            SimLog.evt("Notify 패킷 크기: ${size}바이트" + if (size < MAX_PAYLOAD) " (줄 재조립 시험)" else "")
        }
    }

    /** 패드 블루투스 이름을 UMBRELLA 로 바꾼다 (앱의 이름 필터 스캔 시험용). [restoreName] 으로 되돌린다. */
    fun renameToUmbrella() {
        handler.post {
            val a = adapter ?: return@post
            if (originalName == null) originalName = a.name
            rename(a, DEVICE_NAME)
        }
    }

    fun restoreName() {
        handler.post {
            val a = adapter ?: return@post
            val name = originalName ?: return@post SimLog.err("되돌릴 원래 이름이 없음")
            rename(a, name)
            originalName = null
        }
    }

    // ---------------------------------------------------------------- GATT 서버

    private fun buildService(): BluetoothGattService {
        val c = BluetoothGattCharacteristic(
            CHAR,
            BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        c.addDescriptor(
            BluetoothGattDescriptor(
                CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        characteristic = c
        return BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(c)
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    SimLog.evt("서비스 등록 완료 -> 광고 시작")
                    startAdvertising(includeName = true)
                } else {
                    SimLog.err("서비스 등록 실패 status=$status")
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post { onConnectionChange(device, status, newState) }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            c: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            val copy = value?.copyOf() ?: return
            handler.post {
                if (device != central) return@post
                SimLog.rx(printable(copy))
                sim.onBytes(copy)
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            c: BluetoothGattCharacteristic,
        ) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            d: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val on = value != null && value.isNotEmpty() && (value[0].toInt() and 0x01) != 0
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            handler.post {
                if (device != central) return@post
                notifyOn = on
                _state.update { it.copy(notifyOn = on) }
                SimLog.evt(if (on) "폰이 Notify 켬 (CCCD 01 00)" else "폰이 Notify 끔")
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            d: BluetoothGattDescriptor,
        ) {
            val value = if (notifyOn) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post {
                inFlight = false
                if (status != BluetoothGatt.GATT_SUCCESS) SimLog.err("Notify 전송 실패 status=$status")
                pump()
            }
        }
    }

    private fun onConnectionChange(device: BluetoothDevice, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            val current = central
            if (current != null && current != device) {
                // 폰은 블루투스 주소를 주기적으로 바꾼다. 예전 연결이 실제로는 끊겼는데
                // 끊김 콜백을 못 받은 경우라면 새 연결로 교체한다.
                val oldAlive = manager?.getConnectionState(current, BluetoothProfile.GATT_SERVER) ==
                    BluetoothProfile.STATE_CONNECTED
                if (oldAlive) {
                    SimLog.err("이미 ${current.address} 와 연결 중 -> ${device.address} 거절 (HM-10 은 한 대만)")
                    server?.cancelConnection(device)
                    return
                }
                SimLog.evt("예전 연결(${current.address})은 이미 끊김 -> 새 연결로 교체")
            }
            central = device
            resetLink()
            stopAdvertising()
            _state.update { it.copy(central = device.address, notifyOn = false) }
            SimLog.evt("폰 연결됨: ${device.address}")
            sim.onConnected() // 펌웨어처럼 현재 STATE 를 바로 보냄 (Notify 전이면 유실)
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED && device == central) {
            central = null
            resetLink()
            _state.update { it.copy(central = null, notifyOn = false) }
            SimLog.evt("폰 연결 끊김: ${device.address} (status=$status) -> 광고 다시 시작")
            if (_state.value.running) startAdvertising(includeName = true)
        }
    }

    /**
     * 기기 쪽에서 연결을 끊는다.
     * 안드로이드 GATT 서버의 cancelConnection() 은 폰(클라이언트)이 잡고 있는 연결을 끊지 못하는 경우가 많다.
     * 1.5 초 뒤에도 연결돼 있으면 알려진 우회법(connect 후 cancelConnection)을 한 번 더 쓰고,
     * 그래도 안 되면 로그로 알린다.
     */
    private fun forceDisconnect(device: BluetoothDevice) {
        val s = server ?: return
        s.cancelConnection(device)
        handler.postDelayed({
            if (central != device || !isLinkUp(device)) return@postDelayed
            SimLog.evt("cancelConnection 으로 안 끊김 -> connect 후 다시 끊기 시도")
            s.connect(device, false)
            s.cancelConnection(device)
            handler.postDelayed({
                if (central == device && isLinkUp(device)) {
                    SimLog.err("연결 끊기 실패 (안드로이드 제약). 대신 패드 블루투스를 껐다 켜서 시험하세요")
                }
            }, 2_000)
        }, 1_500)
    }

    private fun isLinkUp(device: BluetoothDevice) =
        manager?.getConnectionState(device, BluetoothProfile.GATT_SERVER) == BluetoothProfile.STATE_CONNECTED

    private fun resetLink() {
        notifyOn = false
        outBuf.clear()
        inFlight = false
    }

    // ---------------------------------------------------------------- Notify 전송

    private fun sendLine(line: String) {
        if (central == null) return SimLog.evt("(연결 없음) 보내지 않음: $line")
        if (!notifyOn) return SimLog.evt("(폰이 Notify 를 켜기 전) 유실: $line")
        SimLog.tx(line)
        "$line\r\n".toByteArray(Charsets.US_ASCII).forEach { outBuf.addLast(it) }
        // 같은 순간에 나온 줄(OK:ARM, STATE:SETTLING)은 HM-10 처럼 한 패킷에 붙어서 갈 수 있게 모아서 보낸다.
        if (!pumpPosted) {
            pumpPosted = true
            handler.post {
                pumpPosted = false
                pump()
            }
        }
    }

    private fun pump() {
        if (inFlight || outBuf.isEmpty()) return
        val dev = central ?: return outBuf.clear()
        val c = characteristic ?: return
        val s = server ?: return
        val size = _state.value.packetSize
        val chunk = ByteArray(min(size, outBuf.size)) { outBuf.removeFirst() }

        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            s.notifyCharacteristicChanged(dev, c, false, chunk) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                c.value = chunk
                s.notifyCharacteristicChanged(dev, c, false)
            }
        }
        if (ok) {
            inFlight = true
            if (size < MAX_PAYLOAD) SimLog.evt("  패킷 ${chunk.size}B: ${printable(chunk)}")
        } else {
            SimLog.err("Notify 전송 시작 실패 -> 남은 ${outBuf.size}B 버림")
            outBuf.clear()
        }
    }

    // ---------------------------------------------------------------- 광고

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            handler.post {
                _state.update { it.copy(advertising = true) }
                SimLog.evt("광고 중: FFE0" + (_state.value.adapterName?.let { " / 이름 $it" } ?: ""))
            }
        }

        override fun onStartFailure(errorCode: Int) {
            handler.post {
                _state.update { it.copy(advertising = false) }
                if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE) {
                    SimLog.err("광고 데이터가 너무 큼(이름이 김) -> 이름 없이 다시 광고. 앱에서 이름 필터를 끄세요")
                    startAdvertising(includeName = false)
                } else {
                    SimLog.err("광고 실패 code=$errorCode (${describeAdvertiseError(errorCode)})")
                }
            }
        }
    }

    private fun startAdvertising(includeName: Boolean) {
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return SimLog.err("광고 불가: 블루투스 꺼짐 또는 미지원")
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(SERVICE))
            .setIncludeDeviceName(false)
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(includeName)
            .build()
        advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback)
    }

    private fun stopAdvertising() {
        runCatching { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        if (_state.value.advertising) {
            _state.update { it.copy(advertising = false) }
            SimLog.evt("광고 멈춤")
        }
    }

    private fun rename(a: BluetoothAdapter, name: String) {
        @Suppress("DEPRECATION")
        val ok = a.setName(name)
        if (!ok) return SimLog.err("블루투스 이름 변경 실패")
        SimLog.evt("블루투스 이름 -> $name (광고에 반영하려면 정지 후 다시 시작)")
        _state.update { it.copy(adapterName = name) }
    }

    companion object {
        @Volatile
        private var instance: Hm10Server? = null

        /** 프로세스에 하나만 둔다. GATT 서버가 여러 개 열리면 폰이 엉뚱한 서버와 통신하게 된다. */
        fun get(context: Context): Hm10Server =
            instance ?: synchronized(this) {
                instance ?: Hm10Server(context).also { instance = it }
            }

        val SERVICE: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val CHAR: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val MAX_PAYLOAD = 20
        const val DEVICE_NAME = "UMBRELLA"

        val PERMISSIONS = listOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )

        /** 로그용: \r \n 을 보이게 바꾼다 */
        fun printable(bytes: ByteArray): String = buildString {
            for (b in bytes) {
                when (val c = (b.toInt() and 0xFF).toChar()) {
                    '\r' -> append("\\r")
                    '\n' -> append("\\n")
                    else -> append(if (c in ' '..'~') c else '?')
                }
            }
        }

        private fun describeAdvertiseError(code: Int) = when (code) {
            AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "광고 슬롯 부족"
            AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "이미 광고 중"
            AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "내부 오류"
            AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "광고 미지원 기기"
            else -> "기타"
        }
    }
}
