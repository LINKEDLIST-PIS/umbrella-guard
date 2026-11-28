// 패드에서 실행하는 가짜 우산 기기(HM-10 + 펌웨어 fw 1.1.0) 앱. 테스트 전용이며 배포하지 않는다.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.umbrellaguard.simulator"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.umbrellaguard.simulator"
        minSdk = 31          // BLE 광고 권한(BLUETOOTH_ADVERTISE) 모델만 지원. 테스트용 패드(S9 FE+)는 충족
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
