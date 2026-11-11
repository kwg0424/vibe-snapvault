package com.snapvault.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore

/**
 * MediaStore 증분 스캐너. 사진과 동영상을 모두 본다.
 *
 * DATE_ADDED 는 **초** 단위다. 커서를 밀리초로 들고 있다가 초로 내릴 때 같은 초에
 * 추가된 항목이 누락되지 않도록 `>=` 로 질의하고, 중복은 원장의 PK 로 걸러낸다.
 */
class MediaScanner(private val context: Context) {

    data class Item(
        val id: Long,
        val name: String,
        val size: Long,
        val addedAtMs: Long,
        val mime: String,
    )

    /**
     * 사진과 동영상을 함께 가져와 추가된 순서로 돌려준다.
     *
     * 두 컬렉션을 각각 질의한 뒤 합쳐서 오래된 것부터 [limit] 개만 자른다.
     * 그래야 커서가 한쪽으로만 앞서 나가 다른 쪽을 건너뛰는 일이 없다.
     * 기본값은 무제한 — "과거 사진도 백업"을 켠 경우 한 번에 전체를 큐에 넣는다.
     */
    fun query(sinceMs: Long, limit: Int = Int.MAX_VALUE): List<Item> {
        val found = mutableListOf<Item>()
        found += queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, sinceMs, limit)
        found += queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, sinceMs, limit)
        return found.sortedBy { it.addedAtMs }.take(limit)
    }

    private fun queryCollection(collection: Uri, sinceMs: Long, limit: Int): List<Item> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.MIME_TYPE,
        )
        val sinceSec = (sinceMs / 1000L).coerceAtLeast(0L)
        val (scopeClause, scopeArg) = dcimScope()
        val out = mutableListOf<Item>()

        context.contentResolver.query(
            collection,
            projection,
            "${MediaStore.MediaColumns.DATE_ADDED} >= ? AND $scopeClause",
            arrayOf(sinceSec.toString(), scopeArg),
            "${MediaStore.MediaColumns.DATE_ADDED} ASC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)

            while (c.moveToNext() && out.size < limit) {
                val id = c.getLong(idCol)
                val size = c.getLong(sizeCol)
                if (size <= 0L) continue // 아직 기록이 끝나지 않은 파일은 다음 스캔으로 넘긴다
                out += Item(
                    id = id,
                    name = c.getString(nameCol) ?: "MEDIA_$id",
                    size = size,
                    addedAtMs = c.getLong(addedCol) * 1000L,
                    mime = c.getString(mimeCol) ?: "application/octet-stream",
                )
            }
        }
        return out
    }

    /** 백업 대상(DCIM 하위 사진 + 동영상) 개수 */
    fun totalCount(): Int =
        countIn(MediaStore.Images.Media.EXTERNAL_CONTENT_URI) +
            countIn(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)

    /**
     * 주어진 id 중 기기에 실제로 남아있는 것만 돌려준다.
     *
     * 원장에서 삭제된 사진을 걸러낼 때 쓴다. `Files` 컬렉션을 쓰면 사진/동영상 구분 없이
     * 한 번에 확인할 수 있다. SQLite 변수 개수 제한을 피하려 청크로 나눠 질의한다.
     */
    fun existingIds(ids: List<Long>): Set<Long> {
        if (ids.isEmpty()) return emptySet()
        val found = mutableSetOf<Long>()
        ids.chunked(500).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns._ID} IN ($placeholders)",
                chunk.map { it.toString() }.toTypedArray(),
                null,
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                while (c.moveToNext()) found += c.getLong(idCol)
            }
        }
        return found
    }

    private fun countIn(collection: Uri): Int {
        val (scopeClause, scopeArg) = dcimScope()
        return context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            scopeClause,
            arrayOf(scopeArg),
            null,
        )?.use { it.count } ?: 0
    }

    /**
     * 백업 범위를 `DCIM/` 하위로 제한하는 조건.
     *
     * 스크린샷(`Pictures/`), 다운로드, 메신저가 받은 파일은 제외된다 — 카메라로 찍은 것만 올린다.
     *
     * `RELATIVE_PATH` 는 API 29 부터라 그 이하에서는 절대경로(`DATA`)로 대신 거른다.
     * `RELATIVE_PATH` 값은 `DCIM/Camera/` 처럼 앞 슬래시 없이 끝에만 붙는 형태다.
     */
    private fun dcimScope(): Pair<String, String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to "${Environment.DIRECTORY_DCIM}/%"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.MediaColumns.DATA} LIKE ?" to "%/${Environment.DIRECTORY_DCIM}/%"
        }

    /**
     * 업로드할 때 쓸 content URI.
     *
     * 사진과 동영상은 컬렉션이 달라서 mime 으로 갈라야 한다 —
     * 잘못된 컬렉션으로 만들면 `openInputStream` 이 열리지 않는다.
     */
    fun uriFor(id: Long, mime: String): Uri {
        val collection = if (mime.startsWith("video/")) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        return ContentUris.withAppendedId(collection, id)
    }

    /**
     * 지금 이 순간 기기에 있는 실제 파일 크기. 없으면 null(=삭제됨).
     *
     * 큐에 넣을 때 기록해 둔 크기를 그대로 믿으면 안 된다 — 큐에 들어간 뒤 사진이
     * 편집(크롭/필터 등)되면 실제 파일 크기가 바뀌는데, 옛 크기를 Content-Length 로
     * 선언한 채 올리면 실제 바이트 수와 달라 OkHttp 가 전송 자체를 막아버린다
     * ("expected N bytes but received M"). 업로드 직전에 항상 다시 확인한다.
     */
    fun currentSize(id: Long, mime: String): Long? {
        val collection = if (mime.startsWith("video/")) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        return context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns.SIZE),
            "${MediaStore.MediaColumns._ID} = ?",
            arrayOf(id.toString()),
            null,
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
    }

    companion object {
        /**
         * 백업 범위가 바뀔 때마다 올린다.
         * 1 = DCIM 하위 사진만, 2 = DCIM 하위 사진 + 동영상
         */
        const val SCOPE_VERSION = 2
    }
}
