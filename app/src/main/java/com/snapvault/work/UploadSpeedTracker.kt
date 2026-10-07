package com.snapvault.work

/**
 * 업로드 속도를 최근 [WINDOW]개 파일의 이동평균으로 추정한다.
 *
 * Worker 와 UI 스레드가 동시에 접근하므로 모든 연산을 `synchronized` 로 감싼다.
 */
class UploadSpeedTracker {

    private data class Sample(val bytes: Long, val elapsedMs: Long)

    private val samples = ArrayDeque<Sample>()
    private val lock = Any()

    fun record(bytes: Long, elapsedMs: Long) {
        if (elapsedMs <= 0L) return
        synchronized(lock) {
            samples.addLast(Sample(bytes, elapsedMs))
            if (samples.size > WINDOW) samples.removeFirst()
        }
    }

    fun currentBytesPerSecond(): Long = synchronized(lock) {
        val totalElapsed = samples.sumOf { it.elapsedMs }
        if (totalElapsed == 0L) return 0L
        samples.sumOf { it.bytes } * 1000L / totalElapsed
    }

    fun reset() = synchronized(lock) { samples.clear() }

    companion object {
        private const val WINDOW = 5
    }
}
