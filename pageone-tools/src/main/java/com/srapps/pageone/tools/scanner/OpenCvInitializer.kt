package com.srapps.pageone.tools.scanner

import org.opencv.android.OpenCVLoader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Safely initializes OpenCV native libraries once per process via OpenCVLoader.initLocal().
 */
object OpenCvInitializer {

    private val initialized = AtomicBoolean(false)

    @Volatile
    var isReady: Boolean = false
        private set

    fun ensureInitialized(): Boolean {
        if (initialized.compareAndSet(false, true)) {
            isReady = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        }
        return isReady
    }
}
