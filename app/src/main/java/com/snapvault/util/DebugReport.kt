package com.snapvault.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import com.snapvault.AppContainer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * "서버 설정" 버튼 아래 "디버깅 오류 내역 수집" 에서 호출된다.
 *
 * 백업 설정·원장 통계·최근 실패 목록·이 프로세스의 logcat 을 한 파일로 모아
 * 다운로드 폴더에 남긴다 — 사용자가 캡쳐해서 보내주기 쉬운 형태.
 *
 * 블로킹 I/O 이므로 `Dispatchers.IO` 에서 호출할 것.
 */
object DebugReport {

    /** @return 사용자에게 보여줄 결과 메시지 */
    fun collect(context: Context, container: AppContainer): String {
        val filename = "snapvault_debug_${FILE_TIMESTAMP.format(Instant.now().atZone(ZONE))}.txt"
        saveToDownloads(context, filename, buildReport(context, container))
        return "다운로드 폴더에 저장됨: $filename"
    }

    private fun buildReport(context: Context, container: AppContainer): String {
        val cfg = container.settings.load()
        val stats = container.ledger.stats()
        val sb = StringBuilder()

        sb.appendLine("SnapVault 디버깅 리포트 — ${DISPLAY_TIMESTAMP.format(Instant.now().atZone(ZONE))}")
        sb.appendLine()
        sb.appendLine("[기기]")
        sb.appendLine("모델: ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine()
        sb.appendLine("[백업 설정]")
        sb.appendLine("대상: ${cfg.target}")
        sb.appendLine("설정 완료 여부: ${cfg.isConfigured}")
        sb.appendLine("자동 백업: ${cfg.enabled}")
        sb.appendLine("사진 추가 시: ${cfg.scheduleRealtime} / 매일: ${cfg.scheduleDaily} / 충전 중: ${cfg.scheduleCharging}")
        sb.appendLine("마지막 실행: ${formatTime(cfg.lastRunAt)}")
        sb.appendLine("마지막 오류: ${cfg.lastError ?: "없음"}")
        sb.appendLine()
        sb.appendLine("[원장 통계] 전체 ${stats.total} / 완료 ${stats.uploaded} / 대기 ${stats.pending} / 실패 ${stats.failed}")
        sb.appendLine()
        sb.appendLine("[최근 실패 목록]")
        val failures = container.ledger.recentFailures(FAILURE_LIMIT)
        if (failures.isEmpty()) {
            sb.appendLine("(없음)")
        } else {
            failures.forEach { sb.appendLine("- ${it.filename}: ${it.detail} (${formatTime(it.at)})") }
        }
        sb.appendLine()
        sb.appendLine("[이 앱의 최근 로그]")
        sb.appendLine(collectLogcat())
        return sb.toString()
    }

    private fun formatTime(epochMs: Long): String =
        if (epochMs <= 0L) "기록 없음" else DISPLAY_TIMESTAMP.format(Instant.ofEpochMilli(epochMs).atZone(ZONE))

    /** 앱 자신의 프로세스 로그만 읽는다 — 다른 앱 로그를 보는 READ_LOGS 권한은 필요 없다. */
    private fun collectLogcat(): String = try {
        val process = Runtime.getRuntime().exec(
            arrayOf("logcat", "-d", "-v", "time", "--pid=${Process.myPid()}"),
        )
        process.inputStream.bufferedReader().use { it.readText() }.ifBlank { "(비어 있음)" }
    } catch (e: Exception) {
        "logcat 수집 실패: ${e.message}"
    }

    /**
     * 공용 다운로드 폴더에 저장한다.
     *
     * API 29+ 는 MediaStore 로 — 앱이 만든 파일이라 별도 저장소 권한이 필요 없다.
     * 그 이하는 레거시 외부 저장소 경로에 직접 쓴다 (WRITE_EXTERNAL_STORAGE 필요).
     */
    private fun saveToDownloads(context: Context, filename: String, content: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("다운로드 폴더에 파일을 만들 수 없습니다")
            context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
                ?: throw IOException("다운로드 파일을 열 수 없습니다")
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            FileOutputStream(File(dir, filename)).use { it.write(content.toByteArray()) }
        }
    }

    private const val FAILURE_LIMIT = 30
    private val ZONE = ZoneId.systemDefault()
    private val FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private val DISPLAY_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
}
