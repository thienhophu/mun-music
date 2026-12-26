// AGP 9 có sẵn Kotlin; khai báo KGP ở đây để dùng đúng phiên bản đã chốt thay vì bản đi kèm AGP.
buildscript {
    dependencies {
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
}
