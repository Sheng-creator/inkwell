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


// TEMP-DEBUG (revert): surface build/test failures as annotations; CI logs unreadable via API.
gradle.buildFinished {
    failure?.let {
        val msg = generateSequence(it) { e -> e.cause }.joinToString(" || ") { e -> e.toString() }
        println("::error::BUILDFAIL " + msg.replace("\n", " | ").take(2500))
        rootDir.walkTopDown().maxDepth(9)
            .filter { f -> f.name.startsWith("TEST-") && f.extension == "xml" }
            .forEach { f ->
                val text = f.readText()
                if (text.contains("<failure") || text.contains("<error")) {
                    val snippet = text.replace(Regex("\\s+"), " ")
                    val idx = maxOf(snippet.indexOf("<failure"), snippet.indexOf("<error"))
                    println("::error::TESTFAIL " + f.name + " " + snippet.substring(maxOf(0, idx - 300), minOf(snippet.length, idx + 1800)).replace("\n", " | "))
                }
            }
    }
}
