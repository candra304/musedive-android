plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "gg.neighbor.musedive.relay"
    compileSdk = 36

    defaultConfig {
        applicationId = "gg.neighbor.musedive.relay"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.3"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
