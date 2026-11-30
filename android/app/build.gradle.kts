plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.umbrellaguard.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.umbrellaguard.app"
        minSdk = 26          // APP_SPEC: Android 8.0 이상
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        // 본딩 안 된 기기에도 연결할지. 배포용(release)은 항상 false (APP_SPEC 5.3.1)
        buildConfigField("boolean", "ALLOW_UNBONDED", "false")
    }

    buildTypes {
        debug {
            // 디버그 빌드만: 패드 시뮬레이터나 nRF Connect 는 HM-10 처럼 PIN 본딩을 재현할 수 없다.
            buildConfigField("boolean", "ALLOW_UNBONDED", "true")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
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
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)

    // QR 등록 (APP_SPEC 4.4, 5.3.1)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.mlkit.vision)
    implementation(libs.mlkit.barcode.scanning)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
}
