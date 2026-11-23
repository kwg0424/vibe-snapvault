import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.snapvault"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.snapvault"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "0.3.0"

        // AppAuth 의 RedirectUriReceiverActivity 가 쓰는 스킴.
        // oidc.client 에 등록된 redirect_uri = snapvault://callback
        manifestPlaceholders["appAuthRedirectScheme"] = "snapvault"

        // 네이티브 라이브러리는 androidx.graphics.path 등 의존성이 전이로 들고 오는 것뿐이고
        // 직접 NDK 코드는 없다. 배포 기기가 모두 arm64 라 다른 ABI 는 묶을 필요가 없다.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // AGP 9 의 optimization{packageScope} DSL 은 이 프로젝트의 AGP 8.13.2 에 없다.
            // 같은 목적(R8 축소/난독화)을 내는 AGP 8 표준 스위치로 대신한다.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// 버전 고정 기준: AGP 8.13.2 / compileSdk 36 과 호환되는 조합.
// 최신 androidx(core-ktx 1.19, compose-bom 2026.xx)는 AGP 9.1+ 와 compileSdk 37 을
// 요구하므로, AGP 를 올리기 전까지는 아래 버전을 유지해야 한다.
dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")

    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.room:room-runtime:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")

    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("net.openid:appauth:0.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.coil-kt:coil-compose:2.6.0")

    testImplementation("junit:junit:4.13.2")
}
