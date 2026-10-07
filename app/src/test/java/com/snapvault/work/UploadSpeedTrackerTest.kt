package com.snapvault.work

import org.junit.Assert.assertEquals
import org.junit.Test

class UploadSpeedTrackerTest {

    @Test
    fun `샘플이 없으면 0을 돌려준다`() {
        assertEquals(0L, UploadSpeedTracker().currentBytesPerSecond())
    }

    @Test
    fun `누적 바이트 나누기 누적 시간으로 평균 속도를 계산한다`() {
        val tracker = UploadSpeedTracker()
        tracker.record(bytes = 1_000_000, elapsedMs = 1000) // 1 MB/s
        tracker.record(bytes = 3_000_000, elapsedMs = 1000) // 3 MB/s
        // 창 안 두 샘플의 평균: (1,000,000+3,000,000) / (1000+1000) * 1000 = 2,000,000
        assertEquals(2_000_000L, tracker.currentBytesPerSecond())
    }

    @Test
    fun `창 크기를 넘으면 가장 오래된 샘플을 버린다`() {
        val tracker = UploadSpeedTracker()
        repeat(5) { tracker.record(bytes = 1_000, elapsedMs = 1000) } // 창을 1 KB/s로 채움
        tracker.record(bytes = 10_000, elapsedMs = 1000) // 가장 오래된 샘플을 밀어냄
        // 남은 5개: 1,000 * 4 + 10,000 = 14,000 bytes / 5000 ms * 1000
        assertEquals(2_800L, tracker.currentBytesPerSecond())
    }

    @Test
    fun `reset 이후에는 다시 0을 돌려준다`() {
        val tracker = UploadSpeedTracker()
        tracker.record(bytes = 1_000_000, elapsedMs = 1000)
        tracker.reset()
        assertEquals(0L, tracker.currentBytesPerSecond())
    }
}
