import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing is only configured when the keystore exists (CI restores it
// from GitHub secrets). Without it, release builds stay unsigned and debug
// builds use the standard Android debug key, so the project builds locally.
val releaseKeystore = rootProject.file("signing/release.jks")

android {
    namespace = "de.timersync.wear"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        // Phone and Watch app share one applicationId on purpose: the Wear OS
        // Data Layer only connects apps with the same package name and signature.
        applicationId = "de.timersync.phone"
        minSdk = 30
        targetSdk = 35
        versionCode = (property("timersync.versionCode") as String).toInt()
        versionName = property("timersync.versionName") as String
    }

    signingConfigs {
        if (releaseKeystore.exists()) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("SIGNING_STORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("SIGNING_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD").orEmpty()
            }
        }
    }

    buildTypes {
        getByName("release") {
            // R8 keeps the Compose-based watch APK small (about 22 MB unshrunk) for the
            // download over the phone's Bluetooth connection. Reflection only targets
            // framework classes (RemoteViews), which R8 does not touch.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":common"))
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    // Ongoing Activity: shows the phone timer on the watch face / Now Bar.
    implementation("androidx.wear:wear-ongoing:1.1.1")
    implementation("androidx.core:core:1.15.0")
    // Compose for Wear OS (Material 3): lists that follow the round screen.
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.wear.compose:compose-material3:1.5.6")
    implementation("androidx.wear.compose:compose-foundation:1.5.6")
    implementation("androidx.wear.compose:compose-navigation:1.5.6")
    testImplementation("junit:junit:4.13.2")
}
