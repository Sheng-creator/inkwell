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
        rootDir.walkTopDown().maxDepth(6)
            .filter { f -> f.name.startsWith("TEST-") && f.extension == "xml" }
            .forEach { f ->
                val text = f.readText()
                if (text.contains("<failure") || text.contains("<error")) {
                    val cases = Regex("""<testcase name="([^"]+)" classname="([^"]+)"[^>]*>\s*<(?:failure|error) message="([^"]*)"""")
                        .findAll(text).take(6)
                        .joinToString(" ;; ") { m -> m.groupValues[2] + "." + m.groupValues[1] + ": " + m.groupValues[3] }
                    println("::error::TESTFAIL " + cases.replace("\n", " | ").take(2500))
                }
            }
    }
}
