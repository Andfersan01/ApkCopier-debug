plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.andy.apkcopier"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.andy.apkcopier"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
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
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Suas dependências atuais (dexlib2, baksmali, androidx, etc.)
    implementation("com.android.tools.smali:smali-dexlib2:3.0.5")
    implementation("com.android.tools.smali:smali-baksmali:3.0.5")

    // Assinador oficial de APKs do Google (para gerar APKs instaláveis no Android)
    implementation("com.android.tools.build:apksig:8.5.0")
}
