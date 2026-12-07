plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
}

val normalizedTargetArch =
    when (
        val raw =
            providers
                .gradleProperty("targetArch")
                .orNull
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
    ) {
        null -> null
        "amd64", "x64", "x86_64", "linuxx64" -> "x64"
        "arm64", "aarch64", "linuxarm64" -> "arm64"
        else -> error("Unsupported targetArch '$raw'. Expected amd64/x64 or arm64.")
    }

val enableJvm = normalizedTargetArch == null
val enableLinuxX64 = normalizedTargetArch == null || normalizedTargetArch == "x64"
val enableLinuxArm64 = normalizedTargetArch == null || normalizedTargetArch == "arm64"

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    if (enableJvm) {
        jvm {
            compilerOptions {
                jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
            }
        }
    }

    buildList {
        if (enableLinuxX64) add(linuxX64())
        if (enableLinuxArm64) add(linuxArm64())
    }.forEach { target ->
        target.binaries {
            executable {
                entryPoint = "com.johnan.orbit.hud.main"
                baseName = "orbit-hud"
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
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
