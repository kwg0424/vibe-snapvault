package com.snapvault.net

import com.snapvault.data.BackupConfig
import com.snapvault.util.Naming
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * 최소한의 WebDAV 클라이언트 — PROPFIND / MKCOL / PUT / MOVE / DELETE.
 *
 * 업로드는 `name.part` 로 PUT 한 뒤 MOVE 로 확정한다. 전송이 중간에 끊겨도
 * 서버에 깨진 사진이 정식 파일명으로 남지 않게 하기 위한 것.
 */
class WebDavClient(cfg: BackupConfig) : UploadTarget {

    private val base: HttpUrl = requireNotNull(cfg.serverUrl.toHttpUrlOrNull()) {
        "서버 URL 형식이 올바르지 않습니다: ${cfg.serverUrl}"
    }
    private val auth = Credentials.basic(cfg.username, cfg.password)
    private val basePath = cfg.remoteBasePath

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.MINUTES)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        // https -> http 강등 리다이렉트는 따라가지 않는다.
        // 리버스 프록시가 끝 슬래시를 붙이며 `Location: http://...` 를 주는 경우가 실제로 있고,
        // 그대로 따라가면 Basic 인증 헤더가 평문으로 나간다.
        .followSslRedirects(false)
        .build()

    /** 이미 MKCOL 을 확인한 경로. 사진마다 MKCOL 을 반복하지 않기 위한 캐시. */
    private val ensuredDirs = mutableSetOf<String>()

    override fun cancel() = client.dispatcher.cancelAll()

    // ---------------------------------------------------------------- 공개 API

    /**
     * 연결/인증 확인. 성공하면 null, 실패하면 사용자에게 보여줄 메시지를 돌려준다.
     *
     * 백업 폴더는 첫 업로드 때 MKCOL 로 만들어지므로, 아직 없다는 이유로 실패를 내면 안 된다.
     * [basePath] 가 404 면 루트로 한 번 더 확인한다.
     */
    override fun testConnection(): String? {
        val code = try {
            propfind(basePath)
        } catch (e: IOException) {
            return "연결 실패: ${e.message}"
        }
        if (code == 200 || code == 207) return null

        if (code == 404 && basePath.trim('/').isNotEmpty()) {
            val rootCode = try {
                propfind("")
            } catch (e: IOException) {
                return "연결 실패: ${e.message}"
            }
            if (rootCode == 200 || rootCode == 207) return null
            return describe(rootCode)
        }
        return describe(code)
    }

    /**
     * 사진을 업로드한다.
     *
     * 목적지에 같은 이름이 이미 있으면(MOVE 412) 원격 크기를 확인해 판정한다.
     *  - 크기가 같다 → 같은 사진이 이미 올라가 있음. 임시 파일만 치우고 완료.
     *  - 크기가 다르다 → **다른 사진**이다. `name_1.jpg`, `name_2.jpg` … 로 비켜서 저장한다.
     *
     * 원장(로컬 DB)이 없어진 채로(예: 앱을 지웠다 다시 설치) 다시 스캔되면 이미 올라간
     * 사진도 "새 파일"로 보인다 — 매번 전체를 다시 전송한 뒤에야 중복인 걸 알면 낭비가 크므로,
     * 전송 전에 먼저 같은 이름·크기 파일이 있는지 확인해 있으면 아예 올리지 않는다.
     *
     * @return 실제로 저장된 원격 경로
     */
    override fun upload(request: UploadRequest): String {
        val dirPath = remoteDirFor(request.takenAtMs)
        val filename = request.filename
        ensureDir(dirPath)

        val finalPath = "$dirPath/$filename"
        if (contentLengthOf(finalPath) == request.size) return finalPath

        // 앞에 점을 붙인 숨김파일로 두지 않는다 — 일부 서버/리버스 프록시가 보안상
        // "."으로 시작하는 경로를 차단해 PUT 이 404 로 떨어지는 경우가 있다.
        val partPath = "$dirPath/$filename.part"

        val (putCode, putDetail) = put(
            partPath,
            UriRequestBody(request.resolver, request.uri, request.size, request.mime),
        )
        if (putCode !in 200..299) {
            val message = if (putDetail.isNotBlank()) {
                "업로드(PUT) 실패: $filename [$putDetail]"
            } else {
                "업로드(PUT) 실패: $filename"
            }
            throw classify(putCode, message)
        }

        var candidate = filename
        var collisions = 0
        while (true) {
            val targetPath = "$dirPath/$candidate"
            val moveCode = move(partPath, targetPath)
            if (moveCode in 200..299) return targetPath
            if (moveCode != 412) throw classify(moveCode, "확정(MOVE) 실패: $candidate")

            if (contentLengthOf(targetPath) == request.size) {
                runCatching { delete(partPath) }
                return targetPath
            }

            collisions++
            if (collisions > MAX_COLLISION_RETRIES) {
                runCatching { delete(partPath) }
                throw FatalUploadException(
                    "이름이 같은 다른 파일이 너무 많습니다: $dirPath/$filename",
                )
            }
            candidate = Naming.suffixedFilename(filename, collisions)
        }
    }

    /** `{기본경로}/yyyy` */
    private fun remoteDirFor(takenAtMs: Long): String {
        val date = Instant.ofEpochMilli(takenAtMs).atZone(ZoneId.systemDefault())
        return "$basePath/${DIR_FORMAT.format(date)}"
    }

    private fun ensureDir(path: String) {
        var acc = ""
        for (segment in path.split('/').filter { it.isNotEmpty() }) {
            acc = "$acc/$segment"
            if (!ensuredDirs.add(acc)) continue
            when (val code = mkcol(acc)) {
                201, 405 -> Unit // 생성됨 / 이미 존재함
                401, 403 -> throw FatalUploadException("폴더 생성 권한이 없습니다: $acc ($code)")
                507 -> throw FatalUploadException("서버 저장 공간이 부족합니다 (507)")
                else -> if (code !in 200..299) {
                    ensuredDirs.remove(acc)
                    throw IOException("MKCOL 실패: $acc ($code)")
                }
            }
        }
    }

    // ------------------------------------------------------------- HTTP 메서드

    /** 컬렉션(폴더) 대상 PROPFIND */
    private fun propfind(path: String): Int =
        execute(
            Request.Builder()
                .url(resolve(path, collection = true))
                .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
                .header("Depth", "0"),
        )

    /** 원격 파일 크기. 조회할 수 없으면 null — 그 경우 호출부는 "다른 파일"로 간주한다. */
    private fun contentLengthOf(path: String): Long? {
        val request = Request.Builder()
            .url(resolve(path))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML))
            .header("Depth", "0")
            .header("Authorization", auth)
            .header("User-Agent", USER_AGENT)
            .build()
        return client.newCall(request).execute().use { response ->
            if (response.code != 207 && response.code != 200) return@use null
            val body = response.body?.string() ?: return@use null
            CONTENT_LENGTH.find(body)?.groupValues?.get(1)?.toLongOrNull()
        }
    }

    private fun mkcol(path: String): Int =
        execute(
            Request.Builder()
                .url(resolve(path, collection = true))
                .method("MKCOL", EMPTY_BODY),
        )

    /**
     * PUT 만 실패 시 응답 본문을 함께 돌려준다 — 같은 파일이 몇 시간째 똑같이 404 로
     * 죽는 경우처럼, 상태 코드만으로는 "진짜 WebDAV 404"인지 "리버스 프록시가 만든
     * 에러 페이지"인지 구분이 안 돼 다음 디버깅 리포트에 원인을 남기기 위함이다.
     */
    private fun put(path: String, body: RequestBody): Pair<Int, String> {
        val request = Request.Builder()
            .url(resolve(path))
            .put(body)
            .header("Authorization", auth)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            val detail = if (response.code !in 200..299) {
                runCatching { response.body?.string() }.getOrNull().orEmpty().take(200)
            } else {
                ""
            }
            return response.code to detail
        }
    }

    /**
     * MOVE. `Destination` 은 **경로만** 보낸다.
     *
     * nginx 의 dav 모듈은 TLS 를 종단하는 프록시 뒤에서 자기 자신을 http 로 인식하기 때문에,
     * `https://` 로 시작하는 Destination 을 400 으로 거부한다. 경로만 주면 스킴 비교 자체가 없다.
     * (전송은 그대로 https 다 — Destination 은 같은 서버 안의 위치를 가리키는 값일 뿐이다)
     *
     * RFC 4918 은 절대 URI 를 권장하므로, 400 이 오면 절대 URI 로 한 번만 재시도한다.
     */
    private fun move(from: String, to: String): Int {
        val target = resolve(to)
        val code = moveTo(from, target.encodedPath)
        return if (code == 400) moveTo(from, target.toString()) else code
    }

    private fun moveTo(from: String, destination: String): Int =
        execute(
            Request.Builder()
                .url(resolve(from))
                .method("MOVE", EMPTY_BODY)
                .header("Destination", destination)
                .header("Overwrite", "F"),
        )

    private fun delete(path: String): Int =
        execute(Request.Builder().url(resolve(path)).delete())

    private fun execute(builder: Request.Builder): Int {
        val request = builder
            .header("Authorization", auth)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { return it.code }
    }

    /**
     * 경로 세그먼트 단위로 인코딩 — 한글/공백/`#` 파일명 대응.
     *
     * [collection] 이면 끝에 슬래시를 붙인다. WebDAV 에서 컬렉션은 `/` 로 끝나는 것이 정규형이고,
     * nginx 계열 서버는 슬래시가 없으면 301 로 되돌려 보낸다 — 그 Location 이 `http://` 로
     * 강등되는 구성이 흔해서, 애초에 리다이렉트를 만들지 않는 편이 안전하다.
     */
    private fun resolve(path: String, collection: Boolean = false): HttpUrl {
        val builder = base.newBuilder()
        for (segment in path.split('/').filter { it.isNotEmpty() }) {
            builder.addPathSegment(segment)
        }
        val url = builder.build()
        return if (collection && !url.encodedPath.endsWith("/")) {
            url.newBuilder().encodedPath(url.encodedPath + "/").build()
        } else {
            url
        }
    }

    private fun describe(code: Int): String = when (code) {
        // followSslRedirects(false) 때문에 https->http 강등 리다이렉트는 여기로 떨어진다.
        301, 302, 307, 308 ->
            "서버가 다른 주소로 redirect 합니다 ($code) — 서버 URL 이 정확한지, " +
                "리버스 프록시가 http 로 되돌려 보내고 있지 않은지 확인하세요"
        401 -> "인증 실패 — 아이디 또는 비밀번호를 확인하세요 (401)"
        403 -> "접근 거부 — 계정에 쓰기 권한이 있는지 확인하세요 (403)"
        404 -> "경로를 찾을 수 없습니다 — 서버 URL 을 확인하세요 (404)"
        405 -> "이 주소는 WebDAV 엔드포인트가 아닙니다 (405)"
        else -> "예상치 못한 응답 코드: $code"
    }

    private fun classify(code: Int, message: String): IOException = when (code) {
        401, 403 -> FatalUploadException("$message — 인증/권한 오류 ($code)")
        413 -> FatalUploadException("$message — 서버의 업로드 크기 제한을 초과했습니다 (413)")
        507 -> FatalUploadException("$message — 서버 저장 공간 부족 (507)")
        else -> IOException("$message ($code)")
    }

    companion object {
        private const val USER_AGENT = "SnapVault/0.2 (Android)"

        /** 같은 이름의 다른 파일을 몇 번까지 비켜서 저장할지 */
        private const val MAX_COLLISION_RETRIES = 20

        private val XML = "application/xml; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null, 0, 0)
        private const val PROPFIND_BODY =
            """<?xml version="1.0" encoding="utf-8"?>""" +
                """<d:propfind xmlns:d="DAV:"><d:prop>""" +
                """<d:resourcetype/><d:getcontentlength/>""" +
                """</d:prop></d:propfind>"""

        /** 네임스페이스 접두사(d:, D:, lp1: …)에 구애받지 않게 느슨하게 매칭한다. */
        private val CONTENT_LENGTH =
            Regex("""getcontentlength[^>]*>\s*(\d+)\s*<""", RegexOption.IGNORE_CASE)

        private val DIR_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy")
    }
}
