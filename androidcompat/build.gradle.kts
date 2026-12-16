import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    alias(kotlinx.plugins.serialization)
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
    api(libs.android.stubs)

    compileOnly(libs.xmlpull)
    compileOnly(androidx.annotation)
    compileOnly(libs.apksig)

    implementation(platform(libs.koin.bom))
    implementation(libs.koin.core)
    implementation(platform(kotlinx.coroutines.bom))
    implementation(kotlinx.coroutines.core)
    implementation(kotlinx.serialization.json)
    implementation(libs.rxjava)
    implementation(libs.jsoup)

    implementation(libs.dex2jar.translator)
    implementation(libs.dex2jar.tools)
    implementation(libs.apk.parser)
    implementation(libs.icu4j)
    implementation(libs.polyglot.core)
    implementation(libs.polyglot.graaljs)
    implementation(libs.settings.core)
    implementation(libs.settings.serialization)
    implementation(libs.kotlin.logging)
    implementation(libs.slf4j.simple)
    implementation(kotlin("reflect"))
    api(libs.jcef)
}
