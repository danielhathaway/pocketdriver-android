package com.example.wifibluetoothrecorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException

class BleScanLifecycleTest {
    @Test fun shutdownStopsAnInFlightRegistrationAfterItCompletes() {
        val events = mutableListOf<String>()
        val registrationEntered = CountDownLatch(1)
        val finishRegistration = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val lifecycle = BleScanLifecycle<String> { events += "stop $it" }
        val threads = Executors.newFixedThreadPool(2)

        try {
            val registration = threads.submit {
                lifecycle.startIfNeeded({ "scanner" }) { scanner, _ ->
                    registrationEntered.countDown()
                    assertTrue(finishRegistration.await(5, SECONDS))
                    events += "start $scanner"
                }
            }
            assertTrue(registrationEntered.await(5, SECONDS))

            val teardown = threads.submit {
                closing.countDown()
                lifecycle.close()
            }
            assertTrue(closing.await(5, SECONDS))
            assertThrows(TimeoutException::class.java) { teardown.get(100, MILLISECONDS) }

            finishRegistration.countDown()
            registration.get(5, SECONDS)
            teardown.get(5, SECONDS)
            assertEquals(listOf("start scanner", "stop scanner"), events)
        } finally {
            finishRegistration.countDown()
            threads.shutdownNow()
        }
    }

    @Test fun lateScanCycleCannotAcquireOrRegisterAScannerAfterShutdown() {
        val lifecycle = BleScanLifecycle<String> { error("No scanner was registered") }
        lifecycle.close()

        lifecycle.startIfNeeded({ error("Scanner lookup after shutdown") }) { _, _ ->
            error("Scan registration after shutdown")
        }
    }

    @Test fun unsupportedScanCanRetryInLegacyMode() {
        val modes = mutableListOf<Boolean>()
        val stopped = mutableListOf<String>()
        val lifecycle = BleScanLifecycle<String> { stopped += it }
        val start: (String, Boolean) -> Unit = { _, legacy -> modes += legacy }

        lifecycle.startIfNeeded({ "scanner" }, start)
        lifecycle.scanFailed(unsupportedFeature = true)
        lifecycle.startIfNeeded({ "scanner" }, start)
        lifecycle.startIfNeeded({ "scanner" }, start)
        lifecycle.close()

        assertEquals(listOf(false, true), modes)
        assertEquals(listOf("scanner"), stopped)
    }
}
