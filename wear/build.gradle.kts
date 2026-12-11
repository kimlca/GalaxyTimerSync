import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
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
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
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
    implementation("androidx.core:core:1.13.1")
    testImplementation("junit:junit:4.13.2")
}
