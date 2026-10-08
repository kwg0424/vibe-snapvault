package com.snapvault.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.snapvault.util.Naming

/**
 * 백업 설정.
 *
 * [password] 는 EncryptedSharedPreferences(Android Keystore) 에만 저장된다.
 * 나머지 값은 일반 SharedPreferences.
 */
data class BackupConfig(
    val enabled: Boolean = true,
    /** 백업 대상 — WebDAV 와 자체 API 중 하나를 고른다. */
    val target: BackupTarget = BackupTarget.WEBDAV,

    // --- WebDAV 전용 ---
    val serverUrl: String = SettingsStore.DEFAULT_SERVER_URL,
    val username: String = "",
    val password: String = "",
    val remoteBasePath: String = SettingsStore.DEFAULT_BASE_PATH,

    // --- 자체 API 전용 ---
    val apiBaseUrl: String = SettingsStore.DEFAULT_API_BASE_URL,
    /** OIDC 이슈어. 로컬 개발 서버와 운영 서버를 오갈 수 있게 설정값으로 둔다. */
    val ssoIssuer: String = SettingsStore.DEFAULT_SSO_ISSUER,
    /** AppAuth `AuthState` 직렬화 JSON. 리프레시 토큰이 들어 있어 secure 저장소에만 둔다. */
    val authState: String = "",

    /**
     * 언제 올릴지. 둘은 독립이라 함께 켤 수 있다 —
     * 평소엔 즉시 올리고, 새벽에 한 번 더 훑어 놓친 것을 메우는 식이다.
     */
    val scheduleRealtime: Boolean = false,
    val scheduleDaily: Boolean = true,
    /** 충전을 시작하면 그 시점에도 백업을 돌린다 — 다른 백업 시점과 독립적으로 추가되는 트리거. */
    val scheduleCharging: Boolean = false,
    val backupExisting: Boolean = true,
    val lastScanAt: Long = 0L,
    val lastRunAt: Long = 0L,
    val lastError: String? = null,
) {
    val isConfigured: Boolean
        get() = when (target) {
            BackupTarget.WEBDAV ->
                serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank()
            BackupTarget.API ->
                apiBaseUrl.isNotBlank() && authState.isNotBlank()
        }
}

class SettingsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("snapvault_settings", Context.MODE_PRIVATE)

    /** Keystore 초기화가 실패하는 기기가 드물게 있어, 그 경우 일반 prefs 로 폴백한다. */
    private val secure: SharedPreferences = try {
        val key = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "snapvault_secure",
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Exception) {
        Log.e(TAG, "EncryptedSharedPreferences 초기화 실패, 일반 저장소로 폴백", e)
        context.getSharedPreferences("snapvault_secure_fallback", Context.MODE_PRIVATE)
    }

    fun load(): BackupConfig = BackupConfig(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        target = BackupTarget.from(prefs.getString(KEY_TARGET, null)),
        serverUrl = prefs.getString(KEY_URL, DEFAULT_SERVER_URL).orEmpty(),
        username = prefs.getString(KEY_USER, "").orEmpty(),
        password = secure.getString(KEY_PASS, "").orEmpty(),
        remoteBasePath = prefs.getString(KEY_BASE, DEFAULT_BASE_PATH).orEmpty(),
        apiBaseUrl = prefs.getString(KEY_API_URL, DEFAULT_API_BASE_URL).orEmpty(),
        ssoIssuer = prefs.getString(KEY_SSO_ISSUER, DEFAULT_SSO_ISSUER).orEmpty(),
        authState = secure.getString(KEY_AUTH_STATE, "").orEmpty(),
        scheduleRealtime = prefs.getBoolean(KEY_SCHEDULE_REALTIME, false),
        scheduleDaily = prefs.getBoolean(KEY_SCHEDULE_DAILY, true),
        scheduleCharging = prefs.getBoolean(KEY_CHARGING, false),
        backupExisting = prefs.getBoolean(KEY_EXISTING, true),
        lastScanAt = prefs.getLong(KEY_LAST_SCAN, 0L),
        lastRunAt = prefs.getLong(KEY_LAST_RUN, 0L),
        lastError = prefs.getString(KEY_LAST_ERROR, null),
    )

    /**
     * 서버 접속 정보만 저장한다 (서버 탭의 "저장" 버튼).
     *
     * 백업 정책은 [savePolicy] 가 따로 맡는다 — 정책은 토글 즉시 저장되는데,
     * 그때 아직 입력 중인 서버 값까지 함께 쓰이면 안 되기 때문이다.
     * [BackupConfig.authState] 는 로그인 플로우가 [saveAuthState] 로 관리한다.
     */
    fun saveServer(cfg: BackupConfig) {
        prefs.edit()
            .putString(KEY_TARGET, cfg.target.name)
            .putString(KEY_URL, cfg.serverUrl.trim())
            .putString(KEY_USER, cfg.username.trim())
            .putString(KEY_BASE, normalizeBasePath(cfg.remoteBasePath))
            .putString(KEY_API_URL, cfg.apiBaseUrl.trim().trimEnd('/'))
            .putString(KEY_SSO_ISSUER, cfg.ssoIssuer.trim().trimEnd('/'))
            .apply()
        secure.edit().putString(KEY_PASS, cfg.password).apply()
    }

    /** 백업 정책만 저장한다 (정책 탭은 토글할 때마다 바로 저장된다). */
    fun savePolicy(cfg: BackupConfig) {
        // "과거 사진도 백업"을 새로 켠 경우에만 스캔 커서를 0 으로 되돌린다.
        // 이게 없으면 첫 실행 이후에 이 옵션을 켜도 아무 일이 없다 — 스캔이 여전히
        // lastScanAt 이후만 보기 때문에 과거 사진이 영영 큐에 들어가지 않는다.
        val wasBackingUpExisting = prefs.getBoolean(KEY_EXISTING, false)
        val rescanAll = cfg.backupExisting && !wasBackingUpExisting

        prefs.edit()
            .apply { if (rescanAll) putLong(KEY_LAST_SCAN, 0L) }
            .putBoolean(KEY_ENABLED, cfg.enabled)
            .putBoolean(KEY_SCHEDULE_REALTIME, cfg.scheduleRealtime)
            .putBoolean(KEY_SCHEDULE_DAILY, cfg.scheduleDaily)
            .putBoolean(KEY_CHARGING, cfg.scheduleCharging)
            .putBoolean(KEY_EXISTING, cfg.backupExisting)
            .apply()
    }

    /**
     * AppAuth `AuthState` 를 저장한다. 토큰이 갱신될 때마다(리프레시 로테이션 대비)
     * 매번 다시 저장해야 한다. null 이면 로그아웃.
     */
    fun saveAuthState(json: String?) {
        secure.edit().putString(KEY_AUTH_STATE, json.orEmpty()).apply()
    }

    fun setEnabled(value: Boolean) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    fun setLastScanAt(value: Long) = prefs.edit().putLong(KEY_LAST_SCAN, value).apply()

    fun setLastRunAt(value: Long) = prefs.edit().putLong(KEY_LAST_RUN, value).apply()

    fun setLastError(value: String?) = prefs.edit().putString(KEY_LAST_ERROR, value).apply()

    /** 이 기기에 적용돼 있는 백업 범위 버전 ([MediaScanner.SCOPE_VERSION] 참조) */
    fun scopeVersion(): Int = prefs.getInt(KEY_SCOPE_VERSION, 0)

    fun setScopeVersion(value: Int) = prefs.edit().putInt(KEY_SCOPE_VERSION, value).apply()

    private fun normalizeBasePath(raw: String): String = Naming.normalizeBasePath(raw)

    companion object {
        private const val TAG = "SettingsStore"

        // 서버 주소와 계정은 소스에 두지 않는다 — 전부 사용자가 앱에서 입력한다.
        // (비밀번호/토큰은 EncryptedSharedPreferences 에만, 나머지는 일반 prefs 에 저장된다)
        const val DEFAULT_SERVER_URL = ""
        const val DEFAULT_API_BASE_URL = ""
        const val DEFAULT_SSO_ISSUER = ""

        /**
         * 서버 안에서 쓸 기준 폴더. 주소가 아니라 폴더 이름이라 기본값으로 둔다.
         * 실제 업로드 경로는 여기에 연도가 자동으로 붙는다 — `/app/snapvault/2026/IMG_0001.jpg`
         */
        const val DEFAULT_BASE_PATH = "/app/snapvault"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_TARGET = "target"
        private const val KEY_API_URL = "api_base_url"
        private const val KEY_SSO_ISSUER = "sso_issuer"
        private const val KEY_AUTH_STATE = "auth_state"
        private const val KEY_URL = "server_url"
        private const val KEY_USER = "username"
        private const val KEY_PASS = "password"
        private const val KEY_BASE = "remote_base_path"
        private const val KEY_SCHEDULE_REALTIME = "schedule_realtime"
        private const val KEY_SCHEDULE_DAILY = "schedule_daily"
        private const val KEY_EXISTING = "backup_existing"
        private const val KEY_CHARGING = "require_charging"
        private const val KEY_LAST_SCAN = "last_scan_at"
        private const val KEY_LAST_RUN = "last_run_at"
        private const val KEY_LAST_ERROR = "last_error"
        private const val KEY_SCOPE_VERSION = "scope_version"

        /** 사용자가 "nas.local/dav" 처럼 스킴 없이 입력해도 받아준다. */
        fun normalizeUrl(raw: String): String = Naming.normalizeUrl(raw)
    }
}
