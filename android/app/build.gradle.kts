import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runtimeZip = file("src/main/assets/rea-runtime.zip")
val prootRuntime = file("src/main/jniLibs/arm64-v8a/libproot.so")
val prootLoader = file("src/main/jniLibs/arm64-v8a/libproot-loader.so")
val runtimeSha256 = if (runtimeZip.isFile) {
    MessageDigest.getInstance("SHA-256")
        .digest(runtimeZip.readBytes())
        .joinToString("") { byte -> "%02x".format(byte) }
} else {
    ""
}

android {
    namespace = "tools.rea.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "tools.rea.android"
        minSdk = 26
        targetSdk = 28
        versionCode = 2
        versionName = "0.2.0"
        buildConfigField("String", "RUNTIME_SHA256", "\"$runtimeSha256\"")
        ndk {
            abiFilters += "arm64-v8a"
        }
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

    buildFeatures {
        buildConfig = true
    }

    androidResources {
        noCompress += "rea-runtime.zip"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

tasks.named("preBuild") {
    doFirst {
        if (!runtimeZip.isFile) {
            throw GradleException(
                "Missing ${runtimeZip.path}. Run `node android/scripts/prepare-runtime.mjs` from the repository root first.",
            )
        }
        if (!prootRuntime.isFile || !prootLoader.isFile) {
            throw GradleException(
                "Missing PRoot runtime binaries. Run `node android/scripts/prepare-runtime.mjs` from the repository root first.",
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.10.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.12.0")
}
