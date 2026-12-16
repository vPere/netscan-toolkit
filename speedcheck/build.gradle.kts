plugins {
    id("com.android.application")
}

android {
    namespace = "dev.watchlab.speedcheck"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.watchlab.speedcheck"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }
    // Watch only. One flavor keeps the APK path the same as the other apps (install.ps1).
    flavorDimensions += "device"
    productFlavors {
        create("wear") { dimension = "device" }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":netcore"))
    implementation(project(":wearkit"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

tasks.withType<Test>().configureEach {
    testLogging { showStandardStreams = true; events("passed", "failed", "skipped") }
}
