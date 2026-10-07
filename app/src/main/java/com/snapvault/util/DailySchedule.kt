package com.snapvault.util

import java.time.Duration
import java.time.ZonedDateTime

/**
 * "매일 정해진 시각" 예약에 쓸 지연 시간 계산.
 *
 * Android 의존성이 없는 순수 로직이라 JVM 단위 테스트 대상이다.
 * ([현재 시각][now] 을 인자로 받는 이유도 테스트에서 시각을 고정하기 위함)
 */
object DailySchedule {

    /** 기본 백업 시각 — 새벽 5시 */
    const val DEFAULT_HOUR = 5

    /**
     * [now] 기준으로 다음 [hour] 시 정각까지 남은 밀리초.
     * 이미 그 시각을 지났으면 다음 날로 넘긴다.
     */
    fun delayMillisUntilNext(now: ZonedDateTime, hour: Int = DEFAULT_HOUR): Long {
        var next = now.withHour(hour).withMinute(0).withSecond(0).withNano(0)
        if (!next.isAfter(now)) {
            next = next.plusDays(1)
        }
        return Duration.between(now, next).toMillis()
    }
}
