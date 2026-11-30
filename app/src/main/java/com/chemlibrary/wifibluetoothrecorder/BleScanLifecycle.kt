package com.example.wifibluetoothrecorder

/** Serializes scanner registration, retry state, and final teardown across service threads. */
internal class BleScanLifecycle<Scanner : Any>(private val stopScan: (Scanner) -> Unit) {
    private var scanner: Scanner? = null
    private var started = false
    private var legacyFallback = false
    private var closed = false

    @Synchronized
    fun startIfNeeded(findScanner: () -> Scanner?, startScan: (Scanner, Boolean) -> Unit) {
        if (closed || started) return
        val candidate = findScanner() ?: return
        scanner = candidate
        started = true
        try {
            startScan(candidate, legacyFallback)
        } catch (e: Exception) {
            started = false
            throw e
        }
    }

    @Synchronized
    fun adapterOff() {
        scanner = null
        started = false
    }

    @Synchronized
    fun scanFailed(unsupportedFeature: Boolean) {
        if (unsupportedFeature) legacyFallback = true
        started = false
    }

    @Synchronized
    fun close() {
        closed = true
        val current = scanner
        scanner = null
        started = false
        if (current != null) stopScan(current)
    }
}
