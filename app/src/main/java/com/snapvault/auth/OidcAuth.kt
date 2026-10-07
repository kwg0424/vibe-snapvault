package com.snapvault.auth

import android.content.Context
import android.net.Uri
import com.snapvault.data.SettingsStore
import com.snapvault.net.FatalUploadException
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 자체 API 백업 대상이 쓰는 OIDC 인증 설정.
 *
 * 로그인 화면은 **서버 것을 쓴다** — oidc-server 의 interaction 정책이
 * `login → twoFactorAuth → consent` 라 2단계 인증이 걸려 있다. 앱이 자체 로그인 UI 를
 * 만들면 안 되고, Custom Tab 으로 서버 화면을 띄워야 한다 (AppAuth 가 표준으로 처리).
 */
object OidcAuth {

    /** `oidc.client` 테이블에 실제로 등록된 값. DB 와 반드시 일치해야 한다. */
    const val CLIENT_ID = "snap-vault-app"
    const val REDIRECT_URI = "snapvault://callback"

    /** `offline_access` 가 있어야 리프레시 토큰이 발급된다 — 백그라운드 업로드에 필수. */
    private val SCOPES = listOf("openid", "profile", "email", "roles", "offline_access")

    /**
     * 이슈어는 소스에 두지 않고 설정값으로 받는다 — 로컬 개발 서버와 운영 서버를 오가기도 한다.
     * 엔드포인트는 discovery 를 거치지 않고 직접 구성한다(네트워크 왕복 1회 절약).
     */
    private fun serviceConfig(issuer: String): AuthorizationServiceConfiguration {
        val base = issuer.trimEnd('/')
        return AuthorizationServiceConfiguration(
            Uri.parse("$base/auth"),
            Uri.parse("$base/token"),
        )
    }

    /**
     * public client(`token_endpoint_auth_method=none`) 라 oidc-provider 가 PKCE 를
     * 자동으로 강제한다. AppAuth 가 code_verifier 를 알아서 만든다.
     */
    fun authorizationRequest(issuer: String): AuthorizationRequest =
        AuthorizationRequest.Builder(
            serviceConfig(issuer),
            CLIENT_ID,
            ResponseTypeValues.CODE,
            Uri.parse(REDIRECT_URI),
        ).setScopes(SCOPES).build()

    fun newState(issuer: String): AuthState = AuthState(serviceConfig(issuer))

    fun deserialize(json: String): AuthState? =
        if (json.isBlank()) null else runCatching { AuthState.jsonDeserialize(json) }.getOrNull()
}

/** 유효한 액세스 토큰을 돌려준다. 블로킹이므로 `Dispatchers.IO` 에서만 호출할 것. */
fun interface TokenProvider {
    /**
     * @param forceRefresh 서버가 401 을 준 뒤처럼, 만료 전이라도 강제로 갱신해야 할 때
     * @throws FatalUploadException 재로그인이 필요한 상태
     * @throws IOException 일시적 실패 (재시도 가능)
     */
    fun accessToken(forceRefresh: Boolean): String
}

/**
 * [AuthState] 기반 토큰 공급자.
 *
 * AppAuth 는 콜백 API 라 [CountDownLatch] 로 블로킹 변환한다. Worker 의 업로드 루프가
 * 이미 블로킹 HTTP 이므로 호출 규약이 일관된다.
 */
class AppAuthTokenProvider(
    context: Context,
    private val settings: SettingsStore,
) : TokenProvider {

    private val appContext = context.applicationContext

    override fun accessToken(forceRefresh: Boolean): String {
        val state = OidcAuth.deserialize(settings.load().authState)
            ?: throw FatalUploadException("로그인이 필요합니다")

        if (forceRefresh) state.needsTokenRefresh = true

        val service = AuthorizationService(appContext)
        try {
            val latch = CountDownLatch(1)
            var token: String? = null
            var failure: AuthorizationException? = null

            state.performActionWithFreshTokens(service) { accessToken, _, ex ->
                token = accessToken
                failure = ex
                latch.countDown()
            }
            if (!latch.await(TOKEN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw IOException("토큰 갱신 시간 초과")
            }

            // 리프레시 토큰 로테이션에 대비해 갱신 결과를 매번 다시 저장한다.
            settings.saveAuthState(state.jsonSerializeString())

            failure?.let { throw it.toUploadException() }
            return token ?: throw IOException("액세스 토큰을 받지 못했습니다")
        } finally {
            service.dispose()
        }
    }

    /**
     * `invalid_grant` 는 리프레시 토큰이 죽은 것이라 재로그인 외에 방법이 없다 — fatal.
     * 네트워크 오류 등 나머지는 재시도 가능으로 분류한다.
     */
    private fun AuthorizationException.toUploadException(): IOException {
        val invalidGrant = type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR &&
            code == AuthorizationException.TokenRequestErrors.INVALID_GRANT.code
        val detail = errorDescription ?: error ?: message ?: "알 수 없는 오류"
        return if (invalidGrant) {
            FatalUploadException("재로그인이 필요합니다 ($detail)")
        } else {
            IOException("토큰 갱신 실패: $detail")
        }
    }

    private companion object {
        const val TOKEN_TIMEOUT_SECONDS = 60L
    }
}
