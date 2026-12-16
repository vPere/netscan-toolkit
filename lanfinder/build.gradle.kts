plugins {
    id("com.android.application")
}

android {
    namespace = "dev.watchlab.lanfinder"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.watchlab.lanfinder"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }
    // Same code for both devices: "wear" adds the watch feature flag, tiles and complications.
    flavorDimensions += "device"
    productFlavors {
        create("wear") { dimension = "device" }
        create("phone") { dimension = "device" }
    }
}

dependencies {
    implementation(project(":netcore"))
    "wearImplementation"(project(":wearkit"))
}
