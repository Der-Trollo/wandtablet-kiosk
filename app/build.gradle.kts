plugins {
    id("com.android.application")
}

// Versionsnummer kommt vom automatischen Build (GitHub Actions)
val buildNumber = (System.getenv("VERSION_CODE") ?: "1").toInt()
val buildName = System.getenv("VERSION_NAME") ?: "0.1.0-lokal"

// Signierschlüssel kommt aus den GitHub-Secrets (nie im Code!)
val keystoreFile: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "de.trollo.kiosk"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.trollo.kiosk"
        minSdk = 23          // Android 6.0 (Galaxy Tab S 8.4)
        targetSdk = 36
        versionCode = buildNumber
        versionName = buildName
    }

    signingConfigs {
        create("release") {
            if (keystoreFile != null) {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystoreFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
