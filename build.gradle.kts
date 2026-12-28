// Oberste Build-Datei: legt die Versionen der Werkzeuge fest.
// Stand 12/2026: Android Gradle Plugin 9.5.3 (eingebautes Kotlin), Kotlin 2.5.0
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // Kotlin-Version für das in AGP 9 eingebaute Kotlin
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
