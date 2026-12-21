import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 正式发布签名只从环境变量读取，绝不把私钥/口令提交进仓库：
// PROMPTVAULT_RELEASE_STORE_FILE / PROMPTVAULT_RELEASE_STORE_PASSWORD /
// PROMPTVAULT_RELEASE_KEY_ALIAS / PROMPTVAULT_RELEASE_KEY_PASSWORD
// 未提供时 release 产物不签名（不会回退到 debug.keystore），可由 CI 或本地再用 apksigner 签名。
val releaseStorePath = providers.environmentVariable("PROMPTVAULT_RELEASE_STORE_FILE").orNull?.trim().orEmpty()
val releaseStorePassword = providers.environmentVariable("PROMPTVAULT_RELEASE_STORE_PASSWORD").orNull.orEmpty()
val releaseKeyAlias = providers.environmentVariable("PROMPTVAULT_RELEASE_KEY_ALIAS").orNull?.trim().orEmpty()
val releaseKeyPassword = providers.environmentVariable("PROMPTVAULT_RELEASE_KEY_PASSWORD").orNull.orEmpty()
val hasReleaseSigning = releaseStorePath.isNotEmpty() &&
    file(releaseStorePath).isFile &&
    releaseStorePassword.isNotEmpty() &&
    releaseKeyAlias.isNotEmpty() &&
    releaseKeyPassword.isNotEmpty()

android {
    namespace = "xyz.promptvault.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "xyz.promptvault.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "2.0.0"
    }

    // 仓库内 debug.keystore 是公开的调试签名，只给 debug 构建用（方便覆盖安装）。
    // release 必须使用自己的正式 keystore：通过上面的环境变量提供，未提供则输出未签名 APK。
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // 正式包开启 R8 代码压缩/混淆与资源压缩；保留规则见 proguard-rules.pro。
            isMinifyEnabled = true
            isShrinkResources = true
            // 没有正式签名配置时为 null（输出 *-unsigned.apk），绝不使用公开的 debug 签名。
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // JVM 单测不依赖真实 Android 框架实现；未 mock 的框架方法返回默认值，避免无谓的 “not mocked” 失败。
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
