plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ch.regie.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "ch.regie.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }

    // Clé fixe versionnée dans le dépôt : chaque APK compilé est signé pareil,
    // donc les mises à jour s'installent par-dessus l'ancienne version.
    signingConfigs {
        create("regie") {
            storeFile = file("regie.keystore")
            storePassword = "regie-app"
            keyAlias = "regie"
            keyPassword = "regie-app"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("regie")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.11.0")
}
