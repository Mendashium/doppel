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
    implementation(projects.sync)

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

    testImplementation(libs.junit.api)
    testRuntimeOnly(libs.junit.engine)
    testImplementation(kotlinx.coroutines.test)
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

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgs(desktopJvmArgs)
}

tasks.register<JavaExec>("runCliTest") {
    group = "verification"
    description = "Runs the headless extension verification runner"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("yokai.desktop.ExtensionTestMainKt")
    jvmArgs(desktopJvmArgs)
}

val jpackageInputDir = layout.buildDirectory.dir("jpackage-input")
val jpackageDestDir = layout.buildDirectory.dir("jpackage")

val prepareJpackageInput by tasks.registering(Sync::class) {
    dependsOn(tasks.jar)
    from(tasks.jar)
    from(configurations.runtimeClasspath) {
        eachFile {
            // Rename dependency JARs with a path hash so distinct Maven groups with identical
            // artifact-version filenames (e.g. org.jetbrains.compose vs androidx.compose) never collide.
            val hash = Integer.toHexString(file.absolutePath.hashCode())
            name = "$hash-$name"
        }
    }
    into(jpackageInputDir)
}

val jpackageModules = listOf(
    "java.base",
    "java.desktop",
    "java.sql",
    "java.naming",
    "java.logging",
    "java.management",
    "java.scripting",
    "java.xml",
    "java.net.http",
    "jdk.crypto.ec",
    "jdk.unsupported",
    "jdk.zipfs",
    "jdk.charsets",
).joinToString(",")

val packageAppImage by tasks.registering(Exec::class) {
    group = "distribution"
    description = "Packages Doppel as a standalone Windows .exe app-image with bundled JDK 21 runtime"
    dependsOn(prepareJpackageInput)

    val jpackageExe = file("${System.getProperty("java.home")}/bin/jpackage.exe")
    val appImageOut = jpackageDestDir.get().dir("Doppel").asFile
    val mainJarName = tasks.jar.get().archiveFileName.get()
    val iconFile = file("src/main/resources/doppel.ico")

    doFirst {
        if (appImageOut.exists()) {
            appImageOut.deleteRecursively()
        }
        jpackageDestDir.get().asFile.mkdirs()
    }

    executable = jpackageExe.absolutePath
    args(
        "--type", "app-image",
        "--name", "Doppel",
        "--app-version", "1.0.0",
        "--vendor", "Mendashium",
        "--icon", iconFile.absolutePath,
        "--input", jpackageInputDir.get().asFile.absolutePath,
        "--dest", jpackageDestDir.get().asFile.absolutePath,
        "--main-jar", mainJarName,
        "--main-class", "yokai.desktop.YokaiDesktopAppKt",
        "--add-modules",
        jpackageModules,
    )
    desktopJvmArgs.forEach { flag ->
        args("--java-options", flag)
    }
    args("--java-options", "-Dfile.encoding=UTF-8")
}

val packageExe by tasks.registering(Exec::class) {
    group = "distribution"
    description = "Packages a single-file Doppel Windows setup .exe installer via jpackage + WiX"
    dependsOn(prepareJpackageInput)

    val jpackageExe = file("${System.getProperty("java.home")}/bin/jpackage.exe")
    val mainJarName = tasks.jar.get().archiveFileName.get()
    val iconFile = file("src/main/resources/doppel.ico")

    val existingPath = System.getenv("PATH").orEmpty()
    val wixDir = file("D:/wix")
    if (wixDir.isDirectory && !existingPath.contains(wixDir.absolutePath, ignoreCase = true)) {
        environment("PATH", "${wixDir.absolutePath};$existingPath")
    }

    doFirst {
        jpackageDestDir.get().asFile.mkdirs()
        jpackageDestDir.get().asFile.listFiles { _, name ->
            name.endsWith(".exe", ignoreCase = true)
        }?.forEach { it.delete() }
    }

    executable = jpackageExe.absolutePath
    args(
        "--type", "exe",
        "--name", "Doppel",
        "--app-version", "1.0.0",
        "--vendor", "Mendashium",
        "--description", "Doppel — Cross-platform Manga Reader with Sync",
        "--icon", iconFile.absolutePath,
        "--win-upgrade-uuid", "8b5b9e84-7f2b-4d4a-9f1a-6c5e2c1a9d01",
        "--win-per-user-install",
        "--win-dir-chooser",
        "--win-menu",
        "--win-menu-group", "Doppel",
        "--win-shortcut",
        "--win-shortcut-prompt",
        "--input", jpackageInputDir.get().asFile.absolutePath,
        "--dest", jpackageDestDir.get().asFile.absolutePath,
        "--main-jar", mainJarName,
        "--main-class", "yokai.desktop.YokaiDesktopAppKt",
        "--add-modules",
        jpackageModules,
    )
    desktopJvmArgs.forEach { flag ->
        args("--java-options", flag)
    }
    args("--java-options", "-Dfile.encoding=UTF-8")
}

val packagePortableZip by tasks.registering(Zip::class) {
    group = "distribution"
    description = "Packages the standalone Doppel Windows app-image into a portable .zip archive"
    dependsOn(packageAppImage)
    from(jpackageDestDir.map { it.dir("Doppel") })
    into("Doppel")
    archiveBaseName.set("Doppel")
    archiveVersion.set("1.0.0")
    archiveClassifier.set("windows-portable")
    destinationDirectory.set(jpackageDestDir)
}
