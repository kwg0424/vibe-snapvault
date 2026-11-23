# SnapVault - release 는 R8 축소/난독화 사용 (app/build.gradle.kts isMinifyEnabled=true).
# 데몬 힙이 2048m 이면 R8 풀 최적화 중 네이티브 OOM 으로 죽어서 3072m 로 올렸다
# (gradle.properties, 2026-11-23).

# WorkManager 의 기본 WorkerFactory 는 workerClassName 을 Class.forName 으로 찾아
# (Context, WorkerParameters) 생성자를 리플렉션 호출한다. 이름/생성자가 없어지면
# 백그라운드 백업이 조용히 실패하므로 명시적으로 지켜준다.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# AppAuth 는 인가/토큰 응답을 JSON 으로 직렬화할 때 일부 클래스를 리플렉션으로 접근한다.
-keep class net.openid.appauth.** { *; }

# androidx.security-crypto 가 쓰는 Tink 가 컴파일 전용(errorprone) 애너테이션을 참조한다.
# 런타임엔 없는 게 정상이라 경고만 꺼둔다.
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi
