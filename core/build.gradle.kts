// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

plugins {
    kotlin("jvm")
    `java-test-fixtures`
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.connectbot.sshlib:sshlib:0.6.16")
    implementation("io.ktor:ktor-io:3.6.2")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.20")
    testImplementation("junit:junit:4.13.2")
}
