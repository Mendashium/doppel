package xyz.nulldev.androidcompat.info

import android.content.pm.ApplicationInfo
import xyz.nulldev.androidcompat.config.CompatConfig

class ApplicationInfoImpl : ApplicationInfo() {
    val appInfoConfig: CompatConfig.AppInfoConfig
        get() = CompatConfig.appInfo

    val debug: Boolean get() = appInfoConfig.debug

    init {
        super.packageName = appInfoConfig.packageName
    }
}
