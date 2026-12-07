// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Agent version: HECATE_AGENT_VERSION (release tag in CI, like the other lampad
// packages), otherwise the Rust crate manifest.
val cargoManifest = rootProject.file("../Cargo.toml")
val agentVersion: String = System.getenv("HECATE_AGENT_VERSION")
    ?.trim()
    ?.removePrefix("v")
    ?.takeIf { it.isNotEmpty() }
    ?: Regex("""(?m)^version\s*=\s*"([^"]+)"""")
        .find(cargoManifest.readText())
        ?.groupValues?.get(1)
    ?: error("version not found in ${cargoManifest.path}")
require(Regex("""^\d+\.\d+\.\d+([-+][0-9A-Za-z.-]+)?$""").matches(agentVersion)) {
    "agent version must be semver X.Y.Z, got '$agentVersion'"
}

fun versionCodeOf(version: String): Int {
    val parts = version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val (major, minor, patch) = (parts + listOf(0, 0, 0)).take(3)
    return major * 1_000_000 + minor * 1_000 + patch
}

// Release signing comes from an untracked keystore.properties (see README).
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "io.github.codebfu.hecate.lampad"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.codebfu.hecate.lampad"
        minSdk = 30
        targetSdk = 36
        versionCode = versionCodeOf(agentVersion)
        versionName = agentVersion
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (keystoreProperties.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Keep .so files extractable-free and page aligned (16 KB devices).
            useLegacyPackaging = false
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // zxing-android-embedded calls androidx.core (ContextCompat) for the camera
    // permission but does not ship it: without this the scanner crashes on open.
    implementation("androidx.core:core:1.16.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Build the Rust JNI library with cargo-ndk before packaging.
// Skip with -PskipCargo=true when jniLibs are already up to date.
val cargoBuild by tasks.registering(Exec::class) {
    group = "build"
    description = "Build libhecate_lampad_android.so for all ABIs with cargo-ndk"
    workingDir = rootProject.file("..")
    environment("HECATE_AGENT_VERSION", agentVersion)
    environment("ANDROID_NDK_HOME", android.ndkDirectory.absolutePath)
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a", "-t", "x86_64",
        "-P", "30",
        "-o", file("src/main/jniLibs").absolutePath,
        "build", "--release", "--locked",
    )
}

tasks.named("preBuild") {
    if (!project.hasProperty("skipCargo")) {
        dependsOn(cargoBuild)
    }
}
