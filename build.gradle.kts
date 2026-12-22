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
subprojects {
    tasks.withType<Test>().configureEach {
        afterSuite { desc, result ->
            if (desc.parent == null && result.failedTestCount > 0) {
                println("::error::TESTSUITEFAIL " + project.path + " failed=" + result.failedTestCount + " total=" + result.testCount)
            }
        }
        afterTest { desc, result ->
            if (result.resultType == org.gradle.api.tasks.testing.TestResult.ResultType.FAILURE) {
                val ex = result.exception
                println("::error::TESTFAIL " + desc.className + "." + desc.name + ": " + (ex?.toString() ?: "").replace("\n", " | ").take(1500))
            }
        }
    }
}
