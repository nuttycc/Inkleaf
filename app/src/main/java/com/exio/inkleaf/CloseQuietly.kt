package com.exio.inkleaf

import java.io.Closeable

/** For teardown only: a failed close must not mask the original error or skip other releases. */
internal fun Closeable.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
        // The resource is already being discarded.
    }
}
