import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    alias(kotlinx.plugins.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

application {
    mainClass.set("yokai.desktop.ExtensionTestMainKt")
    applicationDefaultJvmArgs = listOf(
        "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.peer=ALL-UNNAMED",
    )
}

dependencies {
    implementation(projects.androidcompat)
    implementation(projects.core.main)
    implementation(projects.source.api)

    implementation(platform(kotlinx.coroutines.bom))
    implementation(kotlinx.coroutines.core)
    implementation(kotlinx.serialization.json)
    implementation(kotlinx.serialization.protobuf)

    implementation(platform(libs.koin.bom))
    implementation(libs.koin.core)
    implementation(libs.koin.injekt)

    implementation(libs.okhttp)
    implementation(libs.okio)
    implementation(libs.rxjava)
    implementation(libs.jsoup)

    implementation(libs.dex2jar.translator)
    implementation(libs.dex2jar.tools)
    implementation(libs.apk.parser)
    implementation(libs.commons.compress)
    implementation(libs.jcef)
    implementation(libs.kotlin.logging)
    implementation(libs.slf4j.simple)
}
