/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package xyz.nulldev.androidcompat.config

import java.io.File

/**
 * Lightweight replacement for Suwayomi's ConfigManager/HOCON modules so AndroidCompat
 * runs without typesafe-config/config4k dependencies.
 */
object CompatConfig {
    @Volatile
    var rootDir: String = defaultRootDir()
        private set

    fun setRootDir(path: String) {
        rootDir = path
    }

    private fun defaultRootDir(): String {
        val localAppData = System.getenv("LOCALAPPDATA")
        return if (!localAppData.isNullOrBlank()) {
            File(localAppData, "Yokai/androidcompat").absolutePath
        } else {
            File("androidcompat-root").absolutePath
        }
    }

    val files: FilesConfig
        get() = FilesConfig(rootDir)

    val appInfo: AppInfoConfig = AppInfoConfig()

    val system: SystemConfig = SystemConfig()

    data class FilesConfig(
        private val baseDir: String,
    ) {
        private val appDataDir = File(baseDir, "appdata").absolutePath
        private val extDataDir = File(baseDir, "extappdata").absolutePath

        val rootDir: String = appDataDir
        val externalStorageDir: String = extDataDir
        val dataDir: String = File(appDataDir, "data").absolutePath
        val filesDir: String = File(appDataDir, "files").absolutePath
        val cacheDir: String = File(appDataDir, "cache").absolutePath
        val codeCacheDir: String = File(appDataDir, "code_cache").absolutePath
        val noBackupFilesDir: String = File(appDataDir, "no_backup").absolutePath
        val databasesDir: String = File(appDataDir, "databases").absolutePath
        val prefsDir: String = File(appDataDir, "shared_prefs").absolutePath
        val externalFilesDirs: List<String> = listOf(File(extDataDir, "files").absolutePath)
        val obbDirs: List<String> = listOf(File(extDataDir, "obb").absolutePath)
        val externalCacheDirs: List<String> = listOf(File(extDataDir, "cache").absolutePath)
        val externalMediaDirs: List<String> = listOf(File(extDataDir, "media").absolutePath)
        val downloadCacheDir: String = File(extDataDir, "downloadCache").absolutePath
        val packageDir: String = File(baseDir, "packages").absolutePath
    }

    data class AppInfoConfig(
        val packageName: String = "eu.kanade.tachiyomi",
        val debug: Boolean = true,
    )

    class SystemConfig {
        val isDebuggable: Boolean = true
        private val properties = mutableMapOf<String, String>()

        fun hasProperty(property: String): Boolean = properties.containsKey(property)

        fun getStringProperty(property: String): String = properties.getValue(property)

        fun getIntProperty(property: String): Int = properties.getValue(property).toInt()

        fun getLongProperty(property: String): Long = properties.getValue(property).toLong()

        fun getBooleanProperty(property: String): Boolean = properties.getValue(property).toBoolean()
    }
}
