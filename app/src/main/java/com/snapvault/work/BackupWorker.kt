package com.snapvault.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.snapvault.auth.AppAuthTokenProvider
import com.snapvault.container
import com.snapvault.data.BackupConfig
import com.snapvault.data.BackupTarget
import com.snapvault.data.Ledger
import com.snapvault.data.MediaScanner
import com.snapvault.net.FatalUploadException
import com.snapvault.net.ApiClient
import com.snapvault.net.MediaMissingException
import com.snapvault.net.UploadRequest
import com.snapvault.net.UploadTarget
import com.snapvault.net.WebDavClient
import com.snapvault.util.NetworkState
import com.snapvault.util.Permissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 실제 백업을 수행하는 단일 진입점. 주기 실행 / 콘텐츠 트리거 / 수동 실행이
 * 모두 이 Worker 를 쓴다 — 경로가 갈라지면 백그라운드에서만 나는 버그가 생긴다.
 */
class BackupWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val container = applicationContext.container
        val settings = container.settings
        val ledger = container.ledger
        val cfg = settings.load()

        // 콘텐츠 트리거는 한 번 발동하면 소진된다. 어떤 경로로 들어왔든 즉시 재등록.
        BackupScheduler.armMediaTrigger(applicationContext, cfg)

        // 사용자가 직접 누른 "지금 백업"은 자동 백업 스위치와 무관하게 실행된다.
        // 자동 백업 OFF 는 "백그라운드 예약을 걸지 않는다"는 뜻이지, 수동 실행 금지가 아니다.
        val manual = inputData.getBoolean(BackupScheduler.KEY_MANUAL, false)
        if (!manual && !cfg.enabled) return@withContext Result.success()
        if (!cfg.isConfigured) return@withContext Result.success()
        if (!Permissions.hasMediaAccess(applicationContext)) {
            settings.setLastError("사진 접근 권한이 없습니다")
            return@withContext Result.success()
        }
        if (!NetworkState.canUpload(applicationContext)) {
            Log.i(TAG, "Wi-Fi 가 아니어서 건너뜀: ${NetworkState.kind(applicationContext)}")
            return@withContext Result.retry()
        }

        // 주기/콘텐츠 트리거/수동 실행은 서로 다른 고유 작업이라 WorkManager 가 동시에 띄울 수
        // 있다. 두 워커가 같은 사진을 집으면 중복 업로드가 되므로, 한 번에 하나만 통과시킨다.
        if (!uploadLock.tryLock()) {
            Log.i(TAG, "다른 백업 작업이 이미 실행 중 — 건너뜀")
            return@withContext Result.success()
        }
        container.runState.start()
        val result = try {
            runBackup(cfg, container, settings, ledger, manual)
        } finally {
            container.runState.stop()
            uploadLock.unlock()
        }

        // 매일 트리거는 1회성이라 한 번 실행되면 소진된다. 재시도(Result.retry()) 중에는
        // 손대지 않는다 — 여기서 다시 걸면 당장 돌아야 할 오늘 재시도(30초~5시간 백오프)가
        // "내일 새벽"으로 밀려 버린다. 완결된(성공/포기) 실행에서만 다시 걸어야, 어쩌다
        // 오늘 늦게(예: 오후) 돌았어도 다음 날은 "다음 새벽 N시" 기준으로 스스로 돌아온다.
        // (Result.Retry 는 @RestrictTo 라 타입 체크 대신 Result.retry() 와 동등 비교한다.)
        if (result != Result.retry()) {
            BackupScheduler.armDailyTrigger(applicationContext, cfg)
        }
        result
    }

    private suspend fun runBackup(
        cfg: BackupConfig,
        container: com.snapvault.AppContainer,
        settings: com.snapvault.data.SettingsStore,
        ledger: Ledger,
        manual: Boolean,
    ): Result {
        settings.setLastRunAt(System.currentTimeMillis())

        // 락을 잡은 상태이므로 uploading 행은 전부 직전 실행이 남긴 고아다.
        val orphans = ledger.resetOrphans()
        if (orphans > 0) Log.i(TAG, "중단된 업로드 ${orphans}건 회수")

        // 범위가 바뀌어 커서를 되돌렸다면, cfg 는 이미 읽은 뒤라 그 값이 반영돼 있지 않다.
        // 그대로 쓰면 이번 실행은 옛 커서로 스캔해 한 번을 건너뛰게 된다.
        val rescanFromStart = applyScopeChange(settings, ledger, cfg)
        val effectiveCfg = if (rescanFromStart) cfg.copy(lastScanAt = 0L) else cfg

        // 사용자가 직접 누른 실행이면 "30분 뒤 재시도" 같은 백오프를 기다리게 하지 않는다.
        if (manual) {
            val cleared = ledger.clearBackoff()
            if (cleared > 0) Log.i(TAG, "수동 실행 — 재시도 대기 ${cleared}건의 백오프 해제")
        }

        scan(effectiveCfg, container.scanner, ledger, settings::setLastScanAt)

        // 업로드를 시도하기 전에, 대기/실패 중 기기에서 이미 삭제된 사진을 먼저 걸러낸다.
        // 이미 "실패"로 고정된 행은 재시도 버튼을 눌러야 큐로 돌아오므로 업로드 시도만으로는
        // 안 걸러진다 — 그래서 실행마다 선제적으로 확인해 "전체/대기/실패" 수치를 바로 맞춘다.
        val pruned = ledger.pruneMissing(container.scanner)
        if (pruned > 0) Log.i(TAG, "삭제된 사진 ${pruned}건 원장에서 제거")

        val total = ledger.pendingCount()
        if (total == 0) {
            settings.setLastError(null)
            return Result.success()
        }

        val uploader = try {
            uploaderFor(cfg)
        } catch (e: IllegalArgumentException) {
            settings.setLastError(e.message)
            return Result.success()
        }

        updateNotification(0, total)
        var done = 0
        val deadline = System.currentTimeMillis() + BUDGET_MS
        val speed = container.uploadSpeed
        speed.reset()

        try {
            loop@ while (System.currentTimeMillis() < deadline) {
                if (!NetworkState.canUpload(applicationContext)) {
                    Log.i(TAG, "업로드 중 Wi-Fi 끊김 — 재시도 예약")
                    return Result.retry()
                }
                val batch = ledger.claimBatch(BATCH_SIZE)
                if (batch.isEmpty()) break

                for (item in batch) {
                    if (System.currentTimeMillis() >= deadline) break@loop
                    if (isStopped) return Result.retry()

                    try {
                        // 큐에 넣은 뒤 사진이 편집돼 크기가 바뀌었을 수 있다 — 캐시된 크기를
                        // 그대로 Content-Length 로 선언하면 실제 바이트 수와 달라 전송 자체가
                        // 막힌다("expected N bytes but received M"). 업로드 직전에 항상
                        // 현재 크기를 다시 확인한다.
                        val freshSize = container.scanner.currentSize(item.id, item.mime)
                            ?: throw MediaMissingException("사진을 찾을 수 없습니다: ${item.filename}")

                        val start = System.currentTimeMillis()
                        val remoteId = uploadCancellable(
                            uploader,
                            UploadRequest(
                                resolver = applicationContext.contentResolver,
                                uri = container.scanner.uriFor(item.id, item.mime),
                                filename = item.filename,
                                size = freshSize,
                                mime = item.mime,
                                takenAtMs = item.modifiedAt,
                            ),
                        )
                        speed.record(freshSize, System.currentTimeMillis() - start)
                        ledger.markUploaded(item.id, remoteId)
                        done++
                        updateNotification(done, total)
                    } catch (e: MediaMissingException) {
                        // 올리기 전에 기기에서 이미 삭제된 사진 — 재시도해도 영원히 실패하므로
                        // 원장에서 완전히 지운다. 그대로 두면 "대기" 건수가 영영 줄지 않는다.
                        Log.i(TAG, "삭제된 사진 — 원장에서 제거: ${item.filename}")
                        ledger.remove(item.id)
                    } catch (e: FatalUploadException) {
                        // 인증 실패 같은 상황에서 큐 전체를 태우지 않고 즉시 멈춘다.
                        Log.e(TAG, "치명적 오류로 백업 중단", e)
                        ledger.markFailed(item.id, e.message ?: "fatal", retryable = false)
                        settings.setLastError(e.message)
                        return Result.success()
                    } catch (e: Exception) {
                        // "중지"로 인한 취소라면 네트워크 오류로 집계하지 않고 바로 멈춘다.
                        if (isStopped) return Result.retry()
                        Log.w(TAG, "업로드 실패: ${item.filename}", e)
                        ledger.markFailed(item.id, e.message ?: e.javaClass.simpleName, retryable = true)
                    }
                }
            }
        } finally {
            // 업로드 중이 아닐 때는 UI 에 속도가 남아 보이지 않도록 실행이 끝나면 비운다.
            speed.reset()
        }

        settings.setLastError(null)
        return if (ledger.pendingCount() > 0) Result.retry() else Result.success()
    }

    /**
     * [UploadTarget.upload] 는 블로킹 네트워크 호출이라 "중지"를 눌러도 코루틴 취소만으로는
     * 끼어들지 못한다(중단점이 없다). 업로드를 별도 코루틴에서 돌리는 동안 [isStopped] 를
     * 짧은 주기로 감시해, 눌리는 순간 [UploadTarget.cancel] 로 소켓을 직접 끊어 깨운다.
     */
    private suspend fun uploadCancellable(uploader: UploadTarget, request: UploadRequest): String =
        coroutineScope {
            val job = async(Dispatchers.IO) { uploader.upload(request) }
            val watcher = launch {
                while (isActive) {
                    if (isStopped) {
                        uploader.cancel()
                        break
                    }
                    delay(STOP_POLL_MS)
                }
            }
            try {
                job.await()
            } finally {
                watcher.cancel()
            }
        }

    /** 설정된 백업 대상에 맞는 업로더를 만든다. 나머지 로직은 대상과 무관하게 동일하다. */
    private fun uploaderFor(cfg: BackupConfig): UploadTarget = when (cfg.target) {
        BackupTarget.WEBDAV -> WebDavClient(cfg)
        BackupTarget.API -> ApiClient(
            baseUrl = cfg.apiBaseUrl,
            tokens = AppAuthTokenProvider(applicationContext, applicationContext.container.settings),
        )
    }

    /**
     * 백업 범위가 바뀌었으면(예: 전체 → DCIM 하위) 이전 범위로 쌓인 대기 항목을 한 번 비운다.
     *
     * 이미 올린 기록은 남겨 둬서 중복 업로드가 생기지 않는다.
     * "과거 사진도 백업"이 켜져 있으면 커서도 0 으로 되돌려 새 범위로 다시 훑게 한다.
     */
    private fun applyScopeChange(
        settings: com.snapvault.data.SettingsStore,
        ledger: Ledger,
        cfg: BackupConfig,
    ): Boolean {
        val stored = settings.scopeVersion()
        if (stored >= MediaScanner.SCOPE_VERSION) return false

        // v1(전체 → DCIM)은 범위가 **좁아진** 변경이라 범위 밖 항목이 큐에 남아 비워야 했다.
        // v2(동영상 추가)처럼 넓어지는 변경에서는 큐를 비우면 멀쩡한 대기 항목만 잃는다.
        if (stored < 1) {
            val dropped = ledger.clearQueued()
            Log.i(TAG, "백업 범위 축소 — 이전 범위의 대기 ${dropped}건 제거")
        }
        if (cfg.backupExisting) settings.setLastScanAt(0L)
        settings.setScopeVersion(MediaScanner.SCOPE_VERSION)
        Log.i(TAG, "백업 범위 버전 $stored → ${MediaScanner.SCOPE_VERSION}")
        return cfg.backupExisting
    }

    /** 신규 사진을 원장에 등록하고 스캔 커서를 전진시킨다. */
    private fun scan(
        cfg: BackupConfig,
        scanner: com.snapvault.data.MediaScanner,
        ledger: Ledger,
        setCursor: (Long) -> Unit,
    ) {
        val firstRun = cfg.lastScanAt == 0L
        if (firstRun && !cfg.backupExisting) {
            // 과거 사진을 받지 않기로 했으면 지금 시각부터 시작한다.
            setCursor(System.currentTimeMillis())
            return
        }
        val found = scanner.query(sinceMs = if (firstRun) 0L else cfg.lastScanAt)
        if (found.isEmpty()) return
        ledger.enqueue(found)
        // 빈 스캔에서는 커서를 밀지 않는다 — 스캔과 현재 시각 사이에 들어온 사진이 유실될 수 있다.
        setCursor(found.maxOf { it.addedAtMs })
    }

    private suspend fun updateNotification(done: Int, total: Int) {
        // 이미 중단된 워커가 setForeground 를 호출하면 WorkManager 가 예외를 던진다.
        if (isStopped) return
        try {
            setForeground(Notifications.progress(applicationContext, done, total))
        } catch (e: Exception) {
            // 포그라운드 서비스 시작이 거부될 수 있다(알림 권한 거부, FGS 제약 등).
            // 업로드 자체는 계속 진행한다.
            Log.w(TAG, "진행 알림 표시 실패", e)
        }
    }

    companion object {
        private const val TAG = "BackupWorker"

        /** 프로세스 전체에서 업로드 루프를 한 번에 하나만 돌린다. */
        private val uploadLock = Mutex()

        /** WorkManager 의 10분 실행 한도보다 짧게 끊고, 남으면 retry 로 넘긴다. */
        private const val BUDGET_MS = 9 * 60 * 1000L
        private const val BATCH_SIZE = 16

        /** "중지"가 눌렸는지 감시하는 주기. 블로킹 업로드를 이 정도 지연 안에 깨운다. */
        private const val STOP_POLL_MS = 150L
    }
}
