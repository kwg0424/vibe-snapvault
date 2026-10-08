package com.snapvault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.snapvault.data.BackupConfig
import com.snapvault.data.BackupTarget
import com.snapvault.data.SettingsStore

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSettingsScreen(
    initial: BackupConfig,
    testResult: TestResult,
    apiLoggedIn: Boolean,
    onTest: (BackupConfig) -> Unit,
    /** 저장 전이라도 화면에 입력된 이슈어로 로그인할 수 있도록 현재 입력값을 넘긴다. */
    onApiLogin: (BackupConfig) -> Unit,
    onApiLogout: () -> Unit,
    onSaveServer: (BackupConfig) -> Unit,
    onClose: () -> Unit,
) {
    var target by remember { mutableStateOf(initial.target) }
    // 주소는 거의 https 라 스킴을 미리 채워 둔다 — 호스트만 이어서 적으면 된다.
    var url by remember { mutableStateOf(initial.serverUrl.ifBlank { "https://" }) }
    var user by remember { mutableStateOf(initial.username) }
    var pass by remember { mutableStateOf(initial.password) }
    var basePath by remember { mutableStateOf(initial.remoteBasePath) }
    var showPass by remember { mutableStateOf(false) }
    var apiUrl by remember { mutableStateOf(initial.apiBaseUrl) }
    var issuer by remember { mutableStateOf(initial.ssoIssuer) }
    // 입력칸마다 키보드의 "완료"로 닫히지 않고 "다음"으로 다음 칸에 포커스가 넘어가게 한다.
    val focusManager = LocalFocusManager.current

    fun current() = initial.copy(
        target = target,
        serverUrl = SettingsStore.normalizeUrl(url),
        username = user,
        password = pass,
        remoteBasePath = basePath,
        apiBaseUrl = SettingsStore.normalizeUrl(apiUrl),
        ssoIssuer = SettingsStore.normalizeUrl(issuer),
    )

    val isWebdav = target == BackupTarget.WEBDAV
    // 스킴만 남은 "https://" 는 normalizeUrl 이 빈 값으로 돌려주므로 그대로 판정에 쓴다.
    val normalizedUrl = SettingsStore.normalizeUrl(url)
    val canTest = if (isWebdav) {
        normalizedUrl.isNotBlank() && user.isNotBlank() && pass.isNotBlank()
    } else {
        apiUrl.isNotBlank() && apiLoggedIn
    }

    Scaffold(
        containerColor = Ink,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "서버 설정",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                actions = { TextButton(onClick = onClose) { Text("닫기") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Ink,
                    titleContentColor = TextPrimary,
                ),
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionCard {
                Text("백업 대상", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TargetButton(
                        label = "WebDAV",
                        selected = isWebdav,
                        modifier = Modifier.weight(1f),
                    ) { target = BackupTarget.WEBDAV }
                    TargetButton(
                        label = "API",
                        selected = !isWebdav,
                        modifier = Modifier.weight(1f),
                    ) { target = BackupTarget.API }
                }
                Text(
                    text = if (isWebdav) {
                        "NAS 등 범용 WebDAV 서버에 아이디/비밀번호로 올립니다."
                    } else {
                        "자체 API에 올립니다. 로그인은 SSO 서버 화면에서 진행됩니다."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )
            }

            if (!isWebdav) {
                ApiSection(
                    apiUrl = apiUrl,
                    onApiUrlChange = { apiUrl = it },
                    issuer = issuer,
                    onIssuerChange = { issuer = it },
                    loggedIn = apiLoggedIn,
                    onLogin = { onApiLogin(current()) },
                    onLogout = onApiLogout,
                    testResult = testResult,
                    canTest = canTest,
                    onTest = { onTest(current()) },
                    onSave = { onSaveServer(current()) },
                    focusManager = focusManager,
                )
            }

            if (isWebdav) {
                SectionCard {
                    Text("WebDAV", style = MaterialTheme.typography.titleSmall, color = TextPrimary)

                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("서버 URL") },
                        placeholder = { Text("https://cloud.example.com/remote.php/dav/files/me") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // 주소와 경로는 "어디에" 올릴지라 붙여 두고, 계정은 그 아래로 분리한다.
                    OutlinedTextField(
                        value = basePath,
                        onValueChange = { basePath = it },
                        label = { Text("백업 경로") },
                        placeholder = { Text("/app/snapvault") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "사진은 ${basePath.ifBlank { "/" }}/2026/IMG_0001.jpg 형태로 저장됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )

                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("아이디") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(
                            onNext = { focusManager.moveFocus(FocusDirection.Down) },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("비밀번호") },
                        singleLine = true,
                        visualTransformation = if (showPass) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { focusManager.clearFocus() },
                        ),
                        trailingIcon = {
                            TextButton(onClick = { showPass = !showPass }) {
                                Text(if (showPass) "숨기기" else "보기")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    ServerActions(
                        testResult = testResult,
                        canTest = canTest,
                        onTest = { onTest(current()) },
                        onSave = { onSaveServer(current()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TargetButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
    }
}

@Composable
private fun ApiSection(
    apiUrl: String,
    onApiUrlChange: (String) -> Unit,
    issuer: String,
    onIssuerChange: (String) -> Unit,
    loggedIn: Boolean,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    testResult: TestResult,
    canTest: Boolean,
    onTest: () -> Unit,
    onSave: () -> Unit,
    focusManager: FocusManager,
) {
    SectionCard {
        Text("API", style = MaterialTheme.typography.titleSmall, color = TextPrimary)

        OutlinedTextField(
            value = apiUrl,
            onValueChange = onApiUrlChange,
            label = { Text("API 주소") },
            placeholder = { Text("https://example.com/api") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = issuer,
            onValueChange = onIssuerChange,
            label = { Text("SSO 서버") },
            placeholder = { Text("https://sso.example.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { focusManager.clearFocus() },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "OIDC 이슈어 주소입니다. 로컬 서버로도 바꿔 넣을 수 있습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(if (loggedIn) Teal else Amber)
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (loggedIn) "로그인됨" else "로그인이 필요합니다",
                style = MaterialTheme.typography.bodyMedium,
                color = if (loggedIn) TextPrimary else Amber,
            )
        }

        if (loggedIn) {
            OutlinedButton(onClick = onLogout) { Text("로그아웃") }
        } else {
            Button(onClick = onLogin) { Text("SSO 로그인") }
        }

        Text(
            "로그인 화면은 SSO 서버 것을 그대로 띄웁니다 — 2단계 인증이 포함돼 있어 " +
                "앱이 자체 로그인 화면을 만들지 않습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
        )

        ServerActions(
            testResult = testResult,
            canTest = canTest,
            onTest = onTest,
            onSave = onSave,
        )
    }
}

/** 서버 설정 카드 하단에 붙는 연결 테스트 / 저장 버튼과 결과 표시. */
@Composable
private fun ServerActions(
    testResult: TestResult,
    canTest: Boolean,
    onTest: () -> Unit,
    onSave: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            onClick = onTest,
            enabled = testResult != TestResult.Running && canTest,
            modifier = Modifier.weight(1f),
        ) { Text("연결 테스트") }

        Button(onClick = onSave, modifier = Modifier.weight(1f)) { Text("저장") }
    }
    if (testResult == TestResult.Running) {
        CircularProgressIndicator(modifier = Modifier.height(24.dp))
    }
    when (testResult) {
        is TestResult.Success -> Text(
            "연결 성공 — 서버에 접근할 수 있습니다",
            style = MaterialTheme.typography.bodySmall,
            color = TealSoft,
        )
        is TestResult.Failure -> Text(
            testResult.message,
            style = MaterialTheme.typography.bodySmall,
            color = Danger,
        )
        else -> Unit
    }
}
