package com.umbrellaguard.simulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class FirmwareSimTest {

    /** 가상 시계: advance() 로 시간을 흘려보내면 예약된 작업이 시간 순서대로 실행된다. */
    private class VirtualClock {
        private class Task(val due: Long, val action: () -> Unit) {
            var cancelled = false
        }

        var now = 0L
            private set
        private val tasks = mutableListOf<Task>()

        fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
            val t = Task(now + delayMs, action)
            tasks += t
            return { t.cancelled = true }
        }

        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val t = tasks.filter { !it.cancelled && it.due <= end }.minByOrNull { it.due } ?: break
                tasks.remove(t)
                now = t.due
                t.action()
            }
            now = end
        }
    }

    private lateinit var clock: VirtualClock
    private lateinit var out: MutableList<String>
    private lateinit var sim: FirmwareSim

    @Before
    fun setUp() {
        clock = VirtualClock()
        out = mutableListOf()
        sim = FirmwareSim(sendLine = { out += it }, schedule = clock::schedule)
    }

    private fun write(s: String) = sim.onBytes(s.toByteArray(Charsets.US_ASCII))

    @Test
    fun `연결되면 현재 상태를 보낸다`() {
        sim.onConnected()
        assertEquals(listOf("STATE:DISARMED"), out)
    }

    @Test
    fun `ARM 하면 OK SETTLING 다음 3초 뒤 ARMED`() {
        write("ARM\n")
        assertEquals(listOf("OK:ARM", "STATE:SETTLING"), out)
        clock.advance(2_999)
        assertEquals(2, out.size)
        clock.advance(1)
        assertEquals(listOf("OK:ARM", "STATE:SETTLING", "STATE:ARMED"), out)
    }

    @Test
    fun `움직이면 STATE ALARM 과 ALERT 를 보내고 2초마다 반복`() {
        write("ARM\n")
        clock.advance(3_000)
        out.clear()

        assert(sim.triggerMovement())
        assertEquals(listOf("STATE:ALARM", "ALERT:MOVED"), out)
        clock.advance(4_000)
        assertEquals(listOf("STATE:ALARM", "ALERT:MOVED", "ALERT:MOVED", "ALERT:MOVED"), out)
    }

    @Test
    fun `DISARM 하면 경보가 멈춘다`() {
        write("ARM\n")
        clock.advance(3_000)
        sim.triggerMovement()
        out.clear()

        write("DISARM\n")
        assertEquals(listOf("OK:DISARM", "STATE:DISARMED"), out)
        clock.advance(10_000)
        assertEquals(2, out.size)
    }

    @Test
    fun `보관 중이 아니면 움직여도 경보가 나지 않는다`() {
        assertFalse(sim.triggerMovement())
        write("ARM\n")
        assertFalse(sim.triggerMovement()) // SETTLING
    }

    @Test
    fun `ARM 은 멱등이다`() {
        write("ARM\n")
        clock.advance(3_000)
        out.clear()
        write("ARM\n")
        assertEquals(listOf("OK:ARM", "STATE:ARMED"), out)
    }

    @Test
    fun `소문자와 CRLF 도 받는다`() {
        write("status\r\n")
        assertEquals(listOf("STATE:DISARMED"), out)
    }

    @Test
    fun `쪼개져 와도 한 명령으로 처리한다`() {
        write("PI")
        write("NG\n")
        assertEquals(listOf("PONG"), out)
    }

    @Test
    fun `줄바꿈 없이 100ms 동안 입력이 없으면 명령으로 처리한다`() {
        write("PING")
        assertEquals(emptyList<String>(), out)
        clock.advance(100)
        assertEquals(listOf("PONG"), out)
    }

    @Test
    fun `INFO 와 센서 고장`() {
        write("INFO\n")
        assertEquals("INFO:fw=1.1.0,proto=1,sensor=ok", out.last())
        sim.sensorOk = false
        write("INFO\n")
        assertEquals("INFO:fw=1.1.0,proto=1,sensor=fail", out.last())
        write("ARM\n")
        assertEquals("ERR:SENSOR", out.last())
        assertEquals(SimMode.DISARMED, sim.mode)
    }

    @Test
    fun `모르는 명령은 ERR UNKNOWN, OK+ 알림은 무시`() {
        write("HELLO\n")
        write("OK+CONN\n")
        assertEquals(listOf("ERR:UNKNOWN"), out)
    }

    @Test
    fun `15자를 넘는 글자는 버린다`() {
        write("STATUSXXXXXXXXXXXXXXX\n")
        assertEquals(listOf("ERR:UNKNOWN"), out)
    }

    @Test
    fun `재부팅하면 아무것도 보내지 않고 DISARMED 로 돌아간다`() {
        write("ARM\n")
        clock.advance(3_000)
        sim.triggerMovement()
        out.clear()

        sim.reboot()
        assertEquals(SimMode.DISARMED, sim.mode)
        clock.advance(10_000)
        assertEquals(emptyList<String>(), out)
    }
}
