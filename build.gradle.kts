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
gradle.buildFinished {
    failure?.let {
        runCatching {
            val msg = generateSequence(it) { e -> e.cause }.joinToString(" || ") { e -> e.toString() }
            println("::error::BUILDFAIL " + msg.replace("\n", " | ").take(2000))
        }
        runCatching {
            rootDir.walkTopDown().maxDepth(9)
                .filter { f -> f.name.startsWith("TEST-") && f.extension == "xml" }
                .forEach { f ->
                    runCatching {
                        val text = f.readText()
                        if (text.contains("<failure") || text.contains("<error")) {
                            val snippet = text.replace(Regex("\\s+"), " ")
                            val idx = maxOf(snippet.indexOf("<failure"), snippet.indexOf("<error"))
                            println("::error::TESTFAIL " + f.name + " " + snippet.substring(maxOf(0, idx - 300), minOf(snippet.length, idx + 1800)))
                        }
                    }
                }
        }
    }
}
