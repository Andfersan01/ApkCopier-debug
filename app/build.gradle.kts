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
        versionCode = 2
        versionName = "2.0"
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

    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Engenharia Reversa + Recompilador Smali -> DEX
    implementation("com.android.tools.smali:smali-dexlib2:3.0.5")
    implementation("com.android.tools.smali:smali-baksmali:3.0.5")
    implementation("com.android.tools.smali:smali:3.0.5")

    // Assinatura digital de APKs e Certificado X.509
    implementation("com.android.tools.build:apksig:8.5.0")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
} 
