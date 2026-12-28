import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.munmusic.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.munmusic.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "0.2.0"
        testInstrumentationRunner = "com.munmusic.app.PlainAppRunner"
    }

    // App chỉ dùng tiếng Anh. Không lọc thì chữ tiếng Việt có sẵn trong Compose và Media3 lọt vào giữa.
    androidResources {
        localeFilters += "en"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Cùng khóa với bản debug, để "adb install -r" thay bản đang cài mà playlist của người dùng còn nguyên.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Ktor ghi log qua SLF4J; app không có nơi ghi nên tắt lời nhắc của nó trong test.
        unitTests.all {
            it.systemProperty("slf4j.internal.verbosity", "ERROR")
            // Test hỏng thì in cả câu lỗi, để đọc được ngay trong log của GitHub.
            it.testLogging {
                events("failed")
                exceptionFormat = TestExceptionFormat.FULL
            }
        }
    }
}

// File đối chiếu tên hàm Compose cho stack trace cần tải thêm một thư viện; app không gửi báo cáo lỗi đi đâu nên không cần.
composeCompiler {
    includeComposeMappingFile = false
}

// Room ghi lược đồ database ra file JSON để lần đổi phiên bản sau viết được migration; file này được commit.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.zxing.core)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.cast)
    implementation(libs.palette)
    implementation(libs.car.app)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.guava)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.coroutines.test)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
