package com.snapvault

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.snapvault.auth.AppAuthTokenProvider
import com.snapvault.auth.OidcAuth
import com.snapvault.data.BackupConfig
import com.snapvault.data.BackupTarget
import com.snapvault.data.Ledger
import com.snapvault.net.ApiClient
import com.snapvault.net.WebDavClient
import com.snapvault.ui.HomeScreen
import com.snapvault.ui.HomeState
import com.snapvault.ui.ServerSettingsScreen
import com.snapvault.ui.SettingsScreen
import com.snapvault.ui.SnapVaultTheme
import com.snapvault.ui.TestResult
import com.snapvault.util.DebugReport
import com.snapvault.util.NetworkState
import com.snapvault.util.Permissions
import com.snapvault.work.BackupScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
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

private enum class Screen { Home, Settings, ServerSettings }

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

    var screen by remember { mutableStateOf(Screen.Home) }
    var cfg by remember { mutableStateOf(container.settings.load()) }
    var stats by remember { mutableStateOf(Ledger.Stats()) }
    var recent by remember { mutableStateOf(emptyList<Ledger.Entry>()) }
    var failures by remember { mutableStateOf(emptyList<Ledger.Entry>()) }
    var pending by remember { mutableStateOf(emptyList<Ledger.Entry>()) }
    var uploadSpeedBps by remember { mutableStateOf(0L) }
    var isBackingUp by remember { mutableStateOf(false) }
    var permissionTick by remember { mutableStateOf(0) }
    var testResult by remember { mutableStateOf<TestResult>(TestResult.Idle) }
    var debugReportMessage by remember { mutableStateOf<String?>(null) }
    // 새 오류가 뜨면 한 번만 팝업으로 알린다 — 같은 오류로 매 polling 마다 다시 띄우지 않는다.
    var lastShownError by remember { mutableStateOf<String?>(null) }
    var errorDialogMessage by remember { mutableStateOf<String?>(null) }

    // 설정/서버 설정에서 뒤로가기는 "닫기"와 같게 — 앱이 종료되지 않고 이전 화면으로 돌아간다.
    BackHandler(enabled = screen != Screen.Home) {
        screen = if (screen == Screen.ServerSettings) Screen.Settings else Screen.Home
    }
    var pendingIssuer by remember { mutableStateOf(cfg.ssoIssuer) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionTick++ }

    // AppAuth 는 Activity 수명과 묶여 있으므로 Composable 수명에 맞춰 정리한다.
    val authService = remember { AuthorizationService(context) }
    DisposableEffect(Unit) { onDispose { authService.dispose() } }

    val loginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        val response = data?.let { AuthorizationResponse.fromIntent(it) }
        val error = data?.let { AuthorizationException.fromIntent(it) }

        if (response == null) {
            testResult = TestResult.Failure(
                error?.errorDescription ?: error?.error ?: "로그인이 취소되었습니다",
            )
            return@rememberLauncherForActivityResult
        }

        // 인가 코드를 토큰으로 교환한다. PKCE code_verifier 는 AppAuth 가 처리한다.
        testResult = TestResult.Running
        val state = OidcAuth.newState(pendingIssuer)
        state.update(response, error)
        authService.performTokenRequest(response.createTokenExchangeRequest()) { tokens, ex ->
            state.update(tokens, ex)
            if (ex != null || tokens == null) {
                testResult = TestResult.Failure(
                    ex?.errorDescription ?: ex?.error ?: "토큰 교환에 실패했습니다",
                )
                return@performTokenRequest
            }
            container.settings.saveAuthState(state.jsonSerializeString())
            cfg = container.settings.load()
            BackupScheduler.sync(context, cfg)
            testResult = TestResult.Success
        }
    }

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

    when (screen) {
        Screen.Home -> {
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
                onOpenSettings = {
                    testResult = TestResult.Idle
                    screen = Screen.Settings
                },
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
        }

        Screen.Settings -> SettingsScreen(
            initial = cfg,
            // 정책 토글은 저장 버튼 없이 즉시 반영하고 화면은 그대로 둔다.
            onPolicyChange = { updated ->
                container.settings.savePolicy(updated)
                cfg = container.settings.load()
                BackupScheduler.sync(context, cfg)
            },
            onOpenServerSettings = {
                testResult = TestResult.Idle
                screen = Screen.ServerSettings
            },
            hasFailures = stats.failed > 0,
            debugReportMessage = debugReportMessage,
            onCollectDebugReport = {
                debugReportMessage = "수집 중…"
                scope.launch {
                    debugReportMessage = withContext(Dispatchers.IO) {
                        runCatching { DebugReport.collect(context, container) }
                            .getOrElse { "수집 실패: ${it.message}" }
                    }
                }
            },
            onClose = { screen = Screen.Home },
        )

        Screen.ServerSettings -> ServerSettingsScreen(
            initial = cfg,
            testResult = testResult,
            apiLoggedIn = cfg.authState.isNotBlank(),
            onTest = { candidate ->
                testResult = TestResult.Running
                scope.launch {
                    val error = withContext(Dispatchers.IO) { testConnection(context, candidate) }
                    testResult = if (error == null) TestResult.Success else TestResult.Failure(error)
                }
            },
            onApiLogin = { candidate ->
                testResult = TestResult.Idle
                // 저장 전 입력값으로도 로그인할 수 있도록 이슈어를 기억해 둔다.
                pendingIssuer = candidate.ssoIssuer
                // 서버 로그인 화면(2단계 인증 포함)을 Custom Tab 으로 띄운다.
                loginLauncher.launch(
                    authService.getAuthorizationRequestIntent(
                        OidcAuth.authorizationRequest(candidate.ssoIssuer),
                    ),
                )
            },
            onApiLogout = {
                container.settings.saveAuthState(null)
                cfg = container.settings.load()
                BackupScheduler.sync(context, cfg)
            },
            onSaveServer = { updated ->
                container.settings.saveServer(updated)
                cfg = container.settings.load()
                BackupScheduler.sync(context, cfg)
                screen = Screen.Settings
            },
            onClose = { screen = Screen.Settings },
        )
    }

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

private fun testConnection(context: Context, cfg: BackupConfig): String? = try {
    when (cfg.target) {
        BackupTarget.WEBDAV -> WebDavClient(cfg).testConnection()
        BackupTarget.API -> ApiClient(
            baseUrl = cfg.apiBaseUrl,
            tokens = AppAuthTokenProvider(context, context.container.settings),
        ).testConnection()
    }
} catch (e: Exception) {
    e.message ?: "연결에 실패했습니다"
}
