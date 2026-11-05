package com.snapvault.data

import android.content.Context
import androidx.room.Room
import com.snapvault.util.Backoff

/**
 * 백업 원장. 어떤 사진을 올렸고 무엇이 남았는지의 유일한 진실 공급원.
 *
 * 저장은 Room([AssetDao]) 이 맡고, 이 클래스는 호출부가 쓰기 편한 모양으로 감싼다.
 * 모든 메서드는 **블로킹**이다 — 반드시 `Dispatchers.IO` 에서 호출할 것.
 */
class Ledger(context: Context) {

    data class Pending(
        val id: Long,
        val filename: String,
        val size: Long,
        val modifiedAt: Long,
        val mime: String,
        val attempts: Int,
    )

    data class Stats(
        val total: Int = 0,
        val uploaded: Int = 0,
        val pending: Int = 0,
        val failed: Int = 0,
    ) {
        /** 대기/실패가 없으면 (총량이 0이어도) 100% 로 본다. */
        val progress: Float
            get() = if (pending == 0 && failed == 0) 1f else uploaded.toFloat() / total.toFloat()
    }

    data class Entry(
        val id: Long,
        val filename: String,
        val detail: String,
        val at: Long,
    )

    private val dao: AssetDao

    init {
        // 0.1.0 까지 쓰던 SQLiteOpenHelper 원장은 Room 스키마와 호환되지 않는다.
        // 원장은 다시 스캔하면 복원되므로 그냥 버린다.
        context.deleteDatabase(LEGACY_DB_NAME)
        dao = Room.databaseBuilder(
            context.applicationContext,
            SnapVaultDatabase::class.java,
            DB_NAME,
        ).build().assets()
    }

    /** 스캔 결과를 큐에 넣는다. */
    fun enqueue(items: List<MediaScanner.Item>) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        dao.enqueue(
            items = items.map {
                AssetEntity(
                    id = it.id,
                    filename = it.name,
                    size = it.size,
                    modifiedAt = it.addedAtMs,
                    mime = it.mime,
                    status = STATUS_PENDING,
                    updatedAt = now,
                )
            },
            pending = STATUS_PENDING,
            now = now,
        )
    }

    /** 처리할 배치를 원자적으로 점유한다. */
    fun claimBatch(limit: Int): List<Pending> =
        dao.claim(STATUS_PENDING, STATUS_UPLOADING, System.currentTimeMillis(), limit)
            .map { Pending(it.id, it.filename, it.size, it.modifiedAt, it.mime, it.attempts) }

    fun markUploaded(id: Long, remotePath: String) {
        val row = dao.find(id) ?: return
        dao.update(
            row.copy(
                status = STATUS_UPLOADED,
                remotePath = remotePath,
                nextRetryAt = null,
                lastError = null,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /**
     * 실패 기록. [retryable] 이면 지수 백오프로 pending 으로 되돌리고,
     * 시도 횟수가 [MAX_ATTEMPTS] 를 넘으면 failed 로 고정한다.
     */
    fun markFailed(id: Long, error: String, retryable: Boolean) {
        val row = dao.find(id) ?: return
        val now = System.currentTimeMillis()
        val attempts = row.attempts + 1
        val giveUp = !retryable || attempts >= MAX_ATTEMPTS
        dao.update(
            row.copy(
                status = if (giveUp) STATUS_FAILED else STATUS_PENDING,
                attempts = attempts,
                nextRetryAt = if (giveUp) null else now + Backoff.millis(attempts),
                lastError = error.take(300),
                updatedAt = now,
            ),
        )
    }

    /**
     * `uploading` 으로 남은 고아 행을 회수한다.
     *
     * 업로드 루프는 프로세스 단위 Mutex 로 한 번에 하나만 돈다. 따라서 **락을 잡은 시점에
     * `uploading` 인 행은 정의상 전부 고아**다 — 직전 실행이 취소됐거나 프로세스가 죽은 것이다.
     * 타임아웃을 두면 그 시간 동안 해당 사진이 집히지 않아 백업이 멈춘 것처럼 보인다.
     */
    fun resetOrphans(): Int =
        dao.moveAll(STATUS_UPLOADING, STATUS_PENDING, System.currentTimeMillis(), reset = false)

    /** 사용자가 "지금 백업"을 눌렀으면 30분 뒤로 밀려 있어도 즉시 시도해야 한다. */
    fun clearBackoff(): Int = dao.clearBackoff(STATUS_PENDING, System.currentTimeMillis())

    fun retryAllFailed(): Int =
        dao.moveAll(STATUS_FAILED, STATUS_PENDING, System.currentTimeMillis(), reset = true)

    fun stats(): Stats {
        var uploaded = 0
        var pending = 0
        var failed = 0
        for (row in dao.statusCounts()) {
            when (row.status) {
                STATUS_UPLOADED -> uploaded = row.count
                STATUS_FAILED -> failed = row.count
                STATUS_PENDING, STATUS_UPLOADING -> pending += row.count
            }
        }
        return Stats(uploaded + pending + failed, uploaded, pending, failed)
    }

    fun pendingCount(): Int = dao.countByStatus(listOf(STATUS_PENDING, STATUS_UPLOADING))

    fun recentUploads(limit: Int): List<Entry> =
        dao.recentByStatus(STATUS_UPLOADED, limit).map {
            Entry(it.id, it.filename, it.remotePath.orEmpty(), it.updatedAt)
        }

    fun recentFailures(limit: Int): List<Entry> =
        dao.recentByStatus(STATUS_FAILED, limit).map {
            Entry(it.id, it.filename, it.lastError.orEmpty(), it.updatedAt)
        }

    /**
     * "대기" 목록 — 대기/업로드 중인 것만 보여준다.
     *
     * 실패는 여기 포함하지 않는다 — "실패 목록"이 따로 있는데 같은 항목이 서로 다른 정렬로
     * 두 군데에 겹쳐 보이면 순서가 뒤섞인 것처럼 보인다.
     */
    fun pendingEntries(limit: Int): List<Entry> =
        dao.byStatuses(listOf(STATUS_PENDING, STATUS_UPLOADING), limit).map {
            val detail = if (it.status == STATUS_UPLOADING) "업로드 중" else "대기 중"
            Entry(it.id, it.filename, detail, it.modifiedAt)
        }

    fun clear() = dao.deleteAll()

    /** 아직 못 올린 항목만 비운다. 이미 올린 기록은 남겨 중복 업로드를 막는다. */
    fun clearQueued(): Int =
        dao.deleteByStatus(listOf(STATUS_PENDING, STATUS_UPLOADING, STATUS_FAILED))

    /** 기기에서 이미 삭제된 것으로 확인된 항목을 원장에서 지운다. */
    fun remove(id: Long) = dao.deleteById(id)

    /**
     * 대기/업로드중/실패 상태인 항목 중 기기에서 이미 삭제된 것을 선제적으로 걸러낸다.
     *
     * 업로드를 실제로 시도해야만 걸리는 [MediaMissingException] 경로와 달리, 이미 재시도
     * 한도를 넘겨 "실패"로 고정된 행은 사용자가 재시도를 누르기 전까지 다시 시도되지 않아
     * 그 경로로는 안 걸러진다 — 그래서 스캔마다 한 번씩 직접 확인해 지운다.
     *
     * @return 제거한 항목 수
     */
    fun pruneMissing(scanner: MediaScanner): Int {
        val candidates = dao.byStatuses(
            listOf(STATUS_PENDING, STATUS_UPLOADING, STATUS_FAILED),
            Int.MAX_VALUE,
        )
        if (candidates.isEmpty()) return 0
        val existing = scanner.existingIds(candidates.map { it.id })
        val missingIds = candidates.map { it.id }.filterNot { it in existing }
        if (missingIds.isNotEmpty()) dao.deleteByIds(missingIds)
        return missingIds.size
    }

    companion object {
        private const val DB_NAME = "snapvault-ledger.db"
        private const val LEGACY_DB_NAME = "snapvault.db"

        const val STATUS_PENDING = "pending"
        const val STATUS_UPLOADING = "uploading"
        const val STATUS_UPLOADED = "uploaded"
        const val STATUS_FAILED = "failed"

        val MAX_ATTEMPTS = Backoff.MAX_ATTEMPTS
    }
}
