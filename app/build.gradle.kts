plugins {
    alias(libs.plugins.android.application)
    // Kotlin itself comes from AGP 9's built-in Kotlin support; only the Compose
    // compiler plugin is applied on top of it.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.sui.recorder"
    // androidx.core 1.19.x declares minCompileSdk=37, and Compose 1.13.x declares
    // minCompileSdk=37 with minCompileMinorSdk=1, so the platform has to be 37.1.
    // targetSdk stays at 36: compiling against newer APIs is not a behaviour change.
    compileSdk = 37
    compileSdkMinor = 1

    // Pinned so CI and local builds agree on the exact NDK. The workflow installs
    // this same revision; bump both together.
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.sui.recorder"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"

        vectorDrawables { useSupportLibrary = true }

        // 64-bit ARM is the primary target (the required build gate); the others keep
        // emulators and older devices usable.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DSUI_HOST_BUILD=OFF",
                )
                cppFlags += listOf("-fno-rtti")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_FILE")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = false
        }
    }

    androidResources {
        // The DSP engine works on raw floats/shorts; nothing needs legacy PNG crunching.
        noCompress += listOf("ogg", "opus", "wav")
    }
}

// jvmTarget is not set explicitly: built-in Kotlin defaults it to
// compileOptions.targetCompatibility (17 above).

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    // Reactive storage: the library index, tags and bookmarks.
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // Privilege bridge for Shizuku mode. The provider entry lives in the manifest.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
}