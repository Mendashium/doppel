import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("yokai.android.library")
    kotlin("multiplatform")
    alias(libs.plugins.sqldelight)
}

kotlin {
    androidTarget()
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(project.dependencies.enforcedPlatform(kotlinx.coroutines.bom))
                implementation(kotlinx.coroutines.core)
                api(libs.sqldelight.coroutines)
            }
        }
        commonTest {
            dependencies {
                implementation(kotlin("test"))
                implementation(kotlinx.coroutines.test)
            }
        }
        androidMain {
            dependencies {
                implementation(libs.sqldelight.android.driver)
            }
        }
        val desktopMain by getting {
            dependencies {
                implementation(libs.sqldelight.sqlite.driver)
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(libs.junit.api)
                runtimeOnly(libs.junit.engine)
            }
        }
    }
}

android {
    namespace = "yokai.sync"
}

sqldelight {
    databases {
        create("SyncDatabase") {
            packageName.set("yokai.sync.db")
            dialect(libs.sqldelight.dialects.sql)
        }
    }
}
