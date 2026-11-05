package com.snapvault.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

/**
 * 원장 DAO.
 *
 * 상태 변경은 전부 `@Insert`/`@Update` 로 엔티티를 통째로 쓴다 — 조건 계산은 Kotlin 에서 하고
 * SQL 로는 조회만 한다. 덕분에 컬럼 이름이나 `ContentValues` 키를 손으로 맞출 일이 없고,
 * 남은 조회 SQL 은 Room 이 컴파일 타임에 검증한다.
 */
@Dao
abstract class AssetDao {

    // ------------------------------------------------------------------ 조회

    @Query("SELECT * FROM assets WHERE id = :id")
    abstract fun find(id: Long): AssetEntity?

    @Query("SELECT * FROM assets WHERE id IN (:ids)")
    abstract fun findAll(ids: List<Long>): List<AssetEntity>

    @Query("SELECT * FROM assets WHERE status = :status")
    abstract fun byStatus(status: String): List<AssetEntity>

    @Query(
        "SELECT * FROM assets WHERE status = :status " +
            "ORDER BY updatedAt DESC LIMIT :limit",
    )
    abstract fun recentByStatus(status: String, limit: Int): List<AssetEntity>

    @Query("SELECT * FROM assets WHERE status = :pending AND nextRetryAt IS NOT NULL")
    abstract fun backedOff(pending: String): List<AssetEntity>

    @Query(
        "SELECT * FROM assets WHERE status IN (:statuses) " +
            "ORDER BY modifiedAt ASC LIMIT :limit",
    )
    abstract fun byStatuses(statuses: List<String>, limit: Int): List<AssetEntity>

    @Query(
        "SELECT * FROM assets " +
            "WHERE status = :pending AND (nextRetryAt IS NULL OR nextRetryAt <= :now) " +
            "ORDER BY modifiedAt ASC LIMIT :limit",
    )
    abstract fun claimable(pending: String, now: Long, limit: Int): List<AssetEntity>

    @Query("SELECT status, COUNT(*) AS count FROM assets GROUP BY status")
    abstract fun statusCounts(): List<StatusCount>

    @Query("SELECT COUNT(*) FROM assets WHERE status IN (:statuses)")
    abstract fun countByStatus(statuses: List<String>): Int

    // ------------------------------------------------------------------ 쓰기

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract fun insertIgnore(items: List<AssetEntity>): List<Long>

    @Update
    abstract fun update(items: List<AssetEntity>)

    @Update
    abstract fun update(item: AssetEntity)

    @Query("DELETE FROM assets")
    abstract fun deleteAll()

    @Query("DELETE FROM assets WHERE status IN (:statuses)")
    abstract fun deleteByStatus(statuses: List<String>): Int

    @Query("DELETE FROM assets WHERE id = :id")
    abstract fun deleteById(id: Long)

    @Query("DELETE FROM assets WHERE id IN (:ids)")
    abstract fun deleteByIds(ids: List<Long>)

    // -------------------------------------------------------------- 트랜잭션

    /**
     * 스캔 결과를 큐에 넣는다. 이미 있는 id 는 건드리지 않되,
     * 크기/수정시각이 달라졌으면(편집된 사진) 다시 pending 으로 되돌린다.
     */
    @Transaction
    open fun enqueue(items: List<AssetEntity>, pending: String, now: Long) {
        if (items.isEmpty()) return
        val rowIds = insertIgnore(items)

        // rowId 가 -1 인 항목 = 이미 존재해서 무시된 항목
        val existing = items.filterIndexed { index, _ -> rowIds[index] == -1L }
        if (existing.isEmpty()) return

        val stored = findAll(existing.map { it.id }).associateBy { it.id }
        val changed = existing.mapNotNull { incoming ->
            val old = stored[incoming.id] ?: return@mapNotNull null
            if (old.size == incoming.size && old.modifiedAt == incoming.modifiedAt) {
                null
            } else {
                old.copy(
                    filename = incoming.filename,
                    size = incoming.size,
                    modifiedAt = incoming.modifiedAt,
                    mime = incoming.mime,
                    status = pending,
                    attempts = 0,
                    nextRetryAt = null,
                    lastError = null,
                    updatedAt = now,
                )
            }
        }
        if (changed.isNotEmpty()) update(changed)
    }

    /** 처리할 배치를 원자적으로 점유한다. 조회와 uploading 표시가 한 트랜잭션에서 일어나야 한다. */
    @Transaction
    open fun claim(pending: String, uploading: String, now: Long, limit: Int): List<AssetEntity> {
        val batch = claimable(pending, now, limit)
        if (batch.isNotEmpty()) {
            update(batch.map { it.copy(status = uploading, updatedAt = now) })
        }
        return batch
    }

    /** [from] 상태인 행을 전부 [to] 로 옮긴다. [reset] 으로 재시도 관련 필드를 함께 손본다. */
    @Transaction
    open fun moveAll(
        from: String,
        to: String,
        now: Long,
        reset: Boolean,
    ): Int {
        val rows = byStatus(from)
        if (rows.isEmpty()) return 0
        update(
            rows.map {
                if (reset) {
                    it.copy(status = to, attempts = 0, nextRetryAt = null, lastError = null, updatedAt = now)
                } else {
                    it.copy(status = to, updatedAt = now)
                }
            },
        )
        return rows.size
    }

    /** 대기 중인 항목의 재시도 백오프를 없앤다. */
    @Transaction
    open fun clearBackoff(pending: String, now: Long): Int {
        val rows = backedOff(pending)
        if (rows.isEmpty()) return 0
        update(rows.map { it.copy(nextRetryAt = null, updatedAt = now) })
        return rows.size
    }
}
