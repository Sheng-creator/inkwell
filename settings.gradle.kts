pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "inkwell"

include(":app")
include(":core")
include(":reader")
include(":translation-ipc")
include(":translation-engine")
// 只跑在设备/模拟器上，产出 Baseline Profile 喂给 :app —— 不进包，不参与 assembleDebug
include(":baselineprofile")

// TEMP-DEBUG (revert): surface build failure as annotation; CI logs are not readable via API.
gradle.buildFinished {
    failure?.let {
        val msg = generateSequence(it) { e -> e.cause }.joinToString(" || ") { e -> e.toString() }
        println("::error::BUILDFAIL " + msg.replace("\n", " | ").take(3000))
    }
}
