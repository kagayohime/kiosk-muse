plugins {
    id("com.android.application")
}

android {
    namespace = "jp.nuits.echomuse.helper"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse.helper"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(project(":kws"))
    // Runtime sherpa-onnx (see :kws compileOnly note).
    implementation(files("../kws/libs/sherpa-onnx.aar").builtBy(":kws:fetchSherpaOnnx"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
