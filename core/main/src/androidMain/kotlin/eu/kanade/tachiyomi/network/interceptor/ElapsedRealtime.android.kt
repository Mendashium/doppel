package eu.kanade.tachiyomi.network.interceptor

import android.os.SystemClock

internal actual fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
