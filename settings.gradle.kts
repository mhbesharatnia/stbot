pluginManagement {
    repositories {
        // dl.google.com is unreachable from some networks; the Aliyun mirror
        // proxies both the Gradle Plugin Portal and Google Maven.
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/google")
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
        mavenCentral()
        google()
    }
}
rootProject.name = "STBot"
include(":app")
