plugins {
    id("com.android.library")
}

android {
    namespace = "dev.watchlab.wearkit"
    compileSdk = 36
    defaultConfig {
        minSdk = 30
    }
}

dependencies {
    implementation(project(":netcore"))
    api("androidx.wear.tiles:tiles:1.6.2")
    api("androidx.wear.protolayout:protolayout:1.4.2")
    api("androidx.concurrent:concurrent-futures:1.2.0")
}
