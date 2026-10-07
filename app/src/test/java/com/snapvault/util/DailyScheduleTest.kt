package com.snapvault.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class DailyScheduleTest {

    private val seoul = ZoneId.of("Asia/Seoul")

    private fun at(hour: Int, minute: Int = 0, day: Int = 15): ZonedDateTime =
        ZonedDateTime.of(2026, 10, day, hour, minute, 0, 0, seoul)

    private val hourMs = 60L * 60 * 1000
    private val minuteMs = 60L * 1000

    @Test
    fun `같은 날 새벽 5시 전이면 그날 5시까지 기다린다`() {
        assertEquals(2 * hourMs, DailySchedule.delayMillisUntilNext(at(3)))
        assertEquals(30 * minuteMs, DailySchedule.delayMillisUntilNext(at(4, 30)))
    }

    @Test
    fun `5시를 지났으면 다음 날 5시로 넘어간다`() {
        assertEquals(23 * hourMs, DailySchedule.delayMillisUntilNext(at(6)))
        assertEquals(17 * hourMs, DailySchedule.delayMillisUntilNext(at(12)))
    }

    @Test
    fun `정확히 5시 정각이면 다음 날로 넘긴다`() {
        // 지금 당장 실행하고 또 24시간 뒤에 실행하는 중복을 피한다
        assertEquals(24 * hourMs, DailySchedule.delayMillisUntilNext(at(5)))
    }

    @Test
    fun `자정 직후는 5시간 조금 안 되게 남는다`() {
        assertEquals(5 * hourMs - minuteMs, DailySchedule.delayMillisUntilNext(at(0, 1)))
    }

    @Test
    fun `시각을 바꿔서도 계산된다`() {
        assertEquals(3 * hourMs, DailySchedule.delayMillisUntilNext(at(20), hour = 23))
        assertEquals(22 * hourMs, DailySchedule.delayMillisUntilNext(at(1), hour = 23))
    }
}
