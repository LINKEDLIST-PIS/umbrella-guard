package com.umbrellaguard.simulator

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 시뮬레이터 기록. Logcat(태그 [TAG])과 화면에 함께 보여 준다.
 * 방향은 **기기 입장**이다: RX = 앱이 보낸 명령, TX = 기기가 보낸 응답.
 */
object SimLog {
    const val TAG = "Hm10Sim"
    private const val MAX_ENTRIES = 300

    enum class Kind { RX, TX, EVT, ERR }

    data class Entry(val atMillis: Long, val kind: Kind, val text: String)

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    fun rx(text: String) = add(Kind.RX, text)
    fun tx(text: String) = add(Kind.TX, text)
    fun evt(text: String) = add(Kind.EVT, text)
    fun err(text: String) = add(Kind.ERR, text)

    fun clear() {
        _entries.value = emptyList()
    }

    private fun add(kind: Kind, text: String) {
        val line = "${kind.name}: $text"
        if (kind == Kind.ERR) Log.w(TAG, line) else Log.d(TAG, line)
        _entries.update { (it + Entry(System.currentTimeMillis(), kind, text)).takeLast(MAX_ENTRIES) }
    }
}
