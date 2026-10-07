package com.snapvault.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 백업 원장의 한 행 = 사진 한 장.
 *
 * [id] 는 MediaStore 의 `_ID` 를 그대로 쓴다. 같은 사진을 두 번 넣지 않기 위한 기준이고,
 * 편집으로 [size] / [modifiedAt] 이 바뀌면 다시 pending 으로 되돌린다.
 */
@Entity(
    tableName = "assets",
    indices = [
        Index(value = ["status", "nextRetryAt"]),
        Index(value = ["updatedAt"]),
    ],
)
data class AssetEntity(
    @PrimaryKey val id: Long,
    val filename: String,
    val size: Long,
    val modifiedAt: Long,
    val mime: String,
    val status: String,
    val attempts: Int = 0,
    val remotePath: String? = null,
    val nextRetryAt: Long? = null,
    val lastError: String? = null,
    val updatedAt: Long,
)

/** `GROUP BY status` 집계 결과 */
data class StatusCount(
    val status: String,
    val count: Int,
)
