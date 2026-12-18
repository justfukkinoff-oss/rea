import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runtimeZip = file("src/main/assets/rea-runtime.zip")
val nodeRuntime = file("src/main/jniLibs/arm64-v8a/libnode.so")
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
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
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
        if (!nodeRuntime.isFile) {
            throw GradleException(
                "Missing ${nodeRuntime.path}. Run `node android/scripts/prepare-runtime.mjs` from the repository root first.",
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
