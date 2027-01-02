// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "net.zzjin.luiginette"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "net.zzjin.luiginette"
        minSdk = 36
        targetSdk = 37
        versionCode = System.getenv("LUIGINETTE_VERSION_CODE")?.toIntOrNull() ?: 3
        versionName = System.getenv("LUIGINETTE_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.3.0"
    }
    signingConfigs {
        val keystoreFile = System.getenv("LUIGINETTE_KEYSTORE_FILE")
            ?.takeIf { it.isNotBlank() }
            ?.let(::file)
        val keystorePassword = System.getenv("LUIGINETTE_KEYSTORE_PASSWORD")
        val keyAliasValue = System.getenv("LUIGINETTE_KEY_ALIAS")
        val keyPasswordValue = System.getenv("LUIGINETTE_KEY_PASSWORD")
            ?.takeIf { it.isNotEmpty() }
            ?: keystorePassword
        if (keystoreFile != null && keystoreFile.isFile &&
            !keystorePassword.isNullOrEmpty() &&
            !keyAliasValue.isNullOrEmpty() &&
            !keyPasswordValue.isNullOrEmpty()
        ) {
            create("release") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            val robolectricRepo = System.getenv("ROBOLECTRIC_DEPENDENCY_REPO_URL")
                ?.takeIf { it.isNotBlank() }
                ?: "https://repo.maven.apache.org/maven2"
            it.systemProperty("robolectric.dependency.repo.url", robolectricRepo)
            it.maxHeapSize = "1024m"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation(testFixtures(project(":core")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // The Compose test dependency still pulls an Espresso injector removed in Android 17.
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
