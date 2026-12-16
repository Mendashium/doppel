import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    alias(kotlinx.plugins.serialization)
    kotlin("plugin.compose")
    application
    alias(libs.plugins.sqldelight)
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

dependencies {
    implementation(projects.androidcompat)
    implementation(projects.core.main)
    implementation(projects.domain)
    implementation(projects.source.api)

    implementation(libs.compose.desktop.win)
    implementation(libs.compose.desktop.material3)
    implementation(libs.compose.desktop.icons)

    implementation(platform(kotlinx.coroutines.bom))
    implementation(kotlinx.coroutines.core)
    implementation(kotlinx.coroutines.swing)
    implementation(kotlinx.serialization.json)
    implementation(kotlinx.serialization.protobuf)

    implementation(platform(libs.koin.bom))
    implementation(libs.koin.core)
    implementation(libs.koin.injekt)

    implementation(platform(libs.coil3.bom))
    implementation(libs.coil3.compose)
    implementation(libs.coil3.okhttp)

    implementation(libs.okhttp)
    implementation(libs.okio)
    implementation(libs.rxjava)
    implementation(libs.jsoup)

    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.sqldelight.coroutines)

    implementation(libs.dex2jar.translator)
    implementation(libs.dex2jar.tools)
    implementation(libs.apk.parser)
    implementation(libs.apksig)
    implementation(libs.commons.compress)
    implementation(libs.jcef)
    implementation(libs.kotlin.logging)
    implementation(libs.slf4j.simple)
}

sqldelight {
    databases {
        create("DesktopDatabase") {
            packageName.set("yokai.desktop.db")
            dialect(libs.sqldelight.dialects.sql)
        }
    }
}

val desktopJvmArgs = listOf(
    "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
    "--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED",
    "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
    "--add-opens=java.desktop/java.awt.peer=ALL-UNNAMED",
)

application {
    mainClass.set("yokai.desktop.YokaiDesktopAppKt")
    applicationDefaultJvmArgs = desktopJvmArgs
}

tasks.register<JavaExec>("runCliTest") {
    group = "verification"
    description = "Runs the headless extension verification runner"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("yokai.desktop.ExtensionTestMainKt")
    jvmArgs(desktopJvmArgs)
}
