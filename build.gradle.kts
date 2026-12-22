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
    tasks.withType<Test>().configureEach {
        addTestListener(object : org.gradle.api.tasks.testing.TestListener {
            override fun beforeSuite(suite: org.gradle.api.tasks.testing.TestDescriptor) {}
            override fun afterSuite(suite: org.gradle.api.tasks.testing.TestDescriptor, result: org.gradle.api.tasks.testing.TestResult) {
                if (suite.parent == null && result.failedTestCount > 0) {
                    System.err.println("::error file=build.gradle.kts,line=1::TESTSUITEFAIL " + project.path + " failed=" + result.failedTestCount + " total=" + result.testCount)
                }
            }
            override fun beforeTest(testDescriptor: org.gradle.api.tasks.testing.TestDescriptor) {}
            override fun afterTest(testDescriptor: org.gradle.api.tasks.testing.TestDescriptor, result: org.gradle.api.tasks.testing.TestResult) {
                if (result.resultType == org.gradle.api.tasks.testing.TestResult.ResultType.FAILURE) {
                    System.err.println("::error file=build.gradle.kts,line=1::TESTFAIL " + testDescriptor.className + "." + testDescriptor.name + ": " + (result.exception?.toString() ?: "").replace("\n", " | ").take(1500))
                }
            }
        })
    }
}

// ci-retry
