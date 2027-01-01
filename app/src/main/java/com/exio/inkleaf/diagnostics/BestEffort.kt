package com.exio.inkleaf.diagnostics

import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** For optional work. Log only a fixed operation name and the exception type, never user data. */
internal inline fun runBestEffort(operation: String, action: () -> Unit) {
    try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Timber.w("%s failed: %s", operation, error.javaClass.simpleName)
    }
}
