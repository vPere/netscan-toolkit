pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "netscan-toolkit"

// Shared engine + Wear tile helper
include(":netcore")
include(":wearkit")
// Five small apps, each with "wear" and "phone" flavors
include(":airscan")
include(":linkmeter")
include(":lanfinder")
include(":portprobe")
include(":nethealth")
// Watch-only internet speed test (M-Lab NDT7)
include(":speedcheck")
