plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.sifi11.ditherlauncher"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.sifi11.ditherlauncher"
        minSdk = 29
        targetSdk = 36
        versionCode = (System.getenv("DITHER_VERSION_CODE") ?: "1").toInt()
        versionName = "0.14.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    // Release signing comes from the environment (CI secrets or a local keystore). Without it a
    // release build falls back to the debug key, so it still installs for testing.
    val keystore = System.getenv("DITHER_KEYSTORE")?.let(::file)?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = keystore
            storeType = "pkcs12"
            storePassword = System.getenv("DITHER_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("DITHER_KEY_ALIAS") ?: "dither"
            keyPassword = System.getenv("DITHER_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        jniLibs {
            // proot is started as a program, so it has to exist as a file in the native library
            // directory. That is the only place Android lets an app execute its own files from.
            useLegacyPackaging = true
            keepDebugSymbols += listOf("**/libproot.so", "**/libproot_loader.so", "**/libtalloc.so", "**/libandroid-shmem.so")
        }
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":terminal"))
    implementation(project(":rfb"))
    implementation(libs.dither.design)
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation("androidx.lifecycle:lifecycle-process:2.9.4")
    testImplementation(libs.junit)
    testImplementation("org.json:json:20250517")
}
