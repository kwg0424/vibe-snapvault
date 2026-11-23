package com.snapvault

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import com.snapvault.net.ApiClient
import com.snapvault.net.WebDavClient
import com.snapvault.ui.ServerSettingsScreen
import com.snapvault.ui.SettingsScreen
import com.snapvault.ui.SnapVaultTheme
import com.snapvault.ui.TestResult
import com.snapvault.util.DebugReport
import com.snapvault.work.BackupScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService

/**
 * 설정 화면을 별도 Activity 로 분리해 시스템 전환 애니메이션(진입/종료)과 예측형 뒤로가기를
 * 그대로 사용한다. 내부적으로는 설정/서버 설정 두 하위 화면만 상태로 오간다.
 */
class SettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SnapVaultTheme { SettingsRoot(onFinish = { finish() }) }
        }
    }
}

private enum class SettingsScreenState { Settings, ServerSettings }

@Composable
private fun SettingsRoot(onFinish: () -> Unit) {
    val context = LocalContext.current
    val container = context.container
    val scope = rememberCoroutineScope()

    var screen by remember { mutableStateOf(SettingsScreenState.Settings) }
    var cfg by remember { mutableStateOf(container.settings.load()) }
    // Room 은 메인 스레드 접근을 막으므로 초기값은 false 로 두고 아래 IO 루프가 채운다.
    var hasFailures by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<TestResult>(TestResult.Idle) }
    var debugReportMessage by remember { mutableStateOf<String?>(null) }
    var pendingIssuer by remember { mutableStateOf(cfg.ssoIssuer) }

    // 서버 설정에서 뒤로가기는 설정 화면으로, 설정 화면에서는 시스템 기본 동작(Activity 종료)에 맡긴다.
    BackHandler(enabled = screen == SettingsScreenState.ServerSettings) {
        screen = SettingsScreenState.Settings
    }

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

    // 백업 Worker 가 백그라운드에서 원장을 바꿀 수 있으므로 실패 건수만 주기적으로 다시 읽는다.
    LaunchedEffect(Unit) {
        while (true) {
            hasFailures = withContext(Dispatchers.IO) { container.ledger.stats().failed > 0 }
            delay(1500)
        }
    }

    when (screen) {
        SettingsScreenState.Settings -> SettingsScreen(
            initial = cfg,
            onPolicyChange = { updated ->
                container.settings.savePolicy(updated)
                cfg = container.settings.load()
                BackupScheduler.sync(context, cfg)
            },
            onOpenServerSettings = {
                testResult = TestResult.Idle
                screen = SettingsScreenState.ServerSettings
            },
            hasFailures = hasFailures,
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
            onClose = onFinish,
        )

        SettingsScreenState.ServerSettings -> ServerSettingsScreen(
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
                pendingIssuer = candidate.ssoIssuer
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
                screen = SettingsScreenState.Settings
            },
            onClose = { screen = SettingsScreenState.Settings },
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
