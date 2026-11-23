package com.snapvault

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.snapvault.data.BackupConfig
import com.snapvault.data.Ledger
import com.snapvault.ui.HomeScreen
import com.snapvault.ui.HomeState
import com.snapvault.ui.SnapVaultTheme
import com.snapvault.util.NetworkState
import com.snapvault.util.Permissions
import com.snapvault.work.BackupScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SnapVaultTheme { SnapVaultRoot() }
        }
    }
}

private data class HomeSnapshot(
    val cfg: BackupConfig,
    val stats: Ledger.Stats,
    val recent: List<Ledger.Entry>,
    val failures: List<Ledger.Entry>,
    val pending: List<Ledger.Entry>,
)

/**
 * 원장 통계에 "전체" 수치를 보정한다.
 *
 * Worker 가 아직 한 번도 스캔하지 않은 시점(앱을 처음 켰을 때, 또는 "과거 사진도 백업"을
 * 막 켠 시점)에는 원장이 비어 있어 전체가 0건으로 보인다. 실제로는 DCIM 에 그만큼 사진이
 * 있으므로, 그 옵션이 켜져 있으면 실제 매체 개수까지 바로 반영한다 — 꺼져 있으면 과거
 * 사진은 백업 대상이 아니므로 0건이 맞다.
 */
private fun mergedStats(container: com.snapvault.AppContainer, cfg: BackupConfig): Ledger.Stats {
    val ledgerStats = container.ledger.stats()
    val scannedTotal = if (cfg.backupExisting) container.scanner.totalCount() else 0
    return ledgerStats.copy(total = maxOf(ledgerStats.total, scannedTotal))
}

@Composable
private fun SnapVaultRoot() {
    val context = LocalContext.current
    val container = context.container
    val scope = rememberCoroutineScope()

    var cfg by remember { mutableStateOf(container.settings.load()) }
    var stats by remember { mutableStateOf(Ledger.Stats()) }
    var recent by remember { mutableStateOf(emptyList<Ledger.Entry>()) }
    var failures by remember { mutableStateOf(emptyList<Ledger.Entry>()) }
    var pending by remember { mutableStateOf(emptyList<Ledger.Entry>()) }
    var uploadSpeedBps by remember { mutableStateOf(0L) }
    var isBackingUp by remember { mutableStateOf(false) }
    var permissionTick by remember { mutableStateOf(0) }
    // 새 오류가 뜨면 한 번만 팝업으로 알린다 — 같은 오류로 매 polling 마다 다시 띄우지 않는다.
    var lastShownError by remember { mutableStateOf<String?>(null) }
    var errorDialogMessage by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionTick++ }

    // 앱 시작 시 권한을 한 번 요청한다.
    LaunchedEffect(Unit) {
        if (!Permissions.hasMediaAccess(context) || !Permissions.hasNotificationAccess(context)) {
            permissionLauncher.launch(Permissions.required())
        }
    }

    // 원장/설정은 Worker 가 백그라운드에서 바꾸므로 주기적으로 다시 읽는다.
    LaunchedEffect(Unit) {
        while (true) {
            val snapshot = withContext(Dispatchers.IO) {
                val freshCfg = container.settings.load()
                HomeSnapshot(
                    cfg = freshCfg,
                    stats = mergedStats(container, freshCfg),
                    recent = container.ledger.recentUploads(5),
                    failures = container.ledger.recentFailures(5),
                    pending = container.ledger.pendingEntries(50),
                )
            }
            cfg = snapshot.cfg
            stats = snapshot.stats
            recent = snapshot.recent
            failures = snapshot.failures
            pending = snapshot.pending
            uploadSpeedBps = container.uploadSpeed.currentBytesPerSecond()
            isBackingUp = container.runState.isRunning

            val error = snapshot.cfg.lastError
            if (error != null && error != lastShownError) {
                errorDialogMessage = error
                lastShownError = error
            } else if (error == null) {
                lastShownError = null
            }
            delay(1500)
        }
    }

    // permissionTick 이 바뀌면 재계산된다.
    val hasMedia = remember(permissionTick) { Permissions.hasMediaAccess(context) }
    val hasPartial = remember(permissionTick) { Permissions.hasPartialMediaAccess(context) }
    HomeScreen(
        state = HomeState(
            cfg = cfg,
            stats = stats,
            networkKind = NetworkState.kind(context),
            networkLabel = NetworkState.label(context),
            networkHint = NetworkState.hint(context),
            hasMediaPermission = hasMedia,
            hasPartialPermission = hasPartial,
            uploadSpeedBps = uploadSpeedBps,
            isBackingUp = isBackingUp,
            recent = recent,
            failures = failures,
            pending = pending,
        ),
        // 설정은 별도 Activity 로 띄운다 — 시스템 전환 애니메이션과 예측형 뒤로가기를 그대로 쓴다.
        onOpenSettings = { context.startActivity(Intent(context, SettingsActivity::class.java)) },
        onBackupNow = { BackupScheduler.runNow(context) },
        onStopBackup = { BackupScheduler.stopNow(context, cfg) },
        onRetryFailed = {
            scope.launch {
                withContext(Dispatchers.IO) { container.ledger.retryAllFailed() }
                BackupScheduler.runNow(context)
            }
        },
        onRequestPermission = { permissionLauncher.launch(Permissions.required()) },
    )

    errorDialogMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorDialogMessage = null },
            title = { Text("백업 오류") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { errorDialogMessage = null }) { Text("확인") }
            },
        )
    }
}
