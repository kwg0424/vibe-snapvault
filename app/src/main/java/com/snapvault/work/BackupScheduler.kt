package com.snapvault.work

import android.content.Context
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.snapvault.data.BackupConfig
import com.snapvault.util.DailySchedule
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * 백그라운드 트리거 3종을 등록한다.
 *
 *  1. 주기 실행 — 15분 (OS 가 허용하는 최소 주기). 놓친 사진을 쓸어담는 백스톱.
 *  2. 콘텐츠 변경 트리거 — MediaStore 에 새 사진이 생기면 OS 가 깨운다.
 *     앱이 종료된 상태에서도 동작하며, 한 번 발동하면 소진되므로 다시 등록해 줘야 한다.
 *  3. 수동 실행 — 사용자가 "지금 백업" 을 눌렀을 때.
 *
 * 세 경로 모두 제약 조건이 UNMETERED 라, 데이터 상태에서는 OS 가 실행 자체를 보류한다.
 */
object BackupScheduler {

    /** 사용자가 직접 "지금 백업"을 눌러 시작한 실행인지 */
    const val KEY_MANUAL = "manual"

    private const val WORK_PERIODIC = "snapvault-periodic"
    private const val WORK_DAILY = "snapvault-daily"
    private const val WORK_TRIGGER = "snapvault-media-trigger"
    private const val WORK_ONESHOT = "snapvault-oneshot"

    /**
     * 설정 상태에 맞춰 예약을 켜거나 끈다.
     *
     * 자동 백업이 꺼져 있으면 모든 예약을 취소한다 — 백그라운드에서 아무것도 돌지 않는다.
     */
    fun sync(context: Context, cfg: BackupConfig) {
        if (!cfg.enabled || !cfg.isConfigured) {
            cancelAll(context)
            return
        }
        // 두 시점은 독립이다 — 함께 켜면 즉시 업로드 + 새벽 보완이 같이 돈다.
        val wm = WorkManager.getInstance(context)
        if (cfg.scheduleRealtime) {
            enablePeriodic(context, cfg)
            armMediaTrigger(context, cfg)
        } else {
            wm.cancelUniqueWork(WORK_PERIODIC)
            wm.cancelUniqueWork(WORK_TRIGGER)
        }
        if (cfg.scheduleDaily) {
            enableDaily(context, cfg)
        } else {
            wm.cancelUniqueWork(WORK_DAILY)
        }
    }

    /** "지금 백업". 충전 조건은 무시하고, 대기 중인 항목의 재시도 백오프도 걷어낸다. */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(uploadConstraints(requireCharging = false))
            .setInputData(workDataOf(KEY_MANUAL to true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_ONESHOT, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * 매일 [DailySchedule.DEFAULT_HOUR] 시에 한 번 실행한다.
     *
     * 정확한 시각은 보장되지 않는다 — WorkManager 는 Doze 와 제약(Wi-Fi 등)을 함께 보므로,
     * 그 시각에 Wi-Fi 가 아니거나 기기가 깊은 절전이면 조건이 맞는 다음 기회로 밀린다.
     * 정시 실행이 꼭 필요하면 정확 알람(SCHEDULE_EXACT_ALARM)이 필요한데,
     * 백업 앱은 그 권한의 사용 목적에 해당하지 않는다.
     */
    private fun enableDaily(context: Context, cfg: BackupConfig) {
        val delay = DailySchedule.delayMillisUntilNext(ZonedDateTime.now())
        val request = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(uploadConstraints(cfg.requireCharging))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_DAILY,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    private fun enablePeriodic(context: Context, cfg: BackupConfig) {
        val request = PeriodicWorkRequestBuilder<BackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(uploadConstraints(cfg.requireCharging))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /**
     * 콘텐츠 변경 트리거를 (재)등록한다.
     *
     * REPLACE 로 덮어쓰기 때문에, **실행 중인 BackupWorker 안에서 호출해도 안전하다** —
     * 고유 작업 이름이 서로 다르므로 자기 자신을 취소하지 않는다.
     */
    fun armMediaTrigger(context: Context, cfg: BackupConfig) {
        if (!cfg.enabled || !cfg.isConfigured) return
        // "사진 추가 시"가 꺼져 있으면 새 사진이 생겨도 깨우지 않는다.
        if (!cfg.scheduleRealtime) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(cfg.requireCharging)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            // 연속 촬영을 한 번에 묶어서 처리하기 위한 디바운스
            .setTriggerContentUpdateDelay(15, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(5, TimeUnit.MINUTES)
            .build()

        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_TRIGGER, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * 지금 돌고 있는 업로드를 멈춘다.
     *
     * 어떤 트리거(주기/콘텐츠/수동)가 지금 실행 중인지 UI 는 모르므로 전부 취소한 뒤,
     * 자동 백업이 켜져 있으면 [sync] 로 주기/콘텐츠 트리거를 다시 등록한다.
     */
    fun stopNow(context: Context, cfg: BackupConfig) {
        cancelAll(context)
        sync(context, cfg)
    }

    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_PERIODIC)
        wm.cancelUniqueWork(WORK_DAILY)
        wm.cancelUniqueWork(WORK_TRIGGER)
        wm.cancelUniqueWork(WORK_ONESHOT)
    }

    private fun uploadConstraints(requireCharging: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(requireCharging)
            .build()
}
