plugins {
    id("com.android.library")
}

android {
    namespace = "dev.watchlab.netcore"
    compileSdk = 36
    defaultConfig {
        minSdk = 30
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test>().configureEach {
    testLogging { showStandardStreams = true; events("passed", "failed", "skipped") }
}
