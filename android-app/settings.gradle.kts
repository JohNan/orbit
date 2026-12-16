pluginManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        val gprUser =
            listOf(
                System.getenv("GITHUB_ACTOR"),
                providers.gradleProperty("gpr.user").orNull,
                System.getenv("USER"),
            ).firstOrNull { !it.isNullOrBlank() }
        val gprKey =
            listOf(
                System.getenv("GH_PACKAGES_TOKEN"),
                System.getenv("GITHUB_TOKEN"),
                System.getenv("GH_TOKEN"),
                System.getenv("GH_PAT"),
                providers.gradleProperty("gpr.key").orNull,
            ).firstOrNull { !it.isNullOrBlank() }
        if (!gprKey.isNullOrBlank()) {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/JohNan/kmp-terminal-emulator")
                credentials {
                    username = gprUser ?: "token"
                    password = gprKey
                }
            }
        }
    }
}

rootProject.name = "orbit-android-app"

include(":app")

val localTerminalDir =
    listOf(
        file("../../kmp-terminal-emulator"),
        file("../kmp-terminal-emulator"),
        file("../../kmp-terminal"),
        file("../kmp-terminal"),
    ).firstOrNull { it.exists() && java.io.File(it, "settings.gradle.kts").exists() }

val enableComposite =
    (
        providers.gradleProperty("useLocalTerminal").orNull?.toBoolean()
            ?: providers.gradleProperty("useLocalKmp").orNull?.toBoolean()
            ?: true
    ) &&
        localTerminalDir != null

if (enableComposite && localTerminalDir != null) {
    includeBuild(localTerminalDir) {
        dependencySubstitution {
            substitute(module("io.github.johnan:terminal-core")).using(project(":terminal-core"))
            substitute(module("io.github.johnan:terminal-ui")).using(project(":terminal-ui"))
            substitute(module("com.johnan.terminal.emulator:terminal-core")).using(project(":terminal-core"))
            substitute(module("com.johnan.terminal.emulator:terminal-ui")).using(project(":terminal-ui"))
        }
    }
}
