package com.umbrellaguard.app.ble

/**
 * GATT 작업을 한 번에 하나씩 실행하는 큐 (APP_SPEC 5.3-3).
 *
 * Android BLE 는 이전 작업의 콜백이 오기 전에 다음 작업을 시작하면 조용히 실패한다.
 * 그래서 작업을 넣으면([enqueue]) 앞 작업이 끝났다는 신호([complete])를 받은 뒤에만 다음 작업을 시작한다.
 *
 * 블루투스 API 를 직접 쓰지 않으므로 PC 단위 테스트가 가능하다 (GattQueueTest).
 * 스레드 안전하지 않다. BleClient 의 BLE 전용 스레드에서만 호출한다.
 *
 * @param onStartFailed 작업 시작이 즉시 실패했을 때(start 가 false 반환) 호출. 큐는 다음 작업으로 넘어간다.
 */
class GattQueue(private val onStartFailed: (name: String) -> Unit = {}) {

    private class Op(val name: String, val start: () -> Boolean)

    private val pending = ArrayDeque<Op>()
    private var current: Op? = null

    /** 지금 콜백을 기다리는 작업 이름 (로그용). 없으면 null */
    val currentName: String? get() = current?.name

    /** 실행 중 + 대기 중인 작업 수 */
    val size: Int get() = pending.size + (if (current != null) 1 else 0)

    /** 작업을 넣는다. 실행 중인 작업이 없으면 바로 시작한다. [start] 는 시작에 성공하면 true 를 반환해야 한다. */
    fun enqueue(name: String, start: () -> Boolean) {
        pending.addLast(Op(name, start))
        if (current == null) startNext()
    }

    /** GATT 콜백이 왔을 때 호출. 현재 작업을 끝내고 다음 작업을 시작한다. */
    fun complete() {
        current = null
        startNext()
    }

    /** 연결이 끊기면 호출. 실행 중, 대기 중인 작업을 모두 버린다. */
    fun clear() {
        pending.clear()
        current = null
    }

    private fun startNext() {
        while (current == null) {
            val op = pending.removeFirstOrNull() ?: return
            current = op
            if (!op.start()) {
                current = null
                onStartFailed(op.name)
            }
        }
    }
}
