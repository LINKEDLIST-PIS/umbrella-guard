package com.umbrellaguard.app.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.umbrellaguard.app.BuildConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.min

/**
 * HM-10 과의 BLE 연결 담당 (APP_SPEC 5.3). 앱 전체에 하나만 둔다(UmbrellaGuardApp.bleClient).
 *
 * 연결 흐름:
 * ```
 * connect(MAC) -> connectGatt -> 서비스 검색 -> Notify 켜기(CCCD 쓰기) -> CONNECTED
 *              -> STATUS 전송 -> (최초 1 회) INFO 전송
 * 기기 Notify -> LineAssembler(줄 재조립) -> Protocol.parse -> 상태 갱신 + CommandTracker
 * ```
 *
 * 스레드: 공개 함수와 모든 BLE 콜백은 BLE 전용 스레드([handler])로 옮겨서 처리한다.
 * 그래서 내부 상태에 잠금이 필요 없다. UI 는 [state], [scan] 을 구독한다.
 *
 * 여기서 하지 않는 것: 본딩/PIN 입력(F-1)은 DevicePairer, 경보 알림(F-5)과 끊김 10 초 경고(F-6)는
 * GuardService 가 맡는다. 재시작 안내(F-8)도 GuardService 가 하고, 30 초 PING(R-3)은 아직 없다.
 */
@SuppressLint("MissingPermission") // 모든 진입점에서 hasPermissions() 로 먼저 확인한다
class BleClient(context: Context) {

    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter

    private val thread = HandlerThread("ble").apply { start() }
    private val handler = Handler(thread.looper)

    private val _state = MutableStateFlow(GuardUiState())
    val state: StateFlow<GuardUiState> = _state.asStateFlow()

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    /**
     * 복구할 수 없는 오류(권한 없음, 본딩 없음, 인증 오류, HM-10 아님)로 재연결을 포기했을 때 한 번 알린다.
     * GuardService 가 구독해서 서비스를 멈춘다. 상태(state.error)와 달리 지난 값을 다시 보내지 않는다.
     */
    private val _gaveUp = MutableSharedFlow<GuardError>(extraBufferCapacity = 4)
    val gaveUp: SharedFlow<GuardError> = _gaveUp.asSharedFlow()

    private val assembler = LineAssembler { line -> onLine(line) }

    private val gattQueue = GattQueue(onStartFailed = { name -> onGattOpStartFailed(name) })

    private val tracker = CommandTracker(
        send = { cmd ->
            BleLog.tx(cmd.name)
            writeBytes(cmd.toBytes())
        },
        schedule = { delayMs, action ->
            val r = Runnable(action)
            handler.postDelayed(r, delayMs)
            val cancel: () -> Unit = { handler.removeCallbacks(r) }
            cancel
        },
        onResult = { cmd, result -> onCommandResult(cmd, result) },
    )

    private var gatt: BluetoothGatt? = null
    private var characteristic: BluetoothGattCharacteristic? = null

    /** 연결을 유지해야 하는 기기. null 이면 끊겨도 재연결하지 않는다. */
    private var targetAddress: String? = null
    private var retryCount = 0

    /** 이번 연결에서 서비스 캐시를 비우고 다시 검색했는지 */
    private var serviceRetried = false

    /** 지금 대상 기기와 한 번이라도 CONNECTED 까지 갔는지. 그렇다면 일시적 오류에도 포기하지 않는다. */
    private var everReady = false

    private val reconnectRunnable = Runnable { openGatt(autoConnect = false) }
    private val scanStopRunnable = Runnable { stopScanInternal() }
    private val opTimeoutRunnable = Runnable {
        BleLog.err("GATT 응답 없음(${gattQueue.currentName}) ${OP_TIMEOUT_MS / 1000}초 -> 연결 재시작")
        dropConnection()
    }

    /** 블루투스를 껐다 켜면 다시 연결한다 (F-7). 콜백은 BLE 전용 스레드에서 받는다. */
    private val adapterStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val s = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            onAdapterState(s)
        }
    }

    init {
        // ACTION_STATE_CHANGED 는 시스템만 보낼 수 있는 보호된 브로드캐스트라 EXPORTED 로 받아도 안전하다.
        // (NOT_EXPORTED 는 Android 12 이하에서 블루투스 프로세스가 보내는 방송을 막을 수 있다.)
        ContextCompat.registerReceiver(
            appContext,
            adapterStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            null,
            handler,
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    // ---------------------------------------------------------------- 공개 함수

    /** 기기 스캔 (APP_SPEC 5.3-1). 최대 10 초. [filterByName] 이 false 면 서비스 UUID(FFE0)로만 거른다. */
    fun startScan(filterByName: Boolean = true) {
        handler.post {
            if (!hasPermissions()) return@post fail(GuardError.PERMISSION, "권한 없음 - 스캔 불가")
            val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
                ?: return@post fail(GuardError.BLUETOOTH_OFF, "블루투스가 꺼져 있음 - 스캔 불가")
            if (_scan.value.scanning) stopScanInternal()

            val filter = ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(Hm10.SERVICE))
                .apply { if (filterByName) setDeviceName(Hm10.DEVICE_NAME) }
                .build()
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()

            _scan.value = ScanState(scanning = true)
            scanner.startScan(listOf(filter), settings, scanCallback)
            BleLog.evt(
                "스캔 시작 (FFE0" + (if (filterByName) " + 이름 ${Hm10.DEVICE_NAME}" else "") +
                    ", 최대 ${Hm10.SCAN_TIMEOUT_MS / 1000}초)",
            )
            handler.postDelayed(scanStopRunnable, Hm10.SCAN_TIMEOUT_MS)
        }
    }

    fun stopScan() {
        handler.post { stopScanInternal() }
    }

    /** 기기에 연결하고, 끊기면 다시 연결한다. [disconnect] 를 부를 때까지 연결을 유지하려고 시도한다. */
    fun connect(address: String) {
        handler.post {
            if (!BluetoothAdapter.checkBluetoothAddress(address)) {
                return@post BleLog.err("잘못된 MAC 주소: $address")
            }
            stopScanInternal()
            if (address == targetAddress && gatt != null) {
                return@post BleLog.evt("이미 연결 중: $address")
            }
            closeGatt()
            targetAddress = address
            retryCount = 0
            everReady = false
            _state.value = GuardUiState(address = address) // 이전 기기의 상태를 지운다
            openGatt(autoConnect = false)
        }
    }

    /** 연결을 끊고 재연결도 멈춘다. */
    fun disconnect() {
        handler.post {
            if (targetAddress != null || gatt != null) BleLog.evt("연결 해제 요청")
            disconnectInternal()
        }
    }

    /** 명령 전송. 연결되어 있지 않으면 보내지 않는다. 완료 여부는 state.pendingCommand 로 알 수 있다. */
    fun send(cmd: Command) {
        handler.post {
            if (_state.value.connection != Connection.CONNECTED) {
                return@post BleLog.err("연결되지 않아 ${cmd.name} 을(를) 보내지 않음")
            }
            if (cmd == Command.ARM || cmd == Command.DISARM) _state.update { it.copy(error = null) }
            tracker.submit(cmd)
            syncPending()
        }
    }

    /** 앱 종료 시 정리 */
    fun release() {
        handler.post {
            runCatching { appContext.unregisterReceiver(adapterStateReceiver) }
            stopScanInternal()
            disconnectInternal()
            thread.quitSafely()
        }
    }

    // ---------------------------------------------------------------- 스캔

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post { addFound(result) }
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            val copy = results.toList()
            handler.post { copy.forEach(::addFound) }
        }

        override fun onScanFailed(errorCode: Int) {
            handler.post {
                handler.removeCallbacks(scanStopRunnable)
                _scan.update { it.copy(scanning = false) }
                BleLog.err("스캔 실패 code=$errorCode")
            }
        }
    }

    private fun addFound(result: ScanResult) {
        if (!_scan.value.scanning) return
        val device = result.device
        val found = FoundDevice(
            address = device.address,
            name = result.scanRecord?.deviceName ?: device.name,
            rssi = result.rssi,
            bonded = device.bondState == BluetoothDevice.BOND_BONDED,
        )
        val isNew = _scan.value.devices.none { it.address == found.address }
        _scan.update { s -> s.copy(devices = s.devices.filterNot { it.address == found.address } + found) }
        if (isNew) {
            BleLog.evt("발견: ${found.name ?: "(이름 없음)"} ${found.address} ${found.rssi}dBm" +
                if (found.bonded) " (본딩됨)" else "")
        }
    }

    private fun stopScanInternal() {
        handler.removeCallbacks(scanStopRunnable)
        if (!_scan.value.scanning) return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        _scan.update { it.copy(scanning = false) }
        BleLog.evt("스캔 종료: ${_scan.value.devices.size}대 발견")
    }

    // ---------------------------------------------------------------- 연결

    private fun openGatt(autoConnect: Boolean) {
        // 예약된 재시도가 남아 있으면 지운다. 남겨 두면 이 연결 위에 또 connectGatt 를 해서 이전 연결이 새어 나간다.
        handler.removeCallbacks(reconnectRunnable)
        val address = targetAddress ?: return
        // 열린 연결이 남아 있으면 먼저 close(). 덮어쓰면 연결 슬롯이 남아 HM-10(폰 한 대만 연결)을 붙잡는다.
        if (gatt != null) closeGatt()
        if (!hasPermissions()) return giveUp(GuardError.PERMISSION, "권한 없음 - 연결 불가")
        val a = adapter?.takeIf { it.isEnabled } ?: run {
            // targetAddress 는 남겨 둔다. 블루투스가 켜지면 onAdapterState 가 다시 연결한다.
            fail(GuardError.BLUETOOTH_OFF, "블루투스가 꺼져 있음 - 켜지면 다시 연결")
            return setConnection(Connection.DISCONNECTED)
        }
        val device = a.getRemoteDevice(address)

        // APP_SPEC 5.3.1-2: 연결 전에 본딩 여부를 확인한다.
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            if (BuildConfig.ALLOW_UNBONDED) {
                BleLog.evt("본딩 안 된 기기 - 디버그 빌드라 그대로 연결 (테스트 기기용)")
            } else {
                return giveUp(GuardError.NOT_BONDED, "본딩 안 된 기기 - 다시 등록 필요")
            }
        }

        setConnection(Connection.CONNECTING)
        BleLog.evt("연결 시도: $address (autoConnect=$autoConnect)")
        gatt = device.connectGatt(appContext, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post { onConnectionChange(g, status, newState) }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post { onServicesFound(g, status) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { onNotifyEnabled(g, status) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post { onWritten(g, status) }
        }

        // API 33 이상
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            c: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            val copy = value.copyOf()
            handler.post { if (g == gatt) assembler.feed(copy) }
        }

        // API 32 이하
        @Deprecated("API 33 부터는 value 파라미터가 있는 콜백이 불린다")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val copy = c.value?.copyOf() ?: return
            handler.post { if (g == gatt) assembler.feed(copy) }
        }
    }

    private fun onConnectionChange(g: BluetoothGatt, status: Int, newState: Int) {
        if (g != gatt) return // 이미 닫은 이전 연결의 콜백

        if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
            BleLog.evt("GATT 연결됨 -> 서비스 검색")
            retryCount = 0
            handler.removeCallbacks(reconnectRunnable)
            enqueueOp("discoverServices") { g.discoverServices() }
            return
        }

        val wasReady = _state.value.connection == Connection.CONNECTED
        if (status == BluetoothGatt.GATT_SUCCESS) {
            BleLog.evt("연결 끊김")
        } else {
            BleLog.err("연결 끊김/실패 status=$status (${describeStatus(status)})")
        }
        closeGatt()
        setConnection(Connection.DISCONNECTED)
        if (targetAddress != null) scheduleReconnect(wasReady)
    }

    /**
     * 재연결 (APP_SPEC 5.3-2, 5.3-7).
     * - 잘 쓰다가 끊긴 경우(거리 등): autoConnect=true 로 맡겨 두면 기기가 돌아왔을 때 자동으로 붙는다.
     * - 연결 자체가 실패한 경우(133 등): 1, 2, 4, 8 ... 최대 30 초 간격으로 다시 시도한다.
     */
    private fun scheduleReconnect(wasReady: Boolean) {
        setConnection(Connection.CONNECTING)
        if (wasReady) {
            BleLog.evt("자동 재연결 대기 (autoConnect=true)")
            openGatt(autoConnect = true)
            return
        }
        val delayMs = min(1_000L shl retryCount, MAX_RETRY_DELAY_MS)
        retryCount = min(retryCount + 1, 5)
        BleLog.evt("${delayMs / 1000}초 뒤 다시 연결")
        handler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun onServicesFound(g: BluetoothGatt, status: Int) {
        if (g != gatt) return
        completeOp()
        if (status != BluetoothGatt.GATT_SUCCESS) {
            BleLog.err("서비스 검색 실패 status=$status")
            return dropConnection()
        }
        val c = g.getService(Hm10.SERVICE)?.getCharacteristic(Hm10.CHAR)
        if (c == null) {
            // 안드로이드는 기기별로 서비스 목록을 기억(캐시)해 둔다. 기기 쪽 구성이 바뀌었으면 예전 목록이 나올 수 있어
            // 한 번은 캐시를 비우고 다시 검색한다. 그래도 없으면 HM-10 이 아닌 기기로 본다.
            if (!serviceRetried && refreshCache(g)) {
                serviceRetried = true
                BleLog.evt("FFE0 없음 -> 서비스 캐시를 비우고 다시 검색")
                enqueueOp("discoverServices") { g.discoverServices() }
                return
            }
            if (everReady) {
                // 이미 한 번 정상 연결했던 기기다. 기기 재부팅 직후 등 일시적인 상황으로 보고 계속 다시 연결한다.
                BleLog.err("FFE0/FFE1 없음 - 이전에 연결됐던 기기라 잠시 뒤 다시 연결")
                return dropConnection()
            }
            return giveUp(GuardError.SERVICE_NOT_FOUND, "FFE0/FFE1 없음 - HM-10 이 아닌 기기")
        }
        serviceRetried = false
        characteristic = c
        BleLog.evt("서비스 FFE0 찾음 -> Notify 켜기")
        enqueueOp("enableNotify") { enableNotify(g, c) }
    }

    /** APP_SPEC 5.3-4: setCharacteristicNotification + CCCD 에 0x01 0x00 쓰기 */
    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val cccd = c.getDescriptor(Hm10.CCCD) ?: return false
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                cccd.value = value
                g.writeDescriptor(cccd)
            }
        }
    }

    private fun onNotifyEnabled(g: BluetoothGatt, status: Int) {
        if (g != gatt) return
        completeOp()
        when {
            status == BluetoothGatt.GATT_SUCCESS -> {
                everReady = true
                setConnection(Connection.CONNECTED)
                _state.update { it.copy(error = null) }
                // APP_SPEC 3.3: Notify 를 켜기 전에 기기가 보낸 STATE 는 사라지므로 항상 STATUS 를 보낸다.
                BleLog.evt("Notify 켜짐 -> STATUS 전송")
                tracker.submit(Command.STATUS)
                if (_state.value.info == null) tracker.submit(Command.INFO) // APP_SPEC 3.6
                syncPending()
            }
            isAuthError(status) -> giveUp(GuardError.AUTH_FAILED, "인증 오류 status=$status - 다시 페어링 필요")
            else -> {
                BleLog.err("Notify 켜기 실패 status=$status")
                dropConnection()
            }
        }
    }

    // ---------------------------------------------------------------- 쓰기

    /** 20 바이트씩 나눠서 GATT 큐에 넣는다 (APP_SPEC 5.3-5). v1 명령은 모두 한 조각이다. */
    private fun writeBytes(bytes: ByteArray) {
        bytes.asList().chunked(Hm10.MAX_PAYLOAD).forEach { part ->
            val chunk = part.toByteArray()
            enqueueOp("write") { writeChunk(chunk) }
        }
    }

    private fun writeChunk(chunk: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = characteristic ?: return false
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, chunk, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                c.writeType = type
                c.value = chunk
                g.writeCharacteristic(c)
            }
        }
    }

    private fun onWritten(g: BluetoothGatt, status: Int) {
        if (g != gatt) return
        completeOp()
        if (status == BluetoothGatt.GATT_SUCCESS) return
        if (isAuthError(status)) {
            giveUp(GuardError.AUTH_FAILED, "쓰기 인증 오류 status=$status - 다시 페어링 필요")
        } else {
            BleLog.err("쓰기 실패 status=$status")
        }
    }

    // ---------------------------------------------------------------- 수신

    private fun onLine(line: String) {
        BleLog.rx(line)
        val msg = Protocol.parse(line)
        val now = System.currentTimeMillis()
        val before = _state.value.mode

        tracker.onMessage(msg)
        _state.update { s ->
            when (msg) {
                is DeviceMsg.State -> s.copy(mode = msg.mode, lastRxAtMillis = now)
                is DeviceMsg.Alert -> s.copy(mode = Mode.ALARM, lastRxAtMillis = now)
                is DeviceMsg.Info -> s.copy(
                    info = DeviceInfo(msg.fw, msg.proto ?: 0, msg.sensorOk),
                    lastRxAtMillis = now,
                )
                is DeviceMsg.Err -> s.copy(
                    error = if (msg.code == "SENSOR") GuardError.SENSOR else s.error,
                    lastRxAtMillis = now,
                )
                else -> s.copy(lastRxAtMillis = now)
            }
        }
        syncPending()

        val after = _state.value.mode
        if (after != before) BleLog.evt("기기 상태: ${before ?: "-"} -> $after")
        when (msg) {
            is DeviceMsg.Unknown -> BleLog.evt("모르는 메시지 무시: $line")
            is DeviceMsg.Info -> if ((msg.proto ?: 0) > Protocol.VERSION) {
                BleLog.err("기기 proto=${msg.proto} > 앱 proto=${Protocol.VERSION} - 앱 업데이트 필요")
            }
            is DeviceMsg.Err -> if (msg.code != "SENSOR") BleLog.err("기기 오류: ERR:${msg.code}")
            else -> Unit
        }
    }

    private fun onCommandResult(cmd: Command, result: CommandResult) {
        when (result) {
            CommandResult.Done -> BleLog.evt("${cmd.name} 완료")
            is CommandResult.DeviceError -> {
                BleLog.err("${cmd.name} 실패: ERR:${result.code}")
                if (cmd == Command.INFO) markProtoZero()
            }
            CommandResult.NoResponse -> {
                if (cmd == Command.INFO) {
                    markProtoZero()
                } else {
                    fail(GuardError.NO_RESPONSE, "${cmd.name} 응답 없음(재전송 후에도) -> 연결 이상, 다시 연결")
                    dropConnection()
                }
            }
        }
        syncPending()
    }

    /** APP_SPEC 3.6: INFO 에 응답하지 않는 초기 펌웨어는 proto=0 으로 본다. */
    private fun markProtoZero() {
        BleLog.evt("INFO 응답 없음 -> proto=0 (초기 펌웨어)으로 간주, STATE 형식이 다를 수 있음")
        _state.update { it.copy(info = DeviceInfo(fw = null, proto = 0, sensorOk = true)) }
    }

    // ---------------------------------------------------------------- 내부 도구

    private fun enqueueOp(name: String, start: () -> Boolean) {
        gattQueue.enqueue(name) {
            handler.postDelayed(opTimeoutRunnable, OP_TIMEOUT_MS)
            start()
        }
    }

    private fun completeOp() {
        handler.removeCallbacks(opTimeoutRunnable)
        gattQueue.complete()
    }

    private fun onGattOpStartFailed(name: String) {
        handler.removeCallbacks(opTimeoutRunnable)
        BleLog.err("GATT 작업 시작 실패: $name")
        // 쓰기 실패는 CommandTracker 가 재전송한다. 연결 준비 단계의 실패는 연결을 다시 만든다.
        if (name != "write") handler.post { dropConnection() }
    }

    /** 비정상 상황: 연결을 버리고 백오프로 다시 연결한다. */
    private fun dropConnection() {
        closeGatt()
        setConnection(Connection.DISCONNECTED)
        if (targetAddress != null) scheduleReconnect(wasReady = false)
    }

    /** 복구 불가 오류: 오류를 표시하고, 연결을 끊고, 재연결을 멈춘 뒤 [gaveUp] 으로 알린다. */
    private fun giveUp(error: GuardError, message: String) {
        fail(error, message)
        disconnectInternal()
        _gaveUp.tryEmit(error)
    }

    /** 블루투스 켜짐/꺼짐 (BLE 전용 스레드) */
    private fun onAdapterState(s: Int) {
        when (s) {
            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                // 꺼지면 스캐너와 GATT 가 모두 무효가 된다. 연결 대상(targetAddress)은 남겨 둔다.
                stopScanInternal()
                if (targetAddress == null && gatt == null) return
                handler.removeCallbacks(reconnectRunnable)
                if (gatt != null) closeGatt()
                setConnection(Connection.DISCONNECTED)
                if (_state.value.error != GuardError.BLUETOOTH_OFF) {
                    fail(GuardError.BLUETOOTH_OFF, "블루투스 꺼짐 - 켜지면 다시 연결")
                }
            }
            BluetoothAdapter.STATE_ON -> {
                if (targetAddress == null || gatt != null) return
                BleLog.evt("블루투스 켜짐 -> 다시 연결")
                if (_state.value.error == GuardError.BLUETOOTH_OFF) _state.update { it.copy(error = null) }
                retryCount = 0
                openGatt(autoConnect = false)
            }
        }
    }

    /** 사용자 요청 또는 복구 불가 오류: 연결을 끊고 재연결하지 않는다. */
    private fun disconnectInternal() {
        targetAddress = null
        handler.removeCallbacks(reconnectRunnable)
        closeGatt()
        setConnection(Connection.DISCONNECTED)
    }

    /** APP_SPEC 5.3-7: 끊을 때는 항상 close() 까지 호출한다. 호출하지 않으면 연결 슬롯이 남는다. */
    private fun closeGatt() {
        handler.removeCallbacks(opTimeoutRunnable)
        gattQueue.clear()
        tracker.reset()
        assembler.reset()
        characteristic = null
        serviceRetried = false
        gatt?.let { g ->
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        gatt = null
        syncPending()
    }

    private fun setConnection(c: Connection) {
        val before = _state.value.connection
        if (before == c) return
        _state.update { it.copy(connection = c) }
        BleLog.evt("연결 상태: $before -> $c")
    }

    private fun syncPending() {
        val p = tracker.pending?.takeIf { it == Command.ARM || it == Command.DISARM }
        if (_state.value.pendingCommand != p) _state.update { it.copy(pendingCommand = p) }
    }

    private fun fail(error: GuardError, message: String) {
        BleLog.err(message)
        _state.update { it.copy(error = error) }
    }

    private fun hasPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(appContext, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 기기별 GATT 서비스 캐시를 비운다. 공개 API 가 없어 숨은 메서드 BluetoothGatt.refresh() 를 쓴다
     * (널리 쓰이는 방법이지만 제조사에 따라 없을 수 있어 실패하면 false).
     */
    private fun refreshCache(g: BluetoothGatt): Boolean = runCatching {
        g.javaClass.getMethod("refresh").invoke(g) as Boolean
    }.getOrDefault(false)

    private fun isAuthError(status: Int) =
        status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
            status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION

    private fun describeStatus(status: Int): String = when (status) {
        8 -> "연결 시간 초과: 거리가 멀거나 기기 전원 꺼짐"
        19 -> "기기가 연결을 끊음"
        22 -> "폰이 연결을 끊음"
        62 -> "연결 수립 실패"
        133 -> "GATT_ERROR: 기기를 못 찾았거나 연결 슬롯 문제"
        147 -> "연결 시간 초과: 기기를 찾지 못함 (전원 꺼짐, 거리, 주소 변경)"
        else -> "기타"
    }

    companion object {
        private const val OP_TIMEOUT_MS = 5_000L
        private const val MAX_RETRY_DELAY_MS = 30_000L

        /** 스캔과 연결에 필요한 런타임 권한 (APP_SPEC 5.1) */
        fun requiredPermissions(): List<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
    }
}
