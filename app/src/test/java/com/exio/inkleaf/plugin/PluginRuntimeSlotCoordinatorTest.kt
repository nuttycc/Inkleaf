package com.exio.inkleaf.plugin

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRuntimeSlotCoordinatorTest {
    @Test
    fun selectsLeastRecentlyUsedIdleRuntimeAndSkipsActiveOrRequested() {
        val coordinator = PluginRuntimeSlotCoordinator(maxActiveIsolates = 3)
        val activeA = coordinator.acquireInvocation("a")
        val runtimeIds = linkedSetOf("a", "b", "c")
        val lastUsed = mapOf("a" to 1L, "b" to 3L, "c" to 2L)

        // "a" is oldest but active, so "c" (lastUsed=2) must be evicted.
        assertEquals(
            "c",
            coordinator.selectEvictionCandidate(runtimeIds, "d", lastUsed),
        )
        // When "c" is requested itself, "b" must be selected instead.
        assertEquals(
            "b",
            coordinator.selectEvictionCandidate(runtimeIds, "c", lastUsed),
        )

        coordinator.releaseInvocation("a", activeA)
        // Now "a" is idle and oldest.
        assertEquals(
            "a",
            coordinator.selectEvictionCandidate(runtimeIds, "d", lastUsed),
        )
    }

    @Test
    fun returnsNullWhenAllSlotsAreBusyOrBelowLimit() {
        val coordinator = PluginRuntimeSlotCoordinator(maxActiveIsolates = 3)
        assertNull(
            coordinator.selectEvictionCandidate(setOf("a", "b"), "c", mapOf("a" to 1L, "b" to 2L))
        )

        coordinator.acquireInvocation("a")
        coordinator.acquireInvocation("b")
        coordinator.acquireInvocation("c")
        assertNull(
            coordinator.selectEvictionCandidate(
                setOf("a", "b", "c"),
                "d",
                mapOf("a" to 1L, "b" to 2L, "c" to 3L),
            )
        )
    }

    @Test
    fun waiterWakesOnlyWhenLastInvocationOfPluginCompletes() = runBlocking {
        val coordinator = PluginRuntimeSlotCoordinator(maxActiveIsolates = 3)
        val a1 = coordinator.acquireInvocation("a")
        val a2 = coordinator.acquireInvocation("a")
        val b = coordinator.acquireInvocation("b")
        val c = coordinator.acquireInvocation("c")
        val runtimes = setOf("a", "b", "c")
        val lastUsed = mapOf("a" to 1L, "b" to 2L, "c" to 3L)

        val seen = coordinator.currentReleaseVersion()
        val waiter = async { coordinator.awaitSlotRelease(seen, timeoutMs = 1_000L) }
        delay(20L)

        // Releasing one of two invocations on "a" must not free the slot or wake the waiter.
        coordinator.releaseInvocation("a", a1)
        delay(20L)
        assertFalse(waiter.isCompleted)
        assertNull(coordinator.selectEvictionCandidate(runtimes, "d", lastUsed))

        // Releasing the final invocation on "a" wakes the waiter and makes "a" evictable.
        coordinator.releaseInvocation("a", a2)
        assertTrue(waiter.await())
        assertEquals("a", coordinator.selectEvictionCandidate(runtimes, "d", lastUsed))

        coordinator.releaseInvocation("b", b)
        coordinator.releaseInvocation("c", c)
    }

    @Test
    fun awaitSlotReleaseReturnsFalseOnTimeoutAndSucceedsOnPriorNotify() = runBlocking {
        val coordinator = PluginRuntimeSlotCoordinator(maxActiveIsolates = 3)
        val seenBeforeNotify = coordinator.currentReleaseVersion()
        assertFalse(coordinator.awaitSlotRelease(seenBeforeNotify, timeoutMs = 30L))

        // Release happens before await starts -> must return immediately without lost wakeup.
        coordinator.notifySlotReleased()
        assertTrue(coordinator.awaitSlotRelease(seenBeforeNotify, timeoutMs = 1_000L))
    }

    @Test
    fun cancelledWaiterDoesNotBreakSubsequentWaiters() = runBlocking {
        val coordinator = PluginRuntimeSlotCoordinator(maxActiveIsolates = 1)
        val active = coordinator.acquireInvocation("a")
        val seen = coordinator.currentReleaseVersion()

        var cancelled = false
        val job1 = launch {
            try {
                coordinator.awaitSlotRelease(seen, timeoutMs = 1_000L)
            } catch (error: CancellationException) {
                cancelled = true
                throw error
            }
        }
        val job2 = async { coordinator.awaitSlotRelease(seen, timeoutMs = 1_000L) }
        delay(20L)
        job1.cancel()
        job1.join()
        assertTrue(cancelled)

        coordinator.releaseInvocation("a", active)
        assertTrue(job2.await())
    }
}
