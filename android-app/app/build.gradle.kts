plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.johnan.orbit"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }

    defaultConfig {
        applicationId = "com.johnan.orbit"
        minSdk = 29
        targetSdk = 35
        val orbitVersionCode =
            (
                providers.gradleProperty("orbit.versionCode").orNull
                    ?: providers.environmentVariable("ORBIT_VERSION_CODE").orNull
            )?.toIntOrNull()
                ?.coerceAtLeast(1)
                ?: 1
        val orbitVersionName =
            (
                providers.gradleProperty("orbit.versionName").orNull
                    ?: providers.environmentVariable("ORBIT_VERSION_NAME").orNull
            )?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "1.0.0"
        versionCode = orbitVersionCode
        versionName = orbitVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val releaseStoreFile =
        (
            providers.gradleProperty("orbit.releaseStoreFile").orNull
                ?: providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
        )?.takeIf { it.isNotBlank() }
    val releaseStorePassword =
        (
            providers.gradleProperty("orbit.releaseStorePassword").orNull
                ?: providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
        )?.takeIf { it.isNotBlank() }
    val releaseKeyAlias =
        (
            providers.gradleProperty("orbit.releaseKeyAlias").orNull
                ?: providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
        )?.takeIf { it.isNotBlank() }
    val releaseKeyPassword =
        (
            providers.gradleProperty("orbit.releaseKeyPassword").orNull
                ?: providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
        )?.takeIf { it.isNotBlank() }
    val hasReleaseSigning =
        releaseStoreFile != null &&
            releaseStorePassword != null &&
            releaseKeyAlias != null &&
            releaseKeyPassword != null

    signingConfigs {
        create("sharedDebug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (
            releaseStoreFile != null &&
            releaseStorePassword != null &&
            releaseKeyAlias != null &&
            releaseKeyPassword != null
        ) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("sharedDebug")
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    // Terminal Emulator (GitHub Packages / Local Composite Build)
    implementation(libs.terminal.core)
    implementation(libs.terminal.ui)

    // AndroidX Core & Lifecycle / ViewModel
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Jetpack Compose Material 3 & UI
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // Koin Dependency Injection
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)

    // Coroutines & Serialization
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // Jetpack DataStore Preferences
    implementation(libs.androidx.datastore.preferences)

    // Ktor Client
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.websockets)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)

    // Tooling
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
}
