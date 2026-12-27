import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signing = rootProject.file("signing.properties").takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use(::load) } }

android {
    namespace = "dev.earshot"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "dev.earshot"
        minSdk = 33
        targetSdk = 37
        versionCode = 6
        versionName = "2.1.0"
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
    }

    // The search through the song packs.
    ndkVersion = "30.0.16248370"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "4.1.2" } }

    signingConfigs {
        if (signing != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("password")
            keyAlias = signing.getProperty("alias")
            keyPassword = signing.getProperty("password")
        }
    }

    // Two editions of the same app. Whatever one of them has and the other doesn't is in src/full and src/play.
    flavorDimensions += "edition"
    productFlavors {
        /** The one on GitHub. */
        create("full") { dimension = "edition"; isDefault = true }
        /** The one for Google Play, with an ID of its own so that both fit on one phone. */
        create("play") {
            dimension = "edition"
            applicationId = "com.songglow"
            // The store hands every device its own kind only, and also has some that are not phones.
            ndk { abiFilters += "x86_64" }
            proguardFile("play-rules.pro")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            // The phone is arm64. `-Pemulator` adds the emulator's kind of processor for testing this exact build.
            ndk { abiFilters += listOf("arm64-v8a") + if (providers.gradleProperty("emulator").isPresent) listOf("x86_64") else emptyList() }
        }
        // The release build as it ships, except that it can listen to a computer like the debug build does.
        create("rehearsal") {
            initWith(getByName("release"))
            applicationIdSuffix = ".rehearsal"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            ndk { abiFilters += "x86_64" }
        }
    }

    sourceSets { getByName("rehearsal") { kotlin.directories += "src/debug/kotlin" } }

    buildFeatures { compose = true; buildConfig = true }

    androidResources {
        // Read in place, straight from the installed app.
        noCompress += listOf("tflite", "pack")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging { resources.excludes += listOf("META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin/**") }
    lint { disable += listOf("GoogleAppIndexingWarning"); abortOnError = false }
}

dependencies {
    implementation(project(":engine"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.graphics:graphics-shapes:1.1.0")
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    // Covers come from the web. The edition for Google Play has none.
    "fullImplementation"("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.google.ai.edge.litert:litert:2.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
