package com.snapvault.net

import com.snapvault.auth.TokenProvider
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * 자체 API 로 사진을 올린다. 인증은 OIDC 액세스 토큰(Bearer).
 *
 * 엔드포인트는 `POST /gallery/uploadZipFile` 하나를 그대로 쓴다. 이름은 zip 이지만
 * 서버가 이미지 파일도 받도록 확장될 예정이라, 사진 1장을 그대로 multipart 로 보낸다.
 * 덕분에 원장(사진 1장 = 1행)·재시도·예산 로직을 WebDAV 와 똑같이 쓸 수 있다.
 *
 * id_token 이 아니라 **액세스 토큰**을 보낸다 — id_token 은 `aud` 가 client_id 라서 401 이다.
 */
class ApiClient(
    baseUrl: String,
    private val tokens: TokenProvider,
) : UploadTarget {

    private val base: HttpUrl = requireNotNull(baseUrl.toHttpUrlOrNull()) {
        "API 주소 형식이 올바르지 않습니다: $baseUrl"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    override fun cancel() = client.dispatcher.cancelAll()

    override fun testConnection(): String? {
        val request = Request.Builder()
            .url(resolve("gallery", "date"))
            .get()
        return try {
            execute(request, forceRefresh = false).use { response ->
                when (response.code) {
                    in 200..299 -> null
                    401 -> "인증 실패 — 다시 로그인하세요 (401)"
                    403 -> "권한이 없습니다 (403)"
                    404 -> "주소를 찾을 수 없습니다 — API 주소를 확인하세요 (404)"
                    else -> "예상치 못한 응답 코드: ${response.code}"
                }
            }
        } catch (e: IOException) {
            "연결 실패: ${e.message}"
        }
    }

    /**
     * 사진 1장을 업로드한다.
     *
     * 401 은 한 번만 토큰을 강제 갱신해 재시도한다. 그래도 401 이면 재로그인이 필요한 상태다.
     *
     * @return 원장에 기록할 식별자. 서버 응답에 파일 식별자가 없어 `{date}/{파일명}` 을 쓴다.
     */
    override fun upload(request: UploadRequest): String {
        val zoned = Instant.ofEpochMilli(request.takenAtMs).atZone(ZoneId.systemDefault())
        val date = DATE_FORMAT.format(zoned)
        val title = TITLE_FORMAT.format(zoned)

        var forceRefresh = false
        while (true) {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                // dateOrder 는 보내지 않는다 — 생략해야 서버가 해당 date 의 그룹 번호를 잡는다.
                .addFormDataPart("date", date)
                .addFormDataPart("title", title)
                .addFormDataPart("tag", """["snapvault"]""")
                .addFormDataPart(
                    "file",
                    request.filename,
                    UriRequestBody(request.resolver, request.uri, request.size, request.mime),
                )
                .build()

            val call = Request.Builder()
                .url(resolve("gallery", "uploadZipFile"))
                .post(body)

            execute(call, forceRefresh).use { response ->
                if (response.code == 401 && !forceRefresh) {
                    forceRefresh = true
                    return@use // 토큰을 강제 갱신해 한 번만 재시도
                }
                return handle(response, request.filename, date)
            }
        }
    }

    // ------------------------------------------------------------------ 내부

    private fun handle(response: Response, filename: String, date: String): String {
        when (response.code) {
            in 200..299 -> Unit
            400 -> throw FatalUploadException("요청이 거부되었습니다 — 날짜/제목 형식 확인 (400)")
            401 -> throw FatalUploadException("인증 실패 — 다시 로그인하세요 (401)")
            403 -> throw FatalUploadException("권한이 없습니다 (403)")
            404 -> throw FatalUploadException("업로드 주소를 찾을 수 없습니다 (404)")
            413 -> throw FatalUploadException("서버의 업로드 크기 제한을 초과했습니다 (413)")
            else -> throw IOException("업로드 실패: $filename (${response.code})")
        }

        // 200 이어도 본문의 data 가 "N" 이면 서버가 파일을 못 받은 것이다.
        val payload = response.body?.string().orEmpty()
        val data = runCatching { JSONObject(payload).optString("data") }.getOrNull()
        if (data == "N") {
            throw FatalUploadException("서버가 파일을 받지 못했습니다 (data=N): $filename")
        }
        return "$date/$filename"
    }

    private fun execute(builder: Request.Builder, forceRefresh: Boolean): Response {
        val request = builder
            .header("Authorization", "Bearer ${tokens.accessToken(forceRefresh)}")
            .header("User-Agent", USER_AGENT)
            .build()
        return client.newCall(request).execute()
    }

    private fun resolve(vararg segments: String): HttpUrl =
        base.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    private companion object {
        const val USER_AGENT = "SnapVault/0.3 (Android)"

        /** `gallery` 는 `(date char(8), date_order int)` 로 그룹을 만든다. */
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")

        /** `title` 이 NOT NULL 이라 날짜 문자열을 넣는다. */
        val TITLE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    }
}
