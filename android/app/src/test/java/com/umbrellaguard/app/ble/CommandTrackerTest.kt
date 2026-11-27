package com.umbrellaguard.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CommandTrackerTest {

    /** 시간을 직접 흘려보내는 가짜 타이머 */
    private class FakeScheduler {
        private class Task(val action: () -> Unit) {
            var cancelled = false
        }

        private val tasks = mutableListOf<Task>()

        val active: Int get() = tasks.count { !it.cancelled }

        fun schedule(@Suppress("UNUSED_PARAMETER") delayMs: Long, action: () -> Unit): () -> Unit {
            val t = Task(action)
            tasks += t
            return { t.cancelled = true }
        }

        /** 예약된 작업 중 취소되지 않은 가장 오래된 것을 실행 (= 1 초가 지남) */
        fun elapse() {
            val t = tasks.firstOrNull { !it.cancelled } ?: return
            tasks.remove(t)
            t.action()
        }
    }

    private lateinit var scheduler: FakeScheduler
    private lateinit var sent: MutableList<Command>
    private lateinit var results: MutableList<Pair<Command, CommandResult>>
    private lateinit var tracker: CommandTracker

    @Before
    fun setUp() {
        scheduler = FakeScheduler()
        sent = mutableListOf()
        results = mutableListOf()
        tracker = CommandTracker(
            send = { sent += it },
            schedule = scheduler::schedule,
            onResult = { cmd, r -> results += cmd to r },
        )
    }

    private fun rx(line: String) = tracker.onMessage(Protocol.parse(line))

    @Test
    fun `ARM 은 OK 와 STATE 를 모두 받아야 완료된다`() {
        tracker.submit(Command.ARM)
        assertEquals(listOf(Command.ARM), sent)

        rx("OK:ARM")
        assertEquals(Command.ARM, tracker.pending)

        rx("STATE:SETTLING")
        assertEquals(listOf(Command.ARM to CommandResult.Done), results)
        assertNull(tracker.pending)
        assertEquals(0, scheduler.active)
    }

    @Test
    fun `OK 전에 온 STATE 로는 ARM 이 완료되지 않는다`() {
        tracker.submit(Command.ARM)
        rx("STATE:DISARMED") // 연결 직후 자동 전송된 STATE 가 늦게 도착한 경우
        assertTrue(results.isEmpty())
        rx("OK:ARM")
        rx("STATE:SETTLING")
        assertEquals(listOf(Command.ARM to CommandResult.Done), results)
    }

    @Test
    fun `DISARM 은 STATE DISARMED 를 받아야 완료된다`() {
        tracker.submit(Command.DISARM)
        rx("OK:DISARM")
        rx("STATE:ALARM")
        assertTrue(results.isEmpty())
        rx("STATE:DISARMED")
        assertEquals(listOf(Command.DISARM to CommandResult.Done), results)
    }

    @Test
    fun `1초 안에 응답이 없으면 한 번 다시 보내고 그래도 없으면 NoResponse`() {
        tracker.submit(Command.STATUS)
        scheduler.elapse()
        assertEquals(listOf(Command.STATUS, Command.STATUS), sent)
        assertTrue(results.isEmpty())

        scheduler.elapse()
        assertEquals(listOf(Command.STATUS to CommandResult.NoResponse), results)
        assertEquals(2, sent.size)
        assertNull(tracker.pending)
    }

    @Test
    fun `재전송 뒤에 응답이 오면 완료된다`() {
        tracker.submit(Command.PING)
        scheduler.elapse()
        rx("PONG")
        assertEquals(listOf(Command.PING to CommandResult.Done), results)
        assertEquals(0, scheduler.active)
    }

    @Test
    fun `명령은 하나씩 순서대로 보낸다`() {
        tracker.submit(Command.STATUS)
        tracker.submit(Command.INFO)
        assertEquals(listOf(Command.STATUS), sent)

        rx("STATE:ARMED")
        assertEquals(listOf(Command.STATUS, Command.INFO), sent)

        rx("INFO:fw=1.1.0,proto=1,sensor=ok")
        assertEquals(
            listOf(Command.STATUS to CommandResult.Done, Command.INFO to CommandResult.Done),
            results,
        )
    }

    @Test
    fun `ARM 에 ERR SENSOR 가 오면 기기 오류로 끝난다`() {
        tracker.submit(Command.ARM)
        rx("ERR:SENSOR")
        assertEquals(listOf(Command.ARM to CommandResult.DeviceError("SENSOR")), results)
    }

    @Test
    fun `같은 명령을 연타해도 한 번만 보낸다`() {
        tracker.submit(Command.ARM)
        tracker.submit(Command.ARM)
        assertEquals(listOf(Command.ARM), sent)
    }

    @Test
    fun `reset 하면 대기 중인 명령과 타이머를 버린다`() {
        tracker.submit(Command.STATUS)
        tracker.submit(Command.INFO)
        tracker.reset()
        assertNull(tracker.pending)
        assertEquals(0, scheduler.active)

        scheduler.elapse()
        rx("STATE:ARMED")
        assertTrue(results.isEmpty())
        assertEquals(listOf(Command.STATUS), sent)
    }

    @Test
    fun `결과 처리 중에 reset 해도 다음 명령을 보내지 않는다`() {
        tracker = CommandTracker(
            send = { sent += it },
            schedule = scheduler::schedule,
            onResult = { cmd, r ->
                results += cmd to r
                tracker.reset() // BleClient 가 NoResponse 에서 연결을 끊는 경우
            },
        )
        tracker.submit(Command.ARM)
        tracker.submit(Command.STATUS)
        scheduler.elapse()
        scheduler.elapse()
        assertEquals(listOf(Command.ARM, Command.ARM), sent)
        assertNull(tracker.pending)
    }
}
