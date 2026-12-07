plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
}

kotlin {
    jvm()

    listOf(
        macosArm64(),
        macosX64(),
        linuxX64(),
    ).forEach { target ->
        target.binaries {
            executable {
                entryPoint = "com.johnan.orbit.tui.main"
                baseName = "orbit-tui"
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.terminal.core)
            implementation(libs.terminal.tui)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.cio)
            implementation(libs.ktor.client.websockets)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }

        macosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}

configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
    filter {
        exclude("**/generated/**")
        exclude("**/build/**")
        exclude { element ->
            val path = element.file.path
            path.contains("generated") || path.contains("/build/") || path.contains("\\build\\")
        }
    }
}

tasks.matching { it.name.startsWith("runKtlint") || it.name.startsWith("ktlint") }.configureEach {
    if (this is org.gradle.api.tasks.SourceTask) {
        exclude("**/generated/**")
        exclude("**/build/**")
    }
}
