package eu.kanade.tachiyomi.network.interceptor

internal actual fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L
