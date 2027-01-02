// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

// AGP 9 compiles Kotlin itself (built-in Kotlin). The Kotlin Android plugin
// must not be applied here too. The Compose compiler plugin stays.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val licenseAssetsDir = layout.buildDirectory.dir("generated/licenseAssets")
val copyLicenseAssets = tasks.register<Copy>("copyLicenseAssets") {
    from(rootProject.file("LICENSE"))
    from(rootProject.file("NOTICE.md"))
    from(rootProject.file("LICENSES")) {
        into("licenses")
    }
    into(licenseAssetsDir)
}

android {
    namespace = "com.krish.subextractor"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.krish.subextractor"
        minSdk = 28
        targetSdk = 36
        versionCode = 34
        versionName = "2.14"
        // The Actions run that built this, so beta updates know what is newer. 0 elsewhere.
        buildConfigField("long", "CI_RUN", "${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}L")

        ndk {
            abiFilters += "arm64-v8a"
        }

    }

    // The same key as before, so the update installs over the old app.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // Only "release" is published: R8 removes unused code and it is not debuggable, which makes
    // Compose much smoother. It is signed with the same key as before.
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // AGP 9 does not accept Provider instances in the Android source set API.
    // Resolve the generated folder to a plain directory.
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/licenseAssets").get().asFile)

    packaging {
        jniLibs {
            // The bundled tools load their libraries from the extracted folder,
            // so legacy (extracted) packaging must stay on.
            useLegacyPackaging = true
            pickFirsts += "**/*.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    // The app is English only, so library translations are left out.
    androidResources {
        noCompress += "onnx"
        localeFilters += "en"
    }
}

tasks.named("preBuild").configure { dependsOn(copyLicenseAssets) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(composeBom)

    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Full MediaInfo library (MediaInfoLib + ZenLib, BSD-2-Clause) for the Inspect screen.
    implementation("io.github.marlboro-advance:mediainfo-android:1.0.2")

    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.21.1")

    testImplementation("junit:junit:4.13.2")
}
