package com.umbrellaguard.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GattQueueTest {

    @Test
    fun `앞 작업이 끝나기 전에는 다음 작업을 시작하지 않는다`() {
        val started = mutableListOf<String>()
        val q = GattQueue()
        q.enqueue("discover") { started += "discover"; true }
        q.enqueue("notify") { started += "notify"; true }
        q.enqueue("write") { started += "write"; true }

        assertEquals(listOf("discover"), started)
        assertEquals("discover", q.currentName)

        q.complete()
        assertEquals(listOf("discover", "notify"), started)
        q.complete()
        assertEquals(listOf("discover", "notify", "write"), started)
        q.complete()
        assertNull(q.currentName)
        assertEquals(0, q.size)
    }

    @Test
    fun `시작에 실패한 작업은 알리고 다음 작업으로 넘어간다`() {
        val failed = mutableListOf<String>()
        val started = mutableListOf<String>()
        val q = GattQueue(onStartFailed = { failed += it })
        q.enqueue("first") { started += "first"; true }
        q.enqueue("broken") { false }
        q.enqueue("third") { started += "third"; true }

        q.complete()
        assertEquals(listOf("broken"), failed)
        assertEquals(listOf("first", "third"), started)
        assertEquals("third", q.currentName)
    }

    @Test
    fun `clear 하면 대기 중인 작업을 버린다`() {
        val started = mutableListOf<String>()
        val q = GattQueue()
        q.enqueue("a") { started += "a"; true }
        q.enqueue("b") { started += "b"; true }
        q.clear()
        q.complete()

        assertEquals(listOf("a"), started)
        assertEquals(0, q.size)
    }
}
