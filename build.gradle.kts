plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// TEMP-DEBUG (revert): surface unit-test failures as annotations; CI logs unreadable via API.
println("::warning file=build.gradle.kts,line=1::TESTHOOK-ALIVE")
subprojects {
    val dumpTestFailures = tasks.register("dumpTestFailures") {
        doLast {
            runCatching {
                projectDir.walkTopDown().maxDepth(6)
                    .filter { f -> f.name.startsWith("TEST-") && f.extension == "xml" }
                    .forEach { f ->
                        val text = f.readText()
                        if (text.contains("<failure") || text.contains("<error")) {
                            val snippet = text.replace(Regex("\\s+"), " ")
                            val idx = maxOf(snippet.indexOf("<failure"), snippet.indexOf("<error"))
                            System.err.println("::error file=build.gradle.kts,line=1::TESTFAIL " + f.name + " " + snippet.substring(maxOf(0, idx - 300), minOf(snippet.length, idx + 1800)))
                        }
                    }
            }.onFailure { System.err.println("::error file=build.gradle.kts,line=1::DUMPERR " + it) }
        }
    }
    tasks.withType<Test>().configureEach {
        finalizedBy(dumpTestFailures)
        val label = project.path + ":" + name
        doFirst { System.err.println("::warning file=build.gradle.kts,line=1::TESTTASK " + label) }
    }
}
