package com.snapvault.net

import android.content.ContentResolver
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.FileNotFoundException
import java.io.IOException

/**
 * 재시도해도 의미 없는 오류 — 인증 실패, 용량 초과, 설정 오류 등.
 * 이게 던져지면 Worker 는 큐 전체를 태우지 않고 즉시 멈춘다.
 */
class FatalUploadException(message: String) : IOException(message)

/** 업로드하려던 사진/동영상이 이미 기기에서 삭제된 경우. 재시도해도 의미가 없다. */
class MediaMissingException(message: String) : IOException(message)

data class UploadRequest(
    val resolver: ContentResolver,
    val uri: Uri,
    val filename: String,
    val size: Long,
    val mime: String,
    /** 사진이 추가된 시각. 원격 폴더/그룹을 어떻게 나눌지는 각 대상이 알아서 정한다. */
    val takenAtMs: Long,
)

/**
 * 백업 대상. WebDAV 든 자체 API 든 [BackupWorker] 입장에서는 똑같이 보인다.
 *
 * 구현체는 **블로킹**이다 — `Dispatchers.IO` 에서 호출할 것.
 */
interface UploadTarget {

    /** 연결/인증 확인. 성공하면 null, 실패하면 사용자에게 보여줄 메시지를 돌려준다. */
    fun testConnection(): String?

    /** @return 원장에 기록할 원격 식별자 (WebDAV 는 경로, 자체 API 는 그룹/파일명) */
    fun upload(request: UploadRequest): String

    /** 진행 중인 전송을 즉시 끊는다. "중지"를 눌렀을 때 블로킹 중인 네트워크 호출을 깨우기 위함. */
    fun cancel() {}
}

/**
 * `content://` 를 그대로 소켓에 흘려보내는 RequestBody.
 * 캐시에 임시 복사본을 만들지 않으므로 여유 공간 확인도, 복사본 삭제도 필요 없다.
 */
class UriRequestBody(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val size: Long,
    private val mime: String,
) : RequestBody() {

    override fun contentType() = mime.toMediaTypeOrNull()

    override fun contentLength() = size

    override fun writeTo(sink: BufferedSink) {
        // 행이 아예 사라진 MediaStore id 는 null 을 돌려주지 않고 FileNotFoundException 을
        // 던진다("No item at content://...") — null 체크만으론 못 잡는다.
        val input = try {
            resolver.openInputStream(uri)
        } catch (e: FileNotFoundException) {
            throw MediaMissingException("사진을 열 수 없습니다 — 이미 삭제된 것으로 보입니다: $uri")
        } ?: throw MediaMissingException("사진을 열 수 없습니다 — 이미 삭제된 것으로 보입니다: $uri")
        input.use {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = it.read(buffer)
                if (read == -1) break
                sink.write(buffer, 0, read)
            }
        }
    }
}
