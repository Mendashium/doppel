package yokai.core

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Severity

/**
 * No-op replacement for upstream Firebase Crashlytics log writer so personal builds
 * never send crash or analytics telemetry to upstream servers.
 */
class CrashlyticsLogWriter : LogWriter() {
    override fun isLoggable(tag: String, severity: Severity): Boolean = false

    override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) = Unit
}
