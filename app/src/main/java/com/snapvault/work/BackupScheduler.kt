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
 * 백그라운드 트리거 4종을 등록한다.
 *
 *  1. 주기 실행 — 15분 (OS 가 허용하는 최소 주기). 놓친 사진을 쓸어담는 백스톱.
 *  2. 콘텐츠 변경 트리거 — MediaStore 에 새 사진이 생기면 OS 가 깨운다.
 *     앱이 종료된 상태에서도 동작하며, 한 번 발동하면 소진되므로 다시 등록해 줘야 한다.
 *  3. 충전 중 트리거 — 충전이 시작되면 그 시점에도 한 번 더 돈다. 다른 시점과 독립이라
 *     함께 켜도, 꺼도 서로 영향이 없다.
 *  4. 수동 실행 — 사용자가 "지금 백업" 을 눌렀을 때.
 *
 * 네 경로 모두 네트워크 제약이 UNMETERED 라, 데이터 상태에서는 OS 가 실행 자체를 보류한다.
 */
object BackupScheduler {

    /** 사용자가 직접 "지금 백업"을 눌러 시작한 실행인지 */
    const val KEY_MANUAL = "manual"

    private const val WORK_PERIODIC = "snapvault-periodic"
    private const val WORK_DAILY = "snapvault-daily"
    private const val WORK_TRIGGER = "snapvault-media-trigger"
    private const val WORK_CHARGING = "snapvault-charging"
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
        // 세 시점은 서로 독립이다 — 함께 켜면 즉시 업로드 + 새벽 보완 + 충전 중 보완이 같이 돈다.
        val wm = WorkManager.getInstance(context)
        if (cfg.scheduleRealtime) {
            enablePeriodic(context, cfg)
            armMediaTrigger(context, cfg)
        } else {
            wm.cancelUniqueWork(WORK_PERIODIC)
            wm.cancelUniqueWork(WORK_TRIGGER)
        }
        if (cfg.scheduleDaily) {
            enableDaily(context)
        } else {
            wm.cancelUniqueWork(WORK_DAILY)
        }
        if (cfg.scheduleCharging) {
            enableCharging(context)
        } else {
            wm.cancelUniqueWork(WORK_CHARGING)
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
     * 매일 [DailySchedule.DEFAULT_HOUR] 시에 한 번 실행되도록 예약한다.
     *
     * `PeriodicWorkRequest(24h)` 대신, "다음 N시까지" 지연시킨 1회성 작업을 [armDailyTrigger] 로
     * 매번 다시 거는 방식을 쓴다 — PeriodicWorkRequest 는 한 번 밀리면(그 시각에 Wi-Fi 가
     * 아니거나 절전 상태라 조건이 맞는 다음 기회로 늦게 실행되면) 다음 주기도 **그 밀린
     * 시각을 기준으로 24시간 뒤**에 다시 잡혀, 한 번 오후로 밀리면 계속 오후에 눌러붙는
     * 문제가 있었다. 1회성 작업은 실행될 때마다 [DailySchedule.delayMillisUntilNext] 로
     * "다음 새벽 N시"를 새로 계산해 다시 걸기 때문에, 어쩌다 늦게 돌아도 다음 날은
     * 스스로 새벽 시각으로 돌아온다.
     *
     * 정확한 시각은 여전히 보장되지 않는다 — WorkManager 는 Doze 와 제약(Wi-Fi 등)을 함께
     * 보므로, 그 시각에 Wi-Fi 가 아니거나 기기가 깊은 절전이면 조건이 맞는 다음 기회로
     * 밀린다. 정시 실행이 꼭 필요하면 정확 알람(SCHEDULE_EXACT_ALARM)이 필요한데,
     * 백업 앱은 그 권한의 사용 목적에 해당하지 않는다.
     */
    private fun enableDaily(context: Context) {
        val delay = DailySchedule.delayMillisUntilNext(ZonedDateTime.now())
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(uploadConstraints(requireCharging = false))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_DAILY, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * 매일 트리거를 (재)등록한다. [armMediaTrigger] 와 같은 이유로 — 1회성 작업이라 한 번
     * 실행되면 소진되므로, 어떤 트리거로 들어왔든 백업이 끝날 때마다 다시 걸어서
     * "다음 새벽 N시"로 스스로 맞춰지게 한다.
     */
    fun armDailyTrigger(context: Context, cfg: BackupConfig) {
        if (!cfg.enabled || !cfg.isConfigured) return
        if (!cfg.scheduleDaily) return
        enableDaily(context)
    }

    private fun enablePeriodic(context: Context, cfg: BackupConfig) {
        val request = PeriodicWorkRequestBuilder<BackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(uploadConstraints(requireCharging = false))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /**
     * 충전 중 트리거 — "사진 추가 시"/"매일 새벽"과 독립적으로, 충전 중일 때 한 번 더 훑는다.
     *
     * OS 최소 주기(15분) 로 깨워 그 시점에 충전 중이 아니면 WorkManager 가 조건이 맞을 때까지
     * 자연히 보류한다. 즉 "충전이 시작되면" 이 아니라 "충전 중이면" 15분 내로 돈다.
     */
    private fun enableCharging(context: Context) {
        val request = PeriodicWorkRequestBuilder<BackupWorker>(15, TimeUnit.MINUTES)
            .setConstraints(uploadConstraints(requireCharging = true))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_CHARGING,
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
        wm.cancelUniqueWork(WORK_CHARGING)
        wm.cancelUniqueWork(WORK_ONESHOT)
    }

    private fun uploadConstraints(requireCharging: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(requireCharging)
            .build()
}
