package com.snapvault.util

/**
 * Android 의존성이 없는 순수 로직. JVM 단위 테스트 대상이다.
 * (`app/src/test/java/com/snapvault/util/NamingTest.kt`)
 */
object Naming {

    /**
     * 사용자가 "nas.local/dav" 처럼 스킴 없이 입력해도 받아준다.
     *
     * 입력란에 `https://` 만 미리 채워 두므로, **스킴만 있고 호스트가 없으면 빈 값으로 본다** —
     * 그래야 아직 주소를 안 적은 상태가 "설정 완료"로 오인되지 않는다.
     */
    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""

        val hasScheme = trimmed.startsWith("http://") || trimmed.startsWith("https://")
        val host = if (hasScheme) trimmed.substringAfter("://") else trimmed
        if (host.trim('/').isBlank()) return ""

        val withScheme = if (hasScheme) trimmed else "https://$trimmed"
        return withScheme.trimEnd('/')
    }

    /** 백업 대상 경로를 "/a/b" 형태로 정규화한다. 비면 빈 문자열(= 서버 루트). */
    fun normalizeBasePath(raw: String): String {
        val trimmed = raw.trim().trim('/')
        return if (trimmed.isEmpty()) "" else "/$trimmed"
    }

    /**
     * 파일명 충돌 시 쓰는 대체 이름. `IMG_0001.jpg` + 1 → `IMG_0001_1.jpg`
     *
     * 확장자가 없거나(`noext`) 숨김 파일(`.hidden`) 이면 통째로 이름으로 보고 뒤에 붙인다.
     */
    fun suffixedFilename(filename: String, index: Int): String {
        val dot = filename.lastIndexOf('.')
        return if (dot <= 0) {
            "${filename}_$index"
        } else {
            "${filename.substring(0, dot)}_$index${filename.substring(dot)}"
        }
    }
}

object Backoff {

    const val MAX_ATTEMPTS = 6

    /** 30s → 2m → 8m → 32m → 2h(이후 동일) */
    fun millis(attempts: Int): Long {
        val capped = attempts.coerceIn(1, 5)
        return 30_000L * (1L shl (2 * (capped - 1)))
    }
}
