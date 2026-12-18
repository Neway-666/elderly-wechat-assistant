plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.elderlyassistant"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.elderlyassistant"
        minSdk = 24
        targetSdk = 37
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    // 微信不暴露无障碍节点，改用实时截图 + 中文 OCR 找按钮
    implementation("com.google.mlkit:text-recognition-chinese:16.0.0")
    // 腾讯云实时语音识别（WebSocket 推流）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}