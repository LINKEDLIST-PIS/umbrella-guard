package com.umbrellaguard.app.ble

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * BLE 통신 기록. Logcat(태그 [TAG])에 출력하고, 최근 [MAX_ENTRIES] 개를 메모리에 보관한다.
 *
 * Android Studio Logcat 필터: `package:mine tag:BleClient`
 *
 * 보관한 기록은 디버그 테스트 화면에서 보여 주고, 나중에 통신 로그 화면(APP_SPEC R-2)에서 재사용한다.
 * **PIN 은 절대 기록하지 않는다** (APP_SPEC 4.4).
 */
object BleLog {
    const val TAG = "BleClient"
    private const val MAX_ENTRIES = 300

    enum class Kind {
        /** 앱 -> 기기 */
        TX,

        /** 기기 -> 앱 */
        RX,

        /** 연결 상태 변화 등 사건 */
        EVT,

        /** 오류 */
        ERR,
    }

    data class Entry(val atMillis: Long, val kind: Kind, val text: String)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun tx(text: String) = add(Kind.TX, text)
    fun rx(text: String) = add(Kind.RX, text)
    fun evt(text: String) = add(Kind.EVT, text)
    fun err(text: String) = add(Kind.ERR, text)

    fun clear() {
        _entries.value = emptyList()
    }

    private fun add(kind: Kind, text: String) {
        val line = "${kind.name}: $text"
        if (kind == Kind.ERR) Log.w(TAG, line) else Log.d(TAG, line)
        val entry = Entry(System.currentTimeMillis(), kind, text)
        _entries.update { (it + entry).takeLast(MAX_ENTRIES) }
    }
}
