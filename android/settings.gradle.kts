pluginManagement {
    plugins {
        kotlin("jvm") version "2.1.21"
        kotlin("android") version "2.1.21"
        kotlin("plugin.compose") version "2.1.21"
        id("com.android.application") version "8.10.1"
    }
    repositories {
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        maven { url = uri("https://repo1.maven.org/maven2") }
        mavenCentral()
        gradlePluginPortal()
        maven { url = uri("https://maven.google.com") }
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        maven { url = uri("https://repo1.maven.org/maven2") }
        mavenCentral()
        maven { url = uri("https://maven.google.com") }
    }
}
rootProject.name = "pineapple-ofc"
include(":engine", ":trainer")

// The Android app needs the Android SDK; the engine and trainer are plain JVM
// modules and can be built and tested without it.
val hasSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").exists()
if (hasSdk) include(":app")
