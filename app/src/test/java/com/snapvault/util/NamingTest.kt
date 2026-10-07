package com.snapvault.util

import org.junit.Assert.assertEquals
import org.junit.Test

class NamingTest {

    // ------------------------------------------------------------ normalizeUrl

    @Test
    fun `스킴이 없으면 https 를 붙인다`() {
        assertEquals("https://nas.local/dav", Naming.normalizeUrl("nas.local/dav"))
    }

    @Test
    fun `이미 스킴이 있으면 그대로 둔다`() {
        assertEquals("http://10.0.2.2:8080", Naming.normalizeUrl("http://10.0.2.2:8080"))
        assertEquals("https://cloud.example.com", Naming.normalizeUrl("https://cloud.example.com"))
    }

    @Test
    fun `끝 슬래시와 공백을 제거한다`() {
        assertEquals("https://cloud.example.com/dav", Naming.normalizeUrl("  cloud.example.com/dav/  "))
    }

    @Test
    fun `빈 입력은 빈 문자열로 남긴다`() {
        assertEquals("", Naming.normalizeUrl(""))
        assertEquals("", Naming.normalizeUrl("   "))
    }

    @Test
    fun `스킴만 있으면 아직 입력 전으로 본다`() {
        // 입력란에 기본으로 채워 둔 "https://" 를 그대로 둔 상태
        assertEquals("", Naming.normalizeUrl("https://"))
        assertEquals("", Naming.normalizeUrl("http://"))
        assertEquals("", Naming.normalizeUrl("  https://  "))
        assertEquals("", Naming.normalizeUrl("https:///"))
    }

    @Test
    fun `스킴에 호스트가 한 글자라도 있으면 유효하다`() {
        assertEquals("https://a", Naming.normalizeUrl("https://a"))
        assertEquals("https://nas.local", Naming.normalizeUrl("https://nas.local/"))
    }

    // ------------------------------------------------------- normalizeBasePath

    @Test
    fun `백업 경로는 앞에만 슬래시를 붙인다`() {
        assertEquals("/SnapVault", Naming.normalizeBasePath("SnapVault"))
        assertEquals("/SnapVault", Naming.normalizeBasePath("/SnapVault/"))
        assertEquals("/a/b", Naming.normalizeBasePath("  /a/b/  "))
    }

    @Test
    fun `빈 백업 경로는 서버 루트를 뜻한다`() {
        assertEquals("", Naming.normalizeBasePath(""))
        assertEquals("", Naming.normalizeBasePath("/"))
        assertEquals("", Naming.normalizeBasePath("///"))
    }

    // ------------------------------------------------------- suffixedFilename

    @Test
    fun `확장자 앞에 번호를 붙인다`() {
        assertEquals("IMG_0001_1.jpg", Naming.suffixedFilename("IMG_0001.jpg", 1))
        assertEquals("IMG_0001_2.jpg", Naming.suffixedFilename("IMG_0001.jpg", 2))
    }

    @Test
    fun `마지막 점만 확장자로 본다`() {
        assertEquals("a.b.c_1.jpg", Naming.suffixedFilename("a.b.c.jpg", 1))
    }

    @Test
    fun `확장자가 없으면 이름 뒤에 붙인다`() {
        assertEquals("noext_3", Naming.suffixedFilename("noext", 3))
    }

    @Test
    fun `숨김 파일은 통째로 이름으로 본다`() {
        // ".hidden" 의 점은 확장자 구분자가 아니다
        assertEquals(".hidden_1", Naming.suffixedFilename(".hidden", 1))
    }

    @Test
    fun `한글 파일명도 유지된다`() {
        assertEquals("사진 001_1.jpg", Naming.suffixedFilename("사진 001.jpg", 1))
    }
}

class BackoffTest {

    @Test
    fun `시도 횟수에 따라 30초부터 지수로 늘어난다`() {
        assertEquals(30_000L, Backoff.millis(1))
        assertEquals(120_000L, Backoff.millis(2))
        assertEquals(480_000L, Backoff.millis(3))
        assertEquals(1_920_000L, Backoff.millis(4))
        assertEquals(7_680_000L, Backoff.millis(5))
    }

    @Test
    fun `5회를 넘으면 더 늘어나지 않는다`() {
        assertEquals(Backoff.millis(5), Backoff.millis(6))
        assertEquals(Backoff.millis(5), Backoff.millis(99))
    }

    @Test
    fun `0 이하가 들어와도 최소 간격을 돌려준다`() {
        assertEquals(30_000L, Backoff.millis(0))
        assertEquals(30_000L, Backoff.millis(-5))
    }
}
